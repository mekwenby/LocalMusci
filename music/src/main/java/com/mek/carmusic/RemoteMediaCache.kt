package com.mek.carmusic

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.EOFException
import java.io.File
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

/** Process-wide 1 GB remote cache budget: 960 MB audio LRU + 64 MB covers/lyrics LRU. */
@OptIn(UnstableApi::class)
internal class RemoteMediaCache(context: Context) {
    private val app = context.applicationContext

    val audioCache: SimpleCache by lazy {
        val dir = File(app.filesDir, AUDIO_CACHE_DIR).apply { mkdirs() }
        SimpleCache(dir, LeastRecentlyUsedCacheEvictor(AUDIO_MAX_BYTES), StandaloneDatabaseProvider(app))
    }

    companion object {
        const val AUDIO_CACHE_DIR = "remote-audio-cache"
        const val AUDIO_MAX_BYTES = 960L * 1024 * 1024
        const val META_MAX_BYTES = 64L * 1024 * 1024
        const val TOTAL_MAX_BYTES = AUDIO_MAX_BYTES + META_MAX_BYTES
    }
}

/** Shared auth-aware cache chain so playback and preloading use identical cache keys. */
@OptIn(UnstableApi::class)
internal fun createRemoteCacheDataSourceFactory(
    cache: RemoteMediaCache,
    authHeaders: (String) -> Map<String, String>,
): CacheDataSource.Factory {
    val httpFactory = DefaultHttpDataSource.Factory()
        .setUserAgent("LocalMusic/${BuildConfig.VERSION_NAME}")
        .setConnectTimeoutMs(10_000)
        .setReadTimeoutMs(20_000)
        .setAllowCrossProtocolRedirects(false)
    val upstream = DataSource.Factory { CompleteResponseSource(httpFactory.createDataSource()) }
    val resolvingFactory = ResolvingDataSource.Factory(upstream) { dataSpec ->
        val headers = authHeaders(dataSpec.uri.toString())
        if (headers.isEmpty()) dataSpec else dataSpec.withAdditionalHeaders(headers)
    }
    return CacheDataSource.Factory()
        .setCache(cache.audioCache)
        .setUpstreamDataSourceFactory(resolvingFactory)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
}

/** Do not let a broken socket turn a partial response into a completed cache entry. */
@OptIn(UnstableApi::class)
private class CompleteResponseSource(private val upstream: DataSource) : DataSource by upstream {
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long = upstream.open(dataSpec).also { remaining = it }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = upstream.read(buffer, offset, length)
        if (remaining > 0) {
            if (count == C.RESULT_END_OF_INPUT) throw EOFException("Incomplete audio response")
            remaining -= count
        }
        return count
    }
}

/** The player owns retry cancellation. Never post a delayed play command after a pause or skip. */
@OptIn(UnstableApi::class)
private class OnlineRetryPolicy : DefaultLoadErrorHandlingPolicy(5) {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = info.exception
        val count = info.errorCount
        val defaultDelay = super.getRetryDelayMsFor(info)
        if (defaultDelay == C.TIME_UNSET || count > 5) return C.TIME_UNSET
        val status = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        if (status != null && status !in retryable) return C.TIME_UNSET
        if (error !is HttpDataSource.HttpDataSourceException && error !is EOFException) {
            return if (count <= 3) defaultDelay else C.TIME_UNSET
        }
        when (error.cause) {
            is SocketTimeoutException -> if (count > 1) return C.TIME_UNSET
            is InterruptedIOException, is SSLException -> return C.TIME_UNSET
        }
        return delays[count - 1]
    }

    private val retryable = setOf(408, 429, 500, 502, 503, 504)
    private val delays = longArrayOf(500, 1_000, 2_000, 3_000, 4_000)
}

/** Keep the default Media3 error policy and retry threshold for files and document providers. */
@OptIn(UnstableApi::class)
internal fun playbackMediaSourceFactory(
    context: Context, dataSources: DataSource.Factory, isRemoteUrl: (String) -> Boolean,
): MediaSource.Factory {
    val local = DefaultMediaSourceFactory(context).setDataSourceFactory(dataSources)
    val online = DefaultMediaSourceFactory(context).setDataSourceFactory(dataSources)
        .setLoadErrorHandlingPolicy(OnlineRetryPolicy())
    return object : MediaSource.Factory by local {
        override fun createMediaSource(mediaItem: MediaItem): MediaSource {
            val uri = mediaItem.localConfiguration?.uri
            val factory = if (uri != null && isRemoteUrl(uri.toString())) online else local
            return factory.createMediaSource(mediaItem)
        }
    }
}

/** Routes remote HTTPS playback through the cache/auth chain while local files keep the default path. */
@OptIn(UnstableApi::class)
internal class RemotePlaybackDataSourceFactory(
    context: Context,
    private val cache: RemoteMediaCache,
    private val isRemoteUrl: (String) -> Boolean,
    private val authHeaders: (String) -> Map<String, String>,
) : DataSource.Factory {
    private val appContext = context.applicationContext
    private val localFactory: DataSource.Factory by lazy { DefaultDataSource.Factory(appContext) }
    private val remoteFactory: DataSource.Factory by lazy {
        createRemoteCacheDataSourceFactory(cache, authHeaders)
    }

    override fun createDataSource(): DataSource =
        RoutingDataSource(localFactory.createDataSource(), remoteFactory.createDataSource(), isRemoteUrl)
}

@OptIn(UnstableApi::class)
private class RoutingDataSource(
    private val local: DataSource,
    private val remote: DataSource,
    private val isRemoteUrl: (String) -> Boolean,
) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        local.addTransferListener(transferListener)
        remote.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val target = if (isRemoteUrl(dataSpec.uri.toString())) remote else local
        active = target
        return target.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: 0

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()

    override fun close() {
        val current = active
        active = null
        current?.close()
    }
}
