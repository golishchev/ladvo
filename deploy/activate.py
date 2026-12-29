"""Activate an upload or seed model files. Sent to the web host as a single script."""
from contextlib import contextmanager
from dataclasses import dataclass
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
from zipfile import BadZipFile, ZipFile

SLIM_CODE = 18
STREAM_CODE = 21


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


@dataclass(frozen=True)
class Model:
    name: str
    asset: str
    size: int
    sha256: str

    @property
    def filename(self):
        return f"{self.name}-{self.sha256[:12]}{Path(self.asset).suffix}"

    def check(self, path):
        if (path.is_symlink() or not path.is_file()
                or path.stat().st_size != self.size or digest(path) != self.sha256):
            raise ValueError(f"Model verification failed: {path}")


MODELS = (
    Model("giga", "assets/giga/model.int8.onnx", 242080937,
          "0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462"),
    Model("qwen", "assets/llm/editor.gguf", 590057728,
          "c3ef5827b322c4be08a3a26ce424460d8b37daf593356c2cc1f4e40a7ab0581b"),
)
# Only the two original models can be extracted from the 0.7.3 APK.
STREAM_MODEL = Model("stream", "assets/giga/stream.bin", 251696297,
                     "90cf4d5f9a7c01eda3dc9e810f7c3dd09e947f7f8252fce1ada66e5764a3ff4b")


def staging(root, job):
    if not re.fullmatch("[0-9a-f]{32}", job):
        raise ValueError("Invalid staging directory")
    pending = root / "incoming" / job
    if pending.is_symlink() or not pending.is_dir():
        raise ValueError("Missing staging directory")
    return pending


@contextmanager
def publishing(root):
    with (root / ".publish.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def extract_models(root, dest, models):
    offline = root / "published/releases/ladvo-0.7.3-arm64.apk"
    if offline.is_symlink() or not offline.is_file():
        raise ValueError("Missing models and offline APK. Run --seed-models GIGA QWEN first.")
    try:
        with ZipFile(offline) as apk:
            for model in models:
                entries = [entry for entry in apk.infolist() if entry.filename == model.asset]
                if len(entries) != 1 or entries[0].file_size != model.size:
                    raise ValueError(f"Missing or invalid model in offline APK: {model.asset}")
                with apk.open(entries[0]) as src, (dest / model.filename).open("xb") as out:
                    shutil.copyfileobj(src, out, 1024 * 1024)
    except BadZipFile as error:
        raise ValueError(f"Damaged offline APK: {offline}") from error


def ensure_models(root, models, upload=None):
    """Verify the whole set before linking any new file into Caddy's tree."""
    public = root / "published/models"
    if public.is_symlink():
        raise ValueError("Invalid model directory")
    missing = []
    for model in models:
        path = public / model.filename
        if path.exists() or path.is_symlink():
            model.check(path)
        else:
            missing.append(model)
    if upload is not None:
        for model in models:
            model.check(upload / model.filename)
    elif STREAM_MODEL in missing:
        raise ValueError("Missing streaming model. Run --seed-stream FILE first.")
    if not missing:
        return
    with tempfile.TemporaryDirectory(dir=root / "incoming") as scratch:
        if upload is None:
            upload = Path(scratch)
            extract_models(root, upload, missing)
            for model in missing:
                model.check(upload / model.filename)
        if not public.exists():
            public.mkdir()
            public.chmod(0o755)
        for model in missing:
            path = upload / model.filename
            path.chmod(0o444)
            os.link(path, public / model.filename)


def link_models(site):
    link = site / "models"
    if link.is_symlink() and os.readlink(link) == "../../models":
        return
    link.symlink_to("../../models")


def seed_models(root, job=None, *, stream=False):
    models = (STREAM_MODEL,) if stream else MODELS
    upload = staging(root, job) if job is not None else None
    with publishing(root):
        ensure_models(root, models, upload)
        current = root / "published/current"
        if current.is_dir():
            link_models(current)
    if upload is not None:
        for model in models:
            (upload / model.filename).unlink()
        upload.rmdir()
    return models


def activate(root, job):
    web = root / "published"
    pending = staging(root, job)
    site, apk = pending / "site", pending / "release.apk"
    meta = json.loads((site / "updates.json").read_text())
    version = meta["versionName"]
    if (set(meta) != {"packageName", "versionName", "versionCode", "size", "sha256"}
            or meta["packageName"] != "app.fold.voice"
            or not re.fullmatch(r"[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}", version)
            or type(meta["versionCode"]) is not int or not 0 < meta["versionCode"] < 2**31
            or type(meta["size"]) is not int or not 0 < meta["size"] == apk.stat().st_size < 2**31
            or digest(apk) != meta["sha256"]):
        raise ValueError("Release validation failed")
    release = web / "releases" / f"ladvo-{version}-arm64.apk"
    with publishing(root):
        current = web / "current/updates.json"
        if current.is_file():
            old = json.loads(current.read_text())
            if meta != old and meta["versionCode"] <= old["versionCode"]:
                raise ValueError("versionCode must increase")
        # Offline releases can precede the first seed, even with an empty models directory.
        if meta["versionCode"] >= SLIM_CODE or all((web / "models" / m.filename).is_file() for m in MODELS):
            models = MODELS + (STREAM_MODEL,) if meta["versionCode"] >= STREAM_CODE else MODELS
            ensure_models(root, models)
            link_models(site)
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
    if sys.argv[1] in ("models", "stream"):
        models = seed_models(Path.cwd(), *sys.argv[2:], stream=sys.argv[1] == "stream")
        for model in models:
            print(f"/models/{model.filename} {model.size} {model.sha256}")
    else:
        activate(Path.cwd(), sys.argv[1])
