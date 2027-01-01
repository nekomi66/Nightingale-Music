package com.music.nightingale.playback.fusion

import com.music.nightingale.playback.audio.AudioBlock
import com.music.nightingale.playback.audio.FloatAudioProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Zero-GC Float32 Auralis Auto-Mastering & Track Sonic Character telemetry stage running
 * inside 夜莺音乐's [com.music.nightingale.playback.audio.PrecisionAudioSink] [DspChain].
 *
 * Runs unconditionally on every linear PCM track (16-bit, 24-bit, 32-bit float) on all Android
 * and HarmonyOS 4.2 devices — never bypassed by DefaultAudioSink's float branch.
 */
class AuralisFloatStage(
    private val isAudible: () -> Boolean = { true },
    private val currentTrackId: () -> String? = { null },
) : FloatAudioProcessor {

    private var sampleRate = 48_000f
    private var channels = 2

    private var lpLowL = 0f
    private var lpLowR = 0f
    private var lpHighL = 0f
    private var lpHighR = 0f
    private var lowCoeff = 0.03f
    private var highCoeff = 0.35f

    private var rmsEnv = 0.1f
    private var smoothIntensity = 0f

    private var accSamples = 0
    private var accSumSq = 0.0
    private var accLowSq = 0.0
    private var accMidSq = 0.0
    private var accHighSq = 0.0
    private var accPeak = 0f
    private var publishIntervalSamples = 3_200

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate.toFloat().coerceAtLeast(8_000f)
        this.channels = channelCount.coerceAtLeast(1)
        lowCoeff = (1.0 - exp(-2.0 * PI * 220.0 / this.sampleRate)).toFloat()
        highCoeff = (1.0 - exp(-2.0 * PI * 3500.0 / this.sampleRate)).toFloat()
        publishIntervalSamples = (this.sampleRate / 12f).toInt().coerceAtLeast(2048)
        flush()
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0) return
        val enabled = AuralisMasteringEngine.enabled.value
        val observe = isAudible() && AuralisMasteringEngine.hasCharacterObservers
        // True zero-CPU bypass when Auto-Mastering is off and nobody is watching sonic telemetry.
        if (!enabled && smoothIntensity <= 0.001f && !observe) return

        val stride = block.channelCount.coerceAtLeast(1)
        val stereo = stride >= 2
        val samples = block.samples
        val targetIntensity = if (enabled) AuralisMasteringEngine.intensity.value else 0f

        var appliedGainDb = 0f
        var idx = 0
        for (f in 0 until frames) {
            smoothIntensity += (targetIntensity - smoothIntensity) * 0.0025f

            val inL = samples[idx]
            val inR = if (stereo) samples[idx + 1] else inL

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
            if (observe) {
                val framePeak = max(abs(inL), abs(inR))
                accSumSq += monoSq
                accLowSq += 0.5 * (lowL * lowL + lowR * lowR)
                accMidSq += 0.5 * (midL * midL + midR * midR)
                accHighSq += 0.5 * (highL * highL + highR * highR)
                if (framePeak > accPeak) accPeak = framePeak
                accSamples++
            }

            rmsEnv += 0.0002f * (sqrt(monoSq).toFloat() - rmsEnv)

            if (smoothIntensity > 0.001f) {
                val desiredGain = (0.20f / rmsEnv.coerceAtLeast(0.04f)).coerceIn(0.85f, 1.95f)
                val blendedGain = 1f + (desiredGain - 1f) * smoothIntensity * 0.65f
                appliedGainDb = (20.0 * log10(blendedGain.toDouble())).toFloat()

                val lowBoost = 1f + 0.16f * smoothIntensity
                val highBoost = 1f + 0.22f * smoothIntensity
                val drv = 1f + 0.35f * smoothIntensity

                val shapedL = (lowL * lowBoost + midL + highL * highBoost) * blendedGain
                val shapedR = (lowR * lowBoost + midR + highR * highBoost) * blendedGain

                val satL = (tanh((shapedL * drv).toDouble()) / tanh(drv.toDouble())).toFloat()
                val satR = (tanh((shapedR * drv).toDouble()) / tanh(drv.toDouble())).toFloat()
                samples[idx] = (inL * (1f - smoothIntensity) + satL * smoothIntensity).coerceIn(-0.97f, 0.97f)
                if (stereo) {
                    samples[idx + 1] = (inR * (1f - smoothIntensity) + satR * smoothIntensity).coerceIn(-0.97f, 0.97f)
                }
            }

            if (observe && accSamples >= publishIntervalSamples) {
                val n = accSamples.toDouble()
                val rms = sqrt(accSumSq / n).toFloat().coerceAtLeast(1e-6f)
                val totalBand = (accLowSq + accMidSq + accHighSq).coerceAtLeast(1e-9)
                val lufs = (20.0 * log10(rms.toDouble()) - 0.691).toFloat().coerceIn(-60f, 0f)
                val crest = (20.0 * log10((accPeak.coerceAtLeast(rms) / rms).toDouble())).toFloat().coerceIn(0f, 24f)
                AuralisMasteringEngine.publishCharacter(
                    currentTrackId(),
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
                accSamples = 0
                accSumSq = 0.0
                accLowSq = 0.0
                accMidSq = 0.0
                accHighSq = 0.0
                accPeak = 0f
            }

            idx += stride
        }
    }

    @Deprecated("Reset is preferred")
    override fun flush() {
        lpLowL = 0f; lpLowR = 0f; lpHighL = 0f; lpHighR = 0f
        accSamples = 0; accSumSq = 0.0; accLowSq = 0.0; accMidSq = 0.0; accHighSq = 0.0; accPeak = 0f
    }

    override fun reset() {
        flush()
        rmsEnv = 0.1f
        smoothIntensity = 0f
    }
}

