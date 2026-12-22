package com.music.nightingale.playback.booming

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import com.music.nightingale.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

@Serializable
data class AutoEqPoint(val frequencyHz: Double, val gainDb: Double)

@Serializable
data class AutoEqProfile(
    val name: String,
    val preampDb: Float = 0f,
    val points: List<AutoEqPoint> = emptyList(),
) {
    /**
     * BoomingMusic log10-frequency interpolation onto the 15-band graphic EQ centers.
     */
    fun interpolateToBands(targetHz: FloatArray = Booming15BandEq.FREQUENCIES_HZ): FloatArray {
        if (points.isEmpty()) return FloatArray(targetHz.size)
        val sorted = points.sortedBy { it.frequencyHz }
        return FloatArray(targetHz.size) { i ->
            val f = targetHz[i].toDouble()
            val raw = when {
                f <= sorted.first().frequencyHz -> sorted.first().gainDb
                f >= sorted.last().frequencyHz -> sorted.last().gainDb
                else -> {
                    val hiIdx = sorted.indexOfFirst { it.frequencyHz >= f }.coerceAtLeast(1)
                    val lo = sorted[hiIdx - 1]
                    val hi = sorted[hiIdx]
                    val logLo = log10(lo.frequencyHz.coerceAtLeast(1.0))
                    val logHi = log10(hi.frequencyHz.coerceAtLeast(1.0))
                    val t = if (logHi > logLo) ((log10(f) - logLo) / (logHi - logLo)).coerceIn(0.0, 1.0) else 0.0
                    lo.gainDb + t * (hi.gainDb - lo.gainDb)
                }
            }
            (raw.toFloat() + preampDb).coerceIn(-15f, 15f)
        }
    }
}

/**
 * Parses both BoomingMusic `GraphicEQ:` files and NeriPlayer / Equalizer APO `ParametricEQ.txt` files.
 */
object AutoEqParser {
    private val PARAM_PREAMP = Regex("""(?i)^Preamp:\s*([+-]?\d+(?:\.\d+)?)\s*dB""")
    private val PARAM_FILTER = Regex(
        """(?i)^Filter\s+\d+:\s*ON\s+(PK|LS|HS|LSC|HSC)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz\s+Gain\s+([+-]?\d+(?:\.\d+)?)\s*dB(?:\s+Q\s+(\d+(?:\.\d+)?))?""",
    )

    fun parse(name: String, rawText: String): AutoEqProfile? {
        val text = rawText.trim()
        if (text.isBlank()) return null

        // 1) GraphicEQ: 25 -1.2; 40 0.5; ...
        val graphicLine = text.lineSequence().firstOrNull { it.trim().startsWith("GraphicEQ:", ignoreCase = true) }
        if (graphicLine != null) {
            val body = graphicLine.substringAfter(':').trim()
            val pts = body.split(';').mapNotNull { pair ->
                val parts = pair.trim().split(Regex("\\s+"))
                val f = parts.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
                val g = parts.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
                AutoEqPoint(f, g)
            }
            if (pts.isNotEmpty()) return AutoEqProfile(name = name, preampDb = 0f, points = pts)
        }

        // 2) ParametricEQ.txt (Equalizer APO)
        var preamp = 0f
        val pts = mutableListOf<AutoEqPoint>()
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            PARAM_PREAMP.find(trimmed)?.let { preamp = it.groupValues[1].toFloatOrNull() ?: 0f }
            PARAM_FILTER.find(trimmed)?.let { m ->
                val fc = m.groupValues[2].toDoubleOrNull() ?: return@let
                val gain = m.groupValues[3].toDoubleOrNull() ?: return@let
                pts.add(AutoEqPoint(fc, gain))
            }
        }
        return if (pts.isNotEmpty()) AutoEqProfile(name = name, preampDb = preamp, points = pts) else null
    }
}

@Serializable
data class Eq15State(
    val enabled: Boolean = false,
    val bandsDb: List<Float> = List(15) { 0f },
    val activeProfileName: String? = null,
    val limiterEnabled: Boolean = true,
)

