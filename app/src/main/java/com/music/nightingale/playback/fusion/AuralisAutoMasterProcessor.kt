package com.music.nightingale.playback.fusion

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.nightingale.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Live acoustic fingerprint / sonic character inspired by Auralis desktop.
 */
data class TrackSonicCharacter(
    val energy: Float = 0f,
    val warmth: Float = 0.5f,
    val brightness: Float = 0.5f,
    val dynamics: Float = 0.5f,
    val estimatedLufs: Float = -18f,
    val crestDb: Float = 10f,
    val masterGainDb: Float = 0f,
)

/**
 * Process-wide controller for Auralis real-time Auto-Mastering & Track Character telemetry.
 */
object AuralisMasteringEngine {
    private const val PREF_NAME = "nightingale_auralis_master"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_INTENSITY = "intensity"
    private var prefs: android.content.SharedPreferences? = null

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** 0.0f .. 1.0f mastering intensity, switchable live mid-track with smooth ramping. */
    private val _intensity = MutableStateFlow(0.55f)
    val intensity: StateFlow<Float> = _intensity.asStateFlow()

    private val _character = MutableStateFlow(TrackSonicCharacter())
    val character: StateFlow<TrackSonicCharacter> = _character.asStateFlow()

    val hasCharacterObservers: Boolean
        get() = _character.subscriptionCount.value > 0

    private val trackProfiles = LinkedHashMap<String, TrackSonicCharacter>()

    fun init(context: android.content.Context) {
        val store = context.getSharedPreferences(PREF_NAME, android.content.Context.MODE_PRIVATE)
        prefs = store
        _enabled.value = store.getBoolean(KEY_ENABLED, false)
        _intensity.value = store.getFloat(KEY_INTENSITY, 0.55f).coerceIn(0f, 1f)
    }

    fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
        prefs?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
    }

    fun setIntensity(intensity: Float) {
        val clamped = intensity.coerceIn(0f, 1f)
        _intensity.value = clamped
        prefs?.edit()?.putFloat(KEY_INTENSITY, clamped)?.apply()
    }

    internal fun publishCharacter(trackId: String?, snapshot: TrackSonicCharacter) {
        _character.value = snapshot
        if (!trackId.isNullOrBlank()) {
            synchronized(trackProfiles) {
                trackProfiles[trackId] = snapshot
                if (trackProfiles.size > 300) {
                    val firstKey = trackProfiles.keys.firstOrNull()
                    if (firstKey != null) trackProfiles.remove(firstKey)
                }
            }
        }
    }

    /**
     * Auralis-inspired "Find Similar Tracks": ranks candidate library songs by acoustic fingerprint
     * proximity (energy/warmth/brightness/dynamics) plus artist/album affinity.
     */
    fun findSimilarTracks(seed: Song, candidates: List<Song>, limit: Int = 15): List<Song> {
        val seedChar = synchronized(trackProfiles) { trackProfiles[seed.videoId] }
        return candidates
            .asSequence()
            .filter { it.videoId != seed.videoId }
            .map { song ->
                var score = 0f
                if (song.artist.equals(seed.artist, ignoreCase = true)) score += 3.0f
                if (!seed.albumName.isNullOrBlank() && song.albumName.equals(seed.albumName, ignoreCase = true)) {
                    score += 1.5f
                }
                val candChar = synchronized(trackProfiles) { trackProfiles[song.videoId] }
                if (seedChar != null && candChar != null) {
                    val dEnergy = abs(seedChar.energy - candChar.energy)
                    val dWarmth = abs(seedChar.warmth - candChar.warmth)
                    val dBright = abs(seedChar.brightness - candChar.brightness)
                    val dDyn = abs(seedChar.dynamics - candChar.dynamics)
                    val dist = sqrt(dEnergy * dEnergy + dWarmth * dWarmth + dBright * dBright + dDyn * dDyn)
                    score += (2.5f - dist * 2.5f).coerceAtLeast(0f)
                }
                song to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()
    }
}

/**
 * Real-time zero-GC Media3 [BaseAudioProcessor] implementing Auralis desktop's Auto-Mastering:
 * 1) Live 3-band spectral energy + RMS/peak/crest acoustic analysis.
 * 2) Adaptive target loudness leveling (smooth attack/release toward -14 LUFS).
 * 3) Gentle tonal balance tilt (warmth low-shelf + clarity air-shelf) and subtle harmonic saturation.
 * 4) Stereo-linked soft-clip peak ceiling (-0.3 dBFS).
 */
@UnstableApi
class AuralisAutoMasterProcessor : BaseAudioProcessor() {

    @Volatile
    var currentTrackId: String? = null

    private var sampleRate = 48_000f
    private var channels = 2

    // One-pole crossover states per channel (L/R)
    private var lpLowL = 0f
    private var lpLowR = 0f
    private var lpHighL = 0f
    private var lpHighR = 0f
    private var lowCoeff = 0.03f
    private var highCoeff = 0.35f

    // Adaptive mastering envelope & smoothed mix
    private var rmsEnv = 0.1f
    private var peakEnv = 0.1f
    private var smoothIntensity = 0f

