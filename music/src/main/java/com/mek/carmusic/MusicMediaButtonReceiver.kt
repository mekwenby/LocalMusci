package com.mek.carmusic

import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/** Media3 resumes only on a user PLAY key; an empty/offline queue must not start a foreground service. */
@UnstableApi
class MusicMediaButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        val repository = (context.applicationContext as MusicApplication).repository
        val saved = PlaybackQueueLogic.restore(repository.restoredQueue()) { repository.resolveTrack(it) != null }
        val id = saved.trackIds.getOrNull(saved.index) ?: return false
        return repository.resolveTrack(id)?.available == true
    }
}
