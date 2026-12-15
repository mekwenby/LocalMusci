"""Verify durable paused queue recovery across process death and an owned emulator reboot.

Run the pendingQueueCommandsSeekAndBackgroundPlaybackSurviveServiceRestartPaused
instrumentation test first. This script only accepts an emulator serial.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import time

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.mek.carmusic"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="emulator-5584")
    parser.add_argument("--reboot", action="store_true")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        raise ValueError("This recovery check is restricted to an owned test emulator")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        for line in (ROOT / "local.properties").read_text().splitlines():
            if line.startswith("sdk.dir="):
                sdk = line[8:].replace("\\\\", "\\").replace("\\:", ":")
                break
    adb = str(Path(sdk) / "platform-tools/adb.exe") if sdk else "adb"
    output = ROOT / "artifacts/music"
    output.mkdir(parents=True, exist_ok=True)

    def command(*arguments: str, raw: bool = False, timeout: int = 30):
        result = subprocess.run([adb, "-s", args.serial, *arguments], capture_output=True, timeout=timeout, check=True)
        return result.stdout if raw else result.stdout.decode("utf-8", errors="replace").strip()

    def database_queue() -> tuple[dict, str]:
        payload = command("exec-out", "run-as", PACKAGE, "cat", "databases/music-library.db", raw=True)
        snapshot_path = ROOT / ".cache/music-restore-snapshot.db"
        snapshot_path.parent.mkdir(parents=True, exist_ok=True)
        snapshot_path.write_bytes(payload)
        database = sqlite3.connect(snapshot_path)
        try:
            assert database.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
            saved = json.loads(database.execute("SELECT value FROM state WHERE key='queue'").fetchone()[0])
            assert saved["ids"] and saved["position"] >= 7_000, "Seed a nonempty queue at >=7 seconds first"
            title = database.execute("SELECT title FROM tracks WHERE id=?", (saved["ids"][saved["index"]],)).fetchone()[0]
            return saved, title
        finally:
            database.close()

    command("shell", "am", "force-stop", PACKAGE)
    expected, title = database_queue()
    stages = []

    def verify(stage: str) -> None:
        command("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
        deadline = time.monotonic() + 30
        session = ""
        while time.monotonic() < deadline:
            dump = command("shell", "dumpsys", "media_session")
            marker = "package=" + PACKAGE
            if marker in dump:
                session = dump.split(marker, 1)[1].split("Audio playback", 1)[0]
                if title in session and "state=PlaybackState" in session:
                    break
            time.sleep(.5)
        match = re.search(r"state=PlaybackState \{state=(?:[A-Z_]+\()?([0-9]+)\)?, position=([0-9]+)", session)
        assert match, "Restored platform media session was not published"
        state, position = map(int, match.groups())
        assert state in (0, 2), f"Restored session must wait for user play, got {state}"
        assert abs(position - expected["position"]) < 1_000, (position, expected)
        assert title in session
        assert re.search(r"queueTitle=.*size=" + str(len(expected["ids"])) + r"\b", session), "Queue count changed"
        time.sleep(2)
        later = command("shell", "dumpsys", "media_session")
        later_session = later.split("package=" + PACKAGE, 1)[1]
        later_match = re.search(r"state=PlaybackState \{state=(?:[A-Z_]+\()?([0-9]+)\)?, position=([0-9]+)", later_session)
        assert later_match and int(later_match[1]) in (0, 2) and abs(int(later_match[2]) - position) < 250
        saved, _ = database_queue()
        assert saved["ids"] == expected["ids"] and saved["index"] == expected["index"] and saved["mode"] == expected["mode"]
        (output / f"restore-{stage}-media-session.txt").write_text(later, encoding="utf-8")
        stages.append({"stage": stage, "passed": True, "title": title, "queueCount": len(saved["ids"]),
                       "positionMs": position, "mode": saved["mode"], "platformState": state,
                       "waitsForUserPlay": True, "pid": command("shell", "pidof", PACKAGE)})

    verify("process")
    if args.reboot:
        command("reboot")
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            try:
                if command("shell", "getprop", "sys.boot_completed", timeout=5) == "1":
                    break
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                pass
            time.sleep(1)
        else:
            raise TimeoutError("Owned emulator did not boot within 120 seconds")
        verify("reboot")
    report = {"serial": args.serial, "api": int(command("shell", "getprop", "ro.build.version.sdk")),
              "emulator": True, "physicalVehicleVerified": False, "passed": True, "stages": stages}
    (output / "restore-api36.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=True), flush=True)


if __name__ == "__main__":
    main()
