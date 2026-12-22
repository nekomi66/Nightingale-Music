package com.music.nightingale.data.innertube

import java.io.IOException

/**
 * YouTube Music stream resolution is intentionally disabled in this build.
 * Playback uses Netease Cloud Music, Bilibili, Navidrome/OpenSubsonic, Addons,
 * SMB/WebDAV, and local library sources instead.
 */
object StreamResolver {
    @Volatile
    var maxKbps: () -> Int = { Int.MAX_VALUE }

    @Volatile
    var premiumAudio: () -> Boolean = { false }

    class PermanentlyUnplayableException(reason: String) : IOException(reason)

    class Stream(
        val url: String,
        val kbps: Int,
        val mimeType: String,
        val loudnessDb: Double? = null,
    ) {
        val downloadExtension: String
            get() = when {
                mimeType.contains("flac", ignoreCase = true) -> "flac"
                mimeType.contains("mp4", ignoreCase = true) || mimeType.contains("m4a", ignoreCase = true) -> "m4a"
                mimeType.contains("mpeg", ignoreCase = true) || mimeType.contains("mp3", ignoreCase = true) -> "mp3"
                else -> "webm"
            }

        val downloadMimeType: String
            get() = mimeType.substringBefore(';').trim().ifBlank { "audio/mp4" }
    }

    fun forgetResolved() {}

    suspend fun resolve(videoId: String): String {
        throw PermanentlyUnplayableException("YouTube Music playback has been removed in this build")
    }

    suspend fun resolveForDownload(
        videoId: String,
        maxKbps: Int = Int.MAX_VALUE,
        requireM4a: Boolean = false,
    ): Stream {
        throw PermanentlyUnplayableException("YouTube Music downloads have been removed in this build")
    }

    fun loudnessDbFor(videoId: String): Double? = null

    fun knownUnplayable(videoId: String): String? = "YouTube Music playback is disabled"

    fun onSessionChanged() {
        InnerTubeXResolver.onSessionChanged()
    }

    fun mediaHeadersFor(url: String): Map<String, String> = emptyMap()

    suspend fun signatureTimestamp(videoId: String): Int? = null

    fun onPlaybackRefused(url: String, responseCode: Int) {}

    fun isLiveUrl(url: String): Boolean = false

    suspend fun contentLength(videoId: String): Long? = null
}
