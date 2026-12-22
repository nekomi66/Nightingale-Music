package com.music.nightingale.playback.cast

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Google Cast / Play Services has been removed from this build.
 * The API surface is kept as a no-op so the player and output UI stay intact,
 * but no cast routes are discovered or connected.
 */
object CastController {
    data class Device(
        val id: String,
        val name: String,
        val connecting: Boolean = false,
        val connected: Boolean = false,
    )

    data class State(
        val supported: Boolean = false,
        val devices: List<Device> = emptyList(),
        val connectedName: String? = null,
        val connecting: Boolean = false,
    ) {
        val casting: Boolean get() = false
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _volume = MutableStateFlow(1f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    fun ensureStarted(context: Context) = Unit
    fun attach(target: CastPlayback) = Unit
    fun detach(target: CastPlayback) = Unit
    fun discover(active: Boolean): () -> Unit = {}
    fun connect(deviceId: String) = Unit
    fun disconnect(resumeHere: Boolean) = Unit
    fun setVolume(level: Float) = Unit
}
