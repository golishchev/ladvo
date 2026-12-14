"""Activate one verified upload on the web host. Only published/ is mounted in Caddy."""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import sys


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def activate(root, job):
    if not re.fullmatch("[0-9a-f]{32}", job):
        raise ValueError("Invalid staging directory")
    web = root / "published"
    pending = root / "incoming" / job
    site, apk = pending / "site", pending / "release.apk"
    meta = json.loads((site / "updates.json").read_text())
    version = meta["versionName"]
    if (set(meta) != {"packageName", "versionName", "versionCode", "size", "sha256"}
            or meta["packageName"] != "app.fold.voice"
            or not re.fullmatch(r"[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}", version)
            or type(meta["versionCode"]) is not int or not 0 < meta["versionCode"] < 2**31
            or not 0 < meta["size"] == apk.stat().st_size < 2**31 or digest(apk) != meta["sha256"]):
        raise ValueError("Release validation failed")
    release = web / "releases" / f"ladvo-{version}-arm64.apk"
    with (root / ".publish.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        current = web / "current/updates.json"
        if current.is_file():
            old = json.loads(current.read_text())
            if meta != old and meta["versionCode"] <= old["versionCode"]:
                raise ValueError("versionCode must increase")
        if release.exists():
            if digest(release) != meta["sha256"]:
                raise ValueError("Release files are immutable")
        else:
            apk.chmod(0o644)
            os.link(apk, release)
        # Preserve every versioned URL for clients resuming downloads.
        (site / "releases").symlink_to("../../releases")
        (site / "download").mkdir()
        os.link(release, site / "download/ladvo.apk")
        site.rename(web / "builds" / job)
        link = web / (".next-" + job)
        link.symlink_to("builds/" + job)
        link.replace(web / "current")
        apk.unlink()
        pending.rmdir()


if __name__ == "__main__":
    activate(Path.cwd(), sys.argv[1])
