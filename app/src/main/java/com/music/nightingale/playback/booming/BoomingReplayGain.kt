package com.music.nightingale.playback.booming

import android.content.Context
import android.net.Uri
import android.util.LruCache
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.kyant.taglib.TagLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import kotlin.math.log10
import kotlin.math.pow

enum class ReplayGainMode { OFF, TRACK, ALBUM }

data class ReplayGainInfo(
    val trackGainDb: Float? = null,
    val trackPeak: Float = 1f,
    val albumGainDb: Float? = null,
    val albumPeak: Float = 1f,
)

/**
 * Ported from BoomingMusic (GPL-3.0): Extracts ReplayGain & Opus R128 loudness tags
 * from local audio files via [TagLib] with an audio-thread-safe LRU cache.
 */
object ReplayGainTagExtractor {
    private val cache = LruCache<String, ReplayGainInfo>(128)
    private val DB_REGEX = Regex("""([+-]?\d+(?:\.\d+)?)""")

    fun peek(uri: String): ReplayGainInfo? = cache.get(uri)

    fun extract(context: Context, uriString: String): ReplayGainInfo {
        cache.get(uriString)?.let { return it }
        val info = runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val meta = TagLib.getMetadata(pfd.detachFd(), readPictures = false) ?: return@use ReplayGainInfo()
                val props = meta.propertyMap.entries.associate { (k, v) ->
                    k.uppercase() to v.firstOrNull().orEmpty()
                }
                val trackGain = parseDb(
                    props["REPLAYGAIN_TRACK_GAIN"] ?: props["----:COM.APPLE.ITUNES:REPLAYGAIN_TRACK_GAIN"],
                ) ?: parseR128(props["R128_TRACK_GAIN"])
                val albumGain = parseDb(
                    props["REPLAYGAIN_ALBUM_GAIN"] ?: props["----:COM.APPLE.ITUNES:REPLAYGAIN_ALBUM_GAIN"],
                ) ?: parseR128(props["R128_ALBUM_GAIN"])
                val trackPeak = (props["REPLAYGAIN_TRACK_PEAK"] ?: props["----:COM.APPLE.ITUNES:REPLAYGAIN_TRACK_PEAK"])
                    ?.toFloatOrNull()?.takeIf { it > 0f } ?: 1f
                val albumPeak = (props["REPLAYGAIN_ALBUM_PEAK"] ?: props["----:COM.APPLE.ITUNES:REPLAYGAIN_ALBUM_PEAK"])
                    ?.toFloatOrNull()?.takeIf { it > 0f } ?: 1f
                ReplayGainInfo(trackGain, trackPeak, albumGain, albumPeak)
            } ?: ReplayGainInfo()
        }.getOrDefault(ReplayGainInfo())
        cache.put(uriString, info)
        return info
    }

    private fun parseDb(raw: String?): Float? =
        raw?.let { DB_REGEX.find(it)?.groupValues?.get(1)?.toFloatOrNull() }

    private fun parseR128(raw: String?): Float? =
        raw?.trim()?.toFloatOrNull()?.let { (it / 256f) + 5f }
}

/**
 * Ported from BoomingMusic (GPL-3.0): Zero-GC Media3 [BaseAudioProcessor] applying
 * ReplayGain (Track / Album mode), Preamp, and peak-clipping protection.
 */
@UnstableApi
class ReplayGainAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var mode: ReplayGainMode = ReplayGainMode.OFF
        set(value) {
            field = value
            recomputeGain()
        }

    @Volatile
    var preAmpDb: Float = 0f
        set(value) {
            field = value.coerceIn(-12f, 12f)
            recomputeGain()
        }

    @Volatile
    var preAmpWithoutTagDb: Float = 0f
        set(value) {
            field = value.coerceIn(-12f, 12f)
            recomputeGain()
        }

    @Volatile
    private var currentInfo: ReplayGainInfo? = null

    @Volatile
    private var linearScale: Float = 1f

    private val _activeGainDb = MutableStateFlow(0f)
    val activeGainDb: StateFlow<Float> = _activeGainDb.asStateFlow()

    fun setTrackReplayGain(info: ReplayGainInfo?) {
        currentInfo = info
        recomputeGain()
    }

    private fun recomputeGain() {
        if (mode == ReplayGainMode.OFF) {
            linearScale = 1f
            _activeGainDb.value = 0f
            return
        }
        val info = currentInfo
        val rawGain = when (mode) {
            ReplayGainMode.TRACK -> info?.trackGainDb ?: info?.albumGainDb
            ReplayGainMode.ALBUM -> info?.albumGainDb ?: info?.trackGainDb
            ReplayGainMode.OFF -> null
        }
        val peak = when (mode) {
            ReplayGainMode.TRACK -> info?.trackPeak ?: 1f
            ReplayGainMode.ALBUM -> info?.albumPeak ?: 1f
            ReplayGainMode.OFF -> 1f
        }
        var targetDb = if (rawGain != null) rawGain + preAmpDb else preAmpWithoutTagDb
        // Clipping protection: ensure peak * 10^(targetDb/20) <= 1.0
        if (peak > 0f) {
            val maxSafeDb = (-20.0 * log10(peak.toDouble())).toFloat()
            if (targetDb > maxSafeDb) targetDb = maxSafeDb
        }
        targetDb = targetDb.coerceIn(-18f, 12f)
        _activeGainDb.value = targetDb
        linearScale = 10.0.pow(targetDb / 20.0).toFloat()
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        return if (enc == C.ENCODING_PCM_16BIT || enc == C.ENCODING_PCM_FLOAT) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val gain = linearScale
        val out = replaceOutputBuffer(remaining)
        if (kotlin.math.abs(gain - 1f) < 1e-4f) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_FLOAT -> {
                while (inputBuffer.remaining() >= 4) {
                    val s = (inputBuffer.float * gain).coerceIn(-1f, 1f)
                    out.putFloat(s)
                }
            }
            C.ENCODING_PCM_16BIT -> {
                while (inputBuffer.remaining() >= 2) {
                    val s = (inputBuffer.short * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    out.putShort(s.toShort())
                }
            }
            else -> out.put(inputBuffer)
        }
        out.flip()
    }
}
