"""Run with python3 -m unittest discover -s deploy on a Mac or Linux host."""
from dataclasses import replace
from io import BytesIO
import json
import tempfile
import unittest
from hashlib import sha256
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

import activate as server
from activate import activate
import publish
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

    def test_size_must_be_an_integer_for_the_android_updater(self):
        job = self.stage(1)
        manifest = self.root / "incoming" / job / "site/updates.json"
        meta = json.loads(manifest.read_text())
        meta["size"] = float(meta["size"])
        manifest.write_text(json.dumps(meta))
        with self.assertRaises(ValueError):
            activate(self.root, job)
        self.assertFalse(self.web.exists())

    def models(self):
        fixtures = {}
        for model in server.MODELS:
            data = model.asset.encode()
            small = replace(model, size=len(data), sha256=sha256(data).hexdigest())
            fixtures[small] = data
        patcher = patch.object(server, "MODELS", tuple(fixtures))
        patcher.start()
        self.addCleanup(patcher.stop)
        return fixtures

    def offline(self, files):
        apk = BytesIO()
        with ZipFile(apk, "w") as archive:
            for model, data in files.items():
                archive.writestr(model.asset, data)
        activate(self.root, self.stage(1, 17, "0.7.3", apk.getvalue()))

    def test_seed_from_published_apk_keeps_current_and_reuses_files(self):
        files = self.models()
        (self.root / "published/models").mkdir()
        self.offline(files)
        before = self.web.resolve()
        meta = (self.web / "updates.json").read_bytes()
        server.seed_models(self.root)
        self.assertEqual(self.web.resolve(), before)
        self.assertEqual((self.web / "updates.json").read_bytes(), meta)
        for model, data in files.items():
            self.assertEqual((self.web / "models" / model.filename).read_bytes(), data)
        with patch.object(server, "ZipFile", side_effect=AssertionError("unexpected extraction")):
            server.seed_models(self.root)
            activate(self.root, self.stage(2, 18, "0.7.4"))
        for model in files:
            self.assertTrue((before / "models" / model.filename).samefile(self.web / "models" / model.filename))
        self.assertEqual(list((self.root / "incoming").iterdir()), [])

    def test_slim_activation_can_seed_automatically(self):
        files = self.models()
        self.offline(files)
        activate(self.root, self.stage(2, 18, "0.7.4"))
        for model, data in files.items():
            self.assertEqual((self.web / "models" / model.filename).read_bytes(), data)
        self.assertTrue((self.web / "releases/ladvo-0.7.3-arm64.apk").is_file())

    def stream_model(self):
        data = b"streaming weights"
        model = replace(server.STREAM_MODEL, size=len(data), sha256=sha256(data).hexdigest())
        for module in (server, publish):
            patcher = patch.object(module, "STREAM_MODEL", model)
            patcher.start()
            self.addCleanup(patcher.stop)
        return model, data

    def test_stream_seed_keeps_legacy_release_and_gates_the_next(self):
        files = self.models()
        self.offline(files)
        activate(self.root, self.stage(2, 20, "0.7.6"))
        before = self.web.resolve()
        task = self.stage(3, 21, "0.8.0", b"stream")
        model, data = self.stream_model()
        public = self.web / "models" / model.filename
        with patch.object(server, "ZipFile", side_effect=AssertionError("no stream in 0.7.3")):
            with self.assertRaisesRegex(ValueError, "--seed-stream"):
                activate(self.root, task)
        self.assertFalse((self.web / "releases/ladvo-0.8.0-arm64.apk").exists())
        upload = self.root / "incoming" / ("b" * 32)
        upload.mkdir()
        for invalid in [data[:-1], bytes(len(data))]:
            (upload / model.filename).write_bytes(invalid)
            with self.assertRaises(ValueError):
                server.seed_models(self.root, upload.name, stream=True)
            self.assertFalse(public.exists())
        (upload / model.filename).write_bytes(data)
        server.seed_models(self.root, upload.name, stream=True)
        self.assertFalse(upload.exists())
        self.assertEqual(public.read_bytes(), data)
        self.assertEqual(self.web.resolve(), before)
        self.assertEqual(json.loads((self.web / "updates.json").read_text())["versionCode"], 20)
        activate(self.root, task)
        self.assertEqual((self.web / "download/ladvo.apk").read_bytes(), b"stream")
        for base, content in files.items():
            self.assertEqual((self.web / "models" / base.filename).read_bytes(), content)
        self.assertEqual(public.read_bytes(), data)
        # A previously verified stream pack must be rechecked even on a site-only release.
        current = self.web.resolve()
        public.unlink()
        public.write_bytes(bytes(len(data)))
        with self.assertRaises(ValueError):
            activate(self.root, self.stage(4, 21, "0.8.0", b"stream"))
        self.assertEqual(self.web.resolve(), current)

    def test_seed_stream_cli_checks_file_before_sending_only_that_pack(self):
        model, data = self.stream_model()
        local = self.root / "local.bin"
        args = ["--seed-stream", str(local), "--host", "test-host"]
        with patch.object(publish, "run") as run:
            local.write_bytes(bytes(len(data)))
            with self.assertRaises(ValueError):
                publish.main(args)
            run.assert_not_called()
            local.write_bytes(data)
            publish.main(args)
            commands = [call.args[0] for call in run.call_args_list]
            self.assertEqual([cmd[0] for cmd in commands], ["ssh", "rsync", "ssh"])
            self.assertEqual(Path(commands[1][-1]).name, model.filename)
            self.assertRegex(commands[-1][-1], r"python3 - stream [0-9a-f]{32}$")

    def test_new_server_requires_verified_upload_before_first_slim_release(self):
        files = self.models()
        task = self.stage(1, 18, "0.7.4")
        with self.assertRaises(ValueError):
            activate(self.root, task)
        self.assertFalse(self.web.exists())
        self.assertEqual(list((self.root / "published/releases").iterdir()), [])
        upload = self.root / "incoming" / ("a" * 32)
        upload.mkdir()
        for model, data in files.items():
            (upload / model.filename).write_bytes(data)
        server.seed_models(self.root, upload.name)
        self.assertFalse(upload.exists())
        self.assertFalse(self.web.exists())
        activate(self.root, task)
        for model, data in files.items():
            self.assertEqual((self.web / "models" / model.filename).read_bytes(), data)

    def test_bad_seed_never_exposes_partial_models(self):
        files = self.models()
        last = list(files)[-1]
        self.offline({**files, last: bytes(len(files[last]))})
        before = self.web.resolve()
        with self.assertRaises(ValueError):
            server.seed_models(self.root)
        with self.assertRaises(ValueError):
            activate(self.root, self.stage(2, 18, "0.7.4"))
        self.assertEqual(self.web.resolve(), before)
        self.assertFalse((self.web / "models").exists())
        self.assertFalse((self.web / "releases/ladvo-0.7.4-arm64.apk").exists())
        self.assertFalse(any((self.root / "published/models").glob("*")))
        with self.assertRaises(ValueError):
            server.seed_models(self.root, "../outside")

    def test_missing_archive_asset_and_damaged_upload_are_rejected(self):
        files = self.models()
        self.offline(dict(list(files.items())[:1]))
        with self.assertRaises(ValueError):
            server.seed_models(self.root)
        upload = self.root / "incoming" / ("a" * 32)
        upload.mkdir()
        for model, data in files.items():
            (upload / model.filename).write_bytes(data)
        last = list(files)[-1]
        for invalid in [files[last][:-1], bytes(last.size)]:
            (upload / last.filename).write_bytes(invalid)
            with self.assertRaises(ValueError):
                server.seed_models(self.root, upload.name)
            self.assertFalse((self.web / "models").exists())
            self.assertFalse(any((self.root / "published/models").glob("*")))

    def test_seed_cli_uses_only_script_for_existing_server(self):
        with patch.object(publish, "run") as run:
            publish.main(["--seed-models", "--host", "test-host"])
            self.assertEqual(run.call_count, 1)
            self.assertEqual(run.call_args.args[0][-1], "cd /opt/ladvo && python3 - models")
            self.assertEqual(Path(run.call_args.kwargs["stdin"].name).name, "activate.py")

    def test_seed_cli_checks_both_local_models_before_upload(self):
        files = self.models()
        paths = [self.root / model.filename for model in files]
        for path, data in zip(paths, files.values()):
            path.write_bytes(data)
        args = ["--seed-models", *map(str, paths), "--host", "test-host"]
        with patch.object(publish, "MODELS", tuple(files)), patch.object(publish, "run") as run:
            paths[1].write_bytes(bytes(paths[1].stat().st_size))
            with self.assertRaises(ValueError):
                publish.main(args)
            run.assert_not_called()
            paths[1].write_bytes(list(files.values())[1])
            publish.main(args)
            commands = [call.args[0] for call in run.call_args_list]
            self.assertEqual([cmd[0] for cmd in commands], ["ssh", "rsync", "rsync", "ssh"])
            for model, cmd in zip(files, commands[1:3]):
                self.assertEqual(Path(cmd[-1]).name, model.filename)
            self.assertRegex(commands[-1][-1], r"python3 - models [0-9a-f]{32}$")

    def test_never_replace_corrupt_or_symlinked_public_files(self):
        files = self.models()
        self.offline(files)
        server.seed_models(self.root)
        before = self.web.resolve()
        model = next(iter(files))
        public = self.web / "models" / model.filename
        public.unlink()
        public.write_bytes(bytes(model.size))
        with self.assertRaises(ValueError):
            activate(self.root, self.stage(2, 18, "0.7.4"))
        self.assertEqual(public.read_bytes(), bytes(model.size))
        public.unlink()
        other = self.root / "other"
        other.write_bytes(files[model])
        public.symlink_to(other)
        with self.assertRaises(ValueError):
            activate(self.root, self.stage(3, 18, "0.7.4"))
        self.assertEqual(self.web.resolve(), before)

    def test_inspect_slim_and_offline_assets(self):
        apk = self.root / "test.apk"
        required = ["assets/giga/preprocessor.onnx", "assets/giga/tokens.txt", "assets/giga/silero.onnx",
                    "lib/arm64-v8a/librech.so", "assets/licenses/models.txt"]
        weights = [m.asset for m in server.MODELS]

        def build(names):
            with ZipFile(apk, "w") as archive:
                for name in names:
                    archive.writestr(name, b"test")

        build(required + weights)
        publish.check_assets(apk, 17)
        build(required)
        publish.check_assets(apk, 18)
        publish.check_assets(apk, 21)
        with self.assertRaises(ValueError):
            publish.check_assets(apk, 17)
        for names in [required + weights, required + ["assets/test.wav"], required[1:],
                      required + ["assets/giga/stream/v4_rnnt_640ms_stream_step.int8.onnx"],
                      required + ["assets/giga/stream.bin"],
                      required + ["assets/giga/stream-90cf4d5f9a7c.bin"],
                      required + weights[:1], required + weights[1:]]:
            build(names)
            with self.assertRaises(ValueError):
                publish.check_assets(apk, 18)
            with self.assertRaises(ValueError):
                publish.check_assets(apk, 21)
