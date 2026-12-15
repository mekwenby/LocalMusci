package com.mek.carmusic

import android.app.Application

class MusicApplication : Application() {
    val repository: MusicRepository by lazy { MusicRepository(this) }
}
