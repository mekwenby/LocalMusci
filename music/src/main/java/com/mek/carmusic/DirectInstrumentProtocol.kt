package com.mek.carmusic

import android.net.Uri
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException

/** Independent implementation of the vehicle's observed media display Parcel contract. */
internal object DirectInstrumentProtocol {
    const val SERVICE_PACKAGE = "com.autolink.diminteraction"
    const val SERVICE_CLASS = "com.autolink.diminteraction.DIMMediaInteractioncService"
    const val DESCRIPTOR = "com.autolink.adapterbinder.IDimMediaInteractioncService"
    private const val SOURCE_ONLINE = 6

    /** A normal return confirms submission only; the interface has no rendering acknowledgement. */
    fun send(
        remote: IBinder,
        snapshot: FlymeMediaSnapshot,
        artworkFileUri: Uri?,
        muteState: Int,
        maySend: () -> Boolean = { true },
    ): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Instrument Binder work requires a worker" }
        require(snapshot.hasTrack) { "No instrument track" }
        require(muteState in 0..1) { "Instrument mute must reflect the observed media state" }
        require(artworkFileUri == null || artworkFileUri.scheme == "file") { "Instrument artwork requires a file URI" }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(1) // Non-null PlayMediaInfo, followed directly by its 22 fields.
            data.writeInt(SOURCE_ONLINE)
            data.writeString(snapshot.uuid.take(4096))
            data.writeInt(muteState) // Mirror the current media mute state, as the OEM adapter does.
            data.writeString(snapshot.title.take(4096))
            data.writeString(snapshot.album.take(4096))
            data.writeString(snapshot.artist.take(4096))
            data.writeString(artworkFileUri?.path.orEmpty())
            // This field uses writeParcelable, including the Parcelable class name.
            // It is distinct from the presence-int + Uri.writeToParcel OEM media getter.
            data.writeParcelable(artworkFileUri, 0)
            data.writeString("") // next_artwork
            data.writeString(snapshot.currentLyric.take(4096))
            data.writeString(snapshot.lyric.take(65536))
            data.writeString("") // lyric_url
            data.writeLong(snapshot.durationMs.coerceAtLeast(0))
            data.writeLong(snapshot.positionMs.coerceAtLeast(0))
            data.writeInt(if (snapshot.collected) 1 else 0)
            data.writeInt(snapshot.loopMode.takeIf { it in 0..2 } ?: -1)
            data.writeString("") // media_path: this display transport does not need audio access.
            data.writeInt(if (snapshot.playbackStatus == 1 || snapshot.playbackStatus == 3) 1 else 0)
            data.writeInt(snapshot.queueIndex.coerceAtLeast(0))
            data.writeString("") // radio_frequency
            data.writeInt(-1) // radio_mode
            data.writeString("") // radio_station_name
            data.writeInt(0) // reserved; all observed SDK operations use the same value.
            // A source change can arrive while artwork or this Parcel is being prepared.
            if (!maySend()) return false
            if (!remote.transact(1, data, reply, 0)) throw RemoteException("Instrument transaction unsupported")
            reply.readException()
            return true
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
