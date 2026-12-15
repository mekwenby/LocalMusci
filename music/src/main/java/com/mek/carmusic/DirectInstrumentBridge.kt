package com.mek.carmusic

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Optional display transport. Playback and OEM media focus remain owned by the existing bridge. */
internal class DirectInstrumentBridge(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val settings = app.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
    private val diagnostics = app.getSharedPreferences("flyme_media", Context.MODE_PRIVATE)
    private val closed = AtomicBoolean(false)
    private val bindPending = AtomicBoolean(false)
    private val failurePending = AtomicBoolean(false)
    @Volatile private var supported = false
    @Volatile private var remote: IBinder? = null
    @Volatile private var connectionEpoch = 0L
    @Volatile private var exhausted = false
    @Volatile private var nextBindAt = 0L
    @Volatile private var lastStatus = ""
    private var started = false
    private var connection: ServiceConnection? = null // Main thread only.
    private var attempts = 0 // Main thread only.
    private val retry = Runnable { ensureBound() }
    private val timeout = Runnable {
        if (!closed.get() && connection != null && remote == null) failed("仪表接口连接超时")
    }

    // The existing Flyme worker is the sole writer of these state and artwork caches.
    private var lastSent: FlymeMediaSnapshot? = null
    private var lastSentArtwork: Uri? = null
    private var lastSentBinder: IBinder? = null
    private var lastSentEpoch = -1L
    private var lastSentMute: Int? = null
    private var artworkSource: String? = null
    private var artworkFile: File? = null
    private var artworkFailureUntil = 0L
    private var artworkWarning = ""

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY) main.post {
            if (!closed.get()) {
                if (enabled()) {
                    attempts = 0
                    exhausted = false
                    nextBindAt = 0
                    ensureBound()
                } else {
                    unbind()
                    status("仪表兼容模式未开启")
                }
            }
        }
    }

    fun start() {
        requireMain()
        if (started || closed.get()) return
        started = true
        supported = isSupported(app)
        settings.registerOnSharedPreferenceChangeListener(preferenceListener)
        when {
            !supported -> status("当前车机版本不支持仪表兼容模式")
            !enabled() -> status("仪表兼容模式未开启")
            else -> ensureBound()
        }
    }

    /** Called only on the existing bridge worker, after a fresh OEM focus query. */
    fun publish(
        snapshot: FlymeMediaSnapshot,
        ownsMediaFocus: Boolean,
        maySend: () -> Boolean = { true },
    ) {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Instrument publishing requires a worker" }
        if (closed.get()) return
        if (!enabled()) {
            clearSent()
            main.post { if (!closed.get() && !enabled()) unbind() }
            status("仪表兼容模式未开启")
            return
        }
        if (!supported) {
            clearSent()
            status("当前车机版本不支持仪表兼容模式")
            return
        }
        if (!ownsMediaFocus || !snapshot.hasTrack || !maySend()) {
            clearSent()
            status("仪表兼容等待本地音乐获得媒体焦点")
            return
        }
        val binder = remote
        if (binder == null) {
            clearSent()
            requestBinding()
            return
        }
        if (failurePending.get()) return
        try {
            val bindingEpoch = connectionEpoch
            if (!binder.isBinderAlive || binder.interfaceDescriptor != DirectInstrumentProtocol.DESCRIPTOR) {
                throw IOException("Instrument Binder unavailable")
            }
            val audio = app.getSystemService(AudioManager::class.java)
                ?: throw IOException("Media mute state unavailable")
            val muteState = if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) 1 else 0
            val cover = exportedArtwork(snapshot.artworkUri)
            if (snapshot.playbackStatus in listOf(0, 2) && lastSentBinder === binder &&
                lastSentEpoch == bindingEpoch && lastSentMute == muteState &&
                lastSent == snapshot && lastSentArtwork == cover) return
            val submitted = DirectInstrumentProtocol.send(binder, snapshot, cover, muteState) {
                !closed.get() && enabled() && remote === binder && connectionEpoch == bindingEpoch && maySend()
            }
            if (!submitted) {
                clearSent()
                return
            }
            lastSent = snapshot
            lastSentArtwork = cover
            lastSentBinder = binder
            lastSentEpoch = bindingEpoch
            lastSentMute = muteState
            val message = "已向仪表接口提交；显示待实车确认" +
                if (artworkWarning.isEmpty()) "" else "；$artworkWarning"
            if (lastStatus != message) Log.i("DirectInstrumentBridge", message)
            lastStatus = message
            diagnostics.edit().putString("instrumentStatus", message)
                .putLong("instrumentSentAt", System.currentTimeMillis())
                .putLong("instrumentPositionMs", snapshot.positionMs.coerceAtLeast(0)).apply()
        } catch (failure: Exception) {
            clearSent()
            status("仪表接口提交失败：${failure.javaClass.simpleName}")
            if (failurePending.compareAndSet(false, true)) main.post {
                try {
                    if (!closed.get() && remote === binder) failed("仪表接口提交失败：${failure.javaClass.simpleName}")
                } finally { failurePending.set(false) }
            }
        }
    }

    fun close() {
        requireMain()
        if (!closed.compareAndSet(false, true)) return
        settings.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        unbind()
        // The shared display has no per-client clear/unregister operation. Never clear another app.
    }

    private fun enabled(): Boolean = settings.getBoolean(KEY, false)

    private fun clearSent() {
        lastSent = null
        lastSentArtwork = null
        lastSentBinder = null
        lastSentEpoch = -1L
        lastSentMute = null
    }

    private fun requestBinding() {
        if (exhausted || SystemClock.elapsedRealtime() < nextBindAt) return
        if (bindPending.compareAndSet(false, true)) main.post {
            bindPending.set(false)
            ensureBound()
        }
    }

    private fun ensureBound() {
        requireMain()
        if (closed.get() || !started || !enabled() || connection != null || exhausted ||
            SystemClock.elapsedRealtime() < nextBindAt) return
        supported = isSupported(app)
        if (!supported) { status("当前车机版本不支持仪表兼容模式"); return }
        if (attempts >= MAX_ATTEMPTS) { exhausted = true; return }
        attempts++
        val current = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (closed.get() || connection !== this || !enabled()) return
                main.removeCallbacks(timeout)
                connectionEpoch++
                remote = service
                // Do not send cached data here. The next worker tick must confirm current focus.
                status("仪表接口已连接；等待媒体焦点确认")
            }
            override fun onServiceDisconnected(name: ComponentName) = disconnected()
            override fun onBindingDied(name: ComponentName) = disconnected()
            override fun onNullBinding(name: ComponentName) = disconnected()
            private fun disconnected() {
                if (!closed.get() && connection === this) failed("仪表接口已断开")
            }
        }
        connection = current
        status("正在连接仪表兼容接口")
        try {
            val intent = Intent().setComponent(ComponentName(
                DirectInstrumentProtocol.SERVICE_PACKAGE, DirectInstrumentProtocol.SERVICE_CLASS))
            if (app.bindService(intent, current, Context.BIND_AUTO_CREATE)) main.postDelayed(timeout, 10_000)
            else failed("仪表接口连接被拒绝")
        } catch (failure: Exception) {
            failed("仪表接口连接失败：${failure.javaClass.simpleName}")
        }
    }

    private fun failed(message: String) {
        requireMain()
        unbind()
        exhausted = attempts >= MAX_ATTEMPTS
        status(message + if (exhausted) "；重试已停止" else "；稍后重试")
        if (!exhausted && !closed.get() && enabled()) {
            val delay = attempts.coerceAtLeast(1) * 5_000L
            nextBindAt = SystemClock.elapsedRealtime() + delay
            main.postDelayed(retry, delay)
        }
    }

    private fun unbind() {
        requireMain()
        main.removeCallbacks(retry)
        main.removeCallbacks(timeout)
        connectionEpoch++
        remote = null
        connection?.let { runCatching { app.unbindService(it) } }
        connection = null
    }

    private fun status(message: String) {
        if (lastStatus == message || closed.get()) return
        lastStatus = message
        Log.i("DirectInstrumentBridge", message)
        diagnostics.edit().putString("instrumentStatus", message).apply()
    }

    private fun sharedPermissions(file: File, mode: Int) {
        // Emulated storage can enforce fixed modes and reject chmod even for the owner.
        if (runCatching { Os.chmod(file.absolutePath, mode) }.isFailure) {
            artworkWarning = "封面文件权限待实车确认"
        }
    }

    /** Only our validated artwork provider can supply pixels for the shared display cache. */
    private fun exportedArtwork(uri: Uri?): Uri? {
        if (uri == null) { artworkWarning = ""; return null }
        val source = uri.toString()
        if (artworkSource == source) {
            artworkFile?.takeIf { it.isFile && it.length() in 1..MAX_JPEG_BYTES }?.let { return Uri.fromFile(it) }
            if (SystemClock.elapsedRealtime() < artworkFailureUntil) return null
        }
        artworkSource = source
        artworkFile = null
        artworkWarning = ""
        return try {
            require(uri.scheme == "content" && uri.authority == "${app.packageName}.artwork" &&
                uri.pathSegments.size == 1 && uri.pathSegments[0].matches(Regex("[1-9][0-9]{0,18}")))
            val media = app.externalMediaDirs.firstOrNull { it != null }?.canonicalFile
                ?: throw IOException("External media cache unavailable")
            require(media.name == app.packageName && media.parentFile?.name == "media" &&
                media.parentFile?.parentFile?.name == "Android")
            val directory = File(media, "instrument-covers").canonicalFile
            require(directory.parentFile == media)
            if ((!media.isDirectory && !media.mkdirs()) || (!directory.isDirectory && !directory.mkdirs())) {
                throw IOException("Instrument artwork directory unavailable")
            }
            // Android/data is not traversable by this vehicle's system service. Use only our
            // Android/media directory, with readable JPEGs and traversable owned directories.
            sharedPermissions(media, 493) // 0755
            sharedPermissions(directory, 493)
            val noMedia = File(directory, ".nomedia")
            if (!noMedia.exists()) noMedia.createNewFile()
            sharedPermissions(noMedia, 420) // 0644
            val hash = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            val target = File(directory, "$hash.jpg")
            require(target.canonicalFile == target)
            if (!target.isFile || target.length() !in 1..MAX_JPEG_BYTES) {
                val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MusicArtworkProvider.MAX_COVER_BYTES) throw IOException("Artwork is too large")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: throw IOException("Artwork is unavailable")
                val jpeg = thumbnail(bytes)
                val temporary = File.createTempFile("$hash-", ".tmp", directory)
                try {
                    temporary.outputStream().use { it.write(jpeg) }
                    sharedPermissions(temporary, 420)
                    if (target.exists() && !target.delete()) throw IOException("Old artwork could not be replaced")
                    if (!temporary.renameTo(target)) throw IOException("Artwork could not be published")
                } finally { temporary.delete() }
            }
            sharedPermissions(target, 420)
            target.setLastModified(System.currentTimeMillis())
            directory.listFiles()?.filter { file ->
                file != target && file.name.matches(Regex("[a-f0-9]{64}\\.jpg")) &&
                    file.canonicalFile.parentFile == directory
            }?.sortedByDescending { it.lastModified() }?.drop(7)?.forEach { it.delete() }
            artworkFile = target
            artworkFailureUntil = 0
            Uri.fromFile(target)
        } catch (failure: Exception) {
            artworkFailureUntil = SystemClock.elapsedRealtime() + 30_000
            artworkWarning = "封面缓存不可用 ${failure.javaClass.simpleName}"
            null
        }
    }

    private fun thumbnail(bytes: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || maxOf(bounds.outWidth, bounds.outHeight) > 8192) {
            throw IOException("Invalid artwork dimensions")
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 384) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IOException("Artwork decode failed")
        var bitmap = decoded
        try {
            val largest = maxOf(decoded.width, decoded.height)
            if (largest > 384) bitmap = Bitmap.createScaledBitmap(decoded,
                (decoded.width * 384 / largest).coerceAtLeast(1),
                (decoded.height * 384 / largest).coerceAtLeast(1), true)
            val jpeg = ByteArrayOutputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)) throw IOException("Artwork encode failed")
                output.toByteArray()
            }
            if (jpeg.size.toLong() !in 1..MAX_JPEG_BYTES) throw IOException("Encoded artwork is too large")
            return jpeg
        } finally {
            if (bitmap !== decoded) bitmap.recycle()
            decoded.recycle()
        }
    }

    companion object {
        const val SETTINGS = "music_settings"
        const val KEY = "direct_instrument_enabled"
        private const val MAX_ATTEMPTS = 3
        private const val MAX_JPEG_BYTES = 512L * 1024

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getBoolean(KEY, false)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply()
        }

        /** Fail closed outside the exact Android 11 G733 service version examined on the vehicle. */
        fun isSupported(context: Context): Boolean {
            if (Build.VERSION.SDK_INT != 30 || Build.MODEL != "G733") return false
            return runCatching {
                val manager = context.packageManager
                val info = manager.getPackageInfo(DirectInstrumentProtocol.SERVICE_PACKAGE, 0)
                val service = manager.getServiceInfo(ComponentName(DirectInstrumentProtocol.SERVICE_PACKAGE,
                    DirectInstrumentProtocol.SERVICE_CLASS), 0)
                info.longVersionCode == 30L && service.enabled && service.exported &&
                    service.permission.isNullOrEmpty() && service.applicationInfo.enabled
            }.getOrDefault(false)
        }

        private fun requireMain() {
            check(Looper.myLooper() == Looper.getMainLooper()) { "Instrument binding requires the main thread" }
        }
    }
}
