# 网易云 6.1.20 的车机媒体来源与显示路由调查

调查日期：2026-10-10。对象为用户提供的 `网易云音乐_6.1.20.apk`，包名 `com.netease.cloudmusic.iot`，SHA-256 为 `5D9FA0CE5F40BA02A546E7D146875E4236DF7808CE8E7F527D2EBBE9BFC0918E`。本记录只描述互操作接口、调用顺序与证据边界，不包含第三方 SDK 二进制、应用凭据或资源。

**原始调查确认的差异是：网易云样本把应用媒体源固定声明为 6，常规播放上报也使用 6；本地音乐 1.1.2 则按当前文件位置声明本地 0／USB 1。这个差异值得验证，但尚未证明是仪表不显示的原因。** 截图同时证明外部进程已经通过媒体 Binder 接口读取本地音乐的部分曲目信息，故不能再把问题笼统归因于“没有连接媒体中心”。前六节保留原始调查；1.1.3 实车证据与 1.1.4 的兼容方案见第七节。

## 1. 本地音乐 1.1.2 实车截图提供的证据

依据显示版本为 **1.1.2** 的诊断截图；较早的 1.1.1 截图不作为本轮返回码证据。

| 截图内容 | 能确认的事实 | 不能据此确认的事情 |
|---|---|---|
| Android 11／API 30；`ecarx-user 11 RQ3A.211001.001 eng.jenkin.39031104.204321 test-keys` | 用户实际车机的软件环境 | 与模拟器或另一款车机的服务端实现相同 |
| 原生 EAS；`displayId=0`；`zoneId=0` | 应用选择了原生 EAS 注册路径及上述参数 | `displayId=0` 是仪表 ID |
| 区域注册：外层 200／服务 402；无确认数据 | 该请求得到服务级非成功状态 | 402 的原因一定是权限、白名单或不支持 |
| 扩展控制：外层 200／服务 200；无确认数据 | 两层状态码均成功，未提供可解析确认数据 | 仪表显示注册成功 |
| 显示注册：外层 200／服务 402；无确认数据 | 该请求得到服务级非成功状态 | 基础音乐 token 无效，或这个可选步骤一定是仪表失败根因 |
| 播放请求：接受；歌曲上报：接受 | 对应接口返回了成功结果 | 本应用成为仪表实际显示的媒体源 |
| 最近车机控制：`NEXT`，16:28:56 | 应用收到车机控制回调 | 仪表渲染通路已经工作 |
| 最近上报位置：20616 ms，16:28:50 | 应用记录了一次进度发送 | 服务端显示了该进度 |
| 歌曲 2、时长 2、封面地址 1、包名 2；最近读取 UID 10086 | 外部进程实际调用了这些 Binder 数据接口 | UID 10086 就是仪表进程 |
| 播放信息查询 0、查询进度 0 | 这两个回调没有被调用 | 主动推送的曲目和进度没有发送 |
| 本次播放服务尚无外部封面读取记录 | 没有记录到外部进程打开本应用的封面文件 | 封面 Provider 被拒绝访问；读取封面 URI 不等于尝试打开文件 |

截图说明诊断值为快照，读取计数约每 10 秒记录；这些时间不能单独用于推断进度停止。用户的实车观察“仪表仍没有显示”是最终显示结果，接口成功不能代替该观察。

## 2. 来源类型 6 的实际调用链

以下以方法名定位，避免定向反编译重新生成文件后行号变化。

1. `hd.h` 是样本的通用 `MediaSessionManager`。其内部 `StateObserver.onPlayStateChangedWithAudioInfo` 收到非空 `IAudioInfo` 后，调用 `C(PlayState, IAudioInfo)`。这里没有按音频 URL、是否下载、是否来自本地文件分支。
2. `hd.h.C` 把 `PlayState.PLAY` 映射为 `onPlay`，通过 `IIotServer.sendDirective` 传递曲目 ID、名称、作者、封面地址、位置、时长和 `isVoice`。这张参数表不包含 `sourceType`。
3. `IotGeelyServer.sendDirective(String, Map)` 的 `onPlay` 分支先调用 `GeelyMediaCenterManager.requestPlay()`，再调用 `updateMediaInfo$default(manager, map, 0, 0, 6, null)`。
4. 此处 `6` 是 Kotlin 默认参数掩码。`updateMediaInfo$default` 的位 2 选择 `playStatus=1`，位 4 选择 `playType=6`，随后进入 `updateMediaInfo(map, 1, 6)`。不能把调用点的两个 0 当作最终状态或来源。
5. `GeelyMediaCenterManager.updateMediaInfo` 使用参数 `playType` 调用 `updateCurrentSourceType(token, playType)`。它读取 `map.sourceType`／`map.sourceId` 用于 `originalSourceType` 日志，观察到的常规调用中这两个值没有提供；它们没有在这里决定车机来源。
6. `GeelyMediaCenterManager.getToken` 在 `registerMusic(自身包名, client)` 后调用 `updateMediaSourceTypeList(token, [6])`。`GeelyMusicPlaybackInfo` 的默认 `playType` 也是 6，`getSourceType()` 返回该属性。

