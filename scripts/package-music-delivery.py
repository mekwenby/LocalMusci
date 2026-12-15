"""Package the signed app, portable source and verified actual-device screenshots."""
from __future__ import annotations

import hashlib
import html
import json
import os
from pathlib import Path
import re
import zipfile

from PIL import Image, ImageDraw, ImageFont, ImageOps

ROOT = Path(__file__).resolve().parents[1]
DELIVERY = ROOT / "artifacts/music"
STYLES = [("01-minimal-dark", "极简深色"), ("02-retro-vinyl", "复古黑胶"), ("03-aurora-glass", "极光磨砂"), ("04-warm-light", "暖色浅色"), ("05-apple-music", "Apple Music 风格")]
PAGES = [("01-player", "播放页"), ("02-library", "音乐库与搜索"), ("03-playlists", "歌单页"), ("04-sources", "来源管理")]


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def generated_file(archive: zipfile.ZipFile, name: str, contents: str) -> None:
    # Stable metadata keeps the validated source archive identical when delivery boards are repacked.
    entry = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
    entry.compress_type = zipfile.ZIP_DEFLATED
    archive.writestr(entry, contents)


def font(size: int, bold: bool = False):
    directory = Path(os.environ.get("CARCLOCK_FONT_DIR", "C:/Windows/Fonts"))
    return ImageFont.truetype(str(directory / ("msyhbd.ttc" if bold else "msyh.ttc")), size)


