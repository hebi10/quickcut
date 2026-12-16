#!/usr/bin/env python3
"""Offline safety tests for Google Play listing publication in a single edit."""
import importlib.util
import hashlib
import io
import json
from pathlib import Path
import shutil
import tempfile
from unittest.mock import patch
import unittest

source = Path(__file__).with_name("publish-play-listing-images.py")
spec = importlib.util.spec_from_file_location("play_image_publisher", source)
assert spec and spec.loader
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)

KOREAN_TITLE = "퀵컷 - 동영상 자르기 · 일괄 편집"


class ListingAssetTests(unittest.TestCase):
    def test_real_assets_are_all_valid(self):
        assets, records = mod.verified_assets()
        self.assertEqual(len(assets["phoneScreenshots"]), 8)
        self.assertEqual(len(records["icon"]), 1)
        self.assertEqual(len(records["featureGraphic"]), 1)
        self.assertEqual(len(records["phoneScreenshots"]), 8)

    def test_wrong_directory_fails_closed(self):
        with self.assertRaisesRegex(ValueError, "exactly eight"):
            mod.verified_assets(Path("/this-does-not-exist"))

    def test_approved_screenshot_digest_mismatch_blocks_upload(self):
        with tempfile.TemporaryDirectory() as temp:
            cloned = Path(temp) / "google-play"
            shutil.copytree(mod.FOLDER, cloned)
            manifest = cloned / "ko-KR" / "phoneScreenshots" / "manifest.json"
            data = json.loads(manifest.read_text(encoding="utf-8"))
            data["screenshots"][0]["sha256"] = "0" * 64
            manifest.write_text(json.dumps(data), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "approved final-copy"):
                mod.verified_assets(cloned)

    def test_config_requires_the_reviewed_title_feature_graphic_and_app_tree(self):
        _, summary = mod.verified_assets()
        tree = "a" * 40
        config = {"locale": "ko-KR", "title": KOREAN_TITLE,
                  "featureGraphic_sha256": summary["featureGraphic"][0]["sha256"],
                  "source_app_tree": tree}
        result = mod.subprocess.CompletedProcess(args=[], returncode=0, stdout=tree + "\n")
        with tempfile.TemporaryDirectory() as temp, patch.object(mod.subprocess, "run",
                                                                 return_value=result) as git:
            root = Path(temp)
            self.assertIsNone(mod.verified_listing_title(summary, root))
            path = root / "ko-KR" / "listing.json"
            path.parent.mkdir()
            path.write_text(json.dumps(config), encoding="utf-8")
            self.assertEqual(mod.verified_listing_title(summary, root), KOREAN_TITLE)
            git.assert_called_once_with(
                ["git", "rev-parse", "--verify", "HEAD:app/src/main"],
                check=True, capture_output=True, text=True, timeout=15,
            )
            for field, value, message in (
                ("locale", "en-US", "Invalid Korean"),
                ("title", "가" * 31, "1–30 printable"),
                ("title", KOREAN_TITLE + "\n", "1–30 printable"),
                ("featureGraphic_sha256", "0" * 64, "approved file hash"),
                ("source_app_tree", "b" * 40, "approved captures"),
            ):
                with self.subTest(field=field, value=value):
                    path.write_text(json.dumps({**config, field: value}), encoding="utf-8")
                    with self.assertRaisesRegex(ValueError, message):
                        mod.verified_listing_title(summary, root)

    def test_no_listing_does_not_delete_any_current_images(self):
        called = []
        def fake(token, method, path, body=None, asset=None):
            called.append((method, path))
            if method == "POST" and path == "/edits":
                return {"id": "test_edit"}
            if method == "GET" and path == "/edits/test_edit/listings":
                return {"listings": [{"language": "en-US"}]}
            return {}
        assets, _ = mod.verified_assets()
        with patch.object(mod, "play_request", side_effect=fake):
            with self.assertRaisesRegex(ValueError, "Korean listing"):
                mod.publish("dummy", assets, commit=True)
        self.assertEqual([m for m, _ in called], ["POST", "GET", "DELETE"])

    def test_matching_remote_checksums_never_upload_or_commit(self):
        events = []
        assets, _ = mod.verified_assets()
        expected = {kind: [
            __import__("hashlib").sha256(file.read_bytes()).hexdigest() for file in files
        ] for kind, files in assets.items()}

        def fake(token, method, path, body=None, asset=None):
            events.append((method, path, asset))
            if method == "POST" and path == "/edits":
                return {"id": "test_edit"}
            if method == "GET" and path.endswith("/listings"):
                return {"listings": [{"language": "ko-KR"}]}
            if method == "GET":
                kind = path.rsplit("/", 1)[-1]
                return {"images": [{"sha256": sha} for sha in expected[kind]]}
            return {}

        with patch.object(mod, "play_request", side_effect=fake):
            result = mod.publish("dummy", assets, commit=True)
        self.assertFalse(result["uploaded"])
        self.assertEqual(result["mode"], "unchanged")
        self.assertFalse(any(kind == "POST" and path.endswith(":commit")
                             for kind, path, _ in events))
        self.assertFalse(any(method == "DELETE" and "/listings/" in path
                             for method, path, _ in events))

    def test_exactly_three_types_and_eight_phone_images(self):
        records = []
        remote = {kind: [] for kind in ("icon", "featureGraphic", "phoneScreenshots")}
        def fake(token, method, path, body=None, asset=None):
            records.append((method, path, asset))
            if method == "POST" and path == "/edits":
                return {"id": "test_edit"}
            if method == "GET" and path.endswith("/listings"):
                return {"listings": [{"language": "ko-KR"}]}
            kind = path.rsplit("/", 1)[-1]
            if method == "GET":
                return {"images": remote[kind]}
            if method == "DELETE" and "/listings/" in path:
                remote[kind].clear()
            if method == "POST" and asset is not None:
                remote[kind].append({
                    "id": "test-image",
                    "sha256": hashlib.sha256(Path(asset).read_bytes()).hexdigest(),
                })
                return {"image": {"id": "test-image"}}
            return {}
        assets, _ = mod.verified_assets()
        with patch.object(mod, "play_request", side_effect=fake):
            result = mod.publish("dummy", assets, commit=True)
        self.assertTrue(result["uploaded"])
        self.assertEqual(result["mode"], "committed")
        self.assertTrue(result["precommit_sha256_verified"])
        self.assertFalse(result["review_or_publication_verified"])
        uploads = [r for r in records if r[2] is not None]
        self.assertEqual(len(uploads), 10)
        self.assertEqual(len([r for r in records if r[0] == "DELETE"]), 3)
        self.assertEqual(len([r for r in records if r[1].endswith(":commit")]), 1)
        self.assertFalse(any("/tracks" in path for _, path, _ in records))

    def test_bad_uploaded_sha_never_reaches_play_commit(self):
        records = []
        assets, _ = mod.verified_assets()
        remote = {kind: [] for kind in assets}
        def fake(token, method, path, body=None, asset=None):
            records.append((method, path))
            if method == "POST" and path == "/edits":
                return {"id": "test_edit"}
            if method == "GET" and path.endswith("/listings"):
                return {"listings": [{"language": "ko-KR"}]}
            kind = path.rsplit("/", 1)[-1]
            if method == "GET":
                return {"images": remote[kind]}
            if method == "DELETE" and "/listings/" in path:
                remote[kind].clear()
            if method == "POST" and asset is not None:
                remote[kind].append({"id": "test-image", "sha256": "0" * 64})
                return {"image": {"id": "test-image"}}
            return {}
        with patch.object(mod, "play_request", side_effect=fake):
            with self.assertRaisesRegex(ValueError, "does not match approved"):
                mod.publish("dummy", assets, commit=True)
        self.assertFalse(any(path.endswith(":commit") for _, path in records))
        self.assertIn(("DELETE", "/edits/test_edit"), records)


