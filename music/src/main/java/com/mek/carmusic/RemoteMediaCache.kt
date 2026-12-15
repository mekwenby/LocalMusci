package com.mek.carmusic

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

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
    val resolvingFactory = ResolvingDataSource.Factory(httpFactory) { dataSpec ->
        val headers = authHeaders(dataSpec.uri.toString())
        if (headers.isEmpty()) dataSpec else dataSpec.withAdditionalHeaders(headers)
    }
    return CacheDataSource.Factory()
        .setCache(cache.audioCache)
        .setUpstreamDataSourceFactory(resolvingFactory)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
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