/**
 * Zero-GC Float32 MonsterMusic Studio DSP + 32-band Logarithmic FFT Spectrum Visualizer stage
 * running directly inside [com.music.nightingale.playback.audio.PrecisionAudioSink] [DspChain].
 *
 * Guarantees the 32-band FFT spectrum visualizer and Studio DSP effects work on 100% of Android
 * and HarmonyOS 4.2 devices without requiring `RECORD_AUDIO` permission and without being skipped
 * by Media3's float-output branch.
 */
class MonsterFloatStage(
    private val isAudible: () -> Boolean = { true },
) : FloatAudioProcessor {

    private var sampleRate = 48_000
    private var channels = 2

    private var echoBufL = FloatArray(32_768)
    private var echoBufR = FloatArray(32_768)
    private var echoPos = 0

    private val combDelays = intArrayOf(1116, 1188, 1277, 1356)
    private val combL = Array(4) { i -> FloatArray(combDelays[i]) }
    private val combR = Array(4) { i -> FloatArray(combDelays[i] + 23) }
    private val combIdxL = IntArray(4)
    private val combIdxR = IntArray(4)

    private val chorusBufL = FloatArray(2048)
    private val chorusBufR = FloatArray(2048)
    private var chorusPos = 0
    private var chorusPhase = 0.0

    // 1024-point 50%-overlap zero-GC FFT analyzer
    private val fftN = 1024
    private val fftHop = 512
    private val fftRing = FloatArray(fftN)
    private var fftWritePos = 0
    private var fftHopCount = 0
    private val fftReal = FloatArray(fftN)
    private val fftImag = FloatArray(fftN)
    private val hann = FloatArray(fftN) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / (fftN - 1)))).toFloat() }
    private val smoothBands = FloatArray(32)
    private val rawBands = FloatArray(32)
    private val bandExactLo = DoubleArray(32)
    private val bandExactHi = DoubleArray(32)
    private var adaptiveCeilDb = -10f
    private var fftFrameCounter = 0
    private var fftPublishStride = 2

    // Zero-GC 3-band Crossover Karaoke vocal separator state (bass <160Hz, vocal 160Hz-4.6kHz, air >4.6kHz)
    private var karaokeLowL = 0f
    private var karaokeLowR = 0f
    private var karaokeHighL = 0f
    private var karaokeHighR = 0f
    private var karaokeLowAlpha = 0.02f
    private var karaokeHighAlpha = 0.45f
    private var appliedVocalLevel = 1f

    init {
        rebuildFftBinTable(sampleRate)
        rebuildKaraokeCoeffs(sampleRate)
    }

    private fun rebuildKaraokeCoeffs(sr: Int) {
        val safeSr = sr.coerceAtLeast(8_000).toDouble()
        karaokeLowAlpha = (1.0 - kotlin.math.exp(-2.0 * PI * 160.0 / safeSr)).toFloat().coerceIn(0.001f, 0.5f)
        karaokeHighAlpha = (1.0 - kotlin.math.exp(-2.0 * PI * 4_600.0 / safeSr)).toFloat().coerceIn(0.05f, 0.95f)
    }

    private fun rebuildFftBinTable(sr: Int) {
        val minF = 36.0
        val maxF = (sr / 2.0).coerceAtMost(15_500.0).coerceAtLeast(minF * 2.0)
        val binHz = sr.toDouble() / fftN
        for (b in 0 until 32) {
            val fLo = minF * (maxF / minF).pow(b / 32.0)
            val fHi = minF * (maxF / minF).pow((b + 1) / 32.0)
            bandExactLo[b] = fLo / binHz
            bandExactHi[b] = fHi / binHz
        }
        // Target ~45 Hz spectrum publish rate regardless of 44.1 / 48 / 96 / 192 kHz sample rate
        fftPublishStride = (sr / (fftHop * 45)).coerceAtLeast(1)
    }

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate.coerceAtLeast(8_000)
        this.channels = channelCount.coerceAtLeast(1)
        rebuildFftBinTable(this.sampleRate)
        rebuildKaraokeCoeffs(this.sampleRate)
        val echoCap = (this.sampleRate * 0.7f).toInt().coerceAtLeast(8_192)
        if (echoBufL.size != echoCap) {
            echoBufL = FloatArray(echoCap)
            echoBufR = FloatArray(echoCap)
        }
        if (isAudible()) {
            MonsterAudioBus.updateSignalChain {
                it.copy(
                    sampleRateHz = this.sampleRate,
                    channels = this.channels,
                    encoding = "32-bit Float Precision DSP",
                )
            }
        }
        flush()
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames <= 0) return
        val cfg = MonsterAudioBus.config.value
        val runFft = isAudible() && cfg.visualizerEnabled && MonsterAudioBus.hasSpectrumObservers
        val targetVocal = if (cfg.karaokeEnabled) cfg.karaokeVocalLevel.coerceIn(0f, 1f) else 1f
        val runKaraoke = cfg.karaokeEnabled || appliedVocalLevel < 0.999f
        // True zero-CPU bypass when Studio DSP, Karaoke, and Spectrum are all inactive.
        if (!cfg.enabled && !runKaraoke && !runFft) return

        val stride = block.channelCount.coerceAtLeast(1)
        val stereo = stride >= 2
        val samples = block.samples

        val delaySamples = ((cfg.echoDelayMs / 1000f) * sampleRate).toInt().coerceIn(64, echoBufL.size - 1)
        val chorusPhaseStep = 2.0 * PI * 0.85 / sampleRate
        val reverbFb = (0.68f + cfg.reverbRoomSize * 0.25f).coerceIn(0.65f, 0.92f)
        val lowA = karaokeLowAlpha
        val highA = karaokeHighAlpha

        var idx = 0
        for (f in 0 until frames) {
            var l = samples[idx]
            var r = if (stereo) samples[idx + 1] else l
            var modified = false

            if (runKaraoke && stereo) {
                appliedVocalLevel += (targetVocal - appliedVocalLevel) * 0.0025f
                if (abs(appliedVocalLevel - targetVocal) < 0.0005f) appliedVocalLevel = targetVocal
                if (appliedVocalLevel < 0.999f) {
                    // 3-band split: keep deep bass (<160 Hz) intact, cancel center-panned vocal (160 Hz-4.6 kHz),
                    // gently tame vocal sibilance (>4.6 kHz) while widening backing instruments.
                    karaokeLowL += lowA * (l - karaokeLowL)
                    karaokeLowR += lowA * (r - karaokeLowR)
                    karaokeHighL += highA * (l - karaokeHighL)
                    karaokeHighR += highA * (r - karaokeHighR)

                    val vocalBandL = karaokeHighL - karaokeLowL
                    val vocalBandR = karaokeHighR - karaokeLowR
                    val airL = l - karaokeHighL
                    val airR = r - karaokeHighR

                    val midV = 0.5f * (vocalBandL + vocalBandR)
                    val sideV = 0.5f * (vocalBandL - vocalBandR)
                    val cutAmount = 1f - appliedVocalLevel
                    val outMidV = midV * appliedVocalLevel
                    val outSideV = sideV * (1f + 0.18f * cutAmount)
                    val airGain = 1f - 0.28f * cutAmount

                    l = karaokeLowL + (outMidV + outSideV) + airL * airGain
                    r = karaokeLowR + (outMidV - outSideV) + airR * airGain
                    modified = true
                }
            }

            if (cfg.enabled) {
                if (stereo && abs(cfg.stereoWidth - 1f) > 0.01f) {
                    val mid = 0.5f * (l + r)
                    val side = 0.5f * (l - r) * cfg.stereoWidth
                    l = mid + side
                    r = mid - side
                }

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

                if (cfg.softLimiterEnabled) {
                    val peak = max(abs(l), abs(r))
                    if (peak > 0.85f) {
                        val scale = (tanh(peak.toDouble()).toFloat()) / peak
                        l *= scale
                        r *= scale
                    }
                }
                modified = true
            }

            if (modified) {
                samples[idx] = l.coerceIn(-1f, 1f)
                if (stereo) samples[idx + 1] = r.coerceIn(-1f, 1f)
            }

            if (runFft) {
                fftRing[fftWritePos] = 0.5f * (l + r)
                fftWritePos = (fftWritePos + 1) and (fftN - 1)
                fftHopCount++
                if (fftHopCount >= fftHop) {
                    fftHopCount = 0
                    fftFrameCounter++
                    if (fftFrameCounter % fftPublishStride == 0) {
                        computeSpectrum32()
                    }
                }
            }

            idx += stride
        }
    }

    private fun computeSpectrum32() {
        val mask = fftN - 1
        var ringIdx = fftWritePos
        for (i in 0 until fftN) {
            fftReal[i] = fftRing[ringIdx] * hann[i]
            fftImag[i] = 0f
            ringIdx = (ringIdx + 1) and mask
        }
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
        var frameMaxDb = -90f
        for (b in 0 until 32) {
            val exactLo = bandExactLo[b]
            val exactHi = bandExactHi[b]
            val loBin = exactLo.toInt().coerceIn(1, halfN - 1)
            val hiBin = exactHi.toInt().coerceIn(loBin, halfN - 1)
            val energy: Float = if (hiBin == loBin) {
                val centerBin = ((exactLo + exactHi) * 0.5).coerceIn(1.0, (halfN - 2).toDouble())
                val i0 = centerBin.toInt()
                val frac = (centerBin - i0).toFloat()
                val m0 = sqrt(fftReal[i0] * fftReal[i0] + fftImag[i0] * fftImag[i0]) / halfN
                val m1 = sqrt(fftReal[i0 + 1] * fftReal[i0 + 1] + fftImag[i0 + 1] * fftImag[i0 + 1]) / halfN
                m0 * (1f - frac) + m1 * frac
            } else {
                var peakMag = 0f
                var sumSq = 0f
                val span = (hiBin - loBin + 1).coerceAtLeast(1)
                for (k in loBin..hiBin) {
                    val mag = sqrt(fftReal[k] * fftReal[k] + fftImag[k] * fftImag[k]) / halfN
                    if (mag > peakMag) peakMag = mag
                    sumSq += mag * mag
                }
                val rmsMag = sqrt(sumSq / span)
                peakMag * 0.58f + rmsMag * 0.42f
            }
            val tiltDb = (b / 31f) * 14f - 2f
            val db = (20.0 * log10(energy.toDouble().coerceAtLeast(1e-6))).toFloat() + tiltDb
            if (db > frameMaxDb) frameMaxDb = db
            rawBands[b] = db
        }

        val targetCeil = frameMaxDb.coerceIn(-22f, -3f)
        adaptiveCeilDb = if (targetCeil > adaptiveCeilDb) {
            adaptiveCeilDb * 0.85f + targetCeil * 0.15f
        } else {
            adaptiveCeilDb * 0.992f + targetCeil * 0.008f
        }
        val floorDb = (adaptiveCeilDb - 44f).coerceIn(-68f, -58f)
        val spanDb = (adaptiveCeilDb - floorDb).coerceAtLeast(24f)

        for (b in 0 until 32) {
            val norm = ((rawBands[b] - floorDb) / spanDb).coerceIn(0f, 1f)
            rawBands[b] = norm.pow(1.18f)
        }
        for (b in 0 until 32) {
            val prev = if (b > 0) rawBands[b - 1] else rawBands[b]
            val next = if (b < 31) rawBands[b + 1] else rawBands[b]
            val spatial = prev * 0.16f + rawBands[b] * 0.68f + next * 0.16f
            smoothBands[b] = if (spatial > smoothBands[b]) {
                smoothBands[b] * 0.28f + spatial * 0.72f
            } else {
                smoothBands[b] * 0.78f + spatial * 0.22f
            }
        }
        MonsterAudioBus.publishSpectrum(smoothBands)
    }

    @Deprecated("Reset is preferred")
    override fun flush() {
        echoBufL.fill(0f); echoBufR.fill(0f); echoPos = 0
        combL.forEach { it.fill(0f) }; combR.forEach { it.fill(0f) }
        combIdxL.fill(0); combIdxR.fill(0)
        chorusBufL.fill(0f); chorusBufR.fill(0f); chorusPos = 0
        karaokeLowL = 0f; karaokeLowR = 0f
        karaokeHighL = 0f; karaokeHighR = 0f
        fftRing.fill(0f)
        fftWritePos = 0
        fftHopCount = 0
    }

    override fun reset() {
        flush()
        appliedVocalLevel = if (MonsterAudioBus.config.value.karaokeEnabled) {
            MonsterAudioBus.config.value.karaokeVocalLevel.coerceIn(0f, 1f)
        } else {
            1f
        }
        smoothBands.fill(0f)
        if (isAudible()) {
            MonsterAudioBus.publishSpectrum(smoothBands)
        }
    }
}
