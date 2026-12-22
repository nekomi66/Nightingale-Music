package com.music.nightingale.data.innertube

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/**
 * YouTube Music extraction is intentionally removed in this build.
 * Retains lightweight no-op contracts so non-YouTube subsystems compile cleanly.
 */
object InnerTubeXResolver {

    class Extracted(
        val videoId: String,
        val url: String,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double?,
        val clientName: String,
        val profileId: String,
        val headers: Map<String, String>,
    )

    class VideoStream(
        val videoId: String,
        val url: String,
        val width: Int,
        val height: Int,
        val mimeType: String,
        val headers: Map<String, String>,
        val heights: List<Int>,
        val profileId: String,
    ) {
        val aspect: Float get() = if (height > 0) width.toFloat() / height else 0f
    }

    interface ConfigStore {
        fun getString(key: String): String?
        fun getLong(key: String): Long?
        fun putString(key: String, value: String)
        fun putLong(key: String, value: Long)
    }

    @Volatile
    var debugLogging: Boolean = false

    private val _sessionGeneration = MutableStateFlow(0)
    val sessionGeneration: StateFlow<Int> = _sessionGeneration.asStateFlow()

    fun init(filesDir: File, store: ConfigStore, poTokenProvider: Any? = null) {
        // YouTube Music extraction disabled.
    }

    suspend fun extract(
        videoId: String,
        maxKbps: Int,
        skipClients: Set<String> = emptySet(),
        requireM4a: Boolean = false,
        uploaded: Boolean = false,
        premium: Boolean = false,
    ): Extracted? = null

    suspend fun extractVideo(
        videoId: String,
        maxHeight: Int,
        skipClients: Set<String> = emptySet(),
        ageRestricted: Boolean = false,
    ): VideoStream? = null

    fun onVideoRefused() {}

    fun headersFor(url: String): Map<String, String>? = null

    fun onRefused(url: String): String? = null

    fun exclude(videoId: String, profileId: String) {}

    fun onSessionChanged() {
        _sessionGeneration.update { it + 1 }
    }
}
