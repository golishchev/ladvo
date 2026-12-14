"""Count Ladvo APK responses and send daily Moscow totals to a CronBox signal."""
import argparse
from collections import Counter
from contextlib import ExitStack
from datetime import date, datetime, time, timedelta
from email.utils import formatdate
import fcntl
import http.client
import json
import os
from pathlib import Path
import re
import ssl
from time import sleep
from zoneinfo import ZoneInfo

MSK = ZoneInfo("Europe/Moscow")
DAY = timedelta(days=1)
DELAY = timedelta(minutes=5)
LOOKBACK = 13 * DAY  # Only complete days inside Caddy's 14-day retention window.
ROOT = Path("/opt/ladvo")


def release_index(directory):
    # The same size can occur in multiple releases. Never infer a version from size alone.
    result = {}
    for path in directory.iterdir():
        match = re.fullmatch(r"ladvo-([0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6})-arm64\.apk", path.name)
        if match and not path.is_symlink() and path.is_file():
            info = path.stat()
            key = (str(info.st_size), formatdate(info.st_mtime, usegmt=True))
            result[key] = "unknown" if key in result else match[1]
    if not result:
        raise FileNotFoundError("No published APKs")
    return result


def events(directory):
    # Keep file descriptors across rotation. Retry on the next pass if the set changed.
    with ExitStack() as stack:
        paths = sorted(directory.glob("downloads*.json"))
        if directory / "downloads.json" not in paths:
            raise FileNotFoundError("No active Caddy log")
        files = [stack.enter_context(path.open("rb")) for path in paths]
        if paths != sorted(directory.glob("downloads*.json")) or any(
                not os.path.samestat(os.fstat(f.fileno()), p.stat()) for f, p in zip(files, paths)):
            raise OSError("Caddy rotated its logs during open")
        for stream in files:
            for line in stream:
                try:
                    row = json.loads(line)
                except ValueError:
                    row = None
                yield row


def collect(logs, releases, since, day):
    versions = release_index(releases)
    start = max(since, datetime.combine(day, time.min, MSK))
    end = datetime.combine(day + DAY, time.min, MSK)
    if start >= end:
        raise ValueError("Day predates collection")
    counts = dict(date=day.isoformat(), from_msk=start.strftime("%H:%M"), site=0,
                  release=0, interrupted=0, ranges=0, unverified=0)
    by_version = Counter()
    lo, hi = start.timestamp(), end.timestamp()
    for row in events(logs):
        if not isinstance(row, dict) or type(row.get("ts")) not in (float, int):
            counts["incomplete"] = True
            continue
        source = row.get("source")
        if not lo <= row["ts"] < hi or source not in ("site", "release"):
            continue
        if type(row.get("status")) is not int or type(row.get("size")) is not int:
            counts["incomplete"] = True
            continue
        if row["status"] == 206:
            counts["ranges"] += 1
        elif row["status"] == 200:
            key = (row.get("length"), row.get("modified"))
            size = row["size"]
            if (not all(isinstance(value, str) for value in key) or key not in versions
                    or not 0 <= size <= int(key[0]) or int(key[0]) == 0):
                counts["unverified"] += 1
            elif size < int(key[0]):
                counts["interrupted"] += 1
            else:
                counts[source] += 1
                by_version[versions[key]] += 1
    return dict(**counts, complete=counts["site"] + counts["release"], versions=dict(by_version))


def envelope(data, test=False):
    day = date.fromisoformat(data["date"])
    start = data["from_msk"]
    period = f"{day:%d.%m.%Y}" + (f" с {start}" if start != "00:00" else "") + " МСК"
    msg = (("ТЕСТ · " if test else "") + f"Ladvo · {period} · скачиваний {data['complete']} "
           f"(сайт {data['site']}, ссылки версий {data['release']}) · "
           f"запросов частей {data['ranges']} · прервано {data['interrupted']}")
    if data["unverified"]:
        msg += f" · без проверки {data['unverified']}"
    if data.get("incomplete"):
        msg += " · данные могут быть неполными"
    for version, total in sorted(data["versions"].items(), key=lambda pair: -pair[1]):
        part = f" · {version} × {total}"
        if len(msg + part) > 255:
            break
        msg += part
    return {"message": msg, "payload": dict(**data, test=test)}


