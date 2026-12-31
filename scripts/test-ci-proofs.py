import hashlib
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from ci_proofs import evidence, review

SHA = "a" * 40
BASE = "releaseRuntimeClasspath - runtime\n+--- androidx.core:core:1"
ADS = BASE + "\n+--- com.google.android.gms:play-services-ads:1"


class Proofs(unittest.TestCase):
    def test_no_ads_has_no_network(self):
        review(BASE, SHA, self.fail)
        for report in ["", BASE + " FAILED", BASE + " (n)"]:
            with self.assertRaises(ValueError):
                review(report, SHA, self.fail)

    def test_review(self):
        owner = {"login": "hebi10"}
        digest = "sha256:" + "f"*64
        issue = dict(state="closed", state_reason="completed", user=owner, closed_by=owner,
                     body=f"QC-AD-LICENSE APPROVED {SHA} 42 {digest}")
        artifact = dict(workflow_run=dict(head_sha=SHA, id=11), name="quickcut-corresponding-source",
                        expired=False, digest=digest)
        run = dict(path=".github/workflows/android.yml", head_sha=SHA, head_branch="main",
                   event="push", conclusion="success")
        get = {"issues/80": issue, "actions/artifacts/42": artifact, "actions/runs/11": run}.__getitem__
        review(ADS, SHA, get)
        for obj, key, bad in [(issue,"body",""),(issue,"state","open"),(artifact,"expired",True),
                              (artifact,"digest","other"),(run,"head_sha","b"*40)]:
            old, obj[key] = obj[key], bad
            with self.assertRaises(ValueError):
                review(ADS, SHA, get)
            obj[key] = old

    def test_missing_evidence(self):
        for api in ("29","35","36"):
            with tempfile.TemporaryDirectory() as path:
                root = Path(path)
                files = ["app/build/outputs/androidTest-results/connected/TEST-a.xml",
                         "quickcut-design-review/s.png", "quickcut-stage20-media/stage17-source.mp4",
                         "quickcut-stage20-media/stage17-output.mp4","quickcut-stage20-media/stage17-audio-track.txt"]
                for f in files:
                    (root/f).parent.mkdir(parents=True, exist_ok=True)
                    (root/f).write_bytes(b"x")
                doc = root/"quickcut-stage20-evidence/verified-screens-and-tests.json"
                doc.parent.mkdir()
                doc.write_text(json.dumps(dict(testedGitSha=SHA, androidApi=api,
                    screenshots=[dict(filename="s.png", sha256=hashlib.sha256(b"x").hexdigest())])))
                evidence(root, SHA, api)
                for f in files:
                    (root/f).write_bytes(b"")
                    with self.assertRaises(ValueError):
                        evidence(root, SHA, api)
                    (root/f).write_bytes(b"x")

    def test_individual_shell_checks(self):
        body = Path(".github/workflows/quick-feedback.yml").read_text()
        loop = "for script in " + body.split("for script in ",1)[1].split("done",1)[0] + "done"
        with tempfile.TemporaryDirectory() as path:
            (Path(path)/"scripts").mkdir()
            files = loop.split(" in ",1)[1].split(";")[0].split()
            self.assertGreaterEqual(len(files), 4)
            for f in files:
                (Path(path)/f).write_text("true")
            for f in files:
                (Path(path)/f).write_text("if")
                self.assertNotEqual(subprocess.run(["bash","-c",loop],cwd=path,capture_output=True).returncode,0)
                (Path(path)/f).write_text("true")


if __name__ == "__main__":
    unittest.main()