/**
 * Ported from BoomingMusic (GPL-3.0): 15-Band Graphic Equalizer backed by Android's
 * [DynamicsProcessing] (API 28+, PreEQ + Limiter) + curated & remote AutoEQ headphone profiles.
 */
object Booming15BandEq {
    val FREQUENCIES_HZ = floatArrayOf(
        25f, 40f, 63f, 100f, 160f, 250f, 400f, 630f,
        1000f, 1600f, 2500f, 4000f, 6300f, 10000f, 16000f,
    )

    val BUILTIN_AUTOEQ_PROFILES: List<AutoEqProfile> = listOf(
        AutoEqProfile(
            name = "Harman 2019 (In-Ear)",
            points = listOf(
                AutoEqPoint(25.0, 3.2), AutoEqPoint(63.0, 2.5), AutoEqPoint(160.0, 0.4),
                AutoEqPoint(400.0, -0.5), AutoEqPoint(1000.0, 0.0), AutoEqPoint(2500.0, 2.2),
                AutoEqPoint(4000.0, 1.8), AutoEqPoint(10000.0, -0.6), AutoEqPoint(16000.0, 0.4),
            ),
        ),
        AutoEqProfile(
            name = "Huawei FreeBuds Pro 3 (AutoEQ)",
            points = listOf(
                AutoEqPoint(25.0, 1.5), AutoEqPoint(63.0, 0.8), AutoEqPoint(160.0, -1.6),
                AutoEqPoint(400.0, -1.2), AutoEqPoint(1000.0, 0.4), AutoEqPoint(2500.0, 1.9),
                AutoEqPoint(4000.0, 1.4), AutoEqPoint(6300.0, -1.5), AutoEqPoint(10000.0, 0.6),
                AutoEqPoint(16000.0, 1.2),
            ),
        ),
        AutoEqProfile(
            name = "Apple AirPods Pro 2 (AutoEQ)",
            points = listOf(
                AutoEqPoint(25.0, 2.0), AutoEqPoint(63.0, 1.2), AutoEqPoint(160.0, -1.0),
                AutoEqPoint(400.0, -0.8), AutoEqPoint(1000.0, 0.2), AutoEqPoint(2500.0, 1.6),
                AutoEqPoint(4000.0, 0.9), AutoEqPoint(6300.0, -0.8), AutoEqPoint(10000.0, 1.1),
                AutoEqPoint(16000.0, 1.5),
            ),
        ),
        AutoEqProfile(
            name = "Sony WH-1000XM5 (AutoEQ)",
            points = listOf(
                AutoEqPoint(25.0, -1.8), AutoEqPoint(63.0, -3.4), AutoEqPoint(160.0, -3.8),
                AutoEqPoint(400.0, -1.2), AutoEqPoint(1000.0, 0.6), AutoEqPoint(2500.0, 2.8),
                AutoEqPoint(4000.0, 2.4), AutoEqPoint(6300.0, 1.2), AutoEqPoint(10000.0, 0.8),
                AutoEqPoint(16000.0, 1.4),
            ),
        ),
        AutoEqProfile(
            name = "Sennheiser HD 650 (AutoEQ)",
            points = listOf(
                AutoEqPoint(25.0, 5.2), AutoEqPoint(40.0, 4.1), AutoEqPoint(63.0, 2.4),
                AutoEqPoint(160.0, -1.4), AutoEqPoint(400.0, -0.8), AutoEqPoint(1000.0, 0.0),
                AutoEqPoint(2500.0, 0.5), AutoEqPoint(4000.0, 1.6), AutoEqPoint(6300.0, 2.1),
                AutoEqPoint(10000.0, 1.4), AutoEqPoint(16000.0, 0.8),
            ),
        ),
        AutoEqProfile(
            name = "Moondrop Blessing 3 (AutoEQ)",
            points = listOf(
                AutoEqPoint(25.0, 2.4), AutoEqPoint(63.0, 1.8), AutoEqPoint(160.0, 0.6),
                AutoEqPoint(400.0, 0.0), AutoEqPoint(1000.0, -0.4), AutoEqPoint(2500.0, -0.8),
                AutoEqPoint(4000.0, -0.6), AutoEqPoint(6300.0, -1.2), AutoEqPoint(10000.0, 0.4),
            ),
        ),
    )