    // Telemetry accumulators
    private var accSamples = 0
    private var accSumSq = 0.0
    private var accLowSq = 0.0
    private var accMidSq = 0.0
    private var accHighSq = 0.0
    private var accPeak = 0f
    private var publishIntervalSamples = 3_200

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_FLOAT && enc != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate.toFloat().coerceAtLeast(8_000f)
        channels = inputAudioFormat.channelCount.coerceIn(1, 2)
        // ~220 Hz low split and ~3500 Hz high split
        lowCoeff = (1.0 - exp(-2.0 * Math.PI * 220.0 / sampleRate)).toFloat()
        highCoeff = (1.0 - exp(-2.0 * Math.PI * 3500.0 / sampleRate)).toFloat()
        publishIntervalSamples = (sampleRate / 15f).toInt().coerceAtLeast(1024)
        return inputAudioFormat
    }

    override fun onFlush() {
        lpLowL = 0f; lpLowR = 0f; lpHighL = 0f; lpHighR = 0f
        accSamples = 0; accSumSq = 0.0; accLowSq = 0.0; accMidSq = 0.0; accHighSq = 0.0; accPeak = 0f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        val targetIntensity = if (AuralisMasteringEngine.enabled.value) AuralisMasteringEngine.intensity.value else 0f
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerFrame = (if (isFloat) 4 else 2) * channels
        val frames = remaining / bytesPerFrame

        for (f in 0 until frames) {
            // Smooth intensity ramp to eliminate clicks on mid-track toggle
            smoothIntensity += (targetIntensity - smoothIntensity) * 0.0025f

            val inL: Float
            val inR: Float
            if (isFloat) {
                inL = inputBuffer.float
                inR = if (channels == 2) inputBuffer.float else inL
            } else {
                inL = inputBuffer.short / 32768f
                inR = if (channels == 2) inputBuffer.short / 32768f else inL
            }

            // 3-band split for acoustic telemetry & mastering tilt
            lpLowL += lowCoeff * (inL - lpLowL)
            lpHighL += highCoeff * (inL - lpHighL)
            val lowL = lpLowL
            val highL = inL - lpHighL
            val midL = lpHighL - lpLowL

            lpLowR += lowCoeff * (inR - lpLowR)
            lpHighR += highCoeff * (inR - lpHighR)
            val lowR = lpLowR
            val highR = inR - lpHighR
            val midR = lpHighR - lpLowR

            val monoSq = 0.5 * (inL * inL + inR * inR)
            val framePeak = max(abs(inL), abs(inR))
            accSumSq += monoSq
            accLowSq += 0.5 * (lowL * lowL + lowR * lowR)
            accMidSq += 0.5 * (midL * midL + midR * midR)
            accHighSq += 0.5 * (highL * highL + highR * highR)
            if (framePeak > accPeak) accPeak = framePeak
            accSamples++

            // Slow RMS / Peak tracking for adaptive mastering gain
            rmsEnv += 0.0002f * (sqrt(monoSq).toFloat() - rmsEnv)
            peakEnv = if (framePeak > peakEnv) {
                peakEnv + 0.05f * (framePeak - peakEnv)
            } else {
                peakEnv + 0.0005f * (framePeak - peakEnv)
            }

            var outL = inL
            var outR = inR
            var appliedGainDb = 0f

            if (smoothIntensity > 0.001f) {
                // Target ~0.20 RMS (-14 dBFS), capped at +6 dB gentle lift
                val desiredGain = (0.20f / rmsEnv.coerceAtLeast(0.04f)).coerceIn(0.85f, 1.95f)
                val blendedGain = 1f + (desiredGain - 1f) * smoothIntensity * 0.65f
                appliedGainDb = (20.0 * log10(blendedGain.toDouble())).toFloat()

                // Tonal balance: subtle bass fullness (+1.5dB max) & air sparkle (+2.0dB max)
                val lowBoost = 1f + 0.16f * smoothIntensity
                val highBoost = 1f + 0.22f * smoothIntensity
                val drv = 1f + 0.35f * smoothIntensity

                val shapedL = (lowL * lowBoost + midL + highL * highBoost) * blendedGain
                val shapedR = (lowR * lowBoost + midR + highR * highBoost) * blendedGain

                // Harmonic warmth + soft master ceiling (-0.3 dBFS ≈ 0.966)
                val satL = (tanh((shapedL * drv).toDouble()) / tanh(drv.toDouble())).toFloat()
                val satR = (tanh((shapedR * drv).toDouble()) / tanh(drv.toDouble())).toFloat()
                outL = (inL * (1f - smoothIntensity) + satL * smoothIntensity).coerceIn(-0.97f, 0.97f)
                outR = (inR * (1f - smoothIntensity) + satR * smoothIntensity).coerceIn(-0.97f, 0.97f)
            }

            if (isFloat) {
                out.putFloat(outL)
                if (channels == 2) out.putFloat(outR)
            } else {
                out.putShort((outL * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                if (channels == 2) {
                    out.putShort((outR * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                }
            }

            if (accSamples >= publishIntervalSamples) {
                val n = accSamples.toDouble()
                val rms = sqrt(accSumSq / n).toFloat().coerceAtLeast(1e-6f)
                val totalBand = (accLowSq + accMidSq + accHighSq).coerceAtLeast(1e-9)
                val lufs = (20.0 * log10(rms.toDouble()) - 0.691).toFloat().coerceIn(-60f, 0f)
                val crest = (20.0 * log10((accPeak.coerceAtLeast(rms) / rms).toDouble())).toFloat().coerceIn(0f, 24f)
                AuralisMasteringEngine.publishCharacter(
                    currentTrackId,
                    TrackSonicCharacter(
                        energy = ((lufs + 42f) / 36f).coerceIn(0f, 1f),
                        warmth = (accLowSq / totalBand).toFloat().coerceIn(0f, 1f),
                        brightness = ((accHighSq / totalBand) * 3.5).toFloat().coerceIn(0f, 1f),
                        dynamics = (crest / 18f).coerceIn(0f, 1f),
                        estimatedLufs = lufs,
                        crestDb = crest,
                        masterGainDb = appliedGainDb,
                    ),
                )
                accSamples = 0; accSumSq = 0.0; accLowSq = 0.0; accMidSq = 0.0; accHighSq = 0.0; accPeak = 0f
            }
        }
        out.flip()
    }
}
