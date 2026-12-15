package com.mek.carmusic

import android.app.PendingIntent
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.os.Process
import android.os.RemoteException
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** An immutable view of our player, never an OEM SDK object. All times are milliseconds. */
internal data class FlymeMediaSnapshot(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val playbackStatus: Int = 0,
    val queueIndex: Int = 0,
    // Use the same application source category as the observed NetEase client.
    // The repository tracks actual local/USB availability independently of OEM routing.
    val sourceType: Int = FlymeMediaProtocol.SOURCE_ONLINE,
    val sourceTypes: List<Int> = listOf(FlymeMediaProtocol.SOURCE_ONLINE),
    val artworkUri: Uri? = null,
    val mediaUri: Uri? = null,
    val lyric: String = "",
    val currentLyric: String = "",
    val uuid: String = "",
    val appName: String = "本地音乐",
    val appIconUri: String? = null,
    val launchIntent: PendingIntent? = null,
    val loopMode: Int = 0,
    val collected: Boolean = false,
    val hasTrack: Boolean = false,
)

internal data class FlymeMediaCommand(
    val kind: Kind,
    val value: Int = 0,
    val positionMs: Long = 0L,
    val mediaId: String? = null,
) {
    enum class Kind {
        PLAY, PAUSE, NEXT, PREVIOUS, FORWARD, REWIND, REPLAY, STOP,
        MODE, SELECT, COLLECT, SOURCE_SELECTED, SOURCE_CHANGED, FOCUS_CHANGED, SEEK,
    }
}

/**
 * Interoperability transport independently implemented from observed Binder wire formats.
 * It contains no OEM/NetEase SDK binary, app identity, key, signature or auth override.
 *
 * Evidence in the user-supplied APK (decompiled files under .cache/flyme-research):
 * - com/ecarx/eas/framework/sdk/common/internal/g.java: EAS descriptor, tx 4/6/8.
 * - com/ecarx/eas/framework/sdk/common/internal/q.java: legacy pool, tx 2.
 * - com/ecarx/sdk/openapi/msg/{EASFrameworkMessage,EASFrameworkRetMessage,
 *   SupportServiceRetMessage}.java: parcel field order, including nested class name.
 * - com/ecarx/eas/sdk/mediacenter/{MediaCenterProxy,EasMediaCenterAPIImpl}.java:
 *   obtain main binder, own-package registration and optional extended seek callback.
 * - ecarx/xsf/mediacenter/{IMediaCenterSvc,IMusicClient,IMusicPlaybackInfo}.java:
 *   transaction IDs and primitive/Android Parcelable wire types.
 *
 * Public outgoing methods must run on the bridge worker. Callback queries read a
 * volatile snapshot; command callbacks must enqueue work and return immediately.
 */