因此，**这条上报链按应用媒体源类别使用 6，不随某首音频的实际存储位置切换**。它支持重新审视本地音乐的来源类型选择。它没有证明网易云样本支持任意 USB 文件播放，也没有证明系统允许任意本地播放器使用 6 后必定显示仪表。

SDK 的 `SourceType` 常量仍明确命名为 `SOURCE_TYPE_LOCAL=0`、`SOURCE_TYPE_USB=1`、`SOURCE_TYPE_ONLINE=6`。这些名称与样本的固定声明应结合服务端路由理解。仅根据枚举名字，或者仅根据网易云的固定值，都不足以确认本地音乐应当使用哪一种注册策略。

可验证假设是：当前车机的来源 0／1 是否与系统本地／USB 应用的路由关联，使第三方应用虽然能注册、收到按键和上报曲目，仍没有成为显示端选中的应用。**这是假设，当前 APK 不含车机服务端选择来源和应用的实现。**

## 3. `AppSourceList` 是读取系统音源列表

`com.flyme.auto.music.source.c` 是样本内的音乐来源列表 UI 数据仓库。方法 `m()` 查询：

```text
content://com.flyme.auto.mediacontrol.provider/AppSourceList
```

它读取游标首列作为 JSON 数组；方法 `F(String)` 按 `isAlwaysDisplay` 过滤，并读取 `appName`、`packageName`、`iconUrl`、`cpId` 和 `mediaSourceTypeList`。来源类型按 `p0.b` 枚举展示，不在这里转换成 6。方法 `y()` 注册内容观察者，`A(String)` 将获取结果存入应用自己的 SharedPreferences。这里没有写入系统 Provider 或修改系统音源名单的代码。

Provider 无结果时，方法 `o()` 提供供 UI 使用的默认列表：网易云对应在线来源 6，蓝牙对应 2，USB 对应 1。点击条目时，方法 `C(...)` 启动该包名的入口 Activity 并记录点击；这不是媒体中心应用注册接口。

因此不能把 `AppSourceList` 当作“设置自己的仪表白名单”入口，也不能根据样本默认 UI 列表推断本车机实际返回了哪些包名。读取该 Provider 可以提供路由配置线索，但其真实数据需要车机运行结果。

## 4. 显示 ID 与返回码的边界

`DisplayDevice` 定义 `CSD=0`、`RSDL=1`、`RSDR=2`、`ASML=3`、`ASMR=4`、`ALL=100`，没有定义名为 DIM 的显示 ID。`AbstractMusicClient.TYPE_CAPABILITY_DIM=2` 与 `TYPE_DIM=3` 分别属于能力／操作类型常量，不能当作 `displayId` 使用。

`GeelyAdaptapiManager` 使用 `Car.getPresentationDisplay(4)` 获取音频策略对应的 Display，然后构造音频焦点请求。`IotGeelyServer.needDelegate` 对 `requestFocus`／显示音频流设置的接管条件是蓝牙已连接且当前 Activity 的显示 ID 为 2。这是特定显示设备的音频处理分支，没有发现其发送仪表曲目数据，不能据此推导仪表 ID。

SDK 的 EAS 调用助手 `com.ecarx.eas.framework.sdk.a.a(...)` 只有外层返回码与服务返回码均为 200 时才返回 payload。服务级失败时它读取并记录 `SupportServiceRetMessage.mMsg`。本轮在可用的 EAS／MediaCenter 客户端代码中未找到 402 的定义，因此只能确认截图里的两次 402 是服务级非成功，不能给出更具体的错误语义。服务端返回的 `mMsg` 比单独的数字更有调查价值。

旧版 `MediaCenterAPIImpl.registerMusic(String, MusicClient)` 仅调用 `registerInMusic`。原生 `EasMediaCenterAPIImpl` 的同名重载额外调用 `updateZoneId`、`registerEx` 与 `registerClientWithRequest`，但不会用这三步的返回内容决定是否撤销基础 token。可选注册失败与基础媒体控制可用能够同时发生。样本没有提供这些可选步骤与仪表渲染的因果保证。

## 5. 已有协议支持的只读焦点查询

`ecarx.xsf.mediacenter.IMediaCenterSvc.queryCurrentFocusClient(IMediaCenterClientToken)` 的 Binder transaction 编号是 **42**：

- 请求接口描述符：`ecarx.xsf.mediacenter.IMediaCenterSvc`。
- 请求参数：当前已注册 token 的 StrongBinder。
- 返回：先读取 Binder 异常状态，再读取 String。
- 原生 EAS 和旧版 `MediaCenterAPIImpl` 的同名 SDK 方法都调用这个基础媒体 Binder 接口。