    private const val PREF_NAME = "nightingale_booming_eq15"
    private const val KEY_STATE = "eq15_state"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var prefs: SharedPreferences? = null
    private var attachedSessionId: Int = 0
    private var dynamics: DynamicsProcessing? = null

    private val _state = MutableStateFlow(Eq15State())
    val state: StateFlow<Eq15State> = _state.asStateFlow()

    fun init(context: Context) {
        val store = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        store.getString(KEY_STATE, null)?.let { raw ->
            runCatching { json.decodeFromString(Eq15State.serializer(), raw) }
                .getOrNull()
                ?.takeIf { it.bandsDb.size == 15 }
                ?.let { _state.value = it }
        }
    }

    fun attachToAudioSession(audioSessionId: Int) {
        if (audioSessionId <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (attachedSessionId == audioSessionId && dynamics != null) {
            applyCurrentState()
            return
        }
        release()
        attachedSessionId = audioSessionId
        runCatching {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                true,
                FREQUENCIES_HZ.size,
                false,
                0,
                false,
                0,
                true,
            ).build()
            dynamics = DynamicsProcessing(0, audioSessionId, config)
            applyCurrentState()
        }
    }

    fun release() {
        runCatching { dynamics?.release() }
        dynamics = null
        attachedSessionId = 0
    }

    fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }

    fun setBandGain(index: Int, gainDb: Float) = update { cur ->
        if (index !in 0 until 15) return@update cur
        val mutable = cur.bandsDb.toMutableList()
        mutable[index] = gainDb.coerceIn(-15f, 15f)
        cur.copy(bandsDb = mutable, activeProfileName = null)
    }

    fun applyAutoEqProfile(profile: AutoEqProfile) = update { cur ->
        cur.copy(
            enabled = true,
            bandsDb = profile.interpolateToBands().toList(),
            activeProfileName = profile.name,
        )
    }

    fun resetFlat() = update { cur ->
        cur.copy(bandsDb = List(15) { 0f }, activeProfileName = "Flat")
    }

    fun importAutoEqText(name: String, rawText: String): Boolean {
        val profile = AutoEqParser.parse(name, rawText) ?: return false
        applyAutoEqProfile(profile)
        return true
    }

    /** Downloads a remote AutoEq GraphicEQ.txt directly from URL (e.g. mardous/AutoEq GitHub). */
    suspend fun fetchRemoteAutoEq(name: String, rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(rawUrl).build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                importAutoEqText(name, resp.body.string())
            }
        }.getOrDefault(false)
    }

    private fun update(transform: (Eq15State) -> Eq15State) {
        val next = transform(_state.value)
        _state.value = next
        prefs?.edit()?.putString(KEY_STATE, json.encodeToString(Eq15State.serializer(), next))?.apply()
        applyCurrentState()
    }

    private fun applyCurrentState() {
        val dp = dynamics ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val cur = _state.value
        runCatching {
            val eq = DynamicsProcessing.Eq(true, cur.enabled, FREQUENCIES_HZ.size)
            for (i in FREQUENCIES_HZ.indices) {
                val cutoff = if (i < FREQUENCIES_HZ.lastIndex) {
                    (FREQUENCIES_HZ[i] * FREQUENCIES_HZ[i + 1]).toDouble().pow(0.5).toFloat()
                } else {
                    20_000f
                }
                eq.setBand(i, DynamicsProcessing.EqBand(true, cutoff, cur.bandsDb.getOrElse(i) { 0f }))
            }
            dp.setPreEqAllChannelsTo(eq)
            val limiter = DynamicsProcessing.Limiter(true, cur.limiterEnabled, 0, 1.0f, 60.0f, 10.0f, -0.3f, 0.0f)
            dp.setLimiterAllChannelsTo(limiter)
            dp.enabled = cur.enabled
        }
    }

    fun formatFreqLabel(hz: Float): String =
        if (hz >= 1000f) {
            val k = hz / 1000f
            if (k == k.toInt().toFloat()) "${k.toInt()}k" else String.format(Locale.US, "%.1fk", k)
        } else {
            "${hz.toInt()}"
        }
}
