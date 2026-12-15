# 开发与构建说明

本仓库是独立音乐模块 `:music` 的开源工程（包名 `com.mek.carmusic`），使用 Kotlin、原生 Android Views、Media3 ExoPlayer/MediaSessionService 与 SQLite。界面全部由代码绘制，不使用 XML 布局或 Compose。

## 环境

- JDK 17 或 21
- Gradle Wrapper 8.10.2、Android Gradle Plugin 8.7.3、Kotlin 2.0.21
- Android SDK 35（`platforms;android-35`、`build-tools;35.0.0`）
- Windows 使用 PowerShell 7；Linux/macOS 使用 `./gradlew`

本机的 `local.properties`（`sdk.dir=...`）不进入版本控制；也可通过 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 提供 SDK 路径。

## 常用命令

```powershell
# Debug 构建、JVM 单元测试与 Lint
.\gradlew.bat :music:assembleDebug :music:testDebugUnitTest :music:lintDebug

# 单个测试类
.\gradlew.bat :music:testDebugUnitTest --tests "com.mek.carmusic.UpdateLogicTest"

# 本地正式版构建（首次会生成 .signing/，之后复用）
.\scripts\build-music-release.ps1
```

`scripts/build-music-release.ps1` 会构建 Release、运行 Release 单元测试与 Lint，并校验签名（`CN=LocalMusic Release`）、zipalign、包名、SDK 范围、预期权限，以及 APK 中不含测试/签名材料；输出位于 `artifacts/music/<version>/`（已被忽略）。

### CI 签名环境变量

GitHub Actions 不保存 `.signing/` 文件，而是在发布 workflow 中提供：

- `MUSIC_STORE_FILE`：PKCS12 keystore 文件路径
- `MUSIC_STORE_PASSWORD`、`MUSIC_KEY_ALIAS`（`local-music`）、`MUSIC_KEY_PASSWORD`
- `MUSIC_CERT_SHA256`：期望的签名证书 SHA-256（小写十六进制）
- `MUSIC_KEYSTORE_BASE64`：仅 workflow 解码 keystore 时使用

`music/build.gradle.kts` 优先使用环境变量中的签名配置，否则读取本地 `.signing/music-release.properties`。CI 脚本带 `-RequireExistingSigning`，缺少签名配置时直接失败，不会生成新密钥。更新包必须使用与既有正式版相同的签名，否则无法覆盖安装。

## 发布流程

1. 修改 `music/build.gradle.kts` 中的 `versionCode`（必须递增）和 `versionName`。
2. 更新 `README.md` 的版本说明。
3. 提交推送后创建并推送 tag：`v<versionName>`（例如 `v2.2.0`）。
4. `.github/workflows/release.yml` 校验 tag 与 `versionName` 一致，构建、测试、签名并发布 GitHub Release，资产包含 `LocalMusic-<version>-release.apk`、同名 `.sha256` 和 `release-delivery.json`。
5. 更新检查通过 `UPDATE_REPO`（`music/build.gradle.kts` 中的 `buildConfigField`，默认值必须替换为实际的 `owner/repo`，也可用 `-PupdateRepo=owner/repo` 覆盖）访问 `https://api.github.com/repos/<repo>/releases/latest`。

## 在线音乐库交付

在线音乐库使用 nginx 静态交付，`Library/` 为原始音频目录（不入库），`dist/` 为生成目录（不入库）：

```powershell
# 增量生成 dist：index.json、audio/、covers/、lyrics/ 与隐藏的 .manifest.json
node scripts/build-remote-dist.mjs [--library Library] [--out dist] [--name LocalMusic] [--force]

# 按 manifest 增量同步到远端（默认 root@g.030399.xyz:65432，密钥 ~/.ssh/LotusSSL，远端 /root/Mek/LocalMusic/dist）
node scripts/sync-remote-dist.mjs [--dry-run] [--dist dist] [--remote /root/Mek/LocalMusic/dist]
```

- 生成脚本需要 Node.js 与 FFmpeg（`ffprobe`、`ffmpeg`），ID 由相对路径 SHA-256 稳定派生；未变化的音频/封面/歌词不会重新生成，已删除的曲目会清理对应文件。
- 同步脚本通过 `tar` 流经 `ssh` 上传变化文件，先上传资源后上传 `index.json`，删除旧文件，最后更新 `.manifest.json`；`--dry-run` 只显示变更。
- 线上地址为 `https://astr.030399.xyz:9445/index.json`（nginx 使用 `astr.crt`/`astr.key`、9445 SSL 与 HTTP/2）。nginx 配置与 Bearer 令牌只存在于服务器，不提交到仓库；本地草稿在 `.cache/`（已忽略）。
- 修改 `Library/` 后重新运行生成脚本和同步脚本即可；`dist/` 生成或同步失败时不应删除服务器上已有文件。

## 设备测试

`scripts/start-music-emulator.ps1` 与 `scripts/verify-music-device.ps1` 用于专用 QA 模拟器（默认 `emulator-5584`，API 36，1440×1920）。`verify-music-device.ps1` 会构建并安装 debug 与 androidTest APK，运行 instrumentation 测试并导出截图；它会清空测试模拟器中本应用的目录、歌单和播放状态，切勿在保留真实数据的设备上运行。

测试音频、文档提供器和控制桥只存在于 androidTest APK，生产 APK 不包含这些内容。

## 项目约定

- 默认本地播放与音乐库保持离线：可选的在线音乐库仅在用户手动刷新、测试连接或播放时访问用户配置的 HTTPS 服务器；GitHub Releases 更新检查与安装包下载独立保留；不添加遥测、统计或其它网络端点。在线令牌只保存在应用私有 SharedPreferences（或服务器 nginx 配置）中，不得写入数据库、日志、诊断信息、索引地址或源码。
- 不修改、移动或删除来源目录中的音乐文件；应用只拥有索引数据库和私有缓存。
- ExoPlayer 只能由 `PlaybackService` 独占，播放变更通过 `PlaybackClient`/`PlaybackProtocol` 进入。
- 队列、进程死亡或重启后的恢复必须保持暂停；存储重新挂载不得自动续播。
- 用户可见文案为中文，沿用现有术语与内联 Kotlin 写法。
- 不要提交 `.signing/`、`local.properties`、`build/`、`.gradle/`、`.cache/`、`artifacts/` 等本机或生成内容；发布前确认 APK 不含测试或签名材料。
- 车机媒体集成是可选且 fail-safe 的，不得伪造应用身份或破坏标准播放；详见 `music/FLYME-AUTO.md` 与 `music/research/`。