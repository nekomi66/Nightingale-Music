package com.music.nightingale.data.sources

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Guards against 30s/33s/60s VIP trial clips leaking into playback or downloads,
 * provides a unified cross-platform audio quality ranking score, and remembers
 * per-session `(mediaId, configId)` pairs whose decoded output turned out to be
 * a truncated trial so the resolver automatically switches platforms.
 */
object StreamTrialGuard {

    private val blacklistedSources = ConcurrentHashMap<String, MutableSet<String>>()

    /** Marks [configId] as having served a trial/truncated copy of [mediaId] for this session. */
    fun blacklist(mediaId: String, configId: String) {
        if (mediaId.isBlank() || configId.isBlank()) return
        val set = blacklistedSources.computeIfAbsent(mediaId) {
            Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        }
        set.add(configId)
    }

    /** Sources that already failed the full-length check for [mediaId] in this session. */
    fun blacklistedFor(mediaId: String?): Set<String> {
        if (mediaId.isNullOrBlank()) return emptySet()
        return blacklistedSources[mediaId]?.toSet().orEmpty()
    }

    fun isBlacklisted(mediaId: String?, configId: String?): Boolean {
        if (mediaId.isNullOrBlank() || configId.isNullOrBlank()) return false
        return blacklistedSources[mediaId]?.contains(configId) == true
    }

    fun clearBlacklist(mediaId: String) {
        blacklistedSources.remove(mediaId)
    }

    /**
     * Returns true when a stream looks like a VIP preview/trial clip rather than
     * the full recording.
     */
    fun isLikelyTrial(
        isPreview: Boolean,
        actualDurationSec: Int? = null,
        expectedDurationSec: Int? = null,
        fileSizeBytes: Long? = null,
        format: StreamFormat = StreamFormat(),
    ): Boolean {
        if (isPreview) return true

        val actual = actualDurationSec?.takeIf { it > 0 }
        val expected = expectedDurationSec?.takeIf { it > 0 }

        if (actual != null && expected != null && expected >= 75) {
            // Classic 30s / 33s / 45s VIP preview on a full-length song
            if (actual <= 48) return true
            // 60s trial clip on a >= 110s song
            if (expected >= 110 && actual <= 65) return true
            // General truncation guard: less than 55% of expected length
            if (actual < (expected * 0.55).toInt()) return true
        }

        // Even without expected duration, a 28-35s file under 700 KB is overwhelmingly a VIP trial
        if (actual != null && expected == null && actual in 28..35 && fileSizeBytes != null && fileSizeBytes in 1L..700_000L) {
            return true
        }

        if (fileSizeBytes != null && fileSizeBytes > 0L && expected != null && expected >= 75) {
            if (StreamLengthProbe.tooShort(fileSizeBytes, format, expected, slackSec = 10)) {
                return true
            }
        }
        return false
    }

    /** Whether [format] represents Hi-Res lossless (>= 24-bit or >= 88.2 kHz). */
    fun isHiRes(format: StreamFormat): Boolean {
        if (format.isLossless != true) return false
        return (format.bitDepth ?: 0) >= 24 || (format.sampleRateHz ?: 0) >= 88_200
    }

    /**
     * Higher score = better audio quality.
     * Order: Dolby Atmos (when preferred) > Hi-Res Lossless > CD Lossless > Lossy (by bitrate & codec efficiency).
     */
    fun qualityScore(format: StreamFormat, preferAtmos: Boolean = false): Int {
        if (format.isDolbyAtmos && preferAtmos) return 10_000
        if (format.isLossless == true) {
            val depth = format.bitDepth ?: 16
            val srKhz = (format.sampleRateHz ?: 44_100) / 1000
            val kbpsBonus = (format.kbps ?: 0).coerceIn(0, 5000) / 50
            return if (isHiRes(format)) {
                8_000 + depth * 20 + srKhz * 2 + kbpsBonus
            } else {
                6_000 + depth * 15 + srKhz + kbpsBonus
            }
        }
        if (format.isDolbyAtmos) return 5_500
        val kbps = (format.kbps ?: 128).coerceIn(32, 2000)
        val codecBonus = when (format.codec?.lowercase()) {
            "opus" -> 30
            "aac", "m4a", "mp4" -> 20
            "ogg", "vorbis" -> 15
            else -> 0
        }
        return 1_000 + kbps * 2 + codecBonus
    }
}
