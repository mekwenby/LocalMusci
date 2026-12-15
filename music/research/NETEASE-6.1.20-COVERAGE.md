# 网易云音乐 6.1.20 APK：补充覆盖范围与隐藏通道排查

日期：2026-10-10。对象为用户提供的 `网易云音乐_6.1.20.apk`，SHA-256：`5d9fa0ce5f40ba02a546e7d146875e4236df7808ce8e7f527d2ebbe9bfc0918e`。

本轮回答的是：此前 Java 分析是否漏掉了其他 DEX、资源内代码或 native 仪表通道。结论是，APK 的四个 DEX 均已进入分析；可识别的车机相关类均有对应反编译文件或内联结果；资源中的 React Native 媒体桥接最终仍进入已知 Geely MediaCenter 路径。本轮没有发现独立于该路径的音乐仪表注册接口。这个结论不等于证明不存在隐藏或运行时下发代码，也不等于证明车辆服务会显示任意第三方客户端。

## 原始 DEX 覆盖

使用 `.cache/flyme-research/artifact_deep_scan.py` 直接解析 APK 内的 DEX `string_ids`、`type_ids`、`class_defs`，而非只搜索现有 Java 文件。输出记录为 `.cache/flyme-research/artifact-deep-scan.json`。

| DEX | 原始类定义数 | 名称命中车机关键词的类数 |
| --- | ---: | ---: |
| `classes.dex` | 9,208 | 690 |
| `classes2.dex` | 8,362 | 42 |
| `classes3.dex` | 8,457 | 232 |
| `classes4.dex` | 578 | 0 |
| 合计 | 26,605 | 964 |

车机关键词包含 `ecarx`、`flyme`、`geely`、`oneos`、`mediacenter`、`AppSource`、仪表相关英文及中文，排除了 Android instrumentation 等明显无关项。964 是按类名筛选得到的检查集合，不代表完整的语义覆盖；混淆后的其他业务类仍需从调用关系追踪。

现有 `decompiled/sources/` 有 14,235 个 Java 文件。该数量与 DEX 类数量不同是正常现象：内部类、匿名类和合并生成类不会总是单独输出文件。关键词集合中五个最初未找到独立 Java 文件的类，均可定位到以下内联结果：

| 原始类 | 现有反编译定位（相对 `decompiled/sources/`） |
| --- | --- |
| `com.flyme.auto.music.source.a` | `com/flyme/auto/music/source/MusicSourcePopupWindow.java:101` |
| `com.flyme.auto.music.source.b` | `com/flyme/auto/music/source/c.java:77` |
| `com.flyme.auto.music.source.e` | `com/flyme/auto/music/source/c.java:111` |
| `com.flyme.auto.music.source.d` | `com/flyme/auto/music/source/c.java:123` |
| `com.netease.cloudmusic.iot.geelygalaxy.media.c` | `com/netease/cloudmusic/iot/geelygalaxy/media/GeelyMediaCenterManager.java:259` |

这项检查证明相关类没有因为漏处理某个 DEX 而整体缺失，不能证明每个方法均正确恢复。

## 反编译失败的边界

完整 jadx 日志 `.cache/flyme-research/jadx.log` 报告 15 个错误。在 ECARX、Geely、Flyme 以及应用 `iot` 范围的原始输出中，发现以下七个 `Method not decompiled` 方法：

- `PlayService.Companion.a(Intent)`。
- `IotGeelyServer.needDelegate(String)`。
- `IotGeelyServer.sendDirective(String, Map)`。
- `GeelyMediaCenterManager.updateLyricContent(...)`。
- `GeelyMediaCenterManager.updateMediaInfo(...)`。
- `GeelyVrChannelDataListener.handleVrChannelData(...)`。
- `RNInitTask.initReactNative(...)`。

`needDelegate` 的原始输出保留了指令转写；`sendDirective` 和两个 `GeelyMediaCenterManager` 方法另有 `--show-bad-code` 的针对性输出：

- `.cache/flyme-research/IotGeelyServer-debug.java`，`sendDirective` 起于 330 行。
- `.cache/flyme-research/GeelyMediaCenterManager-debug.java`，`updateLyricContent` 起于 420 行，`updateMediaInfo` 起于 473 行。

这些输出仍带“Code decompiled incorrectly”提示，适合核对方法调用、参数和字符串，不应直接当成可编译原始源码或完整控制流证明。例如 `sendDirective` 的 `onPlayPosition` 分支和与 `onSeek` 共用的处理，必须结合字节码控制流判断，不能把重建后的空分支直接理解为应用没有上报进度。本覆盖报告不声称所有七个方法的全部指令都已经人工验证。

可明确辨认的播放路径为 `sendDirective("onPlay", ...)` 调用 `GeelyMediaCenterManager.requestPlay()` 后调用 `updateMediaInfo(...)`，见 `IotGeelyServer-debug.java:425`。收藏、播放模式、歌词、播放状态和进度也转交给该 manager；没有在这个分发器中发现另一个音乐仪表注册入口。

## 资源内的 React Native 模块

APK 有两个 TAR 代码资源，它们并不包含额外 DEX：