这个方法可只读检查当前媒体焦点对应的客户端，帮助区分“播放请求返回接受”和“媒体焦点实际仍在其他应用”。它在实际车机上仍可能不支持或拒绝调用；空结果和调用失败应分别记录。即使返回本应用包名，也不能据此断言仪表已经选择或显示本应用。

样本中另有 `EasMediaControllerImp.getDisplayClient(int)`：服务 `mediacenter`、模块 `media_session_controller`、方法 `getDisplayClient`，使用 `Controller.ControlRequest`／`ControlResponse` protobuf。它与基础焦点查询不同；是否可用以及返回的显示路由含义需要实际服务验证。本轮没有调用写入全局配置的 `setAppSourceConfig`。

## 6. 可核查位置与尚缺的证据

本地分析缓存中的来源如下；这些是复核索引，不是发布依赖：

| 文件／类 | 关键方法或内容 |
|---|---|
| `.cache/flyme-research/decompiled/sources/hd/h.java` | `StateObserver.onPlayStateChangedWithAudioInfo`、`C` 的播放事件参数 |
| `.cache/flyme-research/IotGeelyServer-debug.java` | `sendDirective(String, Map)` 的 `onPlay` 分支、`needDelegate` |
| `.cache/flyme-research/decompiled/sources/com/netease/cloudmusic/iot/geelygalaxy/media/GeelyMediaCenterManager.java` | `getToken`、`updateMediaInfo$default` |
| `.cache/flyme-research/GeelyMediaCenterManager-debug.java` | 定向反编译的 `updateMediaInfo`；部分重建分支不能单独作为结论依据 |
| `.cache/flyme-research/decompiled/sources/com/netease/cloudmusic/iot/geelygalaxy/media/GeelyMusicPlaybackInfo.java` | 默认 `playType=6`、`getSourceType()` |
| `.cache/flyme-research/decompiled/sources/com/flyme/auto/music/source/c.java` | `m`、`F`、`o`、`y`、`C` |
| `.cache/flyme-research/decompiled/sources/com/ecarx/eas/sdk/mediacenter/DisplayDevice.java` | 显示 ID 常量 |
| `.cache/flyme-research/decompiled/sources/com/ecarx/eas/framework/sdk/a.java` | 双层成功码检查与服务错误说明 |
| `.cache/flyme-research/decompiled/sources/ecarx/xsf/mediacenter/IMediaCenterSvc.java` | `queryCurrentFocusClient` 的 Proxy／Stub 和 transaction 42 |
| `.cache/flyme-research/decompiled/sources/ecarx/xsf/mediacenter/session/EasMediaControllerImp.java` | `getDisplayClient` 等只读媒体路由查询 |

未发现 Geely 适配层在 MediaCenter 之外发送仪表曲目数据的已调用路径。对 APK 内全部 arm64 原生库进行相关名称扫描，也未发现 `ecarx`、`geely`、`flyme`、`IMediaCenter` 或 `MediaCenterAPI` 字符串。字符串扫描不能证明不存在被混淆或间接调用的路径；目前的正向调用链证据集中在 Java MediaCenter。

**缺失的关键材料是车机上的服务端 APK／实现和运行结果**，尤其是 `ecarx.xsf.mediacenter`、`com.ecarx.sdk.openapi` 以及提供 `com.flyme.auto.mediacontrol.provider` 的应用。现有网易云 APK 是客户端样本，无法回答服务端如何解释 402、如何将来源类型映射到显示应用、是否有应用配置限制，以及仪表端为何没有消费已经上报的曲目。

后续结论应由错误说明、实际焦点／显示路由和针对来源类型差异的实车对照支持。修改来源类型或完善诊断的本地测试可以验证客户端行为，不能替代仪表实测。

## 7. 1.1.3 实车反馈与 1.1.4 固定来源验证

最新 1.1.3 诊断截图确认媒体焦点属于本应用，外部 UID 10086 读取媒体信息，UID 10132 成功打开封面。这比 1.1.2 的证据更进一步，说明焦点归属和实际封面访问已经可用；仅凭 UID 不能认定进程身份，截图本身也不能证明仪表已显示。

用户已明确确认按网易云样本使用相同来源类型。1.1.4 将车机媒体来源列表设为 `[6]`，当前来源与曲目来源统一为 `6`，覆盖本机及U盘文件；此前按文件位置声明 0／1 的方式属于 1.1.1～1.1.3 的历史实现。应用使用自己的包名、UID 和签名，不修改车机全局音源列表。

本次变化针对车机媒体路由兼容性。它没有增加网络权限，播放器仍读取用户选择的实际离线文件，文件不可用与U盘断开时的播放门控继续依据真实存储状态。将来源改为 6 不代表音频改为网络播放。

固定来源 6 是依据样本调用链、经用户确认开展的兼容验证，尚未证明来源 0／1 是根因，也不能预先宣称仪表已修复。构建与测试结果以 1.1.4 交付目录的实际记录为准；仪表显示仍以实车观察确认。
