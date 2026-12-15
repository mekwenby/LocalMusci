"""Package a music update in its own version directory, preserving prior deliveries."""
from __future__ import annotations

import argparse
import hashlib
import html
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

from PIL import Image, ImageDraw, ImageFont, ImageOps


ROOT = Path(__file__).resolve().parents[1]
STYLES = [
    ("01-minimal-dark", "极简深色"),
    ("02-retro-vinyl", "复古黑胶"),
    ("03-aurora-glass", "极光磨砂"),
    ("04-warm-light", "暖色浅色"),
    ("05-apple-music", "Apple Music 风格"),
    ("06-cassette", "卡带随身听"),
]
PAGES = [("01-artwork-record", "整面封面唱片"), ("02-fullscreen-lyrics", "全屏滚动歌词")]


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read_json(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8-sig"))


def generated_file(archive: zipfile.ZipFile, name: str, contents: str) -> None:
    entry = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
    entry.compress_type = zipfile.ZIP_DEFLATED
    archive.writestr(entry, contents)


def source_archive(delivery: Path, version: str) -> Path:
    source = delivery / f"LocalMusic-{version}-source.zip"
    with zipfile.ZipFile(source, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for name in ("build.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", ".gitignore", "LICENSE", "NOTICE"):
            archive.write(ROOT / name, name)
        generated_file(archive, "settings.gradle.kts", 'pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\ndependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }\nrootProject.name = "LocalMusic"\ninclude(":music")\n')
        generated_file(archive, "README.md", (ROOT / "README.md").read_text(encoding="utf-8").replace("(research/", "(music/research/"))
        generated_file(archive, "FLYME-AUTO.md", (ROOT / "music/FLYME-AUTO.md").read_text(encoding="utf-8").replace("(research/", "(music/research/"))
        for directory in (ROOT / "music", ROOT / "gradle"):
            for path in sorted(directory.rglob("*")):
                if path.is_file() and not any(part in {"build", ".gradle", ".cache", "__pycache__", "output", "tmp"} for part in path.relative_to(directory).parts):
                    archive.write(path, path.relative_to(ROOT).as_posix())
        for name in ("build-music-release.ps1", "verify-music-device.ps1", "verify-music-restore.py", "verify-music-release-smoke.py", "verify-music-local-picker.py", "verify-music-cassette.py", "start-music-emulator.ps1", "create-music-fixtures.py", "package-music-delivery.py", "package-music-update.py", "install-music-update.py"):
            archive.write(ROOT / "scripts" / name, f"scripts/{name}")
    with zipfile.ZipFile(source) as archive:
        if archive.testzip() is not None or any(name.startswith((".signing/", ".cache/")) or name == "local.properties" for name in archive.namelist()):
            raise ValueError("Source ZIP integrity or exclusions failed")
    (delivery / (source.name + ".sha256")).write_text(sha(source) + "  " + source.name + "\n", encoding="ascii")
    return source


def font(size: int, bold: bool = False):
    directory = Path(os.environ.get("CARCLOCK_FONT_DIR", "C:/Windows/Fonts"))
    return ImageFont.truetype(str(directory / ("msyhbd.ttc" if bold else "msyh.ttc")), size)


def comparison_board(delivery: Path, items: list[dict], version: str, styles: list[tuple[str, str]]) -> None:
    tile_width, tile_height = 360, 480
    margin, gap, header, caption = 32, 24, 130, 58
    board = Image.new("RGB", (margin * 2 + tile_width * len(styles) + gap * (len(styles) - 1), header + (tile_height + caption + gap) * len(PAGES)), "#101725")
    draw = ImageDraw.Draw(board)
    draw.text((margin, 22), f"本地音乐 {version} · 专辑封面与全屏歌词", font=font(38, True), fill="#F3F6FC")
    draw.text((margin, 78), f"{len(styles)} 套主题实际运行截图 · 1440 × 1920", font=font(22), fill="#AABBD0")
    for column, (sid, style_name) in enumerate(styles):
        for row, (pid, _) in enumerate(PAGES):
            item = next(value for value in items if value["style_id"] == sid and value["page_id"] == pid)
            x = margin + column * (tile_width + gap)
            y = header + row * (tile_height + caption + gap)
            with Image.open(delivery / item["file"]) as image:
                preview = ImageOps.contain(image.convert("RGB"), (tile_width, tile_height), Image.Resampling.LANCZOS)
                board.paste(preview, (x + (tile_width - preview.width) // 2, y))
            draw.text((x + 4, y + tile_height + 12), f'{style_name} · {item["page_name"]}', font=font(20, True), fill="#E7EFF9")
    board.save(delivery / "00-lyrics-update.png")


def gallery(delivery: Path, items: list[dict], version: str, styles: list[tuple[str, str]]) -> None:
    sections = []
    for sid, style_name in styles:
        cards = []
        for index, item in enumerate(items):
            if item["style_id"] == sid:
                cards.append(f'<button class="card" data-index="{index}"><img src="{item["file"]}" alt="{html.escape(style_name + " · " + item["page_name"])}" loading="lazy"><span>{html.escape(item["page_name"])}</span></button>')
        sections.append(f'<section><h2>{style_name}</h2><div class="grid">{"".join(cards)}</div></section>')
    document = '''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>本地音乐 __VERSION__ · 专辑封面与全屏歌词</title><style>
*{box-sizing:border-box}body{margin:0;background:#101725;color:#edf3fa;font:16px/1.7 system-ui,"Microsoft YaHei",sans-serif}main{max-width:1200px;margin:auto;padding:40px 28px}h1{font-size:34px;margin:0 0 12px}h2{font-size:25px;margin:38px 0 14px}p{color:#a9bad0}a{color:#6bd8bf;margin-right:18px}.grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:24px}.card{padding:0;border:1px solid #364256;border-radius:16px;overflow:hidden;background:#192435;color:#eef4fa;cursor:pointer;font:inherit;text-align:left}.card img{display:block;width:100%;max-height:680px;aspect-ratio:3/4;object-fit:contain}.card span{display:block;padding:14px}dialog{max-width:96vw;max-height:95vh;border:1px solid #455168;border-radius:14px;background:#121d2d;color:white;padding:18px}dialog::backdrop{background:#03080de8}.tools{display:flex;align-items:center;gap:16px;flex-wrap:wrap;margin-bottom:14px}.control{border:1px solid #415269;border-radius:9px;background:#243145;color:#fff;padding:9px 16px;font:inherit;cursor:pointer}#large{display:block;max-height:77vh;max-width:89vw;width:auto;margin:auto}@media(max-width:650px){main{padding:24px 16px}h1{font-size:27px}.grid{gap:12px}.tools{font-size:13px;gap:8px}}
</style><main><h1>本地音乐 __VERSION__ · 专辑封面与全屏歌词</h1><p>Apple Music 风格展示静态方形专辑封面，其余主题展示旋转唱片。点击封面或唱片进入全屏歌词，当前句随播放进度滚动高亮。</p><nav><a href="LocalMusic-__VERSION__-release.apk" download>下载正式 APK</a><a href="LocalMusic-__VERSION__-source.zip" download>下载源码</a><a href="00-lyrics-update.png">__THEMES__ 主题对比 · __SCREENSHOTS__ 张截图</a><a href="TEST-REPORT.md">测试记录</a></nav>__SECTIONS__<p>以上为 App 实际运行截图，使用原创测试音频。真实银河 L6 车机与物理 U 盘仍需实机验证。</p></main><dialog id="viewer"><div class="tools"><strong id="caption"></strong><a id="original" target="_blank">原图</a><button class="control" id="prev">上一张</button><button class="control" id="next">下一张</button><button class="control" id="close">关闭</button></div><img id="large"><p>← → 切换 · Esc 关闭</p></dialog><script>
const images=__IMAGES__,viewer=document.getElementById('viewer'),large=document.getElementById('large'),caption=document.getElementById('caption'),original=document.getElementById('original');let current=0;
function render(){const item=images[current];large.src=item.file;large.alt=item.style_name+' · '+item.page_name;caption.textContent=large.alt+'  '+(current+1)+' / '+images.length;original.href=item.file;}
function move(step){current=(current+step+images.length)%images.length;render();}
document.querySelectorAll('[data-index]').forEach(button=>button.addEventListener('click',()=>{current=Number(button.dataset.index);render();viewer.showModal()}));document.getElementById('prev').onclick=()=>move(-1);document.getElementById('next').onclick=()=>move(1);document.getElementById('close').onclick=()=>viewer.close();document.addEventListener('keydown',event=>{if(!viewer.open)return;if(event.key==='ArrowLeft'){event.preventDefault();move(-1)}else if(event.key==='ArrowRight'){event.preventDefault();move(1)}});
</script></html>'''
    artwork_description = "Apple Music 风格展示静态方形专辑封面，极简深色、复古黑胶、极光磨砂和暖色浅色展示旋转唱片。"
    if any(sid == "06-cassette" for sid, _ in styles):
        artwork_description += "卡带随身听展示带专辑贴纸和歌名标签的复古磁带。"
    artwork_description += "点击封面、唱片或磁带进入全屏歌词，当前句随播放进度滚动高亮。"
    document = document.replace("Apple Music 风格展示静态方形专辑封面，其余主题展示旋转唱片。点击封面或唱片进入全屏歌词，当前句随播放进度滚动高亮。", artwork_description)
    document = document.replace("__VERSION__", version).replace("__THEMES__", str(len(styles))).replace("__SCREENSHOTS__", str(len(items))).replace("__SECTIONS__", "".join(sections)).replace("__IMAGES__", json.dumps(items, ensure_ascii=False).replace("</", "<\\/"))
    (delivery / "gallery.html").write_text(document, encoding="utf-8")


def lyrics_settings_gallery(delivery: Path, version: str, styles: list[tuple[str, str]]) -> list[dict]:
    pages = [("01-player-settings", "歌词字号与时间设置"), ("02-adjusted-fullscreen", "调节后全屏歌词")]
    expected = {f"{sid}-{pid}": (sid, name, pid, label) for sid, name in styles for pid, label in pages}
    items = []
    for path in sorted((delivery / "lyrics-settings").glob("*.png")):
        sid, name, pid, label = expected.get(path.stem, ("extra", "补充验证", path.stem, path.stem))
        if sid == "extra" and path.name.startswith("06-"):
            label = "Apple Music 静态歌词居中"
        elif sid == "extra" and path.name.startswith(("07-", "08-")):
            label = "160% 字号边界验证 · " + path.stem
        with Image.open(path) as image:
            image.load()
            if image.format != "PNG":
                raise ValueError(f"Expected PNG lyrics settings screenshot: {path.name}")
            width, height = image.size
        items.append({"style_id": sid, "style_name": name, "page_id": pid, "page_name": label,
                      "file": path.relative_to(delivery).as_posix(), "width": width, "height": height, "sha256": sha(path)})
    if not items:
        return []
    tile_width, tile_height, margin, gap, header, caption = 360, 480, 32, 24, 128, 65
    board = Image.new("RGB", (margin * 2 + (tile_width + gap) * len(styles) - gap,
                              header + (tile_height + caption + gap) * len(pages)), "#101725")
    draw = ImageDraw.Draw(board)
    draw.text((margin, 22), f"本地音乐 {version} · 歌词字号与时间调节", font=font(38, True), fill="#F3F6FC")
    draw.text((margin, 78), "字号 70%–160% · 歌曲独立保存时间偏移 ±30 秒 · Apple Music 歌词居中", font=font(22), fill="#AABBD0")
    for column, (sid, style_name) in enumerate(styles):
        for row, (pid, label) in enumerate(pages):
            x, y = margin + column * (tile_width + gap), header + row * (tile_height + caption + gap)
            item = next((value for value in items if value["style_id"] == sid and value["page_id"] == pid), None)
            if item:
                with Image.open(delivery / item["file"]) as image:
                    preview = ImageOps.contain(image.convert("RGB"), (tile_width, tile_height), Image.Resampling.LANCZOS)
                    board.paste(preview, (x + (tile_width - preview.width) // 2, y))
            else:
                draw.text((x + 16, y + 220), "暂无截图", font=font(24), fill="#AABBD0")
            draw.text((x + 4, y + tile_height + 7), style_name, font=font(20, True), fill="#E7EFF9")
            draw.text((x + 4, y + tile_height + 35), label, font=font(18), fill="#AABBD0")
    board.save(delivery / "00-lyrics-settings.png")
    sections = []
    for sid, name in [*styles, ("extra", "补充验证")]:
        cards = []
        for item in items:
            if item["style_id"] == sid:
                path, label = html.escape(item["file"], quote=True), html.escape(item["page_name"])
                cards.append(f'<a class="card" href="{path}" target="_blank"><img src="{path}" alt="{label}" loading="lazy"><span>{label}</span></a>')
        if cards:
            sections.append(f'<section><h2>{html.escape(name)}</h2><div class="grid">{"".join(cards)}</div></section>')
    document = '''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>本地音乐 __VERSION__ · 歌词设置</title><style>
*{box-sizing:border-box}body{margin:0;background:#101725;color:#edf3fa;font:16px/1.7 system-ui,"Microsoft YaHei",sans-serif}main{max-width:1200px;margin:auto;padding:36px 24px}h1{font-size:32px}h2{margin:32px 0 14px}p{color:#a9bad0}nav{display:flex;flex-wrap:wrap;gap:10px 22px}a{color:#6bd8bf}.grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:22px}.card{border:1px solid #364256;border-radius:14px;overflow:hidden;background:#192435;color:#eef4fa;text-decoration:none}.card img{display:block;width:100%;max-height:680px;aspect-ratio:3/4;object-fit:contain}.card span{display:block;padding:14px;overflow-wrap:anywhere}@media(max-width:650px){main{padding:24px 14px}h1{font-size:26px}.grid{gap:12px}}
</style><main><h1>本地音乐 __VERSION__ · 歌词字号与时间调节</h1><p>所有主题支持 70%–160% 歌词字号，预览与全屏同步生效。歌词可按 0.5 秒提前或延后，范围 ±30 秒，并按歌曲保存。Apple Music 同步及静态歌词均水平居中。点击截图查看原图。</p><nav><a href="00-lyrics-settings.png">五套主题设置对比</a><a href="gallery.html">封面与歌词截图</a><a href="LocalMusic-__VERSION__-release.apk" download>正式 APK</a><a href="TEST-REPORT.md">测试记录</a></nav>__SECTIONS__</main></html>'''
    document = document.replace("五套主题设置对比", f"{len(styles)} 套主题设置对比")
    (delivery / "lyrics-settings.html").write_text(document.replace("__VERSION__", html.escape(version)).replace("__SECTIONS__", "".join(sections)), encoding="utf-8")
    return items


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-directory", default="artifacts/music/1.1.13", help="Version directory, absolute or relative to repository root")
    parser.add_argument("--screenshot-directory", default="lyrics-update", help="Capture subdirectory relative to update directory")
    parser.add_argument("--source-only", action="store_true", help="Create source archive before separate build verification")
    args = parser.parse_args()
    delivery = Path(args.output_directory)
    if not delivery.is_absolute():
        delivery = ROOT / delivery
    delivery = delivery.resolve()
    if delivery == (ROOT / "artifacts/music").resolve():
        raise ValueError("Updates require their own version directory; prior delivery must remain unchanged")
    release = read_json(delivery / "release-delivery.json")
    theme_count = int(release["themes"])
    styles = STYLES[:theme_count]
    if not styles or len(styles) != theme_count:
        raise ValueError("Unsupported release theme count")
    version = str(release["versionName"])
    if not re.fullmatch(r"[A-Za-z0-9._-]+", version):
        raise ValueError("Unexpected release version")
    apk = delivery / release["file"]
    if apk.parent != delivery or sha(apk).upper() != release["sha256"].upper():
        raise ValueError("APK does not match verified release record")
    if not release.get("signatureVerified") or not release.get("alignmentVerified") or release.get("debuggable"):
        raise ValueError("Expected a verified signed production release")
    source = source_archive(delivery, version)
    if args.source_only:
        print(json.dumps({"source": str(source), "sha256": sha(source)}, ensure_ascii=False), flush=True)
        return
    if not (delivery / "TEST-REPORT.md").is_file():
        raise ValueError("Write the update test report before final packaging")
    items = []
    for sid, style_name in styles:
        for pid, page_name in PAGES:
            path = (delivery / args.screenshot_directory / f"{sid}-{pid}.png").resolve()
            if delivery not in path.parents:
                raise ValueError("Screenshots must be inside the update directory")
            with Image.open(path) as image:
                image.load()
                if image.size != (1440, 1920) or image.format != "PNG":
                    raise ValueError(f"Unexpected screenshot dimensions/format: {path.name}")
            label = page_name
            if pid == "01-artwork-record":
                if sid == "05-apple-music":
                    label = "方形专辑封面"
                elif sid == "06-cassette":
                    label = "卡带随身听"
            items.append({"style_id": sid, "style_name": style_name, "page_id": pid, "page_name": label, "file": path.relative_to(delivery).as_posix(), "width": 1440, "height": 1920, "sha256": sha(path)})
    if len({item["sha256"] for item in items}) != len(styles) * len(PAGES):
        raise ValueError("Runtime screenshots must be distinct")
    reports = []
    for path in sorted(delivery.glob("device-tests-*.txt")):
        text = path.read_text(encoding="utf-8-sig")
        match = re.search(r"OK \((\d+) tests?\)", text)
        if not match or re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed", text):
            raise ValueError(f"Device report is not passing: {path.name}")
        reports.append({"file": path.name, "tests": int(match.group(1)), "passed": True})
    (delivery / "unit-tests").mkdir(exist_ok=True)
    unit_tests = 0
    for path in sorted((ROOT / "music/build/test-results/testReleaseUnitTest").glob("TEST-*.xml")):
        suite = ET.fromstring(path.read_text(encoding="utf-8"))
        if int(suite.get("failures", "0")) + int(suite.get("errors", "0")):
            raise ValueError(f"Unit tests failed: {path.name}")
        unit_tests += int(suite.get("tests", "0"))
        (delivery / "unit-tests" / path.name).write_bytes(path.read_bytes())
    if unit_tests == 0 or unit_tests != release["unitTests"]:
        raise ValueError("Release unit test evidence is missing or inconsistent")
    for variant in ("debug", "release"):
        path = ROOT / "music/build/reports" / f"lint-results-{variant}.txt"
        if path.is_file():
            (delivery / f"lint-{variant}.txt").write_bytes(path.read_bytes())
    additional_checks = {}
    for name in ("source-build-check.json", "release-smoke-api36.json", "update-upgrade-api36.json", "install-127.0.0.1-5561.json", "local-picker-fallback.json"):
        path = delivery / name
        if path.is_file():
            check = read_json(path)
            if check.get("passed") is not True:
                raise ValueError(f"Additional verification is not passing: {name}")
            if name == "source-build-check.json" and check.get("sourceSha256", "").lower() != sha(source):
                raise ValueError("Source changed after independent build verification")
            if "apkSha256" in check and check["apkSha256"].upper() != release["sha256"].upper():
                raise ValueError(f"APK changed after verification: {name}")
            additional_checks[name] = check
    comparison_board(delivery, items, version, styles)
    gallery(delivery, items, version, styles)
    lyrics_settings_items = lyrics_settings_gallery(delivery, version, styles)
    (delivery / "README.md").write_text((ROOT / "README.md").read_text(encoding="utf-8"), encoding="utf-8")
    (delivery / "FLYME-AUTO.md").write_text((ROOT / "music/FLYME-AUTO.md").read_text(encoding="utf-8"), encoding="utf-8")
    changes = ["依据用户提供的车机网易云 APK 媒体协议增加亿咖通 EAS／OpenAPI 媒体注册", "车机播放控制回调连接唯一播放器，发送封面信息和毫秒进度", "设置中增加可复制的车机媒体诊断，保留服务拒绝与实车验证边界", "保持独立包名签名及暂停恢复，验证后台全局媒体按键与U盘门控"] if version == "1.1.1" else ["无系统目录选择器时自动使用内置浏览器，支持本机/U盘、手动路径与系统存储授权", "直接文件来源递归扫描、重叠目录去重、歌词与封面、断开和权限失效保留", "全屏歌词顶部封面及整面封面唱片", "系统媒体封面、媒体按键与后台播放接入"]
    if version == "1.1.2":
        changes = ["仪表诊断增强，当前尚无已确认的仪表显示修复", "独立展示原生EAS显示注册、扩展控制与区域注册响应", "实际媒体Binder查询计数与外部封面文件打开诊断", "保留1.1.1已通过用户实车验证的方向盘控制链路"]
    if version == "1.1.3":
        changes = ["修复播放中被车机重新选择时未重新申请焦点、重发来源和歌曲信息", "保留经清理的服务错误说明，正确处理200/200空载荷与服务级错误", "增加只读媒体焦点查询，查询不可用不影响播放控制", "附网易云APK补充逆向证据，实体仪表显示仍待实车验证"]
    if version == "1.1.4":
        changes = ["按用户要求统一使用网易云样本的车机媒体来源6，声明列表为[6]", "本地和U盘歌曲统一上报来源6，车机选择来源6连接现有播放器", "继续检查实际文件可用性，USB断开暂停、重连等待主动播放", "来源类型兼容性验证版本，实体仪表显示仍待实车确认"]
    if version == "1.1.6":
        changes = ["新增 Apple Music 风格主题，提供白色音乐库与玫红强调色", "随专辑封面配色的渐变播放页、静态方形封面与全屏歌词", "五套主题即时切换，保留歌曲、队列、播放状态与进度", "覆盖收藏、触摸进度拖动、歌词跳转及界面重建的定点设备测试"]
    if version == "1.1.7":
        changes = ["对齐播放控制并缩小收藏图标，保留清晰的主播放操作", "统一歌单卡片高度、提高封面高度并放大迷你播放器时间", "提高暖色主题按钮、辅助文字及歌词对比度", "播放队列按内容显示高度，验证原四主题对齐、卡片与短队列布局"]
    if version == "1.1.8":
        changes = ["Apple Music 全屏同步及静态歌词改为水平居中", "所有主题新增歌词字号调节，范围70%–160%，同时应用预览和全屏", "新增歌词提前/延后调节，步长0.5秒、范围±30秒，时间偏移按歌曲保存", "全局字号持久保存，歌词跳转正确反向应用时间偏移，静态及加载状态停用时间调节"]
    if version == "1.1.9":
        changes = ["修复低 DPI 车机上歌单编辑、歌曲操作和歌单选择列表字号偏小", "统一主题选择及播放队列等弹窗的关闭、取消、确认与完成按钮字号", "弹窗菜单按应用宽度缩放，增加菜单行高、按钮字号与触控尺寸", "保留原生多选勾选、重命名输入校验与播放状态，五主题统一适配"]
    if version == "1.1.10":
        changes = ["移除普通播放页及主题选择页的歌词设置入口，保留全屏Aa调节", "播放页加入歌单改为歌单加号图标，保留辅助功能名称", "加入歌单弹窗显示封面、名称及歌曲数量，空歌单使用占位封面", "保留新建歌单与原生选择回调，验证五主题、封面滚动复用和歌词设置保存"]
    if version == "1.1.11":
        changes = ["音乐库歌曲列表新增名称、加入时间、播放次数排序及升降序切换", "排序设置持久保存并用于搜索与分组歌曲，保持已有播放队列", "数据库无损升级，保存首次入库时间与实际播放次数，重扫不重置", "暂停续播、进度跳转和焦点恢复不重复计数，自动切歌和循环正确累计"]
    if version == "1.1.12":
        changes = ["播放页移除点击唱片提示及全部主题的循环模式文字，保留模式图标切换", "歌手与专辑改为独立可点击区域，跳转到音乐库对应歌手／专辑分组", "Apple Music 主题封面缩为 80%，歌名与歌手／专辑居中，移除底部歌词按钮", "底部加入歌单按钮与播放控制恢复间距，歌手／专辑点击区域高度 45dp"]
    if version == "1.1.13":
        changes = ["新增第六套卡带随身听主题，使用奶油白、橘红与机械播放按键", "磁带标签显示当前歌名及真实专辑封面贴纸，卷轴播放时转动、暂停保持角度", "全局六套主题即时切换并保存选择，延续音乐库、歌单、来源与全屏歌词交互", "保留现有队列、收藏、歌词及播放控制"]
    record = {"app": "本地音乐", "release": release, "changes": changes, "source": {"file": source.name, "sha256": sha(source), "bytes": source.stat().st_size}, "deviceReports": reports, "additionalChecks": additional_checks, "screenshots": items, "lyricsSettingsScreenshots": lyrics_settings_items, "physicalVehicleUsb": {"verified": False, "reason": "No Galaxy L6 vehicle or physical USB verification for this update"}, "flymeAutoInstrumentCluster": {"verified": False, "reason": "OEM Binder protocol and Android playback tests do not establish physical Flyme Auto instrument routing/rendering"}}
    (delivery / "app-delivery.json").write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")
    bundle = delivery / f"LocalMusic-{version}-delivery.zip"
    with zipfile.ZipFile(bundle, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for path in sorted(delivery.rglob("*")):
            if path.is_file() and path != bundle and path.suffix != ".tmp" and not path.name.startswith("failure-"):
                archive.write(path, path.relative_to(delivery).as_posix())
    with zipfile.ZipFile(bundle) as archive:
        if archive.testzip() is not None:
            raise ValueError("Delivery ZIP integrity failed")
    print(json.dumps({"apk": str(apk), "source": str(source), "bundle": str(bundle), "screenshots": len(items), "unitTests": unit_tests, "deviceReports": reports}, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
