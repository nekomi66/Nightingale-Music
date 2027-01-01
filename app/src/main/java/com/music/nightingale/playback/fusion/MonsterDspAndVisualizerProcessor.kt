package com.music.nightingale.playback.fusion

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

data class MonsterDspConfig(
    val enabled: Boolean = false,
    /** Stereo width: 0.0 = mono, 1.0 = natural, 2.0 = wide spatializer. */
    val stereoWidth: Float = 1.0f,
    /** Ping-Pong stereo delay */
    val echoEnabled: Boolean = false,
    val echoDelayMs: Float = 240f,
    val echoFeedback: Float = 0.35f,
    val echoWet: Float = 0.25f,
    /** Schroeder studio reverb */
    val reverbEnabled: Boolean = false,
    val reverbRoomSize: Float = 0.55f,
    val reverbWet: Float = 0.22f,
    /** Chorus */
    val chorusEnabled: Boolean = false,
    val chorusWet: Float = 0.25f,
    /** Master Tanh soft limiter */
    val softLimiterEnabled: Boolean = true,
    /** MonsterMusic Dual Coarse/Fine Speed (0.25x..3.0x, 0.01x precision) & Independent Pitch (0.5x..2.0x) */
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    /** Toggle 32-band FFT frequency-reactive visualizer overlay on Now Playing cover (default off) */
    val visualizerEnabled: Boolean = false,
    /** Real-time Karaoke vocal separation / accompaniment mode (default off) */
    val karaokeEnabled: Boolean = false,
    /** Remaining lead vocal level when Karaoke mode is on: 0f = full vocal cut, 1f = original */
    val karaokeVocalLevel: Float = 0.15f,
)

data class AudioSignalChainSnapshot(
    val sourceFormat: String = "PCM",
    val sampleRateHz: Int = 48_000,
    val channels: Int = 2,
    val encoding: String = "32-bit Float",
    val replayGainDb: Float = 0f,
    val eq15Enabled: Boolean = false,
    val eq15Profile: String? = null,
    val auralisMasterEnabled: Boolean = false,
    val auralisIntensity: Float = 0f,
    val monsterDspEnabled: Boolean = false,
    val speed: Float = 1f,
    val pitch: Float = 1f,
)

/**
 * Process-wide state & telemetry bus for MonsterMusic's Studio DSP suite, 32-band FFT spectrum,
 * fine speed/pitch controls, and real-time Audio Processing Chain Inspector.
 */
object MonsterAudioBus {
    private const val PREF_NAME = "nightingale_monster_dsp"
    private var prefs: android.content.SharedPreferences? = null

    private val _config = MutableStateFlow(MonsterDspConfig())
    val config: StateFlow<MonsterDspConfig> = _config.asStateFlow()

    private val _spectrum32 = MutableStateFlow(FloatArray(32))
    val spectrum32: StateFlow<FloatArray> = _spectrum32.asStateFlow()

    val hasSpectrumObservers: Boolean
        get() = _spectrum32.subscriptionCount.value > 0

    private val _signalChain = MutableStateFlow(AudioSignalChainSnapshot())
    val signalChain: StateFlow<AudioSignalChainSnapshot> = _signalChain.asStateFlow()

    @Volatile
    var onSpeedPitchChanged: ((speed: Float, pitch: Float) -> Unit)? = null

    fun init(context: android.content.Context) {
        val store = context.getSharedPreferences(PREF_NAME, android.content.Context.MODE_PRIVATE)
        prefs = store
        _config.value = MonsterDspConfig(
            enabled = store.getBoolean("enabled", false),
            stereoWidth = store.getFloat("stereo_width", 1.0f).coerceIn(0f, 2f),
            echoEnabled = store.getBoolean("echo_enabled", false),
            echoDelayMs = store.getFloat("echo_delay_ms", 240f).coerceIn(40f, 600f),
            echoFeedback = store.getFloat("echo_feedback", 0.35f).coerceIn(0f, 0.78f),
            echoWet = store.getFloat("echo_wet", 0.25f).coerceIn(0f, 0.85f),
            reverbEnabled = store.getBoolean("reverb_enabled", false),
            reverbRoomSize = store.getFloat("reverb_room_size", 0.55f).coerceIn(0.1f, 0.92f),
            reverbWet = store.getFloat("reverb_wet", 0.22f).coerceIn(0f, 0.85f),
            chorusEnabled = store.getBoolean("chorus_enabled", false),
            chorusWet = store.getFloat("chorus_wet", 0.25f).coerceIn(0f, 0.85f),
            softLimiterEnabled = store.getBoolean("soft_limiter", true),
            playbackSpeed = store.getFloat("playback_speed", 1.0f).coerceIn(0.25f, 3.0f),
            playbackPitch = store.getFloat("playback_pitch", 1.0f).coerceIn(0.5f, 2.0f),
            visualizerEnabled = store.getBoolean("visualizer_enabled", false),
            karaokeEnabled = store.getBoolean("karaoke_enabled", false),
            karaokeVocalLevel = store.getFloat("karaoke_vocal_level", 0.15f).coerceIn(0f, 1f),
        )
    }

