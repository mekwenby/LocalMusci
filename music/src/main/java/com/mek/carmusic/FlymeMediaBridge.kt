package com.mek.carmusic

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Optional OEM transport. All synchronous vendor Binder work stays off the player/UI thread. */
internal class FlymeMediaBridge(
    context: Context,
    initialSnapshot: FlymeMediaSnapshot,
    private val command: (FlymeMediaCommand) -> Boolean,
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("FlymeMediaBridge").apply { start() }
    private val worker = Handler(thread.looper)
    private val closed = AtomicBoolean(false)
    private val publishPending = AtomicBoolean(false)
    private val claimPending = AtomicBoolean(false)
    private val instrumentFocusEpoch = AtomicLong()
    private val instrument = DirectInstrumentBridge(app)
    private val protocol = FlymeMediaProtocol(app.packageName, initialSnapshot) { incoming ->
        if (incoming.kind == FlymeMediaCommand.Kind.FOCUS_CHANGED) instrumentFocusEpoch.incrementAndGet()
        if (closed.get()) false else command(incoming)
    }
    private var connection: ServiceConnection? = null
    @Volatile private var bindGeneration = 0
    private var failures = 0
    private var lastState: FlymeMediaSnapshot? = null
    @Volatile private var lastStatus = ""
    private var claimGranted = false
    private var lastProgressRecord = 0L
    private val retry = Runnable { connect() }
    private val bindTimeout = Runnable {
        if (!closed.get() && connection != null) failed("车机媒体服务连接超时", null)
    }
    private val publish = Runnable {
        publishPending.set(false)
        if (!closed.get() && protocol.registered) {
            try {
                if (claimPending.getAndSet(false) && protocol.snapshot.playbackStatus != 0) {
                    claimGranted = protocol.requestPlay()
                    // The OEM source selector can select us again while the same song is playing.
                    // Follow the observed requestPlay -> source -> metadata sequence on every claim.
                    lastState = null
                    app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE).edit()
                        .putString("playRequest", if (claimGranted) "接受" else "拒绝").apply()
                    status(if (claimGranted) "已注册；车机已接受播放请求" else "已注册；车机未接受播放请求")
                }
                val snapshot = protocol.snapshot
                // Position is sent separately; artwork/state only change when their data changes.
                val metadata = snapshot.copy(positionMs = 0)
                if (lastState != metadata) {
                    if (lastState?.sourceType != snapshot.sourceType) protocol.updateCurrentSource()
                    val stateAccepted = protocol.updateState()
                    app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE).edit()
                        .putString("stateAccepted", if (stateAccepted) "接受" else "拒绝").apply()
                    if (!stateAccepted) {
                        status("已注册；车机未接受歌曲信息")
                    } else {
                        lastState = metadata
                        if (claimGranted) status("媒体中心已接受歌曲信息；正在上报进度，仪表显示待确认")
                    }
                }
                protocol.updateProgress()
                val directEnabled = DirectInstrumentBridge.isEnabled(app)
                val focusEpoch = instrumentFocusEpoch.get()
                val focusOwner = if (directEnabled) protocol.queryCurrentFocusOwner() else null
                // Instrument failures must not unregister the working media-center transport.
                runCatching {
                    instrument.publish(protocol.snapshot, directEnabled && focusOwner == app.packageName &&
                        focusEpoch == instrumentFocusEpoch.get()) {
                        !closed.get() && focusEpoch == instrumentFocusEpoch.get() &&
                            DirectInstrumentBridge.isEnabled(app)
                    }
                }.onFailure { failure ->
                    app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE).edit()
                        .putString("instrumentStatus", "仪表兼容发送失败：${failure.javaClass.simpleName}").apply()
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastProgressRecord >= 10_000) {
                    lastProgressRecord = now
                    if (!directEnabled) protocol.refreshRoutingDiagnostics()
                    app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE).edit()
                        .putLong("lastProgressAt", System.currentTimeMillis())
                        .putLong("lastProgressMs", snapshot.positionMs)
                        .putString("readDetails", protocol.readDetails)
                        .putString("routingDetails", protocol.routingDetails).apply()
                }
            } catch (failure: Exception) {
                failed("媒体同步失败", failure)
            }
        }
    }

    fun start() {
        instrument.start()
        app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE).edit()
            .putString("registrationDetails", "尚未注册显示设备")
            .putString("readDetails", "本次连接尚未收到媒体数据读取")
            .putString("routingDetails", "尚未查询车机媒体焦点")
            .putString("playRequest", "尚未请求")
            .putString("stateAccepted", "尚未上报")
            .putLong("sessionStartedAt", System.currentTimeMillis()).apply()
        main.post { if (!closed.get()) connect() }
    }

    /** Called on the player's main thread with an immutable snapshot, including paused seeks. */
    fun update(snapshot: FlymeMediaSnapshot, requestActiveSource: Boolean = false) {
        if (closed.get()) return
        protocol.snapshot = snapshot
        if (snapshot.playbackStatus == 0) claimPending.set(false)
        else if (requestActiveSource) claimPending.set(true)
        if (publishPending.compareAndSet(false, true)) worker.post(publish)
    }

    private fun connect() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed.get() || connection != null) return
        val intent = listOf(FlymeMediaProtocol.EAS_ACTION, FlymeMediaProtocol.OPENAPI_ACTION)
            .map { Intent(it).setPackage(FlymeMediaProtocol.OEM_PACKAGE) }
            .firstOrNull { app.packageManager.resolveService(it, 0) != null }
        if (intent == null) { status("未检测到 Flyme／亿咖通媒体服务；使用 Android 媒体控制"); return }
        val resolved = app.packageManager.resolveService(intent, 0)!!.serviceInfo
        intent.component = ComponentName(resolved.packageName, resolved.name)
        val nativeEas = runCatching {
            app.packageManager.getApplicationInfo("ecarx.xsf.mediacenter",
                android.content.pm.PackageManager.GET_META_DATA).metaData?.getInt("EAS_SUPPORT", 0) != 0
        }.getOrDefault(true)
        val generation = ++bindGeneration
        val currentConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (closed.get() || generation != bindGeneration) return
                main.removeCallbacks(bindTimeout)
                worker.post {
                    if (closed.get() || generation != bindGeneration) return@post
                    try {
                        if (protocol.obtainAndRegister(service, nativeEas = nativeEas)) {
                            lastState = null
                            app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE).edit()
                                .putString("registrationDetails", protocol.registrationDetails)
                                .putString("readDetails", protocol.readDetails)
                                .putString("routingDetails", protocol.routingDetails)
                                .putString("playRequest", "尚未请求")
                                .putString("stateAccepted", "尚未上报").apply()
                            status("已连接媒体服务；本地音乐注册成功" +
                                if (protocol.extensionAvailable) "；支持车机进度控制" else "")
                            // A reconnect may publish metadata, but must never resume paused audio.
                            if (protocol.snapshot.playbackStatus == 1) claimPending.set(true)
                            protocol.updateSources()
                            publish.run()
                        } else {
                            failed("车机未允许本地音乐注册（请查看车机媒体接入权限）", null)
                        }
                    } catch (failure: Exception) { failed("媒体服务注册失败", failure) }
                }
            }
            override fun onServiceDisconnected(name: ComponentName) = lost(generation)
            override fun onBindingDied(name: ComponentName) = lost(generation)
            override fun onNullBinding(name: ComponentName) = lost(generation)
        }
        connection = currentConnection
        status("正在连接 Flyme／亿咖通媒体服务")
        try {
            if (!app.bindService(intent, currentConnection, Context.BIND_AUTO_CREATE)) {
                connection = null
                failed("车机媒体服务连接被拒绝", null)
            } else main.postDelayed(bindTimeout, 10_000)
        } catch (failure: Exception) {
            connection = null
            failed("车机媒体服务连接不可用", failure)
        }
    }

    private fun lost(generation: Int) {
        if (closed.get() || generation != bindGeneration) return
        failed("车机媒体服务已断开", null)
    }

    private fun failed(message: String, failure: Exception?) {
        if (closed.get()) return
        instrumentFocusEpoch.incrementAndGet()
        status(message + (failure?.let {
            "：${it.javaClass.simpleName} ${it.message.orEmpty().replace('\n', ' ').take(160)}"
        } ?: ""))
        main.post {
            if (closed.get()) return@post
            ++bindGeneration
            main.removeCallbacks(bindTimeout)
            connection?.let { runCatching { app.unbindService(it) } }
            connection = null
            worker.post {
                runCatching { instrument.publish(protocol.snapshot, false) }
                runCatching { protocol.unregister() }; lastState = null; claimGranted = false
            }
            main.removeCallbacks(retry)
            // Bound retries prevent a denied registration from hammering the OEM service.
            if (++failures <= 3) main.postDelayed(retry, failures * 5_000L)
        }
    }

    private fun status(message: String) {
        if (lastStatus == message || closed.get()) return
        lastStatus = message
        Log.i("FlymeMediaBridge", message)
        app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE).edit()
            .putString("status", message).putLong("updatedAt", System.currentTimeMillis()).apply()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        instrumentFocusEpoch.incrementAndGet()
        instrument.close()
        ++bindGeneration
        main.removeCallbacks(retry)
        main.removeCallbacks(bindTimeout)
        connection?.let { runCatching { app.unbindService(it) } }
        connection = null
        worker.removeCallbacks(publish)
        worker.post {
            runCatching { protocol.unregister() }
            thread.quitSafely()
        }
    }

    companion object {
        fun diagnostic(context: Context): String {
            val prefs = context.getSharedPreferences("flyme_media", Context.MODE_PRIVATE)
            val status = prefs.getString("status", null) ?: "尚未连接；请先播放一首歌曲"
            val updated = prefs.getLong("updatedAt", 0)
            val format = java.text.DateFormat.getDateTimeInstance()
            val commandAt = prefs.getLong("lastCommandAt", 0)
            val progressAt = prefs.getLong("lastProgressAt", 0)
            val instrumentAt = prefs.getLong("instrumentSentAt", 0)
            val artworkAt = prefs.getLong("artworkReadAt", 0)
            val artwork = if (artworkAt >= prefs.getLong("sessionStartedAt", Long.MAX_VALUE)) {
                "外部封面打开：${if (prefs.getBoolean("artworkReadOk", false)) "成功" else "失败 " + prefs.getString("artworkReadError", "")}；UID ${prefs.getInt("artworkReadUid", -1)}\n${format.format(java.util.Date(artworkAt))}"
            } else "本次播放服务尚无外部封面读取记录"
            return "本地音乐 ${BuildConfig.VERSION_NAME}\nAndroid ${android.os.Build.VERSION.RELEASE}" +
                " / API ${android.os.Build.VERSION.SDK_INT}\n系统版本：${android.os.Build.DISPLAY}\n\n$status" +
                (if (updated > 0) "\n最后检查：${format.format(java.util.Date(updated))}" else "") +
                (if (commandAt > 0) "\n最近车机控制：${prefs.getString("lastCommand", "")}\n${format.format(java.util.Date(commandAt))}" else "\n尚未收到车机控制回调") +
                (if (progressAt > 0) "\n最近上报位置：${prefs.getLong("lastProgressMs", 0)} ms\n${format.format(java.util.Date(progressAt))}" else "") +
                "\n\n${prefs.getString("registrationDetails", "尚无显示注册记录")}" +
                "\n播放请求：${prefs.getString("playRequest", "尚未请求")}；歌曲上报：${prefs.getString("stateAccepted", "尚未上报")}" +
                "\n\n${prefs.getString("routingDetails", "尚未查询车机媒体焦点")}" +
                "\n\n媒体数据读取（本次连接）：\n${prefs.getString("readDetails", "尚无记录")}" +
                "\n\n$artwork" +
                "\n\n仪表显示兼容模式：${if (DirectInstrumentBridge.isEnabled(context)) "开启" else "关闭"}" +
                "\n${prefs.getString("instrumentStatus", "尚未启用")}" +
                (if (instrumentAt > 0) "\n最近提交位置：${prefs.getLong("instrumentPositionMs", 0)} ms\n${format.format(java.util.Date(instrumentAt))}" else "") +
                "\n\n读取记录只证明外部媒体进程访问，不代表仪表已显示。计数约每 10 秒更新；播放约 15 秒后点击刷新。"
        }
    }
}