def signal_path(url):
    match = re.fullmatch(r"https://api\.cronbox\.ru(/ping/[A-Za-z0-9_-]{16,160})", url)
    if not match:
        raise ValueError("Invalid CronBox signal URL")
    return match[1]


def post(url, body):
    path = signal_path(url)
    client = http.client.HTTPSConnection("api.cronbox.ru", timeout=15, context=ssl.create_default_context())
    try:
        client.request("POST", path, body=json.dumps(body, ensure_ascii=False).encode(),
                       headers={"Content-Type": "application/json"})
        if client.getresponse().status != 200:
            raise OSError("CronBox did not acknowledge the signal")
    finally:
        client.close()


def save(pending, body):
    temporary = pending.with_suffix(".tmp")
    temporary.write_text(json.dumps(body, ensure_ascii=False) + "\n", encoding="utf-8")
    temporary.replace(pending)


def deliver(pending, send):
    body = json.loads(pending.read_text(encoding="utf-8"))
    send(body)
    pending.replace(pending.with_suffix(".json"))
    print("Sent", body["message"], flush=True)


def send_test(state, data, send):
    with (state / ".test.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        pending = state / "test.pending"
        if pending.with_suffix(".json").exists():
            return False
        save(pending, envelope(data, test=True))
        deliver(pending, send)
        return True


def report_due(logs, releases, state, since, now, send):
    # Freeze each day's totals before any network I/O. The queue outlives Caddy rotations.
    with (state / ".send.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        day = max(since.date(), now.date() - LOOKBACK)
        failure = None
        while day < (now - DELAY).date():
            pending = state / f"{day}.pending"
            if not pending.exists() and not pending.with_suffix(".json").exists():
                try:
                    save(pending, envelope(collect(logs, releases, since, day)))
                except OSError as error:
                    failure = error
                    break
            day += DAY
        for pending in sorted(state.glob("????-??-??.pending")):
            deliver(pending, send)
        if failure:
            raise failure


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["show", "test", "serve"])
    parser.add_argument("--date", type=date.fromisoformat)
    parser.add_argument("--logs", type=Path, default="/var/lib/docker/volumes/ladvo_data/_data/ladvo-stats")
    parser.add_argument("--releases", type=Path, default=ROOT / "published/releases")
    parser.add_argument("--since", type=Path, default=ROOT / "downloads-since")
    args = parser.parse_args()
    state = Path(os.getenv("STATE_DIRECTORY", "/var/lib/ladvo-downloads"))
    since = datetime.fromisoformat(args.since.read_text().strip()).astimezone(MSK)
    today = datetime.now(MSK).date()
    if args.command == "show":
        day = args.date or today
        saved = state / f"{day}.json"
        if saved.with_suffix(".pending").is_file():
            saved = saved.with_suffix(".pending")
        if saved.is_file():
            print(saved.read_text(encoding="utf-8").strip())
        elif max(since.date(), today - LOOKBACK) <= day <= today:
            print(json.dumps(envelope(collect(args.logs, args.releases, since, day)), ensure_ascii=False))
        else:
            parser.error("Date outside available history")
        return
    if args.date:
        parser.error("--date is only valid with show")
    url = (Path(os.getenv("CREDENTIALS_DIRECTORY", "/etc/ladvo")) / "cronbox-url").read_text().strip()

    def send(body):
        post(url, body)

    if args.command == "test":
        if not send_test(state, collect(args.logs, args.releases, since, today), send):
            print("Test already sent")
        return

    signal_path(url)
    print("Ladvo downloads ready. Daily at 00:05 Europe/Moscow.", flush=True)
    while True:
        now = datetime.now(MSK)
        try:
            report_due(args.logs, args.releases, state, since, now, send)
        except (OSError, http.client.HTTPException, ValueError, KeyError) as error:
            # Never log a request path, credential, response text or individual event.
            print("Cannot report. Retrying in five minutes.", type(error).__name__, flush=True)
            sleep(300)
            continue
        next_day = (now - DELAY).date() + DAY
        deadline = datetime.combine(next_day, time.min, MSK) + DELAY
        remaining = (deadline - datetime.now(MSK)).total_seconds()
        sleep(max(1, min(300, remaining)))


if __name__ == "__main__":
    main()
