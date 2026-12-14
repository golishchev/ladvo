"""Run with python3 -m unittest discover -s deploy. No network or real credentials."""
from datetime import datetime, timedelta
from email.utils import formatdate
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from downloads import MSK, collect, envelope, main, post, report_due, send_test


class DownloadsTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.since = datetime(2026, 12, 14, 17, 16, tzinfo=MSK)
        self.day = self.since.date()
        self.log = self.root / "downloads.json"
        self.log.touch()
        for version, mtime in [("0.7.1", 100), ("0.7.2", 101)]:
            apk = self.root / f"ladvo-{version}-arm64.apk"
            apk.write_bytes(b"abcdefghij")
            os.utime(apk, (mtime, mtime))

    def add(self, when=None, mtime=101, **extra):
        row = dict(ts=(when or self.since).timestamp(), source="site", size=10,
                   status=200, length="10", modified=formatdate(mtime, usegmt=True))
        with self.log.open("a") as f:
            print(json.dumps({**row, **extra}), file=f)

    def totals(self, day=None):
        return collect(self.root, self.root, self.since, day or self.day)

    def test_caddy_rotations_full_partial_and_interrupted(self):
        self.add(self.since - timedelta(microseconds=1))  # deployment probe
        self.add(request={"uri": "private"}, client="private", user_id="private")
        self.log.rename(self.root / "downloads-2026-12-14T18-00-00.000.json")
        self.add(source="release", mtime=100)
        self.add(status=206, size=4, length="4", source="release")
        self.add(status=206)  # bytes=0- still counts as a range
        self.add(size=3)
        self.add(size=0)
        for status in (304, 404, 416, 502):
            self.add(status=status)
        self.add(source="other")
        self.add(mtime=102)
        self.add(length="9", size=9)
        self.add(length="")
        with self.log.open("a") as f:
            f.write('{"ts":')
        data = self.totals()
        self.assertEqual(data["complete"], 2)
        self.assertEqual((data["site"], data["release"]), (1, 1))
        self.assertEqual(data["versions"], {"0.7.1": 1, "0.7.2": 1})
        self.assertEqual((data["ranges"], data["interrupted"], data["unverified"]), (2, 2, 3))
        self.assertNotIn("private", json.dumps(envelope(data)))
        self.assertNotIn("modified", json.dumps(data))

    def test_ambiguous_releases_never_guessed(self):
        os.utime(self.root / "ladvo-0.7.1-arm64.apk", (101, 101))
        self.add()
        self.assertEqual(self.totals()["versions"], {"unknown": 1})

    def test_day_boundary_and_first_report(self):
        midnight = datetime(2026, 12, 15, tzinfo=MSK)
        self.add(midnight - timedelta(microseconds=1))
        self.add(midnight, source="release")
        first, second = self.totals(), self.totals(midnight.date())
        self.assertEqual((first["site"], first["release"]), (1, 0))
        self.assertEqual((second["site"], second["release"]), (0, 1))
        self.assertIn("с 17:16 МСК", envelope(first)["message"])
        self.assertNotIn("с 17:16", envelope(second)["message"])
        first["versions"] = {f"0.1.{i}": 1 for i in range(100)}
        self.assertLessEqual(len(envelope(first)["message"]), 255)

    def test_missing_events_are_not_zero(self):
        self.log.unlink()
        with self.assertRaises(OSError):
            self.totals()
        (self.root / "downloads-old-time.json").touch()
        with self.assertRaises(OSError):
            self.totals()

    def test_corrupt_row_marks_summary_incomplete_without_echoing_content(self):
        self.log.write_bytes(b'{"ts":')
        self.add(client="private")
        self.add()
        report = envelope(self.totals())
        self.assertEqual(report["payload"]["complete"], 1)
        self.assertTrue(report["payload"]["incomplete"])
        self.assertIn("неполны", report["message"])
        self.assertNotIn("private", json.dumps(report))

    @patch("downloads.print", create=True)
    def test_existing_queue_delivers_while_new_logs_are_unavailable(self, _):
        self.add()
        day = datetime(2026, 12, 15, 0, 5, tzinfo=MSK)
        send = Mock(side_effect=OSError("offline"))
        with self.assertRaises(OSError):
            report_due(self.root, self.root, self.root, self.since, day, send)
        self.log.unlink()
        send.reset_mock(side_effect=True)
        with self.assertRaises(OSError):
            report_due(self.root, self.root, self.root, self.since, day + timedelta(days=1), send)
        send.assert_called_once()
        self.assertEqual(send.call_args.args[0]["payload"]["complete"], 1)
        self.assertFalse((self.root / "2026-12-15.json").exists())

    @patch("downloads.print", create=True)
    @patch("downloads.post")
    def test_running_service_crosses_midnight_and_show_reads_saved_day(self, post_signal, output):
        self.add()
        now = datetime(2026, 12, 14, 23, 59, 59, tzinfo=MSK)
        due = datetime(2026, 12, 15, 0, 5, tzinfo=MSK)

        class Clock(datetime):
            @classmethod
            def now(cls, tz=None):
                return now.astimezone(tz)

        def advance(seconds):
            nonlocal now
            if now == due:
                raise StopIteration
            post_signal.assert_not_called()
            self.assertGreater(seconds, 0)
            now += timedelta(seconds=seconds)
            self.assertLessEqual(now, due)

        (self.root / "since").write_text(self.since.isoformat())
        (self.root / "cronbox-url").write_text("https://api.cronbox.ru/ping/" + "0" * 32)
        args = ["--logs", str(self.root), "--releases", str(self.root), "--since", str(self.root / "since")]
        env = {"STATE_DIRECTORY": str(self.root), "CREDENTIALS_DIRECTORY": str(self.root)}
        with patch.dict(os.environ, env), patch("downloads.datetime", Clock):
            with patch("sys.argv", ["downloads.py", "serve", *args]), patch("downloads.sleep", advance):
                with self.assertRaises(StopIteration):
                    main()
            self.log.unlink()
            (self.root / "cronbox-url").unlink()
            with patch("sys.argv", ["downloads.py", "show", "--date", "2026-12-14", *args]):
                main()
        post_signal.assert_called_once()
        saved = json.loads(output.call_args.args[0])
        self.assertEqual(saved, post_signal.call_args.args[1])
        self.assertEqual(saved["payload"]["complete"], 1)
        self.assertFalse(saved["payload"]["test"])

    @patch("downloads.print", create=True)
    def test_send_once_retry_and_catch_up_zero_days(self, _):
        send = Mock()
        due = datetime(2026, 12, 15, 0, 5, tzinfo=MSK)

        def run(now):
            return report_due(self.root, self.root, self.root, self.since, now, send)

        run(due - timedelta(seconds=1))
        send.assert_not_called()
        self.assertTrue(send_test(self.root, self.totals(), send))
        self.assertTrue(send.call_args.args[0]["message"].startswith("ТЕСТ"))
        self.assertFalse(send_test(self.root, self.totals(), send))
        send.side_effect = OSError("offline")
        with self.assertRaises(OSError):
            run(due)
        send.side_effect = None
        run(due + timedelta(minutes=5))
        run(due + timedelta(minutes=7))
        self.assertEqual(send.call_count, 3)
        self.assertFalse(send.call_args.args[0]["message"].startswith("ТЕСТ"))
        self.assertEqual(send.call_args.args[0]["payload"]["complete"], 0)
        run(due + timedelta(days=2))
        self.assertEqual(send.call_count, 5)
        self.assertTrue((self.root / "2026-12-16.json").is_file())

    @patch("downloads.print", create=True)
    def test_outage_does_not_lose_daily_totals_when_caddy_rotates(self, _):
        send = Mock(side_effect=OSError("offline"))
        self.add()
        due = datetime(2026, 12, 15, 0, 5, tzinfo=MSK)
        for offset in (0, 1):
            with self.assertRaises(OSError):
                report_due(self.root, self.root, self.root, self.since, due + offset * timedelta(days=1), send)
            self.log.write_bytes(b"")
            if not offset:
                self.add(due, source="release")
        send.reset_mock(side_effect=True)
        report_due(self.root, self.root, self.root, self.since, due + timedelta(days=1), send)
        received = [item.args[0]["payload"] for item in send.call_args_list]
        self.assertEqual([(r["date"], r["site"], r["release"]) for r in received],
                         [("2026-12-14", 1, 0), ("2026-12-15", 0, 1)])

    @patch("downloads.http.client.HTTPSConnection")
    def test_only_cronbox_and_no_redirect(self, connection):
        dummy = "https://api.cronbox.ru/ping/" + "0" * 32
        for bad in (dummy.replace("https:", "http:"), dummy + "?msg=oops",
                    dummy.replace("ru/", "ru.example.org/"), dummy + "/other"):
            with self.assertRaises(ValueError):
                post(bad, {})
        connection.assert_not_called()
        client = connection.return_value
        client.getresponse.return_value.status = 302
        with self.assertRaises(OSError):
            post(dummy, {})
        client.close.assert_called_once()
        client.getresponse.return_value.status = 200
        data = envelope(self.totals())
        post(dummy, data)
        self.assertEqual(connection.call_args.args[0], "api.cronbox.ru")
        self.assertEqual(client.request.call_count, 2)
        self.assertEqual(client.request.call_args.args[:2], ("POST", "/ping/" + "0" * 32))
        self.assertEqual(json.loads(client.request.call_args.kwargs["body"]), data)
