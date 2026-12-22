package com.music.nightingale.wear

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import com.music.nightingale.playback.cast.NoSpeaker
import com.music.nightingale.playback.cast.RemoteSpeaker
import com.music.nightingale.widget.MediaWidgetSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wear OS sync relied on Google Play Services' Wearable Data Layer, which has
 * been removed from this build. The public surface remains as no-ops so the
 * playback service's output routing stays one uniform shape.
 */
object WearBridge {
    private val _watchSession = MutableStateFlow(false)
    val watchSession: StateFlow<Boolean> = _watchSession.asStateFlow()

    private val _watchOutput = MutableStateFlow(WatchOutputState())
    val watchOutput: StateFlow<WatchOutputState> = _watchOutput.asStateFlow()

    fun attachStreams(@Suppress("UNUSED_PARAMETER") factory: DataSource.Factory?) = Unit

    fun refreshWatchOutput(@Suppress("UNUSED_PARAMETER") context: Context) = Unit
    fun selectWatchOutput() = Unit
    fun leaveWatchOutput() = Unit
    fun setWatchVolume(@Suppress("UNUSED_PARAMETER") fraction: Float) = Unit

    fun createSpeaker(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
        @Suppress("UNUSED_PARAMETER") localPlayer: () -> ExoPlayer?,
        @Suppress("UNUSED_PARAMETER") onChanged: () -> Unit,
    ): RemoteSpeaker = NoSpeaker

    fun releaseSpeaker() = Unit

    internal fun publish(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") snapshot: MediaWidgetSnapshot,
        @Suppress("UNUSED_PARAMETER") player: Player,
        @Suppress("UNUSED_PARAMETER") playing: Boolean?,
    ) = Unit

    internal fun republish(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") player: Player,
    ) = Unit
}
