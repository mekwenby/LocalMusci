"""Verify the installed cassette theme through ADB without clearing library data.

Uses existing music and its playback queue, selects the cassette theme, and leaves
the player paused on that theme. If no song is selected, an existing library row
is played. Playback counts and the saved playback position may change normally.
Never installs/uninstalls packages, resets preferences, or edits music sources,
playlists, favorites, permissions, or fixture files. Pillow is required for the
animation and background-color checks.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
from io import BytesIO
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET

from PIL import Image, ImageChops


ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.mek.carmusic"
ACTIVITY = PACKAGE + "/.MainActivity"
CASSETTE = "磁带与专辑封面，点击打开全屏歌词"
NAVIGATION = ("音乐库", "歌单", "来源", "播放")
REMOTE_XML = "/sdcard/music-cassette-verification.xml"


def require(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


def bounds(node: ET.Element) -> tuple[int, int, int, int]:
    values = tuple(map(int, re.findall(r"-?\d+", node.get("bounds", ""))))
    require(len(values) == 4, "Missing accessibility bounds: " + str(node.attrib))
    return values  # type: ignore[return-value]


def visible(node: ET.Element) -> bool:
    left, top, right, bottom = bounds(node)
    return node.get("visible-to-user", "true") != "false" and right > left and bottom > top


def find_adb(override: str | None) -> str:
    if override:
        return override
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    properties = ROOT / "local.properties"
    if not sdk and properties.is_file():
        for line in properties.read_text(encoding="utf-8-sig").splitlines():
            if line.startswith("sdk.dir="):
                sdk = line[8:].replace("\\\\", "\\").replace("\\:", ":")
                break
    if sdk:
        candidate = Path(sdk) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
        if candidate.is_file():
            return str(candidate)
    return shutil.which("adb") or "adb"


class CassetteProbe:
    def __init__(self, adb: str, serial: str, output: Path):
        self.adb = adb
        self.serial = serial
        self.output = output
        self.output.mkdir(parents=True, exist_ok=True)
        previous_run = None
        if (self.output / "cassette-verification.json").is_file():
            # Preserve prior failure evidence before this run reuses stage
            # names. Copies stay inside the dedicated verification directory.
            previous_run = self.output / "previous-runs" / datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
            previous_run.mkdir(parents=True)
            for artifact in self.output.iterdir():
                if artifact.is_file() and artifact.suffix in (".json", ".png", ".xml", ".txt"):
                    shutil.copy2(artifact, previous_run / artifact.name)
        self.last_tree: ET.Element | None = None
        self.report: dict = {
            "passed": False,
            "serial": serial,
            "startedUtc": datetime.now(timezone.utc).isoformat(),
            "appDataCleared": False,
            "packagesInstalledOrUninstalled": False,
            "fixturesUsed": False,
            "progressDragged": False,
            "physicalVehicleVerified": False,
            "checks": [],
            "screenshots": [],
            "normalPlaybackSideEffects": "Saved queue/position and play counts may change; final playback is paused.",
        }
        if previous_run is not None:
            self.report["previousRunPreservedAt"] = str(previous_run.relative_to(self.output))

    def command(self, *arguments: str, raw: bool = False, timeout: float = 20,
                check: bool = True) -> str | bytes:
        result = subprocess.run([self.adb, "-s", self.serial, *arguments],
                                capture_output=True, timeout=min(timeout, 20))
        if check and result.returncode:
            error = result.stderr.decode("utf-8", errors="replace").strip()
            raise RuntimeError(f"adb {' '.join(arguments[:5])} failed ({result.returncode}): {error}")
        return result.stdout if raw else result.stdout.decode("utf-8", errors="replace").strip()

    def dump(self) -> ET.Element:
        self.command("shell", "uiautomator", "dump", "--compressed", REMOTE_XML, timeout=8)
        xml = self.command("exec-out", "cat", REMOTE_XML, raw=True, timeout=4)
        tree = ET.fromstring(xml)
        self.last_tree = tree
        (self.output / "last-ui.xml").write_bytes(xml)
        return tree

    @staticmethod
    def nodes(tree: ET.Element) -> list[ET.Element]:
        return [node for node in tree.iter("node")
                if node.get("package") == PACKAGE and visible(node)]

    def wait(self, predicate, description: str, timeout: float = 20) -> tuple[ET.Element, object]:
        deadline = time.monotonic() + min(timeout, 20)
        last_error: Exception | None = None
        while time.monotonic() < deadline:
            try:
                tree = self.dump()
                # Dismiss only Android's immersive-mode onboarding, if present.
                tutorial = next((node for node in tree.iter("node")
                                 if node.get("resource-id") == "com.android.systemui:id/ok"), None)
                if tutorial is not None:
                    self.tap(tree, tutorial)
                    time.sleep(.25)
                    continue
                value = predicate(tree)
                # ElementTree leaf nodes evaluate as False; a found node is
                # nevertheless a successful accessibility lookup.
                if value is not None and value is not False:
                    return tree, value
            except (subprocess.TimeoutExpired, ET.ParseError, RuntimeError) as error:
                last_error = error
            time.sleep(.2)
        raise AssertionError(f"Timed out waiting for {description}" + (f"; last error: {last_error}" if last_error else ""))

    def node(self, tree: ET.Element, value: str, key: str = "content-desc") -> ET.Element | None:
        return next((node for node in self.nodes(tree)
                     if node.get(key) == value and node.get("enabled", "true") == "true"), None)

    def tap(self, tree: ET.Element, node: ET.Element) -> None:
        parents = {child: parent for parent in tree.iter() for child in parent}
        target = node
        while target.get("clickable") != "true" and target in parents:
            target = parents[target]
        if target.get("clickable") != "true":
            target = node
        left, top, right, bottom = bounds(target)
        require(right > left and bottom > top, "Cannot tap empty node")
        self.command("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def click(self, value: str, key: str = "content-desc") -> None:
        tree, node = self.wait(lambda tree: self.node(tree, value, key), value)
        self.tap(tree, node)

    def check(self, name: str, **details) -> None:
        self.report["checks"].append({"name": name, "passed": True, **details})
        print(json.dumps({"check": name, "passed": True, **details}, ensure_ascii=True), flush=True)

    def capture(self, name: str) -> tuple[ET.Element, Image.Image]:
        return self.capture_screen_only(name, tree=self.dump(), hierarchy_refreshed=True)

    def capture_screen_only(self, name: str, *, tree: ET.Element | None = None,
                            hierarchy_refreshed: bool = False) -> tuple[ET.Element, Image.Image]:
        # A continuously animated Canvas can prevent uiautomator from reaching
        # idle. Playback frames use the last paused hierarchy only for stable
        # layout bounds; the PNG is always captured freshly from the device.
        if tree is None:
            tree = self.last_tree
        require(tree is not None, "A known UI hierarchy is required before screenshot-only capture")
        xml = ET.tostring(tree, encoding="utf-8", xml_declaration=True)
        png = self.command("exec-out", "screencap", "-p", raw=True)
        require(png.startswith(b"\x89PNG\r\n\x1a\n"), "ADB did not return a PNG screenshot")
        image = Image.open(BytesIO(png)).convert("RGB")
        (self.output / f"{name}.xml").write_bytes(xml)
        (self.output / f"{name}.png").write_bytes(png)
        self.report["screenshots"].append({"png": f"{name}.png", "xml": f"{name}.xml",
                                           "width": image.width, "height": image.height,
                                           "uiHierarchyRefreshed": hierarchy_refreshed,
                                           "xmlSource": "current_uiautomator_dump" if hierarchy_refreshed
                                           else "cached_paused_hierarchy_for_layout_bounds_only"})
        return tree, image

    def media(self, name: str | None = None) -> tuple[int | None, str]:
        raw = self.command("shell", "dumpsys", "media_session")
        if name:
            (self.output / f"{name}-media-session.txt").write_text(raw, encoding="utf-8")
        session = raw.split("package=" + PACKAGE, 1)[1] if "package=" + PACKAGE in raw else ""
        match = re.search(r"state=PlaybackState\s*\{state=(?:[A-Z_]+\()?([0-9]+)", session)
        return int(match[1]) if match else None, raw

    def transport(self, tree: ET.Element) -> ET.Element | None:
        nav_top = min((bounds(node)[1] for node in self.nodes(tree)
                       if node.get("content-desc") in NAVIGATION[:3]
                       and node.get("clickable") == "true"), default=10**8)
        # The bottom navigation also says "播放". The transport is above the
        # navigation and underneath the seek bar on both player variants.
        seek = self.node(tree, "播放进度")
        if seek is None:
            return None
        candidates = [node for node in self.nodes(tree)
                      if node.get("content-desc") in ("播放", "暂停", "播放或暂停")
                      and node.get("clickable") == "true"
                      and bounds(node)[1] >= bounds(seek)[3]
                      and bounds(node)[3] <= nav_top]
        return min(candidates, key=lambda node: bounds(node)[1], default=None)

    def set_playing(self, playing: bool) -> None:
        if playing:
            # Resolve/capture bounds while paused, then verify activation via
            # MediaSession alone so no dump runs during cassette animation.
            tree, node = self.wait(lambda tree: self.transport(tree), "paused player transport button")
            observed_description = node.get("content-desc")
            if observed_description != "暂停":
                self.tap(tree, node)
            ui_timing = "before_play_action"
        else:
            # Pause the foreground app's active media session before requesting
            # a hierarchy. This also works if the last play action failed late.
            self.command("shell", "input", "keyevent", "127")
            _, node = self.wait(lambda tree: (node if (node := self.transport(tree)) is not None
                                             and node.get("content-desc") == "播放" else None),
                                "paused player transport description")
            observed_description = node.get("content-desc")
            ui_timing = "after_pause_action"
        deadline = time.monotonic() + 20
        # Restoring a saved queue need not prepare its player until the next
        # play action. NONE/STOPPED/PAUSED are all valid idle states when the
        # actual transport simultaneously presents the play action.
        expected = (3,) if playing else (0, 1, 2)
        last = None
        while time.monotonic() < deadline:
            last, _ = self.media()
            if last in expected:
                self.report.setdefault("playbackStateObservations", []).append({
                    "requestedPlaying": playing,
                    "uiTransportDescription": observed_description,
                    "uiHierarchyTiming": ui_timing,
                    "systemMediaState": last,
                })
                return
            time.sleep(.2)
        raise AssertionError(f"System media state did not become {expected}; observed {last}")

    def navigate(self, label: str) -> None:
        def find_navigation(tree):
            candidates = [node for node in self.nodes(tree)
                          if node.get("content-desc") == label and node.get("clickable") == "true"]
            return max(candidates, key=lambda node: bounds(node)[1], default=None)
        tree, node = self.wait(find_navigation, "navigation " + label)
        self.tap(tree, node)
        heading = {"音乐库": "音乐库", "歌单": "我的歌单", "来源": "音乐来源", "播放": "正在播放"}[label]
        self.wait(lambda tree: self.node(tree, heading, "text"), "page heading " + heading)

    def navigation_visible(self, tree: ET.Element) -> bool:
        return all(any(node.get("content-desc") == label and node.get("clickable") == "true"
                       for node in self.nodes(tree)) for label in NAVIGATION)

    def library_counts(self, tree: ET.Element) -> dict | None:
        for node in self.nodes(tree):
            match = re.fullmatch(r"(\d+) 首歌曲 · (\d+) 个来源", node.get("text", ""))
            if match:
                return {"songs": int(match[1]), "sources": int(match[2])}
        return None

    def title(self, tree: ET.Element) -> str | None:
        hero = self.node(tree, CASSETTE)
        if hero is None:
            return None
        bottom = bounds(hero)[3]
        candidates = [node for node in self.nodes(tree)
                      if node.get("class") == "android.widget.TextView" and node.get("text")
                      and bounds(node)[1] >= bottom - 2]
        first = min(candidates, key=lambda node: bounds(node)[1], default=None)
        return first.get("text") if first is not None else None

    def ensure_song(self) -> None:
        tree = self.dump()
        if self.title(tree) != "选择一首歌曲":
            return
        self.navigate("音乐库")
        # Clear only the search UI so an existing song can be selected. Never
        # add a source, import files, or create a synthetic playback fixture.
        if self.node(self.dump(), "清空搜索") is not None:
            self.click("清空搜索")
        self.click("歌曲")
        tree, row = self.wait(lambda tree: next((node for node in self.nodes(tree)
                             if node.get("clickable") == "true" and "，" in node.get("content-desc", "")
                             and not node.get("content-desc", "").endswith("的操作")
                             and "来源不可用" not in node.get("content-desc", "")), None), "existing available song row")
        selected = row.get("content-desc")
        self.tap(tree, row)
        self.command("shell", "input", "keyevent", "127")
        self.navigate("播放")
        self.wait(lambda tree: self.title(tree) not in (None, "选择一首歌曲"), "selected existing song")
        self.report["selectedExistingSongBecauseQueueWasEmpty"] = selected

    def select_theme(self) -> None:
        self.navigate("来源")
        self.click("设置与主题")
        self.capture("02-theme-picker-before-scroll")
        for _ in range(6):
            tree = self.dump()
            option = self.node(tree, "主题：卡带随身听")
            if option is not None:
                require(self.node(tree, "卡带随身听", "text") is not None,
                        "Cassette option has no visible title")
                self.capture("03-theme-picker-cassette")
                self.tap(tree, option)
                self.wait(lambda tree: self.node(tree, "音乐来源", "text") is not None
                          and self.node(tree, "关闭", "text") is None, "theme selection closes dialog")
                time.sleep(2.4)
                self.check("cassette_option_selected")
                return
            scroller = next((node for node in self.nodes(tree) if node.get("scrollable") == "true"), None)
            require(scroller is not None, "Cassette theme is absent and theme dialog has no scrollable list")
            left, top, right, bottom = bounds(scroller)
            x = (left + right) // 2
            self.command("shell", "input", "swipe", str(x), str(top + (bottom - top) * 4 // 5),
                         str(x), str(top + (bottom - top) // 5), "300")
            time.sleep(.2)
        raise AssertionError("Cassette theme did not become visible after scrolling")

    def run(self) -> None:
        require(self.command("get-state") == "device", "Selected ADB device is not ready")
        require(self.command("shell", "pm", "path", PACKAGE).startswith("package:"), "Install the updated app first")
        self.report["api"] = self.command("shell", "getprop", "ro.build.version.sdk")
        package_info = self.command("shell", "dumpsys", "package", PACKAGE)
        match = re.search(r"versionName=(\S+)", package_info)
        self.report["versionName"] = match[1] if match else None
        self.command("shell", "am", "start", "-W", "-n", ACTIVITY)
        self.report["initialSystemMediaState"] = self.media("00-initial")[0]
        self.command("shell", "input", "keyevent", "127")
        tree, _ = self.wait(lambda tree: bool(self.nodes(tree)), "music activity")
        # Existing Apple/fullscreen pages can hide the bottom navigation.
        for _ in range(3):
            if self.navigation_visible(tree):
                break
            control = next((self.node(tree, description) for description in
                            ("返回磁带", "返回封面", "返回唱片", "收起播放器")
                            if self.node(tree, description) is not None), None)
            require(control is not None, "No accessible way to restore bottom navigation")
            self.tap(tree, control)
            time.sleep(.25)
            tree = self.dump()
        require(self.navigation_visible(tree), "Bottom navigation could not be restored")
        self.navigate("音乐库")
        _, counts = self.wait(self.library_counts, "initial library and source counts")
        self.report["libraryBefore"] = counts
        require(counts["songs"] > 0, "Device has no existing music; this probe does not import fixtures")
        self.capture("01-library-before")
        self.select_theme()
        self.navigate("播放")
        self.wait(lambda tree: self.node(tree, CASSETTE), "cassette artwork")
        self.ensure_song()
        self.set_playing(False)
        time.sleep(.5)
        tree, image = self.capture("04-cassette-player-paused")
        hero = self.node(tree, CASSETTE)
        box = bounds(hero)
        require(0 <= box[0] < box[2] <= image.width and 0 <= box[1] < box[3] <= image.height,
                f"Cassette artwork is clipped outside screen: {box}, screen={image.size}")
        require(box[2] - box[0] >= image.width * .75 and box[3] - box[1] >= image.height * .1,
                f"Cassette artwork has unexpectedly small bounds: {box}")
        require(self.navigation_visible(tree), "Cassette player has incomplete bottom navigation")
        samples = [image.getpixel((max(1, image.width // 100), int(image.height * fraction)))
                   for fraction in (.2, .35, .5, .7, .85)]
        cream = sum(r >= 210 and g >= 190 and b >= 155 and r >= g >= b for r, g, b in samples)
        require(cream >= 3, f"Expected cream page background, found edge samples {samples}")
        self.check("cassette_layout_and_cream_background", bounds=box, backgroundSamples=samples)
        self.report["initialSongTitle"] = self.title(tree)
        self.media("04-paused")

        first_title = self.title(tree)
        self.set_playing(True)
        time.sleep(.5)
        _, first = self.capture_screen_only("05-cassette-playing-a")
        time.sleep(.7)
        _, second = self.capture_screen_only("06-cassette-playing-b")
        difference = ImageChops.difference(first.crop(box), second.crop(box))
        changed = sum(pixel != (0, 0, 0) for pixel in difference.getdata())
        require(changed > 0, "Cassette artwork did not move while playback was active")
        difference.save(self.output / "06-playing-artwork-difference.png")
        self.media("06-playing")
        self.check("reels_animate_during_playback", changedArtworkPixels=changed)

        self.set_playing(False)
        require(self.last_tree is not None and self.title(self.last_tree) == first_title,
                "Song ended or changed during animation observation")
        time.sleep(.6)
        _, first = self.capture("07-cassette-paused-a")
        time.sleep(.7)
        _, second = self.capture("08-cassette-paused-b")
        difference = ImageChops.difference(first.crop(box), second.crop(box))
        require(difference.getbbox() is None, "Cassette artwork changed while playback was paused")
        self.check("reels_stop_when_paused", changedArtworkPixels=0)

        original_title = self.title(self.dump())
        self.click("下一首")
        tree, next_title = self.wait(lambda tree: (title if (title := self.title(tree))
                                    not in (None, original_title) else None), "next song title")
        self.capture("09-next-song")
        self.click("上一首")
        tree, previous_title = self.wait(lambda tree: (title if (title := self.title(tree))
                                        not in (None, next_title) else None), "previous song title")
        self.capture("10-previous-song")
        self.set_playing(False)
        self.check("next_and_previous_update_song", originalTitle=original_title,
                   nextTitle=next_title, previousTitle=previous_title,
                   returnedToOriginalTitle=previous_title == original_title)

        tree, before_lyrics = self.capture("10b-paused-before-fullscreen")
        before_lyrics_box = bounds(self.node(tree, CASSETTE))
        self.click(CASSETTE)
        tree, _ = self.wait(lambda tree: self.node(tree, "返回磁带"), "fullscreen lyrics return button")
        require(self.node(tree, CASSETTE) is None, "Cassette artwork remains accessible over fullscreen lyrics")
        require(not self.navigation_visible(tree), "Bottom navigation remains visible in fullscreen lyrics")
        self.capture("11-fullscreen-lyrics")
        self.click("返回磁带")
        tree, _ = self.wait(lambda tree: self.node(tree, CASSETTE), "cassette after returning from lyrics")
        require(self.title(tree) == previous_title, "Returning from lyrics changed the selected song")
        tree, returned = self.capture("12-returned-to-cassette")
        returned_box = bounds(self.node(tree, CASSETTE))
        require(returned_box == before_lyrics_box, "Returning from lyrics changed cassette layout bounds")
        lyric_return_diff = ImageChops.difference(before_lyrics.crop(before_lyrics_box), returned.crop(returned_box))
        lyric_return_diff.save(self.output / "12-lyrics-return-artwork-difference.png")
        require(lyric_return_diff.getbbox() is None, "Returning from lyrics changed the paused cassette artwork/reel angle")
        self.check("fullscreen_lyrics_and_return_keep_song_and_reel_angle", changedArtworkPixels=0)

        for label, name in (("音乐库", "13-library-cassette"), ("歌单", "14-playlists-cassette"),
                            ("来源", "15-sources-cassette")):
            self.navigate(label)
            tree, _ = self.capture(name)
            require(self.navigation_visible(tree), f"Incomplete navigation on {label}")
        self.check("library_playlists_and_sources_navigation")
        self.navigate("音乐库")
        _, counts = self.wait(self.library_counts, "final library and source counts")
        self.report["libraryAfter"] = counts
        require(counts == self.report["libraryBefore"], "Library/source counts changed during UI verification")
        self.check("library_and_source_counts_preserved", **counts)

        self.navigate("播放")
        self.set_playing(False)
        self.command("shell", "am", "force-stop", PACKAGE)
        self.command("shell", "am", "start", "-W", "-n", ACTIVITY)
        self.wait(lambda tree: self.node(tree, CASSETTE), "saved cassette theme and player page after restart")
        self.set_playing(False)
        tree, _ = self.capture("16-restarted-cassette-final-paused")
        require(self.title(tree) == previous_title, "Restart did not restore the selected song")
        self.media("16-final-paused")
        self.check("theme_player_page_and_song_survive_process_restart")
        self.report["finalTheme"] = "CASSETTE"
        self.report["finalPage"] = "player"
        self.report["finalPlaying"] = False
        self.report["passed"] = True

    def save_report(self) -> None:
        self.report["finishedUtc"] = datetime.now(timezone.utc).isoformat()
        (self.output / "cassette-verification.json").write_text(
            json.dumps(self.report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="127.0.0.1:5561")
    parser.add_argument("--output-directory", default="artifacts/music/1.1.13/target-5561")
    parser.add_argument("--adb", help="Optional absolute path to adb")
    args = parser.parse_args()
    probe = CassetteProbe(find_adb(args.adb), args.serial, (ROOT / args.output_directory).resolve())
    try:
        probe.run()
    except Exception as error:
        probe.report["error"] = f"{type(error).__name__}: {error}"
        try:
            if probe.last_tree is not None:
                probe.capture_screen_only("failure")
            else:
                probe.capture("failure")
        except Exception as capture_error:
            probe.report["failureCaptureError"] = f"{type(capture_error).__name__}: {capture_error}"
        raise
    finally:
        probe.save_report()
        print(json.dumps({"passed": probe.report["passed"], "report": str(probe.output / "cassette-verification.json")},
                         ensure_ascii=True), flush=True)


if __name__ == "__main__":
    main()
