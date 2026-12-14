"""Verify a signed Ladvo APK, stage the website, then atomically publish both via SSH."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
from subprocess import check_output, run
import tempfile
import uuid
from zipfile import ZipFile

from activate import digest

ROOT = Path(__file__).resolve().parents[1]
CERTIFICATE = "f537bb1030910093e3b21ee08916ce25087ab5c77ed7fa511ca476dbf278ea41"
FILES = ("index.html", "site.js", "site.css", "icon.svg", "ladvo.svg",
         "privacy/index.html", "privacy/privacy.css")


def inspect(apk):
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/37.0.0"
    # Check both signing schemes. A local migration APK has only the rotated v3 signature.
    certs = check_output([tools / "apksigner", "verify", "--min-sdk-version", "24",
                          "--print-certs", "--verbose", apk], text=True)
    signers = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", certs)
    if (set(signers) != {CERTIFICATE} or "Number of signers: 1" not in certs
            or "Verified using v2 scheme (APK Signature Scheme v2): true" not in certs
            or "Verified using v3 scheme (APK Signature Scheme v3): true" not in certs):
        raise ValueError("Expected the Ladvo release certificate")
    run([tools / "zipalign", "-c", "-P", "16", "4", apk], check=True)
    info = check_output([tools / "aapt", "dump", "badging", apk], text=True)
    package = re.search(r"^package: name='app\.fold\.voice' versionCode='([0-9]+)' "
                        r"versionName='([0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6})'", info)
    if (not package or "application-debuggable" in info or "application-label:'Ladvo'" not in info
            or "native-code: 'arm64-v8a'\n" not in info):
        raise ValueError("Invalid release build")
    with ZipFile(apk) as contents:
        required = ["assets/giga/model.int8.onnx", "assets/giga/preprocessor.onnx",
                    "assets/giga/tokens.txt", "assets/giga/silero.onnx", "assets/llm/editor.gguf",
                    "lib/arm64-v8a/librech.so", "assets/licenses/models.txt"]
        if "assets/test.wav" in contents.namelist() or not all(contents.getinfo(p).file_size for p in required):
            raise ValueError("Check model assets or debug fixtures")
    return int(package[1]), package[2]


def prepare(source, site, apk, code, version):
    size = apk.stat().st_size
    meta = dict(packageName="app.fold.voice", versionCode=code, versionName=version,
                size=size, sha256=digest(apk))
    for name in FILES:
        dest = site / name
        dest.parent.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(source / name, dest)
    page = site / "index.html"
    html = page.read_text(encoding="utf-8")
    for field, value, expected in (("version", version, 2), ("size", f"{(size + 1048575) // 1048576} МиБ", 1)):
        html, count = re.subn(f"<span data-{field}>[^<]*</span>", f"<span data-{field}>{value}</span>", html)
        if count != expected:
            raise ValueError("Site does not match the release template")
    page.write_text(html, encoding="utf-8")
    (site / "updates.json").write_text(json.dumps(meta) + "\n")
    return meta


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--host", help="SSH host alias. Without it only local checks run.")
    args = parser.parse_args()
    code, version = inspect(args.apk)
    if args.apk.name != f"ladvo-{version}-arm64.apk":
        parser.error("APK file name does not match its version")
    with tempfile.TemporaryDirectory() as scratch:
        site = Path(scratch) / "site"
        metadata = prepare(ROOT / "site", site, args.apk, code, version)
        print(json.dumps(metadata), flush=True)
        if not args.host:
            return
        if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.@-]*", args.host):
            parser.error("Invalid SSH host")
        job = uuid.uuid4().hex
        dest = "/opt/ladvo/incoming/" + job
        ssh = ["ssh", "-o", "BatchMode=yes", args.host]
        run([*ssh, "mkdir -m700 " + dest], check=True)
        transfer = ["rsync", "-rt", "-e", "ssh -o BatchMode=yes"]
        run([*transfer, site, f"{args.host}:{dest}/"], check=True)
        run([*transfer, args.apk, f"{args.host}:{dest}/release.apk"], check=True)
        with Path(__file__).with_name("activate.py").open("rb") as program:
            run([*ssh, "cd /opt/ladvo && python3 - " + job], stdin=program, check=True)


if __name__ == "__main__":
    main()
