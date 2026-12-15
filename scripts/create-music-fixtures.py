"""Create original, quiet audio fixtures with real tags and local lyrics for device QA."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import shutil
import subprocess

from PIL import Image
from mutagen.id3 import ID3, USLT, SYLT, Encoding
from mutagen.flac import FLAC
from mutagen.mp4 import MP4
from mutagen.oggvorbis import OggVorbis

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "music/src/androidTest/assets/music-fixtures"
LYRICS = """[ti:晚风]
[ar:林屿]
[offset:200]
[00:00.00]晚风穿过安静的街道
[00:04.00][00:22.00]把今天轻轻唱给你听
[00:08.000]让心事慢慢落在云里
[00:12.00]灯火沿着远方慢慢亮起
[00:18.00]我们把一路的风景收进歌里
[00:26.00]晚风穿过安静的街道
[00:32.00]把今天轻轻唱给你听
[00:36.00]让心事慢慢落在云里
"""


def main() -> None:
    OUTPUT.mkdir(parents=True, exist_ok=True)
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg is required to generate original test audio")
    source = ROOT / "design-references/local-music-player/raw/01-minimal-dark-02-library.png"
    cover_path = OUTPUT / "cover.png"
    if source.is_file():
        with Image.open(source) as image:
            # Extract only the fictional album illustration, excluding all generated UI text.
            cover = image.crop((62, 527, 171, 635)).resize((512, 512), Image.Resampling.LANCZOS)
            cover.save(cover_path)
    elif not cover_path.is_file():
        raise RuntimeError("Test cover.png is missing; restore it from the source package")
    songs = [
        ("晚风", "林屿", "城市夜航", "mp3", "libmp3lame", 392, True),
        ("微光", "林屿", "城市夜航", "flac", "flac", 440, True),
        ("沿途", "许禾", "远行", "m4a", "aac", 330, True),
        ("雨后", "许禾", "远行", "ogg", "libvorbis", 294, False),
        ("慢慢", "陈暮", "日常", "wav", "pcm_s16le", 262, False),
        ("夜航", "林屿", "城市夜航", "aac", "aac", 349, False),
    ]
    records = []
    for title, artist, album, extension, codec, frequency, has_cover in songs:
        destination = OUTPUT / f"{title}.{extension}"
        command = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                   f"sine=frequency={frequency}:sample_rate=44100:duration=40"]
        if has_cover:
            command += ["-i", str(OUTPUT / "cover.png"), "-map", "0:a", "-map", "1:v", "-c:v", "png", "-disposition:v", "attached_pic"]
        command += ["-af", "volume=0.06", "-c:a", codec, "-metadata", f"title={title}",
                    "-metadata", f"artist={artist}", "-metadata", f"album={album}"]
        if extension == "mp3":
            command += ["-id3v2_version", "3", "-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)"]
        if extension in ("m4a", "aac"):
            command += ["-b:a", "96k"]
        command += [str(destination)]
        subprocess.run(command, check=True)
        if extension == "mp3":
            tags = ID3(destination)
            tags.add(USLT(encoding=Encoding.UTF8, lang="zho", desc="", text="这是内嵌歌词，外置LRC优先显示\n" + LYRICS))
            tags.add(SYLT(encoding=Encoding.UTF8, lang="zho", format=2, type=1, desc="同步歌词", text=[("晚风穿过安静的街道", 0), ("把今天轻轻唱给你听", 4000)]))
            tags.save(destination, v2_version=3)
        elif extension == "flac":
            tags = FLAC(destination)
            tags["LYRICS"] = [LYRICS]
            tags.save()
        elif extension == "m4a":
            tags = MP4(destination)
            tags["\xa9lyr"] = ["沿途的风轻轻吹过\n我们沿着晨光出发\n把远方唱进心里"]
            tags.save()
        elif extension == "ogg":
            tags = OggVorbis(destination)
            tags["UNSYNCEDLYRICS"] = [LYRICS.replace("晚风", "雨后")]
            tags.save()
        records.append({"file": destination.name, "title": title, "artist": artist, "album": album,
                        "duration_seconds": 40, "original_test_tone_hz": frequency,
                        "sha256": hashlib.sha256(destination.read_bytes()).hexdigest()})
        print(f"Created tagged audio: {destination.name}", flush=True)
    (OUTPUT / "晚风.lrc").write_text(LYRICS, encoding="utf-8-sig")
    (OUTPUT / "慢慢.lrc").write_bytes(LYRICS.replace("晚风", "慢慢").encode("gb18030"))
    (OUTPUT / "微光-utf16.lrc").write_bytes(LYRICS.replace("晚风", "微光").encode("utf-16"))
    (OUTPUT / "broken.mp3").write_bytes(b"This is deliberately not valid audio.\x00\xff\x00")
    (OUTPUT / "fixtures.json").write_text(json.dumps({"purpose": "Original test-only audio; never packaged in production APK", "songs": records}, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
