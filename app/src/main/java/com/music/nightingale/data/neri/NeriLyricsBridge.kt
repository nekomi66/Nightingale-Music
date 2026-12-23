package com.music.nightingale.data.neri

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.music.nightingale.data.lyrics.LyricLine
import com.music.nightingale.data.lyrics.LyricsRepository
import com.music.nightingale.data.lyrics.LyricsSource
import com.music.nightingale.data.lyrics.NeriLyricParsers
import com.music.nightingale.data.sources.SourceKind
import com.music.nightingale.data.sources.SourceRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Connects NeriPlayer's multi-source lyrics (Netease YRC + bilingual translation, Bilibili CC,
 * OpenSubsonic structured lyrics) into 夜莺音乐's [LyricsRepository], and manages 夜莺音乐-styled
 * external lyrics surfaces (Floating Overlay, Bluetooth AVRCP metadata, Status-bar ticker).
 */
object NeriLyricsBridge {

    private val _floatingLyricsEnabled = MutableStateFlow(false)
    val floatingLyricsEnabled: StateFlow<Boolean> = _floatingLyricsEnabled.asStateFlow()

    private val _bluetoothLyricsEnabled = MutableStateFlow(false)
    val bluetoothLyricsEnabled: StateFlow<Boolean> = _bluetoothLyricsEnabled.asStateFlow()

    private val _currentLyricLine = MutableStateFlow<String?>(null)
    val currentLyricLine: StateFlow<String?> = _currentLyricLine.asStateFlow()

    private val _currentTranslationLine = MutableStateFlow<String?>(null)
    val currentTranslationLine: StateFlow<String?> = _currentTranslationLine.asStateFlow()

    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayView: View? = null
    private var primaryTextView: TextView? = null
    private var secondaryTextView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private const val PREF_NAME = "nightingale_lyrics_bridge"
    private const val KEY_FLOATING = "floating_lyrics"
    private const val KEY_BLUETOOTH = "bluetooth_lyrics"
    private var prefs: android.content.SharedPreferences? = null

    fun install(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val store = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        _bluetoothLyricsEnabled.value = store.getBoolean(KEY_BLUETOOTH, false)
        val wantFloating = store.getBoolean(KEY_FLOATING, false)
        if (wantFloating && Settings.canDrawOverlays(ctx)) {
            _floatingLyricsEnabled.value = true
            mainHandler.post { showOverlay(ctx) }
        }
        LyricsRepository.externalFetcher = { source, videoId, title, artist, durationMs ->
            fetchExternalLyrics(source, videoId, title, artist, durationMs)
        }
    }

    fun setBluetoothLyricsEnabled(enabled: Boolean) {
        _bluetoothLyricsEnabled.value = enabled
        prefs?.edit()?.putBoolean(KEY_BLUETOOTH, enabled)?.apply()
    }

    fun setFloatingLyricsEnabled(enabled: Boolean): Boolean {
        val ctx = appContext ?: return false
        if (enabled && !Settings.canDrawOverlays(ctx)) {
            _floatingLyricsEnabled.value = false
            prefs?.edit()?.putBoolean(KEY_FLOATING, false)?.apply()
            return false
        }
        _floatingLyricsEnabled.value = enabled
        prefs?.edit()?.putBoolean(KEY_FLOATING, enabled)?.apply()
        mainHandler.post {
            if (enabled) showOverlay(ctx) else hideOverlay()
        }
        return true
    }

