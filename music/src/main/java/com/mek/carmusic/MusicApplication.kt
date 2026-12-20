package com.mek.carmusic

import android.app.Application

class MusicApplication : Application() {
    val repository: MusicRepository by lazy { MusicRepository(this) }
    internal val remoteMediaCache: RemoteMediaCache by lazy { RemoteMediaCache(this) }
    internal val webDavManager: WebDavManager by lazy { WebDavManager(this, repository) }
}