    fun update(transform: (MonsterDspConfig) -> MonsterDspConfig) {
        val prev = _config.value
        val next = transform(prev).let {
            it.copy(
                stereoWidth = it.stereoWidth.coerceIn(0f, 2f),
                echoDelayMs = it.echoDelayMs.coerceIn(40f, 600f),
                echoFeedback = it.echoFeedback.coerceIn(0f, 0.78f),
                echoWet = it.echoWet.coerceIn(0f, 0.85f),
                reverbRoomSize = it.reverbRoomSize.coerceIn(0.1f, 0.92f),
                reverbWet = it.reverbWet.coerceIn(0f, 0.85f),
                chorusWet = it.chorusWet.coerceIn(0f, 0.85f),
                playbackSpeed = it.playbackSpeed.coerceIn(0.25f, 3.0f),
                playbackPitch = it.playbackPitch.coerceIn(0.5f, 2.0f),
                karaokeVocalLevel = it.karaokeVocalLevel.coerceIn(0f, 1f),
            )
        }
        _config.value = next
        prefs?.edit()
            ?.putBoolean("enabled", next.enabled)
            ?.putFloat("stereo_width", next.stereoWidth)
            ?.putBoolean("echo_enabled", next.echoEnabled)
            ?.putFloat("echo_delay_ms", next.echoDelayMs)
            ?.putFloat("echo_feedback", next.echoFeedback)
            ?.putFloat("echo_wet", next.echoWet)
            ?.putBoolean("reverb_enabled", next.reverbEnabled)
            ?.putFloat("reverb_room_size", next.reverbRoomSize)
            ?.putFloat("reverb_wet", next.reverbWet)
            ?.putBoolean("chorus_enabled", next.chorusEnabled)
            ?.putFloat("chorus_wet", next.chorusWet)
            ?.putBoolean("soft_limiter", next.softLimiterEnabled)
            ?.putFloat("playback_speed", next.playbackSpeed)
            ?.putFloat("playback_pitch", next.playbackPitch)
            ?.putBoolean("visualizer_enabled", next.visualizerEnabled)
            ?.putBoolean("karaoke_enabled", next.karaokeEnabled)
            ?.putFloat("karaoke_vocal_level", next.karaokeVocalLevel)
            ?.apply()
        if (next.playbackSpeed != prev.playbackSpeed || next.playbackPitch != prev.playbackPitch) {
            onSpeedPitchChanged?.invoke(next.playbackSpeed, next.playbackPitch)
        }
    }

    internal fun publishSpectrum(bands: FloatArray) {
        _spectrum32.value = bands.copyOf()
    }

    fun updateSignalChain(transform: (AudioSignalChainSnapshot) -> AudioSignalChainSnapshot) {
        _signalChain.value = transform(_signalChain.value)
    }
}

/**
 * Ported & inspired by MonsterMusic (Apache 2.0):
 * Zero-GC real-time Media3 [BaseAudioProcessor] providing:
 * - Stereo Spatializer (Mid/Side width)
 * - Ping-Pong Stereo Delay / Echo with Dry/Wet mix
 * - Schroeder Studio Reverb (4 comb filters) with Dry/Wet mix
 * - LFO Chorus with Dry/Wet mix
 * - Master Tanh Soft Limiter
 * - 512-point radix-2 FFT 32-band logarithmic spectrum visualizer feed
 */
@UnstableApi
class MonsterDspAndVisualizerProcessor : BaseAudioProcessor() {

    private var sampleRate = 48_000
    private var channels = 2