| APK 内路径 | 主要代码文件 | 字节数 |
| --- | --- | ---: |
| `assets/rn_js-kernel-car/js-kernel-car.tar` | `js-kernel-car.hbc` | 971,556 |
| `assets/rn_music-rn-car/music-rn-car.tar` | `music-rn-car.hbc` | 5,159,220 |

两个 `.hbc` 是 Hermes 字节码，本轮检查了归档目录和字节码中的可见字符串，未进行整个 JavaScript 业务的完整反编译。媒体相关字符串包含 `nmcar.mediacenter.register`、`nmcar.mediacenter.syncMediaInfo`、`mediacenter.callback`，其 Java 处理端可追踪到混淆包 `hd`：

- `decompiled/sources/hd/e.java:15` 将 `nmcar.mediacenter` 映射到 `hd.d`。
- `hd/d.java:70` 将 `register`、`syncMediaInfo` 映射到 `hd.c`。
- `hd/c.java:44` 的 `register` 只向 JS 返回成功；这里没有向车机 Binder 注册新客户端。
- `hd/c.java:48` 起的 `syncMediaInfo` 处理 `playMode` 和 `collectState`，转换成 `IIotServer.sendDirective("onPlayModeChange", ...)` 或 `onFavoriteChange`。
- `hd/d.java:37` 把来自 native/Java 层的媒体事件包装为 JS `callback`。

所以这组名称中的“register”是应用自己的 JS 消息桥接口，不能直接作为修复仪表所缺少的车机注册步骤。

两份 `data.json` 含模块版本、下载地址、校验和等更新描述，说明应用支持远程模块资源。实际运行时下载了什么不在本地 APK 的证据范围中；本报告不记录这些地址或凭据。

## 配置与显示编号

`assets/ability.json` 的相关配置是：

- `hasSecondaryDisplay: true`。
- `displayInfoConfig.mainDisplayId: 0`。
- `displayInfoConfig.secondaryDisplayId: 1`。
- `secondaryBlueAudioStreamType: 12`。
- `player.enableLyric: true`。
- `player.enableCoverBitmap: false`。

这些字段是应用的屏幕、播放器适配能力配置。不能据此把显示编号 `1` 当成车辆仪表编号，也不能因为 `enableCoverBitmap: false` 推断仪表不需要封面 URI；这项配置至少表明“必须向 Android MediaSession 上传封面 Bitmap 才能走网易云仪表路径”没有得到该 APK 的配置支持。

原始 DEX 的仪表命名还出现在 `com/geely/lib/oneosapi/navi/` 的导航模型中，例如 `NAVI_DIM_DISPLAY_MODE`、`RSP_SHOW_ON_DIM_FOCUS`、`PresentationInfo.WINDOW_ID_INSTRUMENT = 1002`。这些是导航协议及窗口常量，本轮没有发现音乐业务调用这些导航接口；不应将其数字代入媒体中心注册参数。

ECARX 音乐 SDK 中的 `AbstractMusicClient.TYPE_CAPABILITY_DIM = 2` 与 `TYPE_DIM = 3` 属于不同常量集合，见 `decompiled/sources/com/ecarx/eas/sdk/mediacenter/AbstractMusicClient.java:27` 及 `:38`。前者是媒体能力声明，后者是控制来源类型，不是屏幕编号。

## Native 与额外二进制

APK 内 108 个 `lib/arm64-v8a/*.so` 均做了可见 ASCII 字符串扫描。关键词命中来自数学维度、FFmpeg 容器 cluster/音乐流派、网络 tracker cluster 等无关项目，没有识别出另一个 ECARX、Flyme 或 Geely 音乐仪表实现。

资源下另有四个 ELF 文件 `assets/libwbsafeedit*`，针对 OEM 媒体关键词的补充扫描没有命中。车机应用启动类 `NativeInitTask.init()` 加载 `poison` 库，见 `decompiled/sources/com/netease/cloudmusic/iot/app/startup/NativeInitTask.java:14`；该库在上述 108 个扫描对象中。

这是二进制字符串检查，不能排除符号剥离、字符串加密、动态生成或由系统提供的实现。未对这些大型音视频库做全函数反汇编，也没有理由把无 OEM 证据的解码库当作当前优先排查目标。

## 对 1.1.2 实测的解释范围

用户最新截图显示，基础播放请求和歌曲上报被接受，外部 UID 已读取部分歌曲字段，同时区域、显示注册返回外层 200／服务 402，尚无外部打开封面的记录。

本轮覆盖检查没有补出一个被遗漏的“网易云专用仪表通道”。后续应对照已经找到的 MediaCenter 调用次序、参数编码、能力/来源声明及车辆服务端实际行为。`402` 的含义必须依据这个 SDK/车辆服务的定义确认，不能套用 HTTP 状态含义或仅凭该数字断言权限、付费或白名单问题。读过元数据也只能证明媒体进程访问，不能证明下游仪表路由成功。

本地 APK 不包含车辆端 `ecarx.xsf.mediacenter`、`com.ecarx.sdk.openapi` 或实际仪表服务的实现，因此不能仅靠客户端逆向确定车端过滤规则、仪表显示策略或最终错误原因。