    fun updateActiveLyric(primary: String?, translation: String? = null) {
        if (_currentLyricLine.value == primary && _currentTranslationLine.value == translation) return
        _currentLyricLine.value = primary
        _currentTranslationLine.value = translation
        if (_floatingLyricsEnabled.value) {
            mainHandler.post {
                primaryTextView?.text = primary.orEmpty().ifBlank { "♪" }
                val sub = translation.orEmpty()
                secondaryTextView?.apply {
                    text = sub
                    visibility = if (sub.isNotBlank()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    /** Formats current lyric line cleanly for Bluetooth AVRCP / HarmonyOS 4.2 subtitle cap (<= 240 UTF-8 bytes). */
    fun formatExternalMetadataLine(fallbackArtist: String): String {
        if (!_bluetoothLyricsEnabled.value) return fallbackArtist
        val line = _currentLyricLine.value?.trim().orEmpty()
        if (line.isBlank()) return fallbackArtist
        val sub = _currentTranslationLine.value?.trim().orEmpty()
        val combined = if (sub.isNotBlank()) "$line · $sub" else line
        return trimUtf8Bytes(combined, 240)
    }

    private suspend fun fetchExternalLyrics(
        source: LyricsSource,
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? = when (source) {
        LyricsSource.NETEASE_YRC -> fetchNeteaseLyrics(videoId, title, artist, durationMs)
        LyricsSource.KUGOU_KRC -> fetchKugouKrcLyrics(title, artist, durationMs)
        LyricsSource.QQ_QRC -> fetchQqLyrics(title, artist, durationMs)
        LyricsSource.BILIBILI_CC -> fetchBilibiliCcLyrics(videoId)
        LyricsSource.SUBSONIC_LYRICS -> fetchSubsonicLyrics(videoId, title, artist)
        else -> null
    }

    private val VERSION_MARKERS = listOf(
        "live", "现场", "演唱会", "翻唱", "cover", "dj", "remix", "伴奏",
        "instrumental", "纯音乐", "demo", "片段", "变速", "slowed", "sped up",
        "acoustic", "吉他版", "钢琴版", "女生版", "男生版", "合唱",
    )

    private val ARTIST_SPLIT = Regex("""\s*(?:,|/|、|&|\+|×|\bx\b|\bfeat\.?\b|\bft\.?\b|\bwith\b)\s*""", RegexOption.IGNORE_CASE)

    private fun normalizeLyricToken(raw: String): String =
        raw.lowercase(java.util.Locale.ROOT)
            .replace(Regex("""[（(\[【][^）)\]】]*[）)\]】]"""), " ")
            .replace(Regex("""[^\p{L}\p{Nd}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun extractVersionTags(raw: String): Set<String> {
        val lower = raw.lowercase(java.util.Locale.ROOT)
        return VERSION_MARKERS.filterTo(LinkedHashSet()) { marker ->
            if (marker.all { it.isLetter() || it == ' ' }) {
                Regex("""\b${Regex.escape(marker)}\b""").containsMatchIn(lower)
            } else {
                lower.contains(marker)
            }
        }
    }

    /**
     * Scores a lyrics search candidate against the playing track; returns null when the
     * candidate is clearly a different recording/version (wrong artist, mismatched
     * Live/Remix/Cover tag, or far-off duration).
     */
    private fun scoreLyricsCandidate(
        wantTitle: String,
        wantArtist: String,
        wantDurationMs: Long,
        candTitle: String,
        candArtist: String,
        candDurationMs: Long,
    ): Int? {
        val wantBase = normalizeLyricToken(wantTitle)
        val candBase = normalizeLyricToken(candTitle)
        if (wantBase.isBlank() || candBase.isBlank()) return null

        var score = 0
        score += when {
            candBase == wantBase -> 50
            candBase.contains(wantBase) || wantBase.contains(candBase) -> 28
            else -> return null
        }

        // Artist verification: reject completely unrelated covers/homonyms
        val wantArtists = wantArtist.split(ARTIST_SPLIT).map(::normalizeLyricToken).filter { it.isNotBlank() }
        val candArtists = candArtist.split(ARTIST_SPLIT).map(::normalizeLyricToken).filter { it.isNotBlank() }
        if (wantArtists.isNotEmpty() && candArtists.isNotEmpty()) {
            val matchedCount = wantArtists.count { w ->
                candArtists.any { c -> c == w || c.contains(w) || w.contains(c) }
            }
            if (matchedCount == 0) return null
            score += if (matchedCount == wantArtists.size) 35 else 20
        }

        // Version tag parity (Live / DJ / Remix / Cover / Instrumental)
        val wantTags = extractVersionTags(wantTitle)
        val candTags = extractVersionTags(candTitle)
        val unwantedExtraTags = candTags - wantTags
        val missingWantedTags = wantTags - candTags
        score -= unwantedExtraTags.size * 45
        score -= missingWantedTags.size * 30
        if (wantTags.isNotEmpty() && candTags.containsAll(wantTags)) score += 15

        // Duration verification
        if (wantDurationMs > 0L && candDurationMs > 0L) {
            val diffMs = abs(candDurationMs - wantDurationMs)
            when {
                diffMs <= 2_500L -> score += 30
                diffMs <= 6_000L -> score += 18
                diffMs <= 12_000L -> score += 5
                diffMs <= 20_000L -> score -= 25
                else -> return null
            }
        }
        return score.takeIf { it >= 35 }
    }

    private suspend fun fetchNeteaseLyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? {
        val parsed = SourceRegistry.parseTrackKey(videoId)
        val directId = parsed?.let { (configId, trackId) ->
            if (SourceRegistry.config(configId)?.kind == SourceKind.NETEASE) trackId.toLongOrNull() else null
        }
        val songId = directId ?: run {
            val candidates = NeteaseClient.searchSongs("$title $artist".trim(), limit = 8)
            candidates.mapNotNull { c ->
                val s = scoreLyricsCandidate(
                    wantTitle = title,
                    wantArtist = artist,
                    wantDurationMs = durationMs,
                    candTitle = c.title,
                    candArtist = c.artist,
                    candDurationMs = c.durationMs,
                ) ?: return@mapNotNull null
                s to c.id
            }.maxByOrNull { it.first }?.second
        } ?: return null

        val payload = NeteaseClient.getLyrics(songId) ?: return null
        val primaryRaw = payload.yrc ?: payload.lrc ?: return null
        val lines = NeriLyricParsers.parseAuto(primaryRaw, payload.tlyric)
        return lines.takeIf { it.isNotEmpty() }
    }

    private suspend fun fetchKugouKrcLyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val keyword = "$title $artist".trim()
            if (keyword.isBlank()) return@runCatching null
            val enc = java.net.URLEncoder.encode(keyword, "UTF-8")
            val durParam = if (durationMs > 0L) "&duration=$durationMs" else ""
            val searchReq = okhttp3.Request.Builder()
                .url("https://lyrics.kugou.com/search?ver=1&man=yes&client=mobi&keyword=$enc$durParam")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            val searchBody = com.music.nightingale.data.Http.client.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string().orEmpty()
            }
            val candidates = org.json.JSONObject(searchBody).optJSONArray("candidates") ?: return@runCatching null
            if (candidates.length() == 0) return@runCatching null
            var bestObj: org.json.JSONObject? = null
            var bestScore = Int.MIN_VALUE
            val limit = minOf(candidates.length(), 10)
            for (i in 0 until limit) {
                val obj = candidates.optJSONObject(i) ?: continue
                val candSong = obj.optString("song").ifBlank { title }
                val candSinger = obj.optString("singer").ifBlank { artist }
                val candDur = obj.optLong("duration", 0L)
                val baseScore = scoreLyricsCandidate(
                    wantTitle = title,
                    wantArtist = artist,
                    wantDurationMs = durationMs,
                    candTitle = candSong,
                    candArtist = candSinger,
                    candDurationMs = candDur,
                ) ?: continue
                val kugouBonus = (obj.optInt("score", 0) / 10).coerceIn(0, 6)
                val total = baseScore + kugouBonus
                if (total > bestScore) {
                    bestScore = total
                    bestObj = obj
                }
            }
            val picked = bestObj ?: return@runCatching null
            val id = picked.optString("id")
            val accesskey = picked.optString("accesskey")
            if (id.isBlank() || accesskey.isBlank()) return@runCatching null

            val dlReq = okhttp3.Request.Builder()
                .url("https://lyrics.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$accesskey&fmt=krc&charset=utf8")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            val dlBody = com.music.nightingale.data.Http.client.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string().orEmpty()
            }
            val contentB64 = org.json.JSONObject(dlBody).optString("content").trim()
            if (contentB64.isBlank()) return@runCatching null
            val rawBytes = android.util.Base64.decode(contentB64, android.util.Base64.DEFAULT)
            if (rawBytes.size <= 4) return@runCatching null
            val krcKey = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
            val xored = ByteArray(rawBytes.size - 4) { i ->
                ((rawBytes[i + 4].toInt() and 0xFF) xor krcKey[i % krcKey.size]).toByte()
            }
            val krcText = java.util.zip.InflaterInputStream(java.io.ByteArrayInputStream(xored))
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseKrc(krcText).takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun parseKrc(krc: String): List<LyricLine> {
        val lineRegex = Regex("""^\[(\d+),(\d+)\](.*)$""")
        val wordRegex = Regex("""<(\d+),(\d+),\d+>([^<]*)""")
        val result = ArrayList<LyricLine>()
        krc.lineSequence().forEach { raw ->
            val m = lineRegex.matchEntire(raw.trim()) ?: return@forEach
            val lineStart = m.groupValues[1].toLongOrNull() ?: return@forEach
            val lineDur = m.groupValues[2].toLongOrNull() ?: 0L
            val body = m.groupValues[3]
            val words = wordRegex.findAll(body).mapNotNull { wm ->
                val offset = wm.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val dur = wm.groupValues[2].toLongOrNull() ?: 0L
                val txt = wm.groupValues[3]
                if (txt.isEmpty()) return@mapNotNull null
                com.music.nightingale.data.lyrics.LyricWord(
                    startMs = lineStart + offset,
                    endMs = lineStart + offset + dur.coerceAtLeast(1L),
                    text = txt,
                )
            }.toList()
            val fullText = if (words.isNotEmpty()) words.joinToString("") { it.text } else body.trim()
            if (fullText.isNotBlank()) {
                result += LyricLine(
                    timeMs = lineStart,
                    text = fullText,
                    words = words,
                    sungUntilMs = if (lineDur > 0L) lineStart + lineDur else 0L,
                )
            }
        }
        return result
    }

    private fun stripJsonp(raw: String): String {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
    }

    private fun unescapeHtml(raw: String): String = raw
        .replace("&apos;", "'")
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&#10;", "\n")
        .replace("&#13;", "")

    private suspend fun fetchQqLyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val keyword = "$title $artist".trim()
            if (keyword.isBlank()) return@runCatching null
            val enc = java.net.URLEncoder.encode(keyword, "UTF-8")
            val searchReq = okhttp3.Request.Builder()
                .url("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w=$enc&format=json&n=8")
                .header("Referer", "https://y.qq.com/")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            val searchBody = com.music.nightingale.data.Http.client.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string().orEmpty()
            }
            val list = org.json.JSONObject(stripJsonp(searchBody))
                .optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list") ?: return@runCatching null
            if (list.length() == 0) return@runCatching null
            var bestMid = ""
            var bestScore = Int.MIN_VALUE
            for (i in 0 until minOf(list.length(), 8)) {
                val item = list.optJSONObject(i) ?: continue
                val mid = item.optString("songmid")
                if (mid.isBlank()) continue
                val candName = item.optString("songname")
                val singersArr = item.optJSONArray("singer")
                val candSinger = buildString {
                    if (singersArr != null) {
                        for (s in 0 until singersArr.length()) {
                            val n = singersArr.optJSONObject(s)?.optString("name").orEmpty()
                            if (n.isNotBlank()) {
                                if (isNotEmpty()) append(" / ")
                                append(n)
                            }
                        }
                    }
                }
                val candDurMs = item.optLong("interval", 0L) * 1000L
                val s = scoreLyricsCandidate(
                    wantTitle = title,
                    wantArtist = artist,
                    wantDurationMs = durationMs,
                    candTitle = candName,
                    candArtist = candSinger,
                    candDurationMs = candDurMs,
                ) ?: continue
                if (s > bestScore) {
                    bestScore = s
                    bestMid = mid
                }
            }
            if (bestMid.isBlank()) return@runCatching null

            val lrcReq = okhttp3.Request.Builder()
                .url("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$bestMid&format=json&nobase64=1")
                .header("Referer", "https://y.qq.com/")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            val lrcBody = com.music.nightingale.data.Http.client.newCall(lrcReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string().orEmpty()
            }
            val json = org.json.JSONObject(stripJsonp(lrcBody))
            val lrc = json.optString("lyric").takeIf { it.isNotBlank() }?.let(::unescapeHtml) ?: return@runCatching null
            val trans = json.optString("trans").takeIf { it.isNotBlank() }?.let(::unescapeHtml)
            NeriLyricParsers.parseAuto(lrc, trans).takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private suspend fun fetchBilibiliCcLyrics(videoId: String): List<LyricLine>? {
        val (configId, trackId) = SourceRegistry.parseTrackKey(videoId) ?: return null
        if (SourceRegistry.config(configId)?.kind != SourceKind.BILIBILI) return null
        val parts = trackId.split('#')
        val bvid = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val cid = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        val cues = BiliClient.getCcSubtitles(bvid, cid)
        if (cues.isEmpty()) return null
        return cues.map { cue ->
            LyricLine(timeMs = cue.startMs, text = cue.text, sungUntilMs = cue.endMs)
        }
    }

    private suspend fun fetchSubsonicLyrics(
        videoId: String,
        title: String,
        artist: String,
    ): List<LyricLine>? {
        val (configId, trackId) = SourceRegistry.parseTrackKey(videoId) ?: return null
        if (SourceRegistry.config(configId)?.kind != SourceKind.SUBSONIC) return null
        val creds = SubsonicProfileStore.get(configId) ?: return null
        val raw = SubsonicClient.getLyrics(creds, trackId, artist, title) ?: return null
        return NeriLyricParsers.parseAuto(raw).takeIf { it.isNotEmpty() }
    }

    private fun showOverlay(context: Context) {
        if (overlayView != null) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val density = context.resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (10 * density).toInt()

        // 夜莺音乐 frosted dark pill aesthetics (#CC1C1C1E + subtle white rim)
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * density
            setColor(Color.argb(208, 28, 28, 30))
            setStroke((0.8f * density).toInt().coerceAtLeast(1), Color.argb(38, 255, 255, 255))
        }

        val primary = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 2
            text = _currentLyricLine.value.orEmpty().ifBlank { "♪ 夜莺音乐" }
        }
        val secondary = TextView(context).apply {
            setTextColor(Color.argb(185, 255, 255, 255))
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            val sub = _currentTranslationLine.value.orEmpty()
            text = sub
            visibility = if (sub.isNotBlank()) View.VISIBLE else View.GONE
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = bg
            setPadding(padH, padV, padH, padV)
            addView(primary)
            addView(secondary)
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (72 * density).toInt()
        }

        // Smooth drag positioning
        var startY = 0
        var touchY = 0f
        container.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = params.y
                    touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (startY + (ev.rawY - touchY)).toInt().coerceAtLeast(0)
                    runCatching { wm.updateViewLayout(container, params) }
                    true
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(container, params)
            overlayView = container
            primaryTextView = primary
            secondaryTextView = secondary
            layoutParams = params
        }
    }

    private fun hideOverlay() {
        val view = overlayView ?: return
        val ctx = appContext ?: return
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        runCatching { wm?.removeView(view) }
        overlayView = null
        primaryTextView = null
        secondaryTextView = null
        layoutParams = null
    }

    private fun trimUtf8Bytes(input: String, maxBytes: Int): String {
        val bytes = input.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return input
        var end = input.length
        while (end > 0 && input.substring(0, end).toByteArray(Charsets.UTF_8).size > maxBytes - 3) {
            end--
        }
        return input.substring(0, end) + "…"
    }
}