    // Ping-pong delay lines (max 650ms @ 96kHz = 62400 samples)
    private var echoBufL = FloatArray(48_000)
    private var echoBufR = FloatArray(48_000)
    private var echoPos = 0

    // Schroeder 4-comb reverb buffers
    private val combLens = intArrayOf(1557, 1617, 1491, 1422)
    private var combL = Array(4) { FloatArray(combLens[it]) }
    private var combR = Array(4) { FloatArray(combLens[it] + 23) }
    private var combIdxL = IntArray(4)
    private var combIdxR = IntArray(4)

    // Chorus short delay line + LFO phase
    private var chorusBufL = FloatArray(4096)
    private var chorusBufR = FloatArray(4096)
    private var chorusPos = 0
    private var chorusPhase = 0.0

    // 1024-point radix-2 FFT buffers with 50% overlap (zero allocation during playback)
    private val fftN = 1024
    private val fftHop = 512
    private val fftRing = FloatArray(fftN)
    private var fftWritePos = 0
    private var fftHopCount = 0
    private val fftReal = FloatArray(fftN)
    private val fftImag = FloatArray(fftN)
    private val hann = FloatArray(fftN) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / (fftN - 1)))).toFloat() }
    private val rawBands = FloatArray(32)
    private val smoothBands = FloatArray(32)
    private var adaptiveFloorDb = -58f
    private var adaptiveCeilDb = -10f
    private var fftFrameCounter = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_FLOAT && enc != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        channels = inputAudioFormat.channelCount.coerceIn(1, 2)
        val echoCap = (sampleRate * 0.7f).toInt().coerceAtLeast(8_192)
        if (echoBufL.size != echoCap) {
            echoBufL = FloatArray(echoCap)
            echoBufR = FloatArray(echoCap)
        }
        MonsterAudioBus.updateSignalChain {
            it.copy(
                sampleRateHz = sampleRate,
                channels = channels,
                encoding = if (enc == C.ENCODING_PCM_FLOAT) "32-bit Float PCM" else "16-bit Int PCM",
            )
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        echoBufL.fill(0f); echoBufR.fill(0f); echoPos = 0
        combL.forEach { it.fill(0f) }; combR.forEach { it.fill(0f) }
        combIdxL.fill(0); combIdxR.fill(0)
        chorusBufL.fill(0f); chorusBufR.fill(0f); chorusPos = 0
        fftRing.fill(0f)
        fftWritePos = 0
        fftHopCount = 0
        smoothBands.fill(0f)
        if (MonsterAudioBus.hasSpectrumObservers) {
            MonsterAudioBus.publishSpectrum(smoothBands)
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val cfg = MonsterAudioBus.config.value
        val runVisualizer = cfg.visualizerEnabled && MonsterAudioBus.hasSpectrumObservers
        val out = replaceOutputBuffer(remaining)
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerFrame = (if (isFloat) 4 else 2) * channels
        val frames = remaining / bytesPerFrame

        val delaySamples = ((cfg.echoDelayMs / 1000f) * sampleRate).toInt().coerceIn(64, echoBufL.size - 1)
        val chorusPhaseStep = 2.0 * PI * 0.85 / sampleRate
        val reverbFb = (0.68f + cfg.reverbRoomSize * 0.25f).coerceIn(0.65f, 0.92f)

        for (f in 0 until frames) {
            var l: Float
            var r: Float
            if (isFloat) {
                l = inputBuffer.float
                r = if (channels == 2) inputBuffer.float else l
            } else {
                l = inputBuffer.short / 32768f
                r = if (channels == 2) inputBuffer.short / 32768f else l
            }

            if (cfg.enabled) {
                // 1) Stereo Spatializer (Mid/Side)
                if (channels == 2 && kotlin.math.abs(cfg.stereoWidth - 1f) > 0.01f) {
                    val mid = 0.5f * (l + r)
                    val side = 0.5f * (l - r) * cfg.stereoWidth
                    l = mid + side
                    r = mid - side
                }

                // 2) Chorus (LFO modulated short delay)
                if (cfg.chorusEnabled && cfg.chorusWet > 0.005f) {
                    chorusBufL[chorusPos] = l
                    chorusBufR[chorusPos] = r
                    val lfo = (sin(chorusPhase) * 0.5 + 0.5).toFloat()
                    val tapL = (chorusPos - (120 + (lfo * 180f).toInt()) + chorusBufL.size) % chorusBufL.size
                    val tapR = (chorusPos - (160 + ((1f - lfo) * 180f).toInt()) + chorusBufR.size) % chorusBufR.size
                    val w = cfg.chorusWet
                    l = l * (1f - w) + chorusBufL[tapL] * w
                    r = r * (1f - w) + chorusBufR[tapR] * w
                    chorusPos = (chorusPos + 1) % chorusBufL.size
                    chorusPhase += chorusPhaseStep
                    if (chorusPhase > 2.0 * PI) chorusPhase -= 2.0 * PI
                }

                // 3) Ping-Pong Stereo Delay / Echo
                if (cfg.echoEnabled && cfg.echoWet > 0.005f) {
                    val readIdx = (echoPos - delaySamples + echoBufL.size) % echoBufL.size
                    val delayedL = echoBufL[readIdx]
                    val delayedR = echoBufR[readIdx]
                    echoBufL[echoPos] = l + delayedR * cfg.echoFeedback
                    echoBufR[echoPos] = r + delayedL * cfg.echoFeedback
                    val w = cfg.echoWet
                    l = l * (1f - w) + delayedL * w
                    r = r * (1f - w) + delayedR * w
                    echoPos = (echoPos + 1) % echoBufL.size
                }

                // 4) Studio Reverb (4-comb Schroeder)
                if (cfg.reverbEnabled && cfg.reverbWet > 0.005f) {
                    var revL = 0f
                    var revR = 0f
                    for (c in 0 until 4) {
                        val bL = combL[c]
                        val iL = combIdxL[c]
                        val yL = bL[iL]
                        bL[iL] = l + yL * reverbFb
                        combIdxL[c] = (iL + 1) % bL.size
                        revL += yL

                        val bR = combR[c]
                        val iR = combIdxR[c]
                        val yR = bR[iR]
                        bR[iR] = r + yR * reverbFb
                        combIdxR[c] = (iR + 1) % bR.size
                        revR += yR
                    }
                    val w = cfg.reverbWet
                    l = l * (1f - w) + (revL * 0.25f) * w
                    r = r * (1f - w) + (revR * 0.25f) * w
                }

                // 5) Master Tanh Soft Limiter
                if (cfg.softLimiterEnabled) {
                    val peak = max(kotlin.math.abs(l), kotlin.math.abs(r))
                    if (peak > 0.85f) {
                        val scale = (tanh(peak.toDouble()).toFloat()) / peak
                        l *= scale
                        r *= scale
                    }
                }
            }

            // Feed 1024-point 50%-overlap FFT spectrum analyzer (~45 Hz when visible)
            if (runVisualizer) {
                fftRing[fftWritePos] = 0.5f * (l + r)
                fftWritePos = (fftWritePos + 1) and (fftN - 1)
                fftHopCount++
                if (fftHopCount >= fftHop) {
                    fftHopCount = 0
                    fftFrameCounter++
                    if (fftFrameCounter % 2 == 0) {
                        computeSpectrum32()
                    }
                }
            }

            if (isFloat) {
                out.putFloat(l.coerceIn(-1f, 1f))
                if (channels == 2) out.putFloat(r.coerceIn(-1f, 1f))
            } else {
                out.putShort((l.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                if (channels == 2) out.putShort((r.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
        }
        out.flip()
    }

    /**
     * In-place 1024-point radix-2 FFT binned logarithmically into 32 perceptually
     * balanced bands (36 Hz - 15.5 kHz) with fractional bin interpolation,
     * pink-noise treble tilt, and adaptive dynamic range.
     */
    private fun computeSpectrum32() {
        val mask = fftN - 1
        var idx = fftWritePos
        for (i in 0 until fftN) {
            fftReal[i] = fftRing[idx] * hann[i]
            fftImag[i] = 0f
            idx = (idx + 1) and mask
        }
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until fftN) {
            var bit = fftN shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = fftReal[i]; fftReal[i] = fftReal[j]; fftReal[j] = tr
                val ti = fftImag[i]; fftImag[i] = fftImag[j]; fftImag[j] = ti
            }
        }
        var len = 2
        while (len <= fftN) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wLenR = cos(ang).toFloat()
            val wLenI = sin(ang).toFloat()
            var i = 0
            while (i < fftN) {
                var wR = 1f
                var wI = 0f
                for (k in 0 until half) {
                    val uR = fftReal[i + k]
                    val uI = fftImag[i + k]
                    val vR = fftReal[i + k + half] * wR - fftImag[i + k + half] * wI
                    val vI = fftReal[i + k + half] * wI + fftImag[i + k + half] * wR
                    fftReal[i + k] = uR + vR
                    fftImag[i + k] = uI + vI
                    fftReal[i + k + half] = uR - vR
                    fftImag[i + k + half] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }

        val halfN = fftN / 2
        val minF = 36.0
        val maxF = (sampleRate / 2.0).coerceAtMost(15_500.0)
        val binHz = sampleRate.toDouble() / fftN
        var frameMaxDb = -90f

        for (b in 0 until 32) {
            val fLo = minF * (maxF / minF).pow(b / 32.0)
            val fHi = minF * (maxF / minF).pow((b + 1) / 32.0)
            val exactLo = fLo / binHz
            val exactHi = fHi / binHz
            val loBin = exactLo.toInt().coerceIn(1, halfN - 1)
            val hiBin = exactHi.toInt().coerceIn(loBin, halfN - 1)

            val energy: Float = if (hiBin == loBin) {
                // Fractional linear interpolation so low bass bands stay distinct instead of duplicating bin 1
                val centerBin = ((exactLo + exactHi) * 0.5).coerceIn(1.0, (halfN - 2).toDouble())
                val i0 = centerBin.toInt()
                val frac = (centerBin - i0).toFloat()
                val m0 = sqrt(fftReal[i0] * fftReal[i0] + fftImag[i0] * fftImag[i0]) / halfN
                val m1 = sqrt(fftReal[i0 + 1] * fftReal[i0 + 1] + fftImag[i0 + 1] * fftImag[i0 + 1]) / halfN
                m0 * (1f - frac) + m1 * frac
            } else {
                var peakMag = 0f
                var sumSq = 0f
                val count = (hiBin - loBin + 1)
                for (k in loBin..hiBin) {
                    val mag = sqrt(fftReal[k] * fftReal[k] + fftImag[k] * fftImag[k]) / halfN
                    if (mag > peakMag) peakMag = mag
                    sumSq += mag * mag
                }
                val rms = sqrt(sumSq / count)
                peakMag * 0.58f + rms * 0.42f
            }

            // Pink-noise perceptual tilt (+14 dB across 32 bands) so mids & highs dance cleanly
            val tiltDb = (b / 31f) * 14f - 2f
            val db = (20.0 * log10(energy.toDouble().coerceAtLeast(1e-6))).toFloat() + tiltDb
            if (db > frameMaxDb) frameMaxDb = db
            rawBands[b] = db
        }

        // Slow adaptive ceiling so quiet acoustic songs stay lively and loud tracks don't flat-top
        val targetCeil = frameMaxDb.coerceIn(-22f, -3f)
        adaptiveCeilDb = if (targetCeil > adaptiveCeilDb) {
            adaptiveCeilDb * 0.85f + targetCeil * 0.15f
        } else {
            adaptiveCeilDb * 0.992f + targetCeil * 0.008f
        }
        val floorDb = (adaptiveCeilDb - 44f).coerceIn(-68f, adaptiveFloorDb)
        val spanDb = (adaptiveCeilDb - floorDb).coerceAtLeast(24f)

        for (b in 0 until 32) {
            val norm = ((rawBands[b] - floorDb) / spanDb).coerceIn(0f, 1f)
            // Gentle power curve lifts mid-level detail while keeping noise floor clean
            rawBands[b] = norm.pow(1.18f)
        }

        // Subtle 3-tap spatial smoothing for an organic wave silhouette + fast attack / smooth decay
        for (b in 0 until 32) {
            val prev = rawBands[(b - 1).coerceAtLeast(0)]
            val curr = rawBands[b]
            val next = rawBands[(b + 1).coerceAtMost(31)]
            val blended = prev * 0.16f + curr * 0.68f + next * 0.16f
            smoothBands[b] = if (blended > smoothBands[b]) {
                smoothBands[b] * 0.28f + blended * 0.72f
            } else {
                smoothBands[b] * 0.78f + blended * 0.22f
            }
        }
        MonsterAudioBus.publishSpectrum(smoothBands)
    }
}
