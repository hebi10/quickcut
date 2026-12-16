#!/usr/bin/env python3
"""Apply verified QuickCut Korean Play listing changes in one protected edit.

No upload retry and no production track changes. All edits are committed atomically.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

PACKAGE = "com.hebi.quickcut"
API = "https://androidpublisher.googleapis.com"
BASE = "/androidpublisher/v3/applications/" + PACKAGE
LOCALE = "ko-KR"
FOLDER = Path("store/google-play")
IMAGE_UPDATE_TYPES = ("featureGraphic", "phoneScreenshots")


def verified_assets(folder=FOLDER):
    assets = {
        "icon": [folder / "icon.png"],
        "featureGraphic": [folder / "featureGraphic.png"],
        "phoneScreenshots": sorted((folder / LOCALE / "phoneScreenshots").glob("*.png")),
    }
    if [p.stem for p in assets["phoneScreenshots"]] != [f"{i:02d}" for i in range(1, 9)]:
        raise ValueError("Expected exactly eight ordered phone screenshots")
    sizes = {"icon": (512, 512), "featureGraphic": (1024, 500),
             "phoneScreenshots": (1080, 1920)}
    summary = {}
    for kind, files in assets.items():
        entries = []
        for file in files:
            data = file.read_bytes()
            if (len(data) < 1000 or len(data) > 10_000_000
                    or data[:8] != bytes.fromhex("89504e470d0a1a0a")
                    or data[12:16] != b"IHDR"):
                raise ValueError("Invalid Play PNG asset: " + str(file))
            width = int.from_bytes(data[16:20], "big")
            height = int.from_bytes(data[20:24], "big")
            if (width, height) != sizes[kind]:
                raise ValueError(f"Invalid Play PNG dimensions: {file}, {(width, height)}")
            if kind != "icon" and data[24:26] != b"\x08\x02":
                raise ValueError(f"Expected 24-bit RGB without alpha: {file}")
            entries.append({"file": str(file), "bytes": len(data),
                            "sha256": hashlib.sha256(data).hexdigest()})
        summary[kind] = entries
    manifest = json.loads((folder / LOCALE / "phoneScreenshots" / "manifest.json").read_text(encoding="utf-8"))
    screenshots = manifest.get("screenshots", [])
    if manifest.get("locale") != LOCALE or not isinstance(screenshots, list) or len(screenshots) != 8:
        raise ValueError("Screenshot approval manifest does not match the Korean listing")
    for entry, approved in zip(summary["phoneScreenshots"], screenshots):
        if (not isinstance(approved, dict)
                or Path(entry["file"]).name != approved.get("name")
                or entry["sha256"] != approved.get("sha256")):
            raise ValueError("Screenshot content differs from the approved final-copy manifest")
    return assets, summary


def valid_title(title):
    return (isinstance(title, str) and 1 <= len(title) <= 30
            and title.strip() == title and title.isprintable())


def verified_listing_title(summary, folder=FOLDER):
    config_path = folder / LOCALE / "listing.json"
    try:
        config = json.loads(config_path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return None
    if (not isinstance(config, dict)
            or set(config) != {"locale", "title", "featureGraphic_sha256", "source_app_tree"}
            or config["locale"] != LOCALE):
        raise ValueError("Invalid Korean Play listing configuration")
    if not valid_title(config["title"]):
        raise ValueError("Play title must contain 1–30 printable characters with no outer whitespace")
    if config["featureGraphic_sha256"] != summary["featureGraphic"][0]["sha256"]:
        raise ValueError("Feature graphic differs from the approved file hash")
    expected_tree = config["source_app_tree"]
    if not isinstance(expected_tree, str) or not re.fullmatch(r"[a-f0-9]{40}", expected_tree):
        raise ValueError("Invalid approved app source tree")
    try:
        actual_tree = subprocess.run(
            ["git", "rev-parse", "--verify", "HEAD:app/src/main"],
            check=True, capture_output=True, text=True, timeout=15,
        ).stdout.strip()
    except (OSError, subprocess.SubprocessError):
        raise ValueError("Cannot verify the app source tree in this checkout") from None
    if actual_tree != expected_tree:
        raise ValueError("App source tree differs from the approved captures")
    return config["title"]


def play_request(token, method, path, body=None, asset=None):
    if not re.fullmatch(
        r"/edits(?:/[A-Za-z0-9_-]+(?:(?:/listings(?:/ko-KR"
        r"(?:/(?:icon|featureGraphic|phoneScreenshots))?)?)|(?::(?:validate|commit)))?)?",
        path,
    ):
        raise ValueError("Unexpected Google Play endpoint: refusing API call")
    is_korean_listing = re.fullmatch(r"/edits/[A-Za-z0-9_-]+/listings/ko-KR", path) is not None
    if method == "PATCH":
        if (not is_korean_listing or asset is not None or not isinstance(body, dict)
                or set(body) != {"title"} or not valid_title(body["title"])):
            raise ValueError("Only a title patch to the Korean listing is supported")
    elif is_korean_listing and (method != "GET" or body is not None or asset is not None):
        raise ValueError("Only reading the Korean listing or patching its title is supported")
    query = "?uploadType=media" if asset is not None else ""
    if path.endswith(":commit"):
        path += "?changesInReviewBehavior=ERROR_IF_IN_REVIEW"
    url = API + ("/upload" if asset is not None else "") + BASE + path + query
    if asset is not None:
        data = Path(asset).read_bytes()
        content_type = "image/png"
    elif body is not None:
        data = json.dumps(body).encode("utf-8")
        content_type = "application/json; charset=utf-8"
    else:
        data = None
        content_type = "application/json"
    request = Request(url, data=data, method=method,
                      headers={"Authorization": "Bearer " + token,
                               "Accept": "application/json",
                               "Content-Type": content_type})
    try:
        with urlopen(request, timeout=90 if asset else 45) as response:
            raw = response.read()
            return json.loads(raw) if raw else {}
    except HTTPError as error:
        raise RuntimeError(f"Google Play {method} returned HTTP {error.code}") from None
    except (URLError, TimeoutError, OSError, ValueError):
        raise RuntimeError("Google Play connection/result failed; mutation was not retried") from None


def image_hashes(token, endpoint):
    response = play_request(token, "GET", endpoint)
    images = response.get("images", []) if isinstance(response, dict) else None
    if not isinstance(images, list):
        raise ValueError("Google Play returned malformed image inventory")
    digests = []
    for image in images:
        digest = image.get("sha256") if isinstance(image, dict) else None
        if not isinstance(digest, str) or not re.fullmatch(r"[a-fA-F0-9]{64}", digest):
            raise ValueError("Google Play returned a missing or invalid image checksum")
        digests.append(digest.lower())
    return digests


def publish(token, assets, commit=False, *, title=None):
    if title is not None:
        if not valid_title(title):
            raise ValueError("Invalid approved Korean Play title")
        assets = {kind: assets[kind] for kind in IMAGE_UPDATE_TYPES}
    expected = {
        kind: [hashlib.sha256(file.read_bytes()).hexdigest() for file in files]
        for kind, files in assets.items()
    }
    edit = play_request(token, "POST", "/edits", {})
    edit_id = edit.get("id") if isinstance(edit, dict) else None
    if not isinstance(edit_id, str) or not re.fullmatch(r"[a-zA-Z0-9_-]+", edit_id):
        raise ValueError("Google Play returned an invalid edit ID")
    prefix = "/edits/" + edit_id
    endpoint = prefix + "/listings/" + LOCALE
    committed = False
    try:
        response = play_request(token, "GET", prefix + "/listings")
        listings = response.get("listings") if isinstance(response, dict) else None
        if not isinstance(listings, list) or any(not isinstance(item, dict) for item in listings):
            raise ValueError("Google Play returned malformed listing inventory")
        localized = [item for item in listings if item.get("language") == LOCALE]
        if len(localized) != 1:
            raise ValueError("Expected one existing Korean listing")
        existing = localized[0]
        change_title = title is not None and existing.get("title") != title
        changed_images = {
            kind: assets[kind] for kind, digests in expected.items()
            if image_hashes(token, endpoint + "/" + kind) != digests
        }
        if not changed_images and not change_title:
            return {"mode": "unchanged", "locale": LOCALE, "uploaded": False}
        if not commit:
            return {"mode": "read-only", "locale": LOCALE, "uploaded": False}
        if change_title:
            play_request(token, "PATCH", endpoint, body={"title": title})
        for kind, files in changed_images.items():
            image_endpoint = endpoint + "/" + kind
            play_request(token, "DELETE", image_endpoint)
            for file in files:
                result = play_request(token, "POST", image_endpoint, asset=file)
                if not result.get("image", {}).get("id"):
                    raise ValueError("Google Play image upload did not return an image ID")
        # Read back the title, other listing fields, and approved image hashes
        # within the same edit before sending it for validation.
        if title is not None:
            listing = play_request(token, "GET", endpoint)
            if listing != {**existing, "title": title}:
                raise ValueError("Google Play listing differs from the approved title-only update")
        for kind, digests in expected.items():
            if image_hashes(token, endpoint + "/" + kind) != digests:
                raise ValueError(f"Google Play uploaded {kind} does not match approved file hashes")
        play_request(token, "POST", prefix + ":validate", {})
        # Never retry an uncertain commit or destroy its edit on a network error.
        committed = True
        play_request(token, "POST", prefix + ":commit")
        return {"mode": "committed", "locale": LOCALE, "uploaded": bool(changed_images),
                "title_updated": change_title,
                "precommit_sha256_verified": True,
                "review_or_publication_verified": False,
                "images": {key: len(value) for key, value in changed_images.items()}}
    finally:
        if not committed:
            try:
                play_request(token, "DELETE", prefix)
            except RuntimeError:
                pass


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check-only", action="store_true")
    parser.add_argument("--publish", action="store_true")
    args = parser.parse_args()
    if args.check_only == args.publish:
        raise SystemExit("Select exactly one of --check-only or --publish")
    assets, summary = verified_assets()
    title = verified_listing_title(summary)
    if args.check_only:
        validation = {"result": "assets_valid", "files": summary}
        if title is not None:
            validation["listing"] = {"locale": LOCALE, "title": title,
                                     "image_types": IMAGE_UPDATE_TYPES}
        print(json.dumps(validation, ensure_ascii=False, sort_keys=True))
        return
    token = os.environ.get("PLAY_ACCESS_TOKEN", "")
    if not token or any(ch.isspace() for ch in token):
        raise SystemExit("PLAY_ACCESS_TOKEN is missing or malformed")
    result = publish(token, assets, commit=True, title=title)
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
