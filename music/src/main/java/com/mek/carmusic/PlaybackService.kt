package com.mek.carmusic

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

private const val PRELOAD_AHEAD_COUNT = 3

/** The service is the sole owner of the player, queue, focus and media notification. */
@UnstableApi
class PlaybackService : MediaSessionService() {
    private val handler = Handler(Looper.getMainLooper())
    private val repository get() = (application as MusicApplication).repository
    private val remoteCache get() = (application as MusicApplication).remoteMediaCache
    private lateinit var player: ExoPlayer
    private lateinit var artworkCache: MediaArtworkCache
    private var thumbnailIndex = C.INDEX_UNSET
    private lateinit var preloader: RemotePreloader
    private var session: MediaSession? = null
    private var mode = PlayMode.SEQUENTIAL
    private var errorMessage: String? = null
    private var restoring = true
    private var changingQueue = false
    private var saveTicks = 0
    private val playCounts = PlaybackCountTracker()
    @Volatile private var flymeBridge: FlymeMediaBridge? = null
    private var flymeWantedPlayback = false
    private var launchPendingIntent: PendingIntent? = null
    @Volatile private var flymeAcceptsPlayback = false
    private val flymeProgress = object : Runnable {
        override fun run() {
            publishFlymeState()
            handler.postDelayed(this, 1_000)
        }
    }