class KoreanListingUpdateTests(unittest.TestCase):
    EDIT = "/edits/korean_edit"
    LISTING = EDIT + "/listings/ko-KR"

    def setUp(self):
        self.assets, summary = mod.verified_assets()
        self.images = {
            kind: [{"sha256": entry["sha256"]} for entry in entries]
            for kind, entries in summary.items()
        }
        self.listing = {"language": "ko-KR", "title": "QuickCut",
                        "fullDescription": "기존 상세 설명", "shortDescription": "기존 요약",
                        "video": "https://www.youtube.com/watch?v=existing"}
        self.before = self.listing.copy()
        self.overrides = {}
        self.events = []
        api = patch.object(mod, "play_request", side_effect=self.fake_api)
        api.start()
        self.addCleanup(api.stop)

    def fake_api(self, token, method, path, body=None, asset=None):
        self.events.append((method, path, body, asset))
        if method == "POST" and path == "/edits":
            return {"id": "korean_edit"}
        if method == "GET" and path == self.EDIT + "/listings":
            return {"listings": [self.listing.copy(), {"language": "en-US", "title": "QuickCut"}]}
        if method == "PATCH" and path == self.LISTING:
            self.listing.update(body)
            return self.listing.copy()
        if method == "GET" and path == self.LISTING:
            return {**self.listing, **self.overrides}
        if path.startswith(self.LISTING + "/"):
            kind = path.rsplit("/", 1)[-1]
            if method == "GET":
                return {"images": self.images[kind]}
            if method == "DELETE":
                self.images[kind].clear()
                return {}
            if method == "POST" and asset is not None:
                self.images[kind].append({"sha256": hashlib.sha256(asset.read_bytes()).hexdigest()})
                return {"image": {"id": "uploaded"}}
        if (method, path) in {("POST", self.EDIT + ":validate"), ("POST", self.EDIT + ":commit"),
                             ("DELETE", self.EDIT)}:
            return {}
        self.fail(f"Unexpected Play request: {method} {path}")

    def test_title_and_changed_screenshots_share_one_edit_without_touching_icon(self):
        self.images["phoneScreenshots"].clear()
        result = mod.publish("dummy", self.assets, commit=True, title=KOREAN_TITLE)
        self.assertTrue(result["title_updated"])
        self.assertTrue(result["precommit_sha256_verified"])
        self.assertEqual(result["images"], {"phoneScreenshots": 8})
        self.assertEqual(self.listing, {**self.before, "title": KOREAN_TITLE})
        self.assertEqual([event for event in self.events if event[0] == "PATCH"],
                         [("PATCH", self.LISTING, {"title": KOREAN_TITLE}, None)])
        self.assertEqual([asset for _, _, _, asset in self.events if asset is not None],
                         self.assets["phoneScreenshots"])
        self.assertEqual([path for method, path, _, _ in self.events if method == "DELETE"],
                         [self.LISTING + "/phoneScreenshots"])
        self.assertEqual([(method, path) for method, path, _, _ in self.events[-2:]],
                         [("POST", self.EDIT + ":validate"), ("POST", self.EDIT + ":commit")])
        self.assertFalse(any("/icon" in path or "/tracks" in path or "/en-US" in path
                             for _, path, _, _ in self.events))

    def test_title_only_update_keeps_matching_images(self):
        result = mod.publish("dummy", self.assets, commit=True, title=KOREAN_TITLE)
        self.assertTrue(result["title_updated"])
        self.assertFalse(result["uploaded"])
        self.assertEqual(result["images"], {})
        self.assertFalse(any(method == "DELETE" or asset is not None
                             for method, _, _, asset in self.events))

    def test_matching_title_is_kept_when_only_images_change(self):
        self.listing["title"] = KOREAN_TITLE
        self.images["featureGraphic"].clear()
        result = mod.publish("dummy", self.assets, commit=True, title=KOREAN_TITLE)
        self.assertFalse(result["title_updated"])
        self.assertEqual(result["images"], {"featureGraphic": 1})
        self.assertFalse(any(method == "PATCH" for method, _, _, _ in self.events))

    def test_readback_requires_title_and_preserves_existing_listing_fields(self):
        for field, value in (("title", "QuickCut"), ("fullDescription", "")):
            with self.subTest(field=field):
                self.events.clear()
                self.listing = self.before.copy()
                self.overrides = {field: value}
                with self.assertRaisesRegex(ValueError, "approved title-only update"):
                    mod.publish("dummy", self.assets, commit=True, title=KOREAN_TITLE)
                self.assertFalse(any(path in {self.EDIT + ":validate", self.EDIT + ":commit"}
                                     for _, path, _, _ in self.events))
                self.assertEqual(self.events[-1], ("DELETE", self.EDIT, None, None))


class PlayRequestScopeTests(unittest.TestCase):
    def test_patch_is_limited_to_one_korean_title(self):
        endpoint = "/edits/test_edit/listings/ko-KR"
        payload = {"title": KOREAN_TITLE}
        with patch.object(mod, "urlopen", return_value=io.BytesIO(b"{}")) as request:
            for method, path, body in (
                ("PATCH", endpoint.replace("ko-KR", "en-US"), payload),
                ("PATCH", endpoint + "/phoneScreenshots", payload),
                ("PATCH", endpoint + "?anything=unexpected", payload),
                ("PATCH", endpoint, {**payload, "fullDescription": ""}),
                ("PUT", endpoint, payload),
            ):
                with self.subTest(method=method, path=path, body=body):
                    with self.assertRaises(ValueError):
                        mod.play_request("dummy", method, path, body)
            request.assert_not_called()
            mod.play_request("dummy", "PATCH", endpoint, payload)
            sent = request.call_args.args[0]
            self.assertEqual(sent.get_method(), "PATCH")
            self.assertEqual(sent.full_url, mod.API + mod.BASE + endpoint)
            self.assertEqual(json.loads(sent.data), payload)


if __name__ == "__main__":
    unittest.main()