def board(path: Path, title: str, rows: list[list[tuple[Path, str]]], tile_width: int = 360) -> None:
    tile_height = tile_width * 4 // 3
    margin, gap, header, caption = 32, 28, 124, 62
    width = margin * 2 + len(rows[0]) * tile_width + (len(rows[0]) - 1) * gap
    height = header + margin + len(rows) * (tile_height + caption + gap)
    result = Image.new("RGB", (width, height), "#101725")
    draw = ImageDraw.Draw(result)
    draw.text((margin, 22), title, font=font(40, True), fill="#F4F6FA")
    draw.text((margin, 77), "实际运行截图 · 测试音源", font=font(22), fill="#A4B2C9")
    for row_index, row in enumerate(rows):
        for column, (image_path, label) in enumerate(row):
            x, y = margin + column * (tile_width + gap), header + row_index * (tile_height + caption + gap)
            with Image.open(image_path) as image:
                preview = ImageOps.contain(image.convert("RGB"), (tile_width, tile_height), Image.Resampling.LANCZOS)
                result.paste(preview, (x + (tile_width - preview.width) // 2, y))
            draw.text((x + 6, y + tile_height + 12), label, font=font(25, True), fill="#E6EEF9")
    result.save(path)


def gallery(items: list[dict], version: str, styles: list[tuple[str, str]]) -> None:
    sections = []
    for sid, name in styles:
        cards = []
        for item in items:
            if item["style_id"] != sid:
                continue
            cards.append(f'<button class="card" data-index="{items.index(item)}"><img src="{item["file"]}" alt="{html.escape(name+" · "+item["page_name"])}" loading="lazy"><span>{html.escape(item["page_name"])}</span></button>')
        sections.append(f'<section><h2>{name}</h2><p><a href="{sid}-overview.png">{len(PAGES)} 页总览</a></p><div class="grid">{"".join(cards)}</div></section>')
    document = '''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>本地音乐 · 实际运行截图</title><style>
*{box-sizing:border-box}body{margin:0;background:#101725;color:#edf3fa;font:16px/1.7 system-ui,"Microsoft YaHei",sans-serif}main{max-width:1500px;margin:auto;padding:44px 30px}h1{font-size:38px;margin:0 0 12px}h2{font-size:27px;margin:42px 0 0}p{color:#a9bad0}a{color:#6bd8bf;margin-right:18px}.grid{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:22px}.card{padding:0;border:1px solid #364256;border-radius:16px;overflow:hidden;background:#192435;color:#eef4fa;cursor:pointer;font:inherit;text-align:left}.card img{display:block;width:100%;aspect-ratio:3/4;object-fit:contain}.card span{display:block;padding:14px}dialog{max-width:96vw;max-height:95vh;border:1px solid #455168;border-radius:14px;background:#121d2d;color:white;padding:18px}dialog::backdrop{background:#03080de8}.tools{display:flex;align-items:center;gap:18px;margin-bottom:14px}button.control{border:1px solid #415269;border-radius:9px;background:#243145;color:#fff;padding:9px 16px;font:inherit;cursor:pointer}#large{display:block;max-height:77vh;max-width:89vw;width:auto;margin:auto}.hint{margin-bottom:0;font-size:13px}@media(max-width:800px){.grid{grid-template-columns:repeat(2,minmax(0,1fr));gap:14px}main{padding:26px 18px}h1{font-size:29px}.tools{gap:8px;font-size:13px}}
</style><main><h1>本地音乐，__THEMES__ 套主题已实现</h1><p>独立 Android App · __SCREENSHOTS__ 张原生页面运行截图 · 每张 1440 × 1920 · 点击可放大</p><nav><a href="LocalMusic-__VERSION__-release.apk" download>下载正式 APK</a><a href="LocalMusic-__VERSION__-source.zip" download>下载源码</a><a href="00-app-themes.png">__THEMES__ 主题播放页对比</a><a href="00-app-pages.png">全部 __SCREENSHOTS__ 页</a><a href="app-delivery.json">交付与测试记录</a></nav>__SECTIONS__<p>截图使用测试 APK 的原创音频和模拟目录来源。正式 APK 首次打开为真实空音乐库，需要添加自己的音乐目录；真实车机U盘与后台策略仍需实机验证。</p></main><dialog id="viewer"><div class="tools"><strong id="caption"></strong><a id="original" target="_blank">原图</a><button class="control" id="prev">上一张</button><button class="control" id="next">下一张</button><button class="control" id="close">关闭</button></div><img id="large"><p class="hint">← → 切换 · Esc 关闭</p></dialog><script>
const images=__IMAGES__,viewer=document.getElementById('viewer'),large=document.getElementById('large'),caption=document.getElementById('caption'),original=document.getElementById('original');let current=0;
function render(){const item=images[current];large.src=item.file;large.alt=item.style_name+' · '+item.page_name;caption.textContent=large.alt+'  '+(current+1)+' / '+images.length;original.href=item.file;}
function move(step){current=(current+step+images.length)%images.length;render();}
document.querySelectorAll('[data-index]').forEach(button=>button.addEventListener('click',()=>{current=Number(button.dataset.index);render();viewer.showModal()}));document.getElementById('prev').onclick=()=>move(-1);document.getElementById('next').onclick=()=>move(1);document.getElementById('close').onclick=()=>viewer.close();document.addEventListener('keydown',event=>{if(!viewer.open)return;if(event.key==='ArrowLeft'){event.preventDefault();move(-1)}else if(event.key==='ArrowRight'){event.preventDefault();move(1)}});
</script></html>'''
    document = document.replace("__VERSION__", version).replace("__THEMES__", str(len(styles))).replace("__SCREENSHOTS__", str(len(items))).replace("__SECTIONS__", "".join(sections)).replace("__IMAGES__", json.dumps(items, ensure_ascii=False).replace("</", "<\\/"))
    (DELIVERY / "gallery.html").write_text(document, encoding="utf-8")


def main() -> None:
    release = json.loads((DELIVERY / "release-delivery.json").read_text(encoding="utf-8-sig"))
    theme_count = int(release["themes"])
    styles = STYLES[:theme_count]
    if not styles or len(styles) != theme_count:
        raise ValueError("Unsupported release theme count")
    version = release["versionName"]
    if sha(DELIVERY / release["file"]).upper() != release["sha256"].upper():
        raise ValueError("APK does not match the verified release record")
    items = []
    for sid, style_name in styles:
        for pid, page_name in PAGES:
            path = DELIVERY / "screenshots" / f"{sid}-{pid}.png"
            with Image.open(path) as image:
                image.load()
                if image.size != (1440, 1920) or image.format != "PNG":
                    raise ValueError(f"Unexpected screenshot dimensions/format: {path.name}")
            items.append({"style_id": sid, "style_name": style_name, "page_id": pid, "page_name": page_name,
                          "file": path.relative_to(DELIVERY).as_posix(), "width": 1440, "height": 1920, "sha256": sha(path)})
    if len({item["sha256"] for item in items}) != len(styles) * len(PAGES):
        raise ValueError("Runtime screenshots must be distinct")
    board(DELIVERY / "00-app-themes.png", f"本地音乐 · {len(styles)} 套主题实际播放页", [[(DELIVERY / item["file"], item["style_name"]) for item in items if item["page_id"] == "01-player"]])
    board(DELIVERY / "00-app-pages.png", f"本地音乐 · {len(items)} 个实际页面", [[(DELIVERY / next(item["file"] for item in items if item["style_id"] == sid and item["page_id"] == pid), name) for sid, name in styles] for pid, _ in PAGES])
    for sid, name in styles:
        selected = [item for item in items if item["style_id"] == sid]
        board(DELIVERY / f"{sid}-overview.png", f"{name} · 实际运行 {len(PAGES)} 页", [[(DELIVERY / item["file"], item["page_name"]) for item in selected[i:i+2]] for i in range(0, len(selected), 2)], 540)
    gallery(items, version, styles)
    source = DELIVERY / f"LocalMusic-{version}-source.zip"
    with zipfile.ZipFile(source, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for name in ("build.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", ".gitignore", "LICENSE", "NOTICE"):
            archive.write(ROOT / name, name)
        generated_file(archive, "settings.gradle.kts", 'pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\ndependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }\nrootProject.name = "LocalMusic"\ninclude(":music")\n')
        generated_file(archive, "README.md", (ROOT / "README.md").read_text(encoding="utf-8"))
        for directory in (ROOT / "music", ROOT / "gradle"):
            for path in directory.rglob("*"):
                if path.is_file() and not any(part in {"build", ".gradle", ".cache", "__pycache__"} for part in path.relative_to(directory).parts):
                    archive.write(path, path.relative_to(ROOT).as_posix())
        for name in ("build-music-release.ps1", "verify-music-device.ps1", "verify-music-restore.py", "verify-music-release-smoke.py", "start-music-emulator.ps1", "create-music-fixtures.py", "package-music-delivery.py"):
            archive.write(ROOT / "scripts" / name, f"scripts/{name}")
    with zipfile.ZipFile(source) as archive:
        if archive.testzip() is not None or any(name.startswith((".signing/", ".cache/")) or name == "local.properties" for name in archive.namelist()):
            raise ValueError("Source ZIP integrity or exclusions failed")
    reports = []
    for path in sorted(DELIVERY.glob("device-tests-*.txt")):
        text = path.read_text(encoding="utf-8-sig")
        match = re.search(r"OK \((\d+) tests?\)", text)
        if not match or "FAILURES!!!" in text or "Process crashed" in text:
            raise ValueError(f"Device report is not passing: {path.name}")
        reports.append({"file": path.name, "tests": int(match.group(1)), "passed": True})
    for variant in ("debug", "release"):
        report = ROOT / "music/build/reports" / f"lint-results-{variant}.txt"
        if report.is_file():
            (DELIVERY / f"lint-{variant}.txt").write_bytes(report.read_bytes())
    unit_directory = ROOT / "music/build/test-results/testReleaseUnitTest"
    (DELIVERY / "unit-tests").mkdir(exist_ok=True)
    for path in unit_directory.glob("TEST-*.xml"):
        (DELIVERY / "unit-tests" / path.name).write_bytes(path.read_bytes())
    (DELIVERY / "README.md").write_text((ROOT / "README.md").read_text(encoding="utf-8"), encoding="utf-8")
    extra_checks = {}
    for name in ("restore-api36.json", "release-smoke-api36.json", "source-build-check.json"):
        path = DELIVERY / name
        if path.is_file():
            check = json.loads(path.read_text(encoding="utf-8-sig"))
            if check.get("passed") is not True:
                raise ValueError(f"Additional verification is not passing: {name}")
            if name == "source-build-check.json" and check.get("sourceSha256") != sha(source):
                raise ValueError("Source changed after independent build verification")
            if name == "release-smoke-api36.json" and check.get("apkSha256", "").upper() != release["sha256"].upper():
                raise ValueError("APK changed after fresh-install verification")
            extra_checks[name] = check
    record = {"app": "本地音乐", "release": release, "source": {"file": source.name, "sha256": sha(source), "bytes": source.stat().st_size},
              "additionalChecks": extra_checks,
              "deviceReports": reports, "screenshots": items, "physicalVehicleUsb": {"verified": False, "reason": "No Galaxy L6 Android 11 vehicle or physical USB connected to this workspace"}}
    (DELIVERY / "app-delivery.json").write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")
    (DELIVERY / (source.name + ".sha256")).write_text(sha(source) + "  " + source.name + "\n", encoding="ascii")
    bundle = DELIVERY / f"LocalMusic-{version}-delivery.zip"
    candidates = [path for path in DELIVERY.rglob("*") if path.is_file() and path != bundle
                  and path.suffix != ".tmp" and path.name != "music-first.png"
                  and not path.name.startswith("failure-")]
    with zipfile.ZipFile(bundle, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for path in candidates:
            archive.write(path, path.relative_to(DELIVERY).as_posix())
    with zipfile.ZipFile(bundle) as archive:
        if archive.testzip() is not None:
            raise ValueError("Delivery ZIP integrity failed")
    print(json.dumps({"apk": release["file"], "source": source.name, "bundle": bundle.name, "screenshots": len(items), "unitTests": release["unitTests"], "deviceReports": reports}, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
