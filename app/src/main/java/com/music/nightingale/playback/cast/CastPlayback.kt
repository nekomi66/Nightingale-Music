package com.music.nightingale.playback.cast

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope

/** A stream a remote receiver could open by itself: a URL and what it holds. */
class CastStream(val url: String, val mimeType: String)

/** Told when a remote receiver changes something the session player reports as its own. */
interface CastSink {
    fun onRemotePlaybackChanged()
    fun onRemoteRouteChanged()
    fun onRemoteVolumeChanged()
}

/**
 * Google Cast has been removed from this build, so nothing is ever sent to a
 * receiver. The class stays as an inert [RemoteSpeaker] so the playback
 * service's speaker plumbing keeps one uniform shape.
 */
class CastPlayback(
    @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
    @Suppress("UNUSED_PARAMETER") localPlayer: () -> ExoPlayer?,
    @Suppress("UNUSED_PARAMETER") resolve: suspend (MediaItem) -> CastStream?,
    @Suppress("UNUSED_PARAMETER") say: (Int) -> Unit,
) : RemoteSpeaker {
    override var sink: CastSink? = null
    override val active: Boolean = false
    override val playWhenReady: Boolean = false
    override val isPlaying: Boolean = false
    override val playbackState: Int = Player.STATE_IDLE
    override val positionMs: Long = 0L
    override val durationMs: Long = C.TIME_UNSET
    override val deviceVolume: Int = 0

    fun onConnectFailed() = Unit
    fun release() = Unit

    override fun play() = Unit
    override fun pause() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun setVolume(fraction: Float) = Unit
    override fun onLocalTransition(item: MediaItem?, reason: Int) = Unit
    override fun onLocalQueueChanged() = Unit
    override fun onLocalRepeatChanged(repeatMode: Int) = Unit
    override fun onLocalStartedPlaying(player: Player) = Unit

    companion object {
        fun mimeTypeOf(uri: Uri): String {
            uri.getQueryParameter("mime")?.takeIf { it.isNotBlank() }?.let { return it }
            val path = uri.lastPathSegment?.lowercase().orEmpty()
            return when {
                path.endsWith(".flac") -> "audio/flac"
                path.endsWith(".mp3") -> "audio/mpeg"
                path.endsWith(".ogg") || path.endsWith(".opus") -> "audio/ogg"
                path.endsWith(".wav") -> "audio/wav"
                path.endsWith(".mpd") -> "application/dash+xml"
                path.endsWith(".m3u8") -> "application/x-mpegurl"
                else -> "audio/mp4"
            }
        }
    }
}