    private val libraryListener: () -> Unit = { onLibraryChanged() }
    private val saveProgress = object : Runnable {
        override fun run() {
            if (::player.isInitialized) {
                if (player.playWhenReady) persistQueue()
                if (++saveTicks % 3 == 0) repository.refreshSourceAvailability()
            }
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        artworkCache = MediaArtworkCache(this)
        preloader = RemotePreloader(
            remoteCache,
            { url -> repository.remoteAuthHeaders(url) },
            { track -> repository.prefetchLyrics(track) },
        )
        // A partial CPU wake lock keeps local/U盘 audio running with the display asleep.
        // ExoPlayer holds it only while playback is active; no Wi-Fi or screen wake lock is used.
        val dataSourceFactory = RemotePlaybackDataSourceFactory(
            this, remoteCache,
            { url -> repository.isRemoteUrl(url) },
            { url -> repository.remoteAuthHeaders(url) },
        )
        player = ExoPlayer.Builder(this).setRenderersFactory(SpectrumRenderersFactory(this))
            .setMediaSourceFactory(playbackMediaSourceFactory(this, dataSourceFactory, repository::isRemoteUrl))
            .setWakeMode(C.WAKE_MODE_LOCAL).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
            addListener(playerListener)
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val builder = MediaSession.Builder(this, SafePlayer()).setId("local-music")
            .setCallback(sessionCallback).setPeriodicPositionUpdateEnabled(true)
        if (launchIntent != null) {
            launchPendingIntent = PendingIntent.getActivity(this, 0, launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.setSessionActivity(launchPendingIntent!!)
        }
        session = builder.build()
        val saved = PlaybackQueueLogic.restore(repository.restoredQueue()) { repository.resolveTrack(it) != null }
        mode = saved.mode
        applyMode()
        val restoredTracks = saved.trackIds.mapNotNull(repository::resolveTrack)
        if (restoredTracks.isNotEmpty()) {
            playCounts.begin(restoredTracks[saved.index].id)
            player.setMediaItems(restoredTracks.map(::mediaItem), saved.index,
                PlaybackQueueLogic.boundPosition(saved.positionMs, restoredTracks[saved.index].durationMs))
            reshuffle()
            // Do not prepare or start restored music: opening the app never causes unsolicited audio.
            player.pause()
            if (!restoredTracks[saved.index].available) setError("音乐来源已断开，请连接后点击播放")
        }
        restoring = false
        flymeBridge = FlymeMediaBridge(this, flymeSnapshot(), ::acceptFlymeCommand).also { it.start() }
        refreshCurrentArtwork()
        repository.addListener(libraryListener)
        publishExtras()
        repository.refreshSourceAvailability()
        handler.postDelayed(saveProgress, 5_000)
        handler.postDelayed(flymeProgress, 1_000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        if (isOwnController(controllerInfo) || controllerInfo.isTrusted || isLegacyBootstrap(controllerInfo)) session else null

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistQueue()
        // A navigation prompt or buffering suppresses isPlaying without cancelling playback intent.
        // Keep those foreground sessions alive so focus return can resume the same song.
        val continuing = ::player.isInitialized && player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        if (!isPlaybackOngoing || !continuing) pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        repository.removeListener(libraryListener)
        if (::artworkCache.isInitialized) artworkCache.close()
        if (::preloader.isInitialized) preloader.release()
        if (::player.isInitialized) persistQueue()
        restoring = true
        if (::player.isInitialized) player.removeListener(playerListener)
        flymeBridge?.close()
        flymeBridge = null
        session?.release()
        session = null
        if (::player.isInitialized) player.release()
        SpectrumAudioTap.reset()
        super.onDestroy()
    }

    private fun isOwnController(controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid() && controller.packageName == packageName

    // MediaSessionService uses this internal placeholder when an inactive session receives a
    // hardware PLAY intent. Real controller connections still pass the stricter onConnect policy.
    private fun isLegacyBootstrap(controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == -1 && controller.packageName == "android.media.session.MediaController"

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            if (!isOwnController(controller) && !controller.isTrusted) return MediaSession.ConnectionResult.reject()
            val commands = SessionCommands.Builder()
            if (isOwnController(controller)) PlaybackProtocol.actions.forEach {
                commands.add(SessionCommand(it, Bundle.EMPTY))
            }
            // No controller can submit arbitrary file/HTTP URIs or alter the private library queue.
            val playerCommands = Player.Commands.Builder()
                .addAllCommands()
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .remove(Player.COMMAND_SET_MEDIA_ITEM)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands.build())
                .setAvailablePlayerCommands(playerCommands).build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            if (!isOwnController(controller)) return result(SessionResult.RESULT_ERROR_PERMISSION_DENIED)
            try {
                when (customCommand.customAction) {
                    PlaybackProtocol.PLAY_QUEUE -> {
                        val ids = args.getLongArray(PlaybackProtocol.IDS) ?: return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                        val tracks = ids.map(repository::resolveTrack).filterNotNull()
                        if (tracks.isEmpty()) { setError("队列中没有可播放的歌曲"); return result(SessionResult.RESULT_ERROR_BAD_VALUE) }
                        val requested = args.getInt(PlaybackProtocol.INDEX).coerceIn(0, ids.lastIndex)
                        val selectedId = ids[requested]
                        val index = tracks.indexOfFirst { it.id == selectedId }
                        if (index < 0) {
                            setError("选择的歌曲已移除，请从音乐库重新选择")
                            return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                        }
                        replaceQueue(tracks, index)
                    }
                    PlaybackProtocol.TOGGLE -> if (player.playWhenReady) pause() else resumeCurrent()
                    PlaybackProtocol.PREVIOUS -> neighbour(false)
                    PlaybackProtocol.NEXT -> neighbour(true)
                    PlaybackProtocol.SEEK -> seek(args.getLong(PlaybackProtocol.POSITION))
                    PlaybackProtocol.MODE -> {
                        val requested = PlayMode.entries.firstOrNull { it.name == args.getString(PlaybackProtocol.MODE_VALUE) }
                            ?: return result(SessionResult.RESULT_ERROR_BAD_VALUE)
                        setMode(requested)
                    }
                    PlaybackProtocol.JUMP -> select(args.getInt(PlaybackProtocol.INDEX), 0, true)
                    else -> return result(SessionResult.RESULT_ERROR_NOT_SUPPORTED)
                }
                return result(SessionResult.RESULT_SUCCESS)
            } catch (_: SecurityException) {
                pause(); setError("音乐目录授权已失效，请在来源管理中重新授权")
                repository.refreshSourceAvailability()
                return result(SessionResult.RESULT_ERROR_PERMISSION_DENIED)
            } catch (_: IllegalArgumentException) {
                return result(SessionResult.RESULT_ERROR_BAD_VALUE)
            }
        }

        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
            Futures.immediateFuture(mediaItems.mapNotNull { item ->
                item.mediaId.toLongOrNull()?.let(repository::resolveTrack)?.let(::mediaItem)
            })

        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo):
            ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val saved = PlaybackQueueLogic.restore(repository.restoredQueue()) { repository.resolveTrack(it) != null }
            val tracks = saved.trackIds.mapNotNull(repository::resolveTrack)
            val current = tracks.getOrNull(saved.index)
            if (current == null || !current.available) {
                return Futures.immediateFailedFuture(IllegalStateException("Saved music source is unavailable"))
            }
            // Called for an explicit controller PLAY request, never a boot or library scan event.
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                tracks.map(::mediaItem), saved.index,
                PlaybackQueueLogic.boundPosition(saved.positionMs, current.durationMs)))
        }
    }

    private fun result(code: Int): ListenableFuture<SessionResult> = Futures.immediateFuture(SessionResult(code))

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (restoring || changingQueue || mediaItem == null) return
            val track = mediaItem.mediaId.toLongOrNull()?.let(repository::resolveTrack)
            when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> playCounts.begin(track?.id)
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> playCounts.begin(track?.id, forceNewCycle = false)
            }
            if (track == null || !track.available) {
                pause(); setError("音乐来源已断开，请连接后点击播放")
            } else {
                refreshCurrentArtwork()
                setError(null)
            }
            persistQueue()
            updatePreload()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePreload()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo, reason: Int) {
            if (restoring || changingQueue || mode != PlayMode.SHUFFLE) return
            if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION || player.mediaItemCount < 2) return
            // Auto-advance past the end of a shuffled cycle wraps to its first song. Regenerate the
            // order here so consecutive cycles never play the identical list.
            if (PlaybackQueueLogic.completedShuffleCycle(oldPosition.mediaItemIndex,
                    newPosition.mediaItemIndex, player.mediaItemCount,
                    player.shuffleOrder.firstIndex, player.shuffleOrder.lastIndex)) reshuffle()
        }

        override fun onPlayerError(error: PlaybackException) {
            pause()
            val current = player.currentMediaItem?.mediaId?.toLongOrNull()?.let(repository::resolveTrack)
            val remote = current != null && RemoteLibrary.isRemoteTrack(current)
            val status = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            setError(when {
                current != null && !current.available -> "音乐来源已断开，请连接后点击播放"
                remote && (status == 401 || status == 403) -> "在线音乐库授权失效，请更新令牌"
                remote && (status == 404 || status == 410) -> "在线音乐曲目不存在或已被移除"
                remote && status != null -> "在线音乐服务暂时不可用，请稍后点击播放重试"
                remote -> when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "在线音乐库授权失效，请更新令牌"
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "在线音乐曲目不存在或已被移除"
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "在线音乐加载失败，请检查网络后重试"
                    else -> "在线音乐加载失败，请检查网络、令牌或歌曲状态后重试"
                }
                else -> when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "音乐目录授权已失效，请重新授权"
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "音乐文件不可访问，请检查来源连接或重新扫描"
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "这首歌曲无法解码，请检查文件是否损坏或格式是否支持"
                    else -> "播放失败，请检查音乐文件与来源连接后重试"
                }
            })
            repository.refreshSourceAvailability()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) persistQueue()
            recordCurrentPlay()
            publishFlymeState()
        }
    }

    private fun replaceQueue(tracks: List<Track>, index: Int) {
        changingQueue = true
        playCounts.begin(tracks[index].id)
        try {
            player.pause()
            player.setMediaItems(tracks.map(::mediaItem), index, 0)
            thumbnailIndex = C.INDEX_UNSET
            reshuffle()
        } finally { changingQueue = false }
        refreshCurrentArtwork()
        resumeCurrent()
        persistQueue()
    }

    private fun resumeCurrent() {
        val id = player.currentMediaItem?.mediaId?.toLongOrNull() ?: run {
            setError("请先从音乐库选择歌曲"); return
        }
        repository.refreshSourceAvailability()
        val track = repository.resolveTrack(id)
        if (track == null || !track.available) {
            pause(); setError("音乐来源不可用，请连接U盘或重新授权目录后播放"); return
        }
        refreshItem(player.currentMediaItemIndex, track)
        setError(null)
        if (player.playbackState == Player.STATE_ENDED) {
            playCounts.begin(id)
            player.seekTo(0)
        }
        if (player.playbackState == Player.STATE_IDLE || player.playerError != null) player.prepare()
        player.play()
        persistQueue()
    }

    private fun pause() {
        player.pause()
        if (::preloader.isInitialized) preloader.clear()
        persistQueue()
    }

    private fun seek(positionMs: Long) {
        val track = player.currentMediaItem?.mediaId?.toLongOrNull()?.let(repository::resolveTrack) ?: return
        val duration = if (player.duration != C.TIME_UNSET && player.duration > 0) player.duration else track.durationMs
        player.seekTo(PlaybackQueueLogic.boundPosition(positionMs, duration))
        persistQueue()
    }

    private fun select(index: Int, positionMs: Long, startPlaying: Boolean, newActivation: Boolean = true) {
        if (index !in 0 until player.mediaItemCount) return
        val track = player.getMediaItemAt(index).mediaId.toLongOrNull()?.let(repository::resolveTrack)
        changingQueue = true
        if (newActivation || index != player.currentMediaItemIndex) playCounts.begin(track?.id)
        try {
            player.pause()
            if (track != null && index != player.currentMediaItemIndex) refreshItem(index, track)
            player.seekTo(index, PlaybackQueueLogic.boundPosition(positionMs, track?.durationMs ?: 0))
        } finally { changingQueue = false }
        refreshCurrentArtwork()
        if (track == null || !track.available) setError("音乐来源不可用，请连接后点击播放")
        else if (startPlaying) resumeCurrent() else setError(null)
        persistQueue()
    }

    private fun neighbour(forward: Boolean) {
        if (player.mediaItemCount == 0) return
        val playing = player.playWhenReady
        // Pressing next on the last song of a shuffled cycle would wrap to the start of the same
        // order; reshuffle first so the next cycle is a different list.
        if (forward && mode == PlayMode.SHUFFLE && player.mediaItemCount > 1 &&
            player.currentMediaItemIndex == player.shuffleOrder.lastIndex) reshuffle()
        val shuffled = if (forward) player.nextMediaItemIndex else player.previousMediaItemIndex
        val index = if (mode == PlayMode.SHUFFLE && shuffled != C.INDEX_UNSET) shuffled
            else PlaybackQueueLogic.sequentialNeighbour(player.currentMediaItemIndex, player.mediaItemCount, forward)
        select(index, 0, playing)
    }

    private fun setMode(value: PlayMode) {
        val enteringShuffle = value == PlayMode.SHUFFLE && mode != PlayMode.SHUFFLE
        mode = value
        applyMode()
        // ExoPlayer keeps one shuffled order per queue. Turning shuffle on again without rebuilding
        // it would replay the exact same sequence, which users report as shuffle being "fixed".
        if (enteringShuffle) reshuffle()
        publishExtras()
        persistQueue()
        updatePreload()
    }

    /** Replaces ExoPlayer's current shuffle order with a freshly randomized one for the queue. */
    private fun reshuffle() {
        if (!::player.isInitialized || player.mediaItemCount == 0) return
        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(player.mediaItemCount))
        if (::preloader.isInitialized) updatePreload()
    }

    private fun applyMode() {
        player.shuffleModeEnabled = mode == PlayMode.SHUFFLE
        player.repeatMode = when (mode) {
            PlayMode.SEQUENTIAL -> Player.REPEAT_MODE_OFF
            PlayMode.SHUFFLE -> Player.REPEAT_MODE_ALL
            PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
        }
    }

    private fun onLibraryChanged() {
        if (session == null || !::player.isInitialized) return
        val currentId = player.currentMediaItem?.mediaId?.toLongOrNull()
        val current = currentId?.let(repository::resolveTrack)
        if (currentId != null && (current == null || !current.available)) {
            pause(); setError("音乐来源已断开，请连接后点击播放")
        }
        for (i in 0 until player.mediaItemCount) {
            if (i == player.currentMediaItemIndex) continue
            player.getMediaItemAt(i).mediaId.toLongOrNull()?.let(repository::resolveTrack)?.let { refreshItem(i, it) }
        }
        refreshCurrentArtwork()
        // Reconnecting the disk deliberately leaves playback paused until the user resumes it.
        publishExtras()
        updatePreload()
    }

    private fun updatePreload() {
        if (!::preloader.isInitialized || restoring || !::player.isInitialized) return
        if (!player.isPlaying || player.mediaItemCount <= 1) {
            preloader.clear()
            return
        }
        val count = player.mediaItemCount
        val shuffleOrder = if (mode == PlayMode.SHUFFLE) player.shuffleOrder else null
        val indices = PlaybackQueueLogic.upcomingIndices(
            currentIndex = player.currentMediaItemIndex,
            count = count,
            mode = mode,
            ahead = PRELOAD_AHEAD_COUNT,
            shuffleNext = { index -> shuffleOrder?.getNextIndex(index)?.takeIf { it >= 0 } },
            shuffleFirst = shuffleOrder?.firstIndex,
        )
        val targets = indices.mapNotNull { index ->
            player.getMediaItemAt(index).mediaId.toLongOrNull()?.let(repository::resolveTrack)
        }.filter { it.available && RemoteLibrary.isRemoteTrack(it) }
        preloader.setTargets(targets)
    }

    private fun refreshItem(index: Int, track: Track) {
        if (index !in 0 until player.mediaItemCount) return
        val old = player.getMediaItemAt(index)
        val current = index == player.currentMediaItemIndex
        // Play-count updates and remote scan progress publish the library frequently. Avoid
        // re-opening every JPEG on the player thread. Recheck its exact version on activation.
        if (!current && old.mediaMetadata.run {
                title == track.title && artist == track.artist && albumTitle == track.album &&
                    durationMs == track.durationMs.takeIf { it > 0 } &&
                    (artworkUri == null) == (track.coverPath == null)
            } && old.localConfiguration?.uri?.toString() == track.contentUri &&
            old.localConfiguration?.mimeType == track.mimeType.takeIf { it.isNotBlank() && RemoteLibrary.isRemoteTrack(track) }
        ) return
        var updated = mediaItem(track)
        if (current) {
            val data = artworkCache.cachedData(updated.mediaMetadata.artworkUri)
            if (data != null) updated = withThumbnail(updated, data)
            thumbnailIndex = if (data == null) C.INDEX_UNSET else index
        }
        if (old == updated) return
        val currentUriChanged = current &&
            old.localConfiguration?.uri != updated.localConfiguration?.uri
        replaceItem(index, updated, if (currentUriChanged) track else null)
    }

    private fun withThumbnail(item: MediaItem, data: ByteArray?): MediaItem =
        item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
            .setArtworkData(data, data?.let { MediaMetadata.PICTURE_TYPE_FRONT_COVER }).build()).build()

    private fun replaceItem(index: Int, updated: MediaItem, changedSource: Track? = null) {
        val position = player.currentPosition
        val wasChanging = changingQueue
        changingQueue = true
        try {
            player.replaceMediaItem(index, updated)
            // A different tree grant can represent the same file. Keep its exact playback position.
            if (changedSource != null) player.seekTo(index, PlaybackQueueLogic.boundPosition(position, changedSource.durationMs))
        } finally {
            changingQueue = wasChanging
        }
    }

    private fun mediaItem(track: Track): MediaItem {
        val metadata = MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist)
            .setAlbumTitle(track.album).setIsPlayable(true).setIsBrowsable(false)
            .setDisplayTitle(track.title).setSubtitle(track.artist).setDescription(track.album)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        if (track.durationMs > 0) metadata.setDurationMs(track.durationMs)
        // Queue entries carry a public, read-only URI. refreshItem adds a small thumbnail only
        // to the current item so large queues do not inflate binder traffic or decoded bitmaps.
        MusicArtworkProvider.artworkUri(this, track)?.let(metadata::setArtworkUri)
        val builder = MediaItem.Builder().setMediaId(track.id.toString()).setUri(track.contentUri)
        if (RemoteLibrary.isRemoteTrack(track) && track.mimeType.isNotBlank()) builder.setMimeType(track.mimeType)
        return builder.setMediaMetadata(metadata.build()).build()
    }

    private fun refreshCurrentArtwork() {
        // Only the current entry can own a thumbnail. A transition needs one removal at most.
        val previous = thumbnailIndex
        if (previous != player.currentMediaItemIndex && previous in 0 until player.mediaItemCount) {
            thumbnailIndex = C.INDEX_UNSET
            val item = player.getMediaItemAt(previous)
            if (item.mediaMetadata.artworkData != null) replaceItem(previous, withThumbnail(item, null))
        }
        val current = player.currentMediaItem?.mediaId?.toLongOrNull()?.let(repository::resolveTrack) ?: return
        refreshItem(player.currentMediaItemIndex, current)
        val uri = player.currentMediaItem?.mediaMetadata?.artworkUri ?: return
        artworkCache.load(current, uri) { data ->
            if (session == null) return@load
            val item = player.currentMediaItem ?: return@load
            if (item.mediaId != current.id.toString() || item.mediaMetadata.artworkUri != uri ||
                item.mediaMetadata.artworkData != null) return@load
            thumbnailIndex = player.currentMediaItemIndex
            replaceItem(thumbnailIndex, withThumbnail(item, data))
        }
    }

    private fun persistQueue() {
        if (restoring || changingQueue || !::player.isInitialized) return
        val ids = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).mediaId.toLongOrNull() }
        repository.saveQueue(SavedQueue(ids, player.currentMediaItemIndex.coerceAtLeast(0),
            player.currentPosition.coerceAtLeast(0), mode))
    }

    private fun recordCurrentPlay() {
        if (restoring || changingQueue) return
        val id = playCounts.onPlaying(player.currentMediaItem?.mediaId?.toLongOrNull(), player.isPlaying) ?: return
        repository.recordPlay(id)
    }

    private fun setError(message: String?) {
        if (errorMessage == message) return
        errorMessage = message
        publishExtras()
    }

    private fun publishExtras() {
        session?.setSessionExtras(Bundle().apply {
            putString(PlaybackProtocol.MODE_VALUE, mode.name)
            errorMessage?.let { putString(PlaybackProtocol.ERROR, it) }
        })
        publishFlymeState()
    }

    private fun flymeSnapshot(): FlymeMediaSnapshot {
        val track = player.currentMediaItem?.mediaId?.toLongOrNull()?.let(repository::resolveTrack)
        flymeAcceptsPlayback = track?.available == true
        val duration = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: track?.durationMs ?: 0
        return FlymeMediaSnapshot(
            title = track?.title.orEmpty(), artist = track?.artist.orEmpty(), album = track?.album.orEmpty(),
            durationMs = duration, positionMs = player.currentPosition.coerceAtLeast(0),
            playbackStatus = when {
                player.isPlaying -> 1
                player.playWhenReady && player.playbackState == Player.STATE_BUFFERING -> 3
                player.playWhenReady && player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE -> 2
                else -> 0
            },
            queueIndex = player.currentMediaItemIndex.coerceAtLeast(0),
            artworkUri = track?.let { player.currentMediaItem?.mediaMetadata?.artworkUri },
            uuid = track?.id?.toString().orEmpty(), launchIntent = launchPendingIntent,
            loopMode = when (mode) { PlayMode.REPEAT_ONE -> 1; PlayMode.SHUFFLE -> 2; else -> 0 },
            collected = track?.let { repository.isFavorite(it.id) } == true, hasTrack = track != null,
        )
    }

    private fun publishFlymeState(requestActiveSource: Boolean = false) {
        val bridge = flymeBridge ?: return
        if (restoring || changingQueue || !::player.isInitialized) return
        val wanted = player.playWhenReady &&
            player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
        bridge.update(flymeSnapshot(), requestActiveSource = wanted && (requestActiveSource || !flymeWantedPlayback))
        flymeWantedPlayback = wanted
    }

    /** Vendor callbacks arrive on Binder threads; the same sole player handles all controls. */
    private fun acceptFlymeCommand(command: FlymeMediaCommand): Boolean {
        val kind = command.kind
        if (kind == FlymeMediaCommand.Kind.FOCUS_CHANGED) return true
        if (kind == FlymeMediaCommand.Kind.SOURCE_SELECTED && command.value != FlymeMediaProtocol.SOURCE_ONLINE) return false
        if (kind == FlymeMediaCommand.Kind.MODE && command.value !in 0..3) return false
        // Admission uses the published immutable snapshot. The main-thread handlers recheck
        // file availability so an unplug between callback and execution cannot start audio.
        if (flymeBridge == null) return false
        if (kind in listOf(FlymeMediaCommand.Kind.PLAY, FlymeMediaCommand.Kind.SOURCE_SELECTED,
                FlymeMediaCommand.Kind.REPLAY) && !flymeAcceptsPlayback) return false
        handler.post {
            if (session == null) return@post
            getSharedPreferences("flyme_media", MODE_PRIVATE).edit()
                .putString("lastCommand", kind.name).putLong("lastCommandAt", System.currentTimeMillis()).apply()
            when (kind) {
                FlymeMediaCommand.Kind.PLAY, FlymeMediaCommand.Kind.SOURCE_SELECTED -> resumeCurrent()
                FlymeMediaCommand.Kind.PAUSE -> pause()
                FlymeMediaCommand.Kind.NEXT -> neighbour(true)
                FlymeMediaCommand.Kind.PREVIOUS -> neighbour(false)
                FlymeMediaCommand.Kind.FORWARD -> seek(player.currentPosition + 10_000)
                FlymeMediaCommand.Kind.REWIND -> seek(player.currentPosition - 10_000)
                FlymeMediaCommand.Kind.SEEK -> seek(command.positionMs)
                FlymeMediaCommand.Kind.REPLAY -> {
                    playCounts.begin(player.currentMediaItem?.mediaId?.toLongOrNull())
                    seek(0); resumeCurrent()
                }
                FlymeMediaCommand.Kind.STOP -> { pause(); player.stop(); persistQueue() }
                FlymeMediaCommand.Kind.MODE -> setMode(when (command.value) {
                    1 -> PlayMode.REPEAT_ONE
                    2 -> PlayMode.SHUFFLE
                    3 -> PlayMode.entries[(mode.ordinal + 1) % PlayMode.entries.size]
                    else -> PlayMode.SEQUENTIAL
                })
                FlymeMediaCommand.Kind.SELECT -> {
                    val index = (0 until player.mediaItemCount).firstOrNull {
                        player.getMediaItemAt(it).mediaId == command.mediaId
                    }
                    if (index != null) select(index, 0, true)
                }
                FlymeMediaCommand.Kind.COLLECT -> {
                    player.currentMediaItem?.mediaId?.toLongOrNull()?.let { id ->
                        if ((command.mediaId == null || command.mediaId == id.toString()) &&
                            repository.isFavorite(id) != (command.value != 0)) repository.toggleFavorite(id)
                    }
                }
                FlymeMediaCommand.Kind.SOURCE_CHANGED, FlymeMediaCommand.Kind.FOCUS_CHANGED -> Unit
            }
            // A source selection is an explicit request to reclaim the OEM media source even
            // when playWhenReady was already true. A source-change notification is only informational.
            publishFlymeState(requestActiveSource = kind == FlymeMediaCommand.Kind.SOURCE_SELECTED)
        }
        return true
    }

    /** Apply the same availability checks to notification, Bluetooth and system transport controls. */
    private inner class SafePlayer : ForwardingPlayer(SessionArtworkPlayer(player)) {
        override fun play() = resumeCurrent()
        override fun pause() = this@PlaybackService.pause()
        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) resumeCurrent() else this@PlaybackService.pause()
        }
        override fun prepare() {
            val track = player.currentMediaItem?.mediaId?.toLongOrNull()?.let(repository::resolveTrack)
            if (track?.available == true) { refreshItem(player.currentMediaItemIndex, track); player.prepare() }
            else setError("音乐来源不可用，请连接后点击播放")
        }
        override fun seekTo(positionMs: Long) = seek(positionMs)
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) = select(mediaItemIndex, positionMs, player.playWhenReady, newActivation = false)
        override fun seekToDefaultPosition() {
            // MediaSession rewinds an ended item before calling play(), which clears STATE_ENDED.
            if (player.playbackState == Player.STATE_ENDED) {
                playCounts.begin(player.currentMediaItem?.mediaId?.toLongOrNull())
            }
            seek(0)
        }
        override fun seekToDefaultPosition(mediaItemIndex: Int) = select(mediaItemIndex, 0, player.playWhenReady,
            newActivation = player.playbackState == Player.STATE_ENDED)
        override fun seekToNext() = neighbour(true)
        override fun seekToNextMediaItem() = neighbour(true)
        override fun seekToPrevious() = neighbour(false)
        override fun seekToPreviousMediaItem() = neighbour(false)
        override fun seekBack() = seek(player.currentPosition - player.seekBackIncrement)
        override fun seekForward() = seek(player.currentPosition + player.seekForwardIncrement)
        override fun setRepeatMode(repeatMode: Int) = setMode(when (repeatMode) {
            Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
            else -> if (player.shuffleModeEnabled) PlayMode.SHUFFLE else PlayMode.SEQUENTIAL
        })
        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) = setMode(
            if (shuffleModeEnabled) PlayMode.SHUFFLE else PlayMode.SEQUENTIAL)
        override fun stop() { player.stop(); persistQueue() }
    }
}
