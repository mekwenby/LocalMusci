package com.mek.carmusic

import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * ExoPlayer may merge a multi-megabyte embedded picture into the current metadata even
 * when the queue contains only our small thumbnail. Limit the state feeding both the
 * session getter and onMediaMetadataChanged, keeping audio and transport controls intact.
 */
@UnstableApi
internal class SessionArtworkPlayer(player: Player) : ForwardingSimpleBasePlayer(player) {
    override fun getState(): State {
        val state = super.getState()
        val merged = state.currentMetadata
        val picture = merged.artworkData ?: return state
        val item = player.currentMediaItem?.mediaMetadata
        val thumbnail = item?.artworkData?.takeIf { it.size <= MediaArtworkCache.MAX_THUMBNAIL_BYTES }
        if (picture.size <= MediaArtworkCache.MAX_THUMBNAIL_BYTES &&
            (item?.artworkUri == null || picture.contentEquals(thumbnail))) return state
        val bounded = merged.buildUpon()
            .setArtworkData(thumbnail, thumbnail?.let { MediaMetadata.PICTURE_TYPE_FRONT_COVER })
            .setArtworkUri(item?.artworkUri)
            .build()
        return state.buildUpon().setPlaylist(state.timeline, state.currentTracks, bounded).build()
    }
}