internal class FlymeMediaProtocol(
    private val packageName: String,
    initialSnapshot: FlymeMediaSnapshot = FlymeMediaSnapshot(),
    private val onCommand: (FlymeMediaCommand) -> Boolean,
) {
    @Volatile private var currentSnapshot = initialSnapshot.copy(sourceTypes = initialSnapshot.sourceTypes.toList())
    var snapshot: FlymeMediaSnapshot
        get() = currentSnapshot
        set(value) { currentSnapshot = value.copy(sourceTypes = value.sourceTypes.toList()) }

    private var media: IBinder? = null
    private var token: IBinder? = null
    private var framework: IBinder? = null
    var remoteDescriptor: String = ""
        private set
    var frameworkDescriptor: String = ""
        private set
    var extensionAvailable: Boolean = false
        private set
    var diagnostic: String = "尚未连接"
        private set
    val registered: Boolean get() = token != null && media?.isBinderAlive == true

    private val reads = ConcurrentHashMap<String, AtomicLong>()
    @Volatile private var lastReadAt = 0L
    @Volatile private var lastReadUid = -1
    var registrationDetails: String = "尚未注册显示设备"
        private set
    var routingDetails: String = "尚未查询车机媒体焦点"
        private set
    private var focusQueryAvailable = true
    val readDetails: String get() =
        listOf("歌曲", "时长", "封面地址", "包名", "播放信息", "查询进度").joinToString("、") {
            "$it ${reads[it]?.get() ?: 0}"
        } + if (lastReadAt > 0) "\n最近读取 UID $lastReadUid；${java.text.DateFormat.getTimeInstance().format(java.util.Date(lastReadAt))}" else "\n本次连接尚未收到媒体数据读取"

    private fun recordRead(name: String) {
        reads.getOrPut(name) { AtomicLong() }.incrementAndGet()
        lastReadAt = System.currentTimeMillis()
        lastReadUid = Binder.getCallingUid()
    }

    private val playbackInfo = object : Binder() {
        init { attachInterface(null, PLAYBACK_DESCRIPTOR) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(PLAYBACK_DESCRIPTOR)
                return true
            }
            if (code !in 1..33) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(PLAYBACK_DESCRIPTOR)
            val out = reply ?: return false
            when (code) {
                2 -> recordRead("歌曲")
                7 -> recordRead("时长")
                16 -> recordRead("封面地址")
                27 -> recordRead("包名")
            }
            val state = snapshot
            out.writeNoException()
            when (code) {
                1, 33 -> writePendingIntent(out, state.launchIntent)
                2 -> out.writeString(state.title.take(4096))
                3 -> out.writeString(state.artist.take(4096))
                4 -> out.writeString(state.album.take(4096))
                5, 6 -> out.writeString("")
                7 -> out.writeLong(state.durationMs.coerceAtLeast(0))
                8 -> out.writeInt(state.queueIndex.coerceAtLeast(0))
                9 -> out.writeInt(state.sourceType)
                10 -> writeUri(out, state.mediaUri)
                11 -> out.writeInt(state.playbackStatus)
                12 -> out.writeString(state.lyric.take(65536))
                13, 15, 17 -> writeUri(out, null)
                14 -> out.writeString(state.currentLyric.take(4096))
                16 -> writeUri(out, safeArtwork(state.artworkUri))
                18 -> out.writeInt(state.loopMode)
                19 -> out.writeInt(0)
                20, 28 -> out.writeInt(1)
                21 -> out.writeInt(if (state.collected) 1 else 0)
                22, 23, 29, 31 -> out.writeInt(0)
                24 -> out.writeString(state.uuid.take(4096))
                25 -> out.writeString(state.appName.take(4096))
                26 -> out.writeString(state.appIconUri?.let { safeArtwork(Uri.parse(it))?.toString() })
                27 -> out.writeString(packageName)
                30 -> out.writeString("local-queue")
                32 -> out.writeInt(0)
            }
            return true
        }
    }

    private val client = object : Binder() {
        init { attachInterface(null, CLIENT_DESCRIPTOR) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(CLIENT_DESCRIPTOR)
                return true
            }
            if (code !in 1..35) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CLIENT_DESCRIPTOR)
            val out = reply ?: return false
            when (code) {
                10 -> { recordRead("播放信息"); out.writeNoException(); out.writeStrongBinder(if (snapshot.hasTrack) playbackInfo else null); return true }
                11 -> { out.writeNoException(); out.writeIntArray(snapshot.sourceTypes.toIntArray()); return true }
                12 -> { out.writeNoException(); out.writeInt(snapshot.sourceType); return true }
                13 -> { recordRead("查询进度"); out.writeNoException(); out.writeLong(snapshot.positionMs.coerceAtLeast(0)); return true }
                14 -> { data.readInt(); out.writeNoException(); out.writeInt(0); return true }
                28 -> { out.writeNoException(); out.writeInt(0); return true }
                29 -> { data.createIntArray(); out.writeNoException(); out.writeInt(0); return true }
            }
            val command = when (code) {
                1 -> FlymeMediaCommand(FlymeMediaCommand.Kind.PLAY)
                2 -> FlymeMediaCommand(FlymeMediaCommand.Kind.PAUSE)
                3 -> FlymeMediaCommand(FlymeMediaCommand.Kind.NEXT)
                4 -> FlymeMediaCommand(FlymeMediaCommand.Kind.PREVIOUS)
                5 -> FlymeMediaCommand(FlymeMediaCommand.Kind.FORWARD)
                6 -> FlymeMediaCommand(FlymeMediaCommand.Kind.REWIND)
                7 -> FlymeMediaCommand(FlymeMediaCommand.Kind.MODE, value = data.readInt())
                8 -> FlymeMediaCommand(FlymeMediaCommand.Kind.SOURCE_SELECTED, value = data.readInt())
                15 -> { data.readInt(); FlymeMediaCommand(FlymeMediaCommand.Kind.COLLECT, value = if (data.readInt() != 0) 1 else 0, mediaId = snapshot.uuid) }
                17 -> FlymeMediaCommand(FlymeMediaCommand.Kind.SOURCE_CHANGED, value = data.readInt(), mediaId = data.readString()?.take(4096))
                18 -> FlymeMediaCommand(FlymeMediaCommand.Kind.REPLAY)
                21 -> FlymeMediaCommand(FlymeMediaCommand.Kind.SELECT, value = data.readInt(), mediaId = data.readString()?.take(4096))
                25 -> FlymeMediaCommand(FlymeMediaCommand.Kind.FOCUS_CHANGED, mediaId = data.readString()?.take(4096))
                26 -> FlymeMediaCommand(FlymeMediaCommand.Kind.STOP)
                30, 31 -> { data.readInt(); null }
                32 -> { data.readInt(); FlymeMediaCommand(FlymeMediaCommand.Kind.COLLECT, value = if (data.readInt() != 0) 1 else 0, mediaId = snapshot.uuid) }
                34 -> { data.readInt(); val id = data.readString()?.take(4096); FlymeMediaCommand(FlymeMediaCommand.Kind.COLLECT, value = if (data.readInt() != 0) 1 else 0, mediaId = id) }
                else -> null
            }
            val accepted = command?.let(::dispatch) ?: false
            out.writeNoException()
            // These callbacks have void return types. Other unsupported operations return false.
            if (code !in listOf(25, 33, 34, 35)) out.writeInt(if (accepted) 1 else 0)
            return true
        }
    }

    private val extendedClient = object : Binder() {
        init { attachInterface(null, EX_DESCRIPTOR) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(EX_DESCRIPTOR); return true }
            if (code !in 1..2) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(EX_DESCRIPTOR)
            val out = reply ?: return false
            if (code == 1) {
                val type = data.readInt()
                data.readString()
                val payload = data.readString()
                data.readStrongBinder()
                if (type == 5 && payload != null && payload.length <= 8192) {
                    val progress = runCatching { JSONObject(payload).getLong("progress") }.getOrNull()
                    if (progress != null && progress >= 0) dispatch(FlymeMediaCommand(FlymeMediaCommand.Kind.SEEK, positionMs = progress))
                }
                out.writeNoException()
                out.writeString(null)
            } else {
                // No extended media-list capabilities are advertised.
                out.writeNoException()
                out.writeInt(0)
            }
            return true
        }
    }

    /** Call only after binding the observed OEM package/action, using our own identity. */
    fun obtainAndRegister(root: IBinder, nativeEas: Boolean = true): Boolean {
        requireWorker()
        check(token == null) { "Already registered" }
        reads.clear()
        lastReadAt = 0L
        lastReadUid = -1
        routingDetails = "尚未查询车机媒体焦点"
        focusQueryAvailable = true
        frameworkDescriptor = root.interfaceDescriptor.orEmpty()
        val found = when (frameworkDescriptor) {
            EAS_DESCRIPTOR -> {
                if (!nativeEas) {
                    // SDK service metadata can select the legacy module inside EAS.
                    framework = null
                    legacyService(root, 8)
                } else {
                    framework = root
                    val message = try {
                        frameworkMessage(root, "getMainBinder", "NoParam")
                    } catch (_: UnsupportedFrameworkTransaction) {
                        null
                    }
                    if (message == null) {
                        // Only an unsupported transaction reaches this legacy SDK branch.
                        framework = null
                        legacyService(root, 8)
                    } else {
                        check(message.code == 200) { "OEM media API denied or unavailable (${message.code})" }
                        // SDK checks outer status; nested service status varies by platform.
                        check(message.serviceCode != 401 && message.serviceCode != 403) { "OEM media service denied (${message.serviceCode})" }
                        message.binder
                    }
                }
            }
            POOL_DESCRIPTOR -> legacyService(root, 2)
            MEDIA_DESCRIPTOR -> root
            else -> throw IllegalArgumentException("Unsupported OEM service descriptor")
        } ?: throw IllegalStateException("OEM media service returned no binder")
        check(found.interfaceDescriptor == MEDIA_DESCRIPTOR) { "Unexpected OEM media descriptor" }
        remoteDescriptor = MEDIA_DESCRIPTOR
        val registeredToken = transact(found, 19, MEDIA_DESCRIPTOR, {
            writeString(packageName)
            writeStrongBinder(client)
        }) { readStrongBinder() } ?: throw IllegalStateException("OEM media registration returned no token for this app")
        media = found
        token = registeredToken
        registrationDetails = "通道：${if (framework != null) "原生 EAS" else "传统媒体服务"}\n显示注册：传统通道未提供该接口"
        framework?.let { service ->
            val zone = optionalRegistration(service, "updateZoneId", "0", registeredToken)
            val extension = optionalRegistration(service, "registerEx", packageName, extendedClient)
            extensionAvailable = extension.second
            // Keep the independently observed display registration even if the extension is absent.
            val display = optionalRegistration(service, "registerClientWithRequest",
                JSONObject().put("packageName", packageName).put("displayId", 0).toString(), registeredToken)
            registrationDetails = "通道：原生 EAS；displayId=0；zoneId=0\n区域注册：${zone.first}\n扩展控制：${extension.first}\n显示注册：${display.first}"
        }
        diagnostic = if (extensionAvailable) "已注册车机媒体中心及扩展控制" else "已注册车机媒体中心，扩展控制未提供"
        return true
    }

    fun requestPlay(): Boolean = mediaBoolean(5) { writeStrongBinder(requireToken()) }

    fun updateState(): Boolean = mediaBoolean(6) {
        writeStrongBinder(requireToken())
        writeStrongBinder(if (snapshot.hasTrack) playbackInfo else null)
    }

    fun updateProgress() {
        mediaVoid(10) { writeStrongBinder(requireToken()); writeLong(snapshot.positionMs.coerceAtLeast(0)) }
    }

    fun updateSources() {
        mediaVoid(7) { writeStrongBinder(requireToken()); writeIntArray(snapshot.sourceTypes.toIntArray()) }
        updateCurrentSource()
        // Observed AbstractMusicClient constants: SQUARE_KEY = 0, DIM = 2.
        mediaVoid(30) { writeStrongBinder(requireToken()); writeIntArray(intArrayOf(0, 2)) }
    }

    fun updateCurrentSource() {
        mediaVoid(8) { writeStrongBinder(requireToken()); writeInt(snapshot.sourceType) }
    }

    /** A fresh owner query. Never reuse a previous owner to authorize instrument output. */
    fun queryCurrentFocusOwner(): String? {
        requireWorker()
        if (!focusQueryAvailable || !registered) return null
        return try {
            val owner = transact(checkNotNull(media), 42, MEDIA_DESCRIPTOR, {
                writeStrongBinder(requireToken())
            }) { readString() }
            val validOwner = owner?.takeIf {
                it.length <= 200 && it.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))
            }
            val description = when {
                owner.isNullOrBlank() -> "车机未返回焦点应用"
                owner == packageName -> "本地音乐（$packageName）"
                validOwner != null -> validOwner
                else -> "返回格式无法识别"
            }
            routingDetails = "车机媒体焦点：$description\n本应用上报来源：${snapshot.sourceType}；查询时间：" +
                java.text.DateFormat.getTimeInstance().format(java.util.Date()) +
                "\n媒体焦点不等同于仪表显示目标"
            validOwner
        } catch (failure: Exception) {
            // Older servers may lack tx 42. Retry only after a new connection.
            focusQueryAvailable = false
            routingDetails = "车机媒体焦点查询不可用：${failure.javaClass.simpleName}（本次连接不再重复查询）"
            null
        }
    }

    /** Observed IMediaCenterSvc tx 42; a read failure must not tear down playback. */
    fun refreshRoutingDiagnostics() { queryCurrentFocusOwner() }

    fun unregister() {
        requireWorker()
        try {
            if (token != null && media?.isBinderAlive == true) mediaBoolean(4) { writeStrongBinder(requireToken()) }
        } finally {
            token = null
            media = null
            framework = null
            extensionAvailable = false
            routingDetails = "媒体服务已断开"
            diagnostic = "已断开"
        }
    }

    /** Optional display failures must remain visible without breaking working wheel controls. */
    private fun optionalRegistration(root: IBinder, method: String, parameter: String, binder: IBinder): Pair<String, Boolean> = try {
        val result = frameworkMessage(root, method, parameter, binder)
        if (result == null) "无响应" to false else {
            val text = result.data?.toString(Charsets.UTF_8)?.trim().orEmpty()
            val negative = text.equals("false", true) || text == "0" || text == "null"
            // Some firmware acknowledges registerEx with 200/200 and no mData.
            // Unknown payloads or a non-success service status must not imply acceptance.
            val explicitYes = text.equals("true", true) || text == "1"
            val accepted = result.code == 200 && !negative &&
                (result.serviceCode == 200 || (result.serviceCode == 0 && explicitYes))
            val value = when {
                result.code != 200 || result.serviceCode !in listOf(0, 200) -> "服务未确认成功"
                negative -> "明确返回否"
                explicitYes -> "返回是"
                text.isEmpty() && accepted -> "服务返回成功；无附加数据"
                text.isEmpty() -> "无确认数据"
                else -> "返回数据 ${result.data?.size ?: 0} 字节（含义未确认）"
            }
            val reason = listOfNotNull(
                result.message.takeIf { result.code != 200 && it.isNotEmpty() }?.let { "框架说明：$it" },
                result.serviceMessage.takeIf { result.serviceCode !in listOf(0, 200) && it.isNotEmpty() }?.let { "服务说明：$it" },
            ).joinToString("；")
            ("外层 ${result.code} / 服务 ${result.serviceCode}；$value" +
                if (reason.isEmpty()) "" else "\n$reason") to accepted
        }
    } catch (failure: Exception) {
        // Do not expose arbitrary vendor reply text or private data in a user diagnostic.
        "调用失败 ${failure.javaClass.simpleName}" to false
    }

    private fun dispatch(command: FlymeMediaCommand): Boolean = runCatching { onCommand(command) }.getOrDefault(false)
    private fun requireToken(): IBinder = checkNotNull(token) { "OEM media client not registered" }
    private fun mediaBoolean(code: Int, write: Parcel.() -> Unit): Boolean {
        requireWorker()
        return transact(checkNotNull(media), code, MEDIA_DESCRIPTOR, write) { readInt() != 0 }
    }
    private fun mediaVoid(code: Int, write: Parcel.() -> Unit) {
        requireWorker()
        transact(checkNotNull(media), code, MEDIA_DESCRIPTOR, write) { Unit }
    }

    private fun legacyService(root: IBinder, code: Int): IBinder? = transact(root, code, frameworkDescriptor, {
        writeInt(Process.myPid())
        writeInt(Process.myUid())
        writeString(packageName)
        writeString("mediacenter")
    }) { readStrongBinder() }

    private data class FrameworkReply(
        val code: Int, val serviceCode: Int, val binder: IBinder?, val data: ByteArray? = null,
        val message: String = "", val serviceMessage: String = "",
    )
    private class UnsupportedFrameworkTransaction : Exception()

    private fun frameworkMessage(root: IBinder, method: String, parameter: String, binder: IBinder? = null): FrameworkReply? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(EAS_DESCRIPTOR)
            data.writeInt(1)
            data.writeString("mediacenter")
            data.writeString("MediaCenterAPI")
            data.writeString(method)
            data.writeByteArray(parameter.toByteArray(Charsets.UTF_8))
            data.writeByteArray(byteArrayOf())
            if (binder != null) data.writeStrongBinder(binder)
            if (!root.transact(if (binder == null) 4 else 6, data, reply, 0)) throw UnsupportedFrameworkTransaction()
            reply.readException()
            if (reply.readInt() == 0) throw IllegalStateException("OEM framework returned an empty media reply")
            val code = reply.readInt()
            val message = diagnosticMessage(reply.readString())
            reply.createByteArray()
            val nestedType = reply.readString()
            if (nestedType == null) return FrameworkReply(code, -1, null, message = message)
            check(nestedType == "com.ecarx.sdk.openapi.msg.SupportServiceRetMessage") { "Unexpected OEM reply format" }
            val serviceCode = reply.readInt()
            val serviceMessage = diagnosticMessage(reply.readString())
            val resultData = reply.createByteArray()
            return FrameworkReply(code, serviceCode, reply.readStrongBinder(), resultData, message, serviceMessage)
        } finally { data.recycle(); reply.recycle() }
    }

    private fun <T> transact(remote: IBinder, code: Int, descriptor: String, write: Parcel.() -> Unit, read: Parcel.() -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            data.write()
            if (!remote.transact(code, data, reply, 0)) throw RemoteException("OEM media transaction $code unsupported")
            reply.readException()
            return reply.read()
        } finally { data.recycle(); reply.recycle() }
    }

    companion object {
        const val OEM_PACKAGE = "com.ecarx.sdk.openapi"
        const val EAS_ACTION = "com.ecarx.easframework.intent.action.EASFRAMEWORK"
        const val OPENAPI_ACTION = "ecarx.intent.action.OpenAPIService"
        const val EAS_DESCRIPTOR = "com.ecarx.eas.framework.sdk.IEASFrameworkService"
        const val POOL_DESCRIPTOR = "com.ecarx.sdk.openapi.IServicePool"
        const val MEDIA_DESCRIPTOR = "ecarx.xsf.mediacenter.IMediaCenterSvc"
        const val CLIENT_DESCRIPTOR = "ecarx.xsf.mediacenter.IMusicClient"
        const val PLAYBACK_DESCRIPTOR = "ecarx.xsf.mediacenter.IMusicPlaybackInfo"
        const val EX_DESCRIPTOR = "com.ecarx.eas.xsf.mediacenter.IExCallback"
        const val SOURCE_LOCAL = 0
        const val SOURCE_USB = 1
        const val SOURCE_ONLINE = 6
        const val STATUS_PAUSED = 0
        const val STATUS_PLAYING = 1
        const val STATUS_INTERRUPTED = 2
        const val STATUS_PREPARING = 3
        const val LOOP_ALL = 0
        const val LOOP_SINGLE = 1
        const val LOOP_SHUFFLE = 2

        private fun requireWorker() {
            check(Looper.myLooper() != Looper.getMainLooper()) { "OEM Binder calls must run on the bridge worker" }
        }
        /** Keep short error explanations, without copying paths, URLs or credential values. */
        private fun diagnosticMessage(message: String?): String = message.orEmpty().take(4096)
            .replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")
            .replace(Regex("(?i)(?:[a-z][a-z0-9+.-]*://|/)[^\\s,;]+"), "[地址]")
            .replace(Regex("(?i)((?:app_?key|api_?key|token|secret|password|authorization)\\s*[:=]\\s*)[^\\s,;]+"), "$1[已隐藏]")
            .replace(Regex("[A-Za-z0-9_+/=-]{32,}"), "[长标识]")
            .replace(Regex("\\s+"), " ").trim().take(240)
        private fun safeArtwork(uri: Uri?): Uri? = uri?.takeIf { it.scheme == "content" || it.scheme == "android.resource" }
        private fun writeUri(reply: Parcel, uri: Uri?) {
            reply.writeInt(if (uri == null) 0 else 1)
            uri?.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
        }
        private fun writePendingIntent(reply: Parcel, intent: PendingIntent?) {
            reply.writeInt(if (intent == null) 0 else 1)
            intent?.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
        }
    }
}
