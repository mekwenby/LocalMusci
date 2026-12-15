package com.mek.carmusic

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.ArrayDeque

/** A short-lived screen connection; disconnecting it never stops background playback. */
@UnstableApi
class PlaybackClient(context: Context) {
    private val context = context.applicationContext
    private val repository get() = (context as MusicApplication).repository
    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var connecting: ListenableFuture<MediaController>? = null
    private var generation = 0
    private var wanted = false
    private var observing = false
    private var queueDirty = true
    private var resolvedQueue: List<Track> = emptyList()
    private val pending = ArrayDeque<Pair<String, Bundle>>()

    var onChanged: ((PlaybackState) -> Unit)? = null
    var state: PlaybackState = PlaybackState()
        private set

    private val libraryListener: () -> Unit = { queueDirty = true; publish() }
    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) queueDirty = true
            publish()
        }
    }
    private val poll = object : Runnable {
        override fun run() {
            if (!wanted || controller == null) return
            publish()
            handler.postDelayed(this, 250)
        }
    }

    fun connect() = main {
        wanted = true
        if (controller != null || connecting != null) return@main
        if (!observing) { repository.addListener(libraryListener); observing = true }
        val requestGeneration = ++generation
        val future = MediaController.Builder(context, SessionToken(context,
            ComponentName(context, PlaybackService::class.java)))
            .setApplicationLooper(Looper.getMainLooper())
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) { publish() }
                override fun onDisconnected(controller: MediaController) {
                    if (this@PlaybackClient.controller !== controller) return
                    this@PlaybackClient.controller = null
                    handler.removeCallbacks(poll)
                    update(state.copy(connected = false, isPlaying = false,
                        errorMessage = if (wanted) "播放器连接已断开，请点击播放重试" else state.errorMessage))
                }
            }).buildAsync()
        connecting = future
        future.addListener({
            if (requestGeneration != generation || !wanted) {
                MediaController.releaseFuture(future)
                return@addListener
            }
            connecting = null
            try {
                controller = future.get().also { it.addListener(playerListener) }
                queueDirty = true
                publish()
                while (pending.isNotEmpty() && controller != null) {
                    val (action, args) = pending.removeFirst()
                    send(action, args)
                }
                handler.removeCallbacks(poll)
                handler.post(poll)
            } catch (_: Exception) {
                pending.clear()
                update(state.copy(connected = false, isPlaying = false,
                    errorMessage = "暂时无法连接播放器，请重试"))
            }
        }, context.mainExecutor)
    }

    fun disconnect() = main {
        wanted = false
        generation++
        handler.removeCallbacks(poll)
        if (observing) { repository.removeListener(libraryListener); observing = false }
        pending.clear()
        val oldController = controller
        controller = null
        oldController?.removeListener(playerListener)
        oldController?.release()
        connecting?.let(MediaController::releaseFuture)
        connecting = null
        update(state.copy(connected = false))
    }

    fun playTracks(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        command(PlaybackProtocol.PLAY_QUEUE, Bundle().apply {
            putLongArray(PlaybackProtocol.IDS, tracks.map { it.id }.toLongArray())
            putInt(PlaybackProtocol.INDEX, startIndex.coerceIn(0, tracks.lastIndex))
        })
    }

    fun playTrack(track: Track) = playTracks(listOf(track))
    fun toggle() = command(PlaybackProtocol.TOGGLE)
    fun previous() = command(PlaybackProtocol.PREVIOUS)
    fun next() = command(PlaybackProtocol.NEXT)
    fun seekTo(positionMs: Long) = command(PlaybackProtocol.SEEK, Bundle().apply {
        putLong(PlaybackProtocol.POSITION, positionMs.coerceAtLeast(0))
    })
    fun setMode(mode: PlayMode) = command(PlaybackProtocol.MODE, Bundle().apply {
        putString(PlaybackProtocol.MODE_VALUE, mode.name)
    })
    fun queueJump(index: Int) = command(PlaybackProtocol.JUMP, Bundle().apply {
        putInt(PlaybackProtocol.INDEX, index)
    })

    private fun command(action: String, args: Bundle = Bundle.EMPTY) = main {
        if (controller == null) {
            pending.addLast(action to args)
            connect()
        } else send(action, args)
    }

    private fun send(action: String, args: Bundle) {
        val active = controller ?: return
        val future = active.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
        future.addListener({
            if (controller !== active || !wanted) return@addListener
            try {
                val result = future.get()
                if (result.resultCode != SessionResult.RESULT_SUCCESS &&
                    active.sessionExtras.getString(PlaybackProtocol.ERROR) == null) {
                    update(state.copy(errorMessage = "操作未完成，请检查歌曲与播放器状态"))
                } else publish()
            } catch (_: Exception) {
                update(state.copy(errorMessage = "播放器未响应，请重试"))
            }
        }, context.mainExecutor)
    }

    private fun publish() {
        val active = controller ?: return
        if (queueDirty) {
            val previous = resolvedQueue.associateBy { it.id }
            resolvedQueue = (0 until active.mediaItemCount).map { index ->
                val item = active.getMediaItemAt(index)
                val id = item.mediaId.toLongOrNull() ?: -1
                repository.resolveTrack(id) ?: previous[id]?.copy(available = false)
                    ?: missingTrack(item, id)
            }
            queueDirty = false
        }
        val index = active.currentMediaItemIndex.coerceAtLeast(0)
        val track = resolvedQueue.getOrNull(index)
        val duration = active.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: track?.durationMs ?: 0
        val mode = PlayMode.entries.firstOrNull { it.name == active.sessionExtras.getString(PlaybackProtocol.MODE_VALUE) }
            ?: if (active.repeatMode == Player.REPEAT_MODE_ONE) PlayMode.REPEAT_ONE
            else if (active.shuffleModeEnabled) PlayMode.SHUFFLE else PlayMode.SEQUENTIAL
        update(PlaybackState(track, active.isPlaying, active.currentPosition.coerceAtLeast(0),
            duration, resolvedQueue, index, mode, true, active.sessionExtras.getString(PlaybackProtocol.ERROR)))
    }

    private fun missingTrack(item: MediaItem, id: Long) = Track(
        id, "removed:$id", item.mediaMetadata.title?.toString() ?: "歌曲不可用",
        item.mediaMetadata.artist?.toString() ?: "未知歌手",
        item.mediaMetadata.albumTitle?.toString() ?: "未知专辑", 0, "",
        "", "来源已移除", false,
    )

    private fun update(next: PlaybackState) {
        if (state == next) return
        state = next
        onChanged?.invoke(next)
    }

    private fun main(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }
}
