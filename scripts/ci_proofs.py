"""Offline evidence checks and the read-only, ad-specific approval gate."""
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path


def require(valid, label):
    if not valid:
        raise ValueError(label)


def evidence(root, sha, api):
    xml = root / "app/build/outputs/androidTest-results/connected"
    require(any(p.stat().st_size for p in xml.rglob("TEST-*.xml")), "instrumentation XML")
    for filename in ("stage17-source.mp4", "stage17-output.mp4", "stage17-audio-track.txt"):
        require((root / "quickcut-stage20-media" / filename).stat().st_size, filename)
    doc = json.loads((root / "quickcut-stage20-evidence/verified-screens-and-tests.json").read_text())
    require(doc["testedGitSha"] == sha and doc["androidApi"] == api, "wrong device or revision")
    require(doc["screenshots"], "empty screenshot manifest")
    for image in doc["screenshots"]:
        name = image["filename"]
        require(Path(name).name == name and name.endswith(".png"), "unexpected image path")
        data = (root / "quickcut-design-review" / name).read_bytes()
        require(data and hashlib.sha256(data).hexdigest() == image["sha256"], name)


def fetch(path):
    return json.loads(subprocess.check_output(
        ["gh", "api", "repos/hebi10/quickcut/" + path], timeout=30))


def review(report, sha, get=fetch):
    require(re.fullmatch("[0-9a-f]{40}", sha), "commit")
    require("releaseRuntimeClasspath" in report and "androidx." in report
            and not re.search(r"FAILED|\(n\)|[Uu]nresolved", report), "incomplete dependencies")
    if not re.search(r"com\.google\.(?:android\.gms:play-services-ads|android\.ump:|"
                     r"ads(?:\.|:)|android\.libraries\.ads\.)", report):
        return
    issue = get("issues/80")
    require(issue["state"] == "closed" and issue["state_reason"] == "completed"
            and issue["user"]["login"] == "hebi10" and issue["closed_by"]["login"] == "hebi10",
            "QC-AD-LICENSE #80 owner approval required")
    matches = re.findall(r"^QC-AD-LICENSE APPROVED " + sha +
                         r" ([1-9][0-9]*) (sha256:[0-9a-f]{64})$", issue["body"].replace("\r",""), re.M)
    require(len(matches) == 1, "missing or ambiguous corresponding-source approval")
    artifact_id, digest = matches[0]
    artifact = get("actions/artifacts/" + artifact_id)
    require(artifact["workflow_run"]["head_sha"] == sha and artifact["name"] == "quickcut-corresponding-source"
            and artifact["expired"] is False and artifact["digest"] == digest, "source artifact mismatch")
    run = get("actions/runs/" + str(artifact["workflow_run"]["id"]))
    require(run["path"] == ".github/workflows/android.yml" and run["head_sha"] == sha
            and run["head_branch"] == "main" and run["event"] == "push"
            and run["conclusion"] == "success", "source run mismatch")


if __name__ == "__main__":
    mode, sha, value = sys.argv[1:]
    if mode == "emulator":
        evidence(Path.cwd(), sha, value)
    elif mode == "ads":
        require(subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip() == sha, "checkout")
        review(Path(value).read_text(), sha)
    else:
        raise SystemExit("unknown mode")
