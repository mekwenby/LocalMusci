"""Fresh-install the signed release on the owned QA emulator and verify its empty library."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.mek.carmusic"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="emulator-5584")
    parser.add_argument("--output-directory", default="artifacts/music")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        raise ValueError("Fresh-install checks are restricted to an owned test emulator")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        for line in (ROOT / "local.properties").read_text().splitlines():
            if line.startswith("sdk.dir="):
                sdk = line[8:].replace("\\\\", "\\").replace("\\:", ":")
                break
    adb = str(Path(sdk) / "platform-tools/adb.exe") if sdk else "adb"
    output = (ROOT / args.output_directory).resolve()
    release = json.loads((output / "release-delivery.json").read_text(encoding="utf-8-sig"))

    def command(*arguments: str, raw: bool = False):
        result = subprocess.run([adb, "-s", args.serial, *arguments], capture_output=True, check=True, timeout=45)
        return result.stdout if raw else result.stdout.decode("utf-8", errors="replace").strip()

    def package_exists(package: str) -> bool:
        result = subprocess.run([adb, "-s", args.serial, "shell", "pm", "path", package], capture_output=True, timeout=20)
        if result.returncode not in (0, 1):
            result.check_returncode()
        return result.returncode == 0 and result.stdout.startswith(b"package:")

    for package in (PACKAGE + ".test", PACKAGE):
        if package_exists(package):
            command("uninstall", package)
    command("install", str(output / release["file"]))
    command("logcat", "-c")
    launch = command("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    assert "Status: ok" in launch, launch
    tree = None
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        command("shell", "uiautomator", "dump", "/sdcard/music-release-smoke.xml")
        xml = command("exec-out", "cat", "/sdcard/music-release-smoke.xml", raw=True)
        tree = ET.fromstring(xml)
        confirmation = next((node for node in tree.iter("node") if node.get("resource-id") == "com.android.systemui:id/ok"), None)
        if confirmation is not None:
            values = list(map(int, re.findall(r"\d+", confirmation.get("bounds", ""))))
            assert len(values) == 4
            command("shell", "input", "tap", str((values[0] + values[2]) // 2), str((values[1] + values[3]) // 2))
            time.sleep(.3)
            continue
        texts = [node.get("text", "") for node in tree.iter("node") if node.get("package") == PACKAGE]
        if "还没有音乐" in texts and "0 首歌曲 · 0 个来源" in texts:
            break
        time.sleep(.3)
    else:
        raise AssertionError("Signed release did not display its real empty-library import guide")
    import_button = next((node for node in tree.iter("node") if node.get("content-desc") == "添加目录" and node.get("clickable") == "true"), None)
    assert import_button is not None, "Real import action must be accessible"
    button_bounds = list(map(int, re.findall(r"\d+", import_button.get("bounds", ""))))
    display = list(map(int, re.findall(r"\d+", tree.find("node").get("bounds", ""))))
    assert len(button_bounds) == 4 and len(display) == 4
    assert button_bounds[3] - button_bounds[1] >= (display[2] - display[0]) * 90 / 1440, "Import button must retain its full touch height"
    assert not package_exists(PACKAGE + ".test"), "Test APK must be absent"
    assert command("shell", "pidof", PACKAGE), "Release process must stay alive"
    errors = command("logcat", "-d", "-b", "crash")
    assert PACKAGE not in errors, errors
    (output / "release-first-launch.xml").write_bytes(xml)
    (output / "release-first-launch.png").write_bytes(command("exec-out", "screencap", "-p", raw=True))
    report = {"passed": True, "serial": args.serial, "api": int(command("shell", "getprop", "ro.build.version.sdk")),
              "apk": release["file"], "apkSha256": release["sha256"], "testApkInstalled": False,
              "emptyLibrary": True, "importGuideVisible": True, "importButtonFullHeight": True, "noCrash": True,
              "screenshot": "release-first-launch.png", "physicalVehicleVerified": False}
    (output / "release-smoke-api36.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=True), flush=True)


if __name__ == "__main__":
    main()
