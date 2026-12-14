"""Run with python3 -m unittest discover -s deploy on a Mac or Linux host."""
import json
import tempfile
import unittest
from hashlib import sha256
from pathlib import Path

from activate import activate
from publish import prepare

ROOT = Path(__file__).resolve().parents[1]


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.root = Path(self.work.name)
        (self.root / "published/builds").mkdir(parents=True)
        (self.root / "published/releases").mkdir()
        self.web = self.root / "published/current"

    def stage(self, i, code=14, version="0.7.0", data=b"test"):
        name = f"{i:032x}"
        dest = self.root / "incoming" / name
        dest.mkdir(parents=True)
        apk = dest / "release.apk"
        apk.write_bytes(data)
        prepare(ROOT / "site", dest / "site", apk, code, version)
        return name

    def test_atomic_update_and_stable_historical_urls(self):
        activate(self.root, self.stage(1))
        self.assertEqual((self.web / "download/ladvo.apk").read_bytes(), b"test")
        old_url = self.web / "releases/ladvo-0.7.0-arm64.apk"
        self.assertEqual(old_url.read_bytes(), b"test")
        activate(self.root, self.stage(2, 15, "0.7.1", b"next"))
        self.assertEqual(old_url.read_bytes(), b"test")
        self.assertEqual((self.web / "download/ladvo.apk").read_bytes(), b"next")
        self.assertEqual(json.loads((self.web / "updates.json").read_text()), {
            "packageName": "app.fold.voice", "size": 4, "sha256": sha256(b"next").hexdigest(),
            "versionCode": 15, "versionName": "0.7.1",
        })
        self.assertEqual((self.web / "index.html").read_text().count("data-version>0.7.1<"), 2)
        self.assertTrue((self.web / "privacy/index.html").is_file())
        # Releasing the site alone is safe if the APK is unchanged.
        activate(self.root, self.stage(3, 15, "0.7.1", b"next"))

    def test_do_not_switch_on_corruption_reuse_or_downgrade(self):
        activate(self.root, self.stage(1))
        before = self.web.resolve()
        damaged = self.stage(2, 15, "0.7.1")
        (self.root / "incoming" / damaged / "release.apk").write_bytes(b"oops")
        for task in [damaged, self.stage(3, 13, "0.6.3"), self.stage(4, 14, "0.7.1"),
                     self.stage(5, 15, "0.7.0", b"other"), "../outside"]:
            with self.assertRaises(ValueError):
                activate(self.root, task)
            self.assertEqual(self.web.resolve(), before)
            self.assertEqual((self.web / "download/ladvo.apk").read_bytes(), b"test")
