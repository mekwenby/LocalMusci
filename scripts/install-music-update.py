"""Install a signed update on the explicitly selected device without deleting app data."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.mek.carmusic"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output-directory", required=True)
    args = parser.parse_args()
    output = (ROOT / args.output_directory).resolve()
    release = json.loads((output / "release-delivery.json").read_text(encoding="utf-8-sig"))
    apk = output / release["file"]
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    assert digest.upper() == release["sha256"].upper(), "APK differs from verified release"
    assert release["signatureVerified"] and not release["debuggable"]
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        for line in (ROOT / "local.properties").read_text().splitlines():
            if line.startswith("sdk.dir="):
                sdk = line[8:].replace("\\\\", "\\").replace("\\:", ":")
                break
    adb = str(Path(sdk) / "platform-tools/adb.exe") if sdk else "adb"

    def command(*arguments: str, raw: bool = False):
        result = subprocess.run([adb, "-s", args.serial, *arguments], capture_output=True, check=True, timeout=90)
        return result.stdout if raw else result.stdout.decode("utf-8", errors="replace").strip()

    def package_info() -> dict:
        text = command("shell", "dumpsys", "package", PACKAGE)
        def field(pattern: str):
            match = re.search(pattern, text)
            return match.group(1).strip() if match else None
        return {"versionName": field(r"versionName=([^\r\n]+)"), "versionCode": field(r"versionCode=(\d+)"),
                "uid": field(r"userId=(\d+)"), "firstInstallTime": field(r"firstInstallTime=([^\r\n]+)")}

    assert command("get-state") == "device", "Selected device is not ready"
    before = package_info()
    installed = command("install", "-r", str(apk))
    if "Success" not in installed:
        raise RuntimeError("Update rejected; existing app and data were retained: " + installed)
    after = package_info()
    assert after["versionName"] == release["versionName"]
    assert int(after["versionCode"]) == release["versionCode"]
    if before["uid"]:
        assert before["uid"] == after["uid"] and before["firstInstallTime"] == after["firstInstallTime"], "Update must preserve app identity and installation"
    launch = command("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    assert "Status: ok" in launch, launch
    foreground = command("shell", "dumpsys", "activity", "activities")
    assert any(PACKAGE + "/.MainActivity" in line for line in foreground.splitlines() if "ResumedActivity" in line or "topResumedActivity" in line), "App did not become foreground"
    safe_serial = re.sub(r"[^A-Za-z0-9._-]", "-", args.serial)
    screenshot_name = "installed-" + safe_serial + ".png"
    png = command("exec-out", "screencap", "-p", raw=True)
    assert png.startswith(b"\x89PNG\r\n\x1a\n")
    (output / screenshot_name).write_bytes(png)
    record = {"passed": True, "serial": args.serial, "api": int(command("shell", "getprop", "ro.build.version.sdk")),
              "model": command("shell", "getprop", "ro.product.model"), "package": PACKAGE,
              "before": before, "after": after, "apkSha256": digest, "install": installed, "launch": launch,
              "dataCleared": False, "screenshot": screenshot_name, "flymePhysicalClusterVerified": False}
    (output / ("install-" + safe_serial + ".json")).write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(record, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
