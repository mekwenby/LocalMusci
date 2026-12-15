"""Exercise the real no-DocumentsUI folder import flow on the owned emulator-5584 only.

Does not clear app data. Known DocumentsUI states and the storage app-op are restored,
and only the marked /sdcard/Music/CarMusic-Picker-QA fixture folder is removed.
"""
from __future__ import annotations

import argparse
from contextlib import closing
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import sqlite3
import struct
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.mek.carmusic"
OWNED_SERIAL = "emulator-5584"
REMOTE_FOLDER = "/sdcard/Music/CarMusic-Picker-QA"
CANONICAL_FOLDER = "/storage/emulated/0/Music/CarMusic-Picker-QA"
MARKER = REMOTE_FOLDER + "/.codex-owned-picker-qa"
DOCUMENTS_PACKAGES = ("com.google.android.documentsui", "com.android.documentsui")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default=OWNED_SERIAL)
    parser.add_argument("--output-directory", default="artifacts/music")
    parser.add_argument("--pregrant-storage", action="store_true", help="Focus on picker fallback; explicitly record an adb app-op pregrant instead of testing Settings")
    parser.add_argument("--require-debug-database", action="store_true")
    args = parser.parse_args()
    if args.serial != OWNED_SERIAL:
        raise ValueError("This test is restricted to the isolated owned emulator-5584; other devices are never modified")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    properties = ROOT / "local.properties"
    if not sdk and properties.is_file():
        for line in properties.read_text(encoding="utf-8-sig").splitlines():
            if line.startswith("sdk.dir="):
                sdk = line[8:].replace("\\\\", "\\").replace("\\:", ":")
                break
    adb = str(Path(sdk) / "platform-tools/adb.exe") if sdk else "adb"
    output = (ROOT / args.output_directory).resolve()
    output.mkdir(parents=True, exist_ok=True)
    report_path = output / "local-picker-fallback.json"
    report: dict = {"passed": False, "serial": args.serial, "physicalVehicleVerified": False,
                    "startedUtc": datetime.now(timezone.utc).isoformat(), "appDataCleared": False,
                    "fixtureFolder": REMOTE_FOLDER, "storagePermissionGuideVerified": False, "screenshots": [], "cleanup": {}}
    changed_documents: list[tuple[str, int]] = []
    fixture_created = False
    initial_appop: str | None = None
    initial_appop_modes: dict[str, str] | None = None
    failure: Exception | None = None

    def command(*arguments: str, raw: bool = False, check: bool = True, timeout: int = 45):
        result = subprocess.run([adb, "-s", args.serial, *arguments], capture_output=True, timeout=timeout)
        if check and result.returncode:
            raise RuntimeError(f"adb {' '.join(arguments[:5])} failed: {result.stderr.decode('utf-8', errors='replace').strip()}")
        return result.stdout if raw else result.stdout.decode("utf-8", errors="replace").strip()

    def appop() -> str:
        return appop_modes()["effectiveMode"]

    def appop_modes() -> dict[str, str]:
        value = command("shell", "appops", "get", PACKAGE, "MANAGE_EXTERNAL_STORAGE")
        modes = r"(allow|ignore|deny|default|foreground|errored)"
        uid = re.search(r"^\s*Uid mode:\s*MANAGE_EXTERNAL_STORAGE:\s*" + modes, value, re.MULTILINE)
        package = re.search(r"^\s*MANAGE_EXTERNAL_STORAGE:\s*" + modes, value, re.MULTILINE)
        match = re.search(r"MANAGE_EXTERNAL_STORAGE:\s*(allow|ignore|deny|default|foreground|errored)", value)
        return {"uidMode": uid[1] if uid else "default", "packageMode": package[1] if package else "default",
                "effectiveMode": match[1] if match else "default"}

    def remote_exists(path: str, flag: str = "-e") -> bool:
        result = subprocess.run([adb, "-s", args.serial, "shell", "test", flag, path], capture_output=True, timeout=20)
        if result.returncode not in (0, 1):
            result.check_returncode()
        return result.returncode == 0

    def package_enabled_state(package: str) -> int:
        details = command("shell", "dumpsys", "package", package)
        match = re.search(r"User 0:.*?\benabled=(\d+)", details)
        assert match, "Cannot safely preserve DocumentsUI enabled state"
        return int(match[1])

    def dump() -> tuple[ET.Element, bytes]:
        remote = "/sdcard/music-local-picker-ui.xml"
        for _ in range(3):
            command("shell", "uiautomator", "dump", remote)
            xml = command("exec-out", "cat", remote, raw=True)
            tree = ET.fromstring(xml)
            tutorial = next((node for node in tree.iter("node") if node.get("resource-id") == "com.android.systemui:id/ok"), None)
            if tutorial is None:
                return tree, xml
            tap(tree, tutorial)
            time.sleep(.3)
        raise AssertionError("Immersive-mode onboarding could not be dismissed")

    def tap(tree: ET.Element, node: ET.Element) -> None:
        parents = {child: parent for parent in tree.iter() for child in parent}
        target = node
        while target.get("clickable") != "true" and target in parents:
            target = parents[target]
        if target.get("clickable") != "true":
            target = node
        bounds = list(map(int, re.findall(r"\d+", target.get("bounds", ""))))
        assert len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1], target.attrib
        command("shell", "input", "tap", str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))

    def wait_node(predicate, description: str, timeout: int = 20) -> tuple[ET.Element, ET.Element]:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            tree, _ = dump()
            found = next((node for node in tree.iter("node") if predicate(node)), None)
            if found is not None:
                return tree, found
            time.sleep(.25)
        raise AssertionError("Timed out waiting for " + description)

    def click(value: str, *, description: bool = False, timeout: int = 20) -> None:
        key = "content-desc" if description else "text"
        tree, node = wait_node(lambda item: item.get(key) == value and item.get("enabled", "true") == "true", value, timeout)
        tap(tree, node)

    def capture(name: str) -> None:
        _, xml = dump()
        png = command("exec-out", "screencap", "-p", raw=True)
        assert png.startswith(b"\x89PNG\r\n\x1a\n")
        width, height = struct.unpack(">II", png[16:24])
        (output / f"{name}.png").write_bytes(png)
        (output / f"{name}.xml").write_bytes(xml)
        report["screenshots"].append({"png": f"{name}.png", "xml": f"{name}.xml", "width": width, "height": height})

    def media_state() -> tuple[int | None, str]:
        raw = command("shell", "dumpsys", "media_session")
        marker = "package=" + PACKAGE
        session = raw.split(marker, 1)[1] if marker in raw else ""
        match = re.search(r"state=PlaybackState\s*\{state=(?:[A-Z_]+\()?([0-9]+)", session)
        return (int(match[1]) if match else None), raw

    def wait_media(expected: int, timeout: int = 15) -> str:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            state, raw = media_state()
            if state == expected:
                return raw
            time.sleep(.2)
        raise AssertionError(f"System media state did not become {expected}; got {media_state()[0]}")

    try:
        assert command("shell", "getprop", "ro.boot.qemu") == "1", "Target must be the owned emulator"
        report["api"] = int(command("shell", "getprop", "ro.build.version.sdk"))
        assert report["api"] >= 30
        assert command("shell", "pm", "path", PACKAGE).startswith("package:"), "Install the current music APK first"
        initial_appop_modes = appop_modes()
        initial_appop = initial_appop_modes["effectiveMode"]
        report["initialStorageAppOp"] = initial_appop
        report["initialStorageAppOpModes"] = initial_appop_modes
        report["documentsPackages"] = []
        for package in DOCUMENTS_PACKAGES:
            if not command("shell", "pm", "path", package, check=False).startswith("package:"):
                continue
            state = package_enabled_state(package)
            report["documentsPackages"].append({"package": package, "initialEnabledState": state})
            if state in (0, 1):
                command("shell", "pm", "disable-user", "--user", "0", package)
                changed_documents.append((package, state))
        resolved = command("shell", "cmd", "package", "resolve-activity", "--brief", "--user", "0", "-a", "android.intent.action.OPEN_DOCUMENT_TREE", check=False)
        assert not re.search(r"[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+", resolved), "Another directory-picker Activity is present: " + resolved
        report["documentsUiUnavailable"] = True
        if remote_exists(REMOTE_FOLDER, "-d"):
            assert remote_exists(MARKER, "-f"), "Refusing an unmarked existing fixture directory"
            assert command("shell", "readlink", "-f", REMOTE_FOLDER) == CANONICAL_FOLDER
            command("shell", "rm", "-rf", REMOTE_FOLDER)
        command("shell", "mkdir", "-p", REMOTE_FOLDER)
        command("shell", "touch", MARKER)
        fixture_created = True
        assert command("shell", "readlink", "-f", REMOTE_FOLDER) == CANONICAL_FOLDER
        fixtures = ROOT / "music/src/androidTest/assets/music-fixtures"
        command("push", str(fixtures / "晚风.mp3"), REMOTE_FOLDER + "/late-wind.mp3")
        command("push", str(fixtures / "晚风.lrc"), REMOTE_FOLDER + "/late-wind.lrc")
        if args.pregrant_storage:
            command("shell", "appops", "set", PACKAGE, "MANAGE_EXTERNAL_STORAGE", "allow")
            report["storageGrantMethod"] = "adb_appops_pregrant_explicit_test_option"
        crash_before = command("logcat", "-d", "-b", "crash")
        command("shell", "am", "force-stop", PACKAGE)
        command("shell", "am", "start", "-W", "-f", "0x10008000", "-n", PACKAGE + "/.MainActivity")
        click("音乐库", description=True)
        wait_node(lambda node: node.get("text") == "还没有音乐", "empty library (this script never clears app data)")
        capture("local-picker-01-empty-library")
        click("添加目录", description=True)
        tree, _ = wait_node(lambda node: node.get("text") in ("读取本机和U盘音乐", "选择音乐文件夹"), "automatic built-in picker fallback")
        report["automaticFallbackFromAddDirectory"] = True
        if any(node.get("text") == "选择音乐文件夹" for node in tree.iter("node")) and appop() != "allow":
            click("存储访问权限", description=True)
        if appop() != "allow":
            wait_node(lambda node: node.get("text") == "读取本机和U盘音乐", "storage permission guidance")
            capture("local-picker-02-storage-permission-guide")
            report["storagePermissionGuideVerified"] = True
            click("授权存储访问")
            deadline = time.monotonic() + 10
            settings_visible = False
            while time.monotonic() < deadline:
                tree, _ = dump()
                settings_visible = any(node.get("package") == "com.android.settings" for node in tree.iter("node"))
                permission_dialog_visible = any("permissioncontroller" in node.get("package", "") for node in tree.iter("node"))
                if settings_visible or permission_dialog_visible:
                    break
                time.sleep(.25)
            if settings_visible:
                switch = next((node for node in tree.iter("node") if node.get("checkable") == "true" or node.get("class") in ("android.widget.Switch", "android.widget.SwitchButton") or node.get("resource-id", "").endswith("switch_widget")), None)
                if switch is None:
                    click("本地音乐")
                    tree, switch = wait_node(lambda node: node.get("checkable") == "true" or node.get("class") == "android.widget.Switch" or node.get("resource-id", "").endswith("switch_widget"), "Android all-files access switch")
                capture("local-picker-03-android-storage-settings")
                if switch.get("checked") != "true":
                    tap(tree, switch)
                deadline = time.monotonic() + 8
                while appop() != "allow" and time.monotonic() < deadline:
                    time.sleep(.2)
                assert appop() == "allow", "Settings did not grant all-files access"
                report["storageGrantMethod"] = "real_android_settings_switch"
                command("shell", "input", "keyevent", "KEYCODE_BACK")
            else:
                capture("local-picker-03-storage-settings-unavailable")
                report["storageGrantMethod"] = "adb_appops_fallback_settings_ui_unavailable"
                report["permissionBoundary"] = "The app permission guide was exercised; storage granting used adb because the Settings UI was unavailable"
                command("shell", "input", "keyevent", "KEYCODE_BACK")
                command("shell", "appops", "set", PACKAGE, "MANAGE_EXTERNAL_STORAGE", "allow")
                command("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
                click("来源", description=True)
                click("浏览本机 / U盘", description=True)
        else:
            report.setdefault("storageGrantMethod", "already_granted_before_test")
        wait_node(lambda node: node.get("text") == "选择音乐文件夹", "built-in folder chooser after permission result")
        capture("local-picker-04-built-in-storage-roots")
        tree, field = wait_node(lambda node: node.get("content-desc") == "文件夹完整路径" or node.get("class") == "android.widget.EditText", "native folder path field")
        old_text = field.get("text", "")
        tap(tree, field)
        command("shell", "input", "keyevent", "KEYCODE_MOVE_END")
        if old_text:
            command("shell", "input", "keyevent", *("KEYCODE_DEL" for _ in range(len(old_text) + 2)))
        command("shell", "input", "text", REMOTE_FOLDER)
        click("前往", description=True)
        wait_node(lambda node: node.get("class") == "android.widget.EditText" and node.get("text") == CANONICAL_FOLDER, "canonical native folder path")
        wait_node(lambda node: node.get("text") == "选择此文件夹" and node.get("enabled") == "true", "enabled choose-folder action")
        capture("local-picker-05-selected-music-folder")
        click("选择此文件夹")
        wait_node(lambda node: "CarMusic-Picker-QA" in node.get("text", ""), "native source card")
        wait_node(lambda node: re.search(r"1\s*首", node.get("text", "")) is not None, "native source scanned song count")
        capture("local-picker-06-indexed-native-source")
        click("音乐库", description=True)
        wait_node(lambda node: node.get("content-desc") == "晚风，林屿", "indexed real MP3 title and artist")
        capture("local-picker-07-real-mp3-library")
        try:
            payload = command("exec-out", "run-as", PACKAGE, "cat", "databases/music-library.db", raw=True)
            with tempfile.TemporaryDirectory(prefix="music-picker-qa-") as temporary:
                database_path = Path(temporary) / "snapshot.db"
                database_path.write_bytes(payload)
                with closing(sqlite3.connect(database_path)) as database:
                    rows = database.execute("SELECT s.tree_uri,s.status,t.title,t.artist,t.album,t.duration,st.uri,st.lyrics_uri,t.cover_path FROM sources s JOIN source_tracks st ON st.source_id=s.id JOIN tracks t ON t.id=st.track_id WHERE s.tree_uri=? AND st.active=1", ("file://" + CANONICAL_FOLDER,)).fetchall()
            assert len(rows) == 1, rows
            row = rows[0]
            assert row[1] == "READY" and row[2:5] == ("晚风", "林屿", "城市夜航") and row[5] >= 39_000
            assert row[6].startswith("file://") and row[7].endswith("late-wind.lrc") and row[8]
            report["nativeFileMetadata"] = dict(zip(("sourceUri", "status", "title", "artist", "album", "durationMs", "audioUri", "lyricsUri", "cachedCoverPath"), row))
            report["debugDatabaseVerified"] = True
        except RuntimeError as error:
            if args.require_debug_database:
                raise
            report["debugDatabaseVerified"] = False
            report["debugDatabaseBoundary"] = str(error)
        click("晚风，林屿", description=True)
        wait_media(3)
        report["realNativeFilePlaybackVerified"] = True
        click("迷你播放器播放或暂停", description=True)
        wait_media(2)
        click("播放", description=True)
        tree, seek = wait_node(lambda node: node.get("class") == "android.widget.SeekBar", "production playback seek bar")
        bounds = list(map(int, re.findall(r"\d+", seek.get("bounds", ""))))
        command("shell", "input", "tap", str(int(bounds[0] + (bounds[2] - bounds[0]) * .16)), str((bounds[1] + bounds[3]) // 2))
        capture("local-picker-08-native-file-record-player")
        click("专辑封面唱片，点击打开全屏歌词", description=True)
        wait_node(lambda node: node.get("content-desc") == "当前歌词：把今天轻轻唱给你听", "same-folder LRC follows the real paused seek")
        wait_node(lambda node: node.get("content-desc") == "当前歌曲专辑封面", "fullscreen album cover")
        capture("local-picker-09-native-file-fullscreen-lyrics")
        report["nativeLrcAndFullscreenVerified"] = True
        _, media = media_state()
        (output / "local-picker-media-session.txt").write_text(media, encoding="utf-8")
        crash_after = command("logcat", "-d", "-b", "crash")
        new_crashes = crash_after[len(crash_before):] if crash_after.startswith(crash_before) else crash_after
        (output / "local-picker-crash-log.txt").write_text(new_crashes, encoding="utf-8")
        assert not ("FATAL EXCEPTION" in new_crashes and PACKAGE in new_crashes), new_crashes
        report["noCrash"] = True
        report["passed"] = True
    except Exception as error:
        failure = error
        report["failure"] = {"type": type(error).__name__, "message": str(error)}
        try:
            capture("local-picker-failure-state")
        except Exception as capture_error:
            report["failureCaptureError"] = str(capture_error)
    finally:
        cleanup_errors: list[str] = []
        for package, original in reversed(changed_documents):
            try:
                action = "default-state" if original == 0 else "enable"
                command("shell", "pm", action, "--user", "0", package)
                assert package_enabled_state(package) == original, "DocumentsUI state did not restore"
            except Exception as error:
                cleanup_errors.append(f"Restore {package}: {error}")
        report["cleanup"]["documentsUiRestored"] = not cleanup_errors
        if initial_appop_modes is not None:
            try:
                command("shell", "appops", "set", "--uid", PACKAGE, "MANAGE_EXTERNAL_STORAGE", initial_appop_modes["uidMode"])
                command("shell", "appops", "set", PACKAGE, "MANAGE_EXTERNAL_STORAGE", initial_appop_modes["packageMode"])
                restored_modes = appop_modes()
                assert restored_modes == initial_appop_modes, f"Storage UID/package app-ops did not restore: {restored_modes}"
                report["cleanup"]["restoredStorageAppOpModes"] = restored_modes
                report["cleanup"]["storageAppOpRestored"] = True
            except Exception as error:
                cleanup_errors.append(f"Restore storage app-op: {error}")
        if fixture_created:
            try:
                command("shell", "am", "force-stop", PACKAGE)
                assert command("shell", "readlink", "-f", REMOTE_FOLDER) == CANONICAL_FOLDER
                command("shell", "rm", "-rf", REMOTE_FOLDER)
                report["cleanup"]["ownedFixtureFolderRemoved"] = True
            except Exception as error:
                cleanup_errors.append(f"Remove owned fixture: {error}")
        report["cleanup"]["errors"] = cleanup_errors
        if cleanup_errors:
            report["passed"] = False
        report["finishedUtc"] = datetime.now(timezone.utc).isoformat()
        report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(report, ensure_ascii=True), flush=True)
    if failure is not None:
        raise RuntimeError(f"Local picker test failed; see {report_path}") from failure
    if not report["passed"]:
        raise RuntimeError(f"Local picker cleanup failed; see {report_path}")


if __name__ == "__main__":
    main()
