package com.music.nightingale.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Unified Apple Music word/syllable-synced (TTML) lyrics provider.
 *
 * Races the fastest Apple Music TTML hosts ([LrcRed], [BetterLyrics], [BiniLyrics],
 * and Paxsenix Apple Music TTML mirror) so a single host outage never drops
 * Apple Music syllable timing.
 */
object AppleMusicLyrics {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val PAXSENIX_APPLE_ENDPOINT = "https://lyrics.paxsenix.org/apple-music/lyrics"

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        isrc: String? = null,
        hit: BiniLyrics.Hit? = null,
        get: suspend (String) -> String? = ::lyricsGet,
    ): List<LyricLine>? = coroutineScope {
        val lrcRedJob = async(Dispatchers.IO) {
            runCatching { LrcRed.lyrics(title, artist, durationMs, isrc, get) }.getOrNull()
        }
        val betterJob = async(Dispatchers.IO) {
            runCatching { BetterLyrics.lyrics(title, artist, durationMs, album) }.getOrNull()
        }
        val biniJob = async(Dispatchers.IO) {
            runCatching {
                (hit?.let { BiniLyrics.lyricsFor(it, get) }
                    ?: BiniLyrics.lyrics(title, artist, durationMs, album, isrc, get))
                    ?.lines
            }.getOrNull()
        }
        val paxJob = async(Dispatchers.IO) {
            runCatching { fetchPaxsenixAppleMusic(title, artist, album) }.getOrNull()
        }

        val jobs = listOf(lrcRedJob, betterJob, biniJob, paxJob)
        var fallbackSynced: List<LyricLine>? = null
        try {
            for (job in jobs) {
                val res = job.await() ?: continue
                if (res.hasRichWordSync()) return@coroutineScope res
                if (fallbackSynced == null && res.any { it.timeMs > 0L }) {
                    fallbackSynced = res
                }
            }
            fallbackSynced
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    private suspend fun fetchPaxsenixAppleMusic(
        title: String,
        artist: String,
        album: String?,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val url = PAXSENIX_APPLE_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("title", title)
            .addQueryParameter("artist", artist)
            .apply {
                if (!album.isNullOrBlank()) addQueryParameter("album", album)
            }
            .build()
        val body = lyricsGet(url.toString()) ?: return@withContext null
        val trimmed = body.trim()
        if (trimmed.startsWith("<")) {
            return@withContext TtmlLyrics.parse(trimmed).takeIf { it.isNotEmpty() }
        }
        val root = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return@withContext null
        val ttml = (root["ttml"] as? JsonPrimitive)?.contentOrNull
            ?: (root["ttmlContent"] as? JsonPrimitive)?.contentOrNull
        if (!ttml.isNullOrBlank()) {
            val parsed = TtmlLyrics.parse(ttml)
            if (parsed.isNotEmpty()) return@withContext parsed
        }
        val content = root["content"] as? JsonArray ?: return@withContext null
        val lines = buildList {
            for (entry in content) {
                val obj = entry as? JsonObject ?: continue
                val lineTextParts = obj["text"] as? JsonArray
                if (lineTextParts != null && lineTextParts.isNotEmpty()) {
                    val words = buildList {
                        for (part in lineTextParts) {
                            val po = part as? JsonObject ?: continue
                            val wText = (po["text"] as? JsonPrimitive)?.contentOrNull ?: continue
                            val wStart = (po["timestamp"] as? JsonPrimitive)?.longOrNull ?: continue
                            val wEnd = (po["endtime"] as? JsonPrimitive)?.longOrNull
                                ?: (wStart + 250L)
                            val partFlag = (po["part"] as? JsonPrimitive)?.contentOrNull == "true"
                            val rendered = if (partFlag || wText.endsWith(" ")) wText else "$wText "
                            add(LyricWord(wStart, maxOf(wStart + 20L, wEnd), rendered))
                        }
                    }
                    val startMs = (obj["timestamp"] as? JsonPrimitive)?.longOrNull
                        ?: words.firstOrNull()?.startMs
                        ?: continue
                    val endMs = (obj["endtime"] as? JsonPrimitive)?.longOrNull
                        ?: words.lastOrNull()?.endMs
                    val full = words.joinToString("") { it.text }.trim()
                    if (full.isNotBlank()) {
                        add(LyricLine(timeMs = startMs, text = full, words = words, sungUntilMs = endMs))
                    }
                } else {
                    val plain = (obj["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    val startMs = (obj["timestamp"] as? JsonPrimitive)?.longOrNull ?: continue
                    val endMs = (obj["endtime"] as? JsonPrimitive)?.longOrNull
                    if (plain.isNotBlank()) {
                        add(LyricLine(timeMs = startMs, text = plain, sungUntilMs = endMs))
                    }
                }
            }
        }
        lines.takeIf { it.isNotEmpty() }
    }
}

/**
 * True when a lyric document carries genuine song-wide word-by-word timing
 * (at least 3 word-synced lines or >= 35% of non-blank lines), preventing a
 * broken 1-line stub from shadowing a true word-synced provider.
 */
fun List<LyricLine>.hasRichWordSync(): Boolean {
    val nonBlank = count { it.text.isNotBlank() }
    if (nonBlank == 0) return false
    val wordLines = count { it.isWordSynced }
    return wordLines >= 3 || (wordLines > 0 && wordLines.toFloat() / nonBlank >= 0.35f)
}

/**
 * Refines coarse word-by-word timings into finer per-character (for CJK) and
 * per-word (for multi-word Latin chunks) [LyricWord] runs while preserving exact
 * start/end boundaries, so every character lights up smoothly instead of jumping
 * in multi-character blocks.
 */
fun List<LyricLine>.refineWordTimings(): List<LyricLine> = map { line ->
    val refinedWords = if (line.words.isNotEmpty()) refineRuns(line.words) else line.words
    val refinedBg = line.background?.let { bg ->
        if (bg.words.isNotEmpty()) bg.copy(words = refineRuns(bg.words)) else bg
    }
    if (refinedWords === line.words && refinedBg === line.background) {
        line
    } else {
        line.copy(words = refinedWords, background = refinedBg)
    }
}

private fun refineRuns(words: List<LyricWord>): List<LyricWord> {
    var needsSplit = false
    for (w in words) {
        if (shouldSubdivide(w.text)) {
            needsSplit = true
            break
        }
    }
    if (!needsSplit) return words
    val out = ArrayList<LyricWord>(words.size * 2)
    for (w in words) {
        if (!shouldSubdivide(w.text)) {
            out.add(w)
            continue
        }
        val tokens = splitIntoFineTokens(w.text)
        if (tokens.size <= 1) {
            out.add(w)
            continue
        }
        val totalDur = (w.endMs - w.startMs).coerceAtLeast(tokens.size * 20L)
        val weights = tokens.map { tokenWeight(it) }
        val totalWeight = weights.sum().coerceAtLeast(1f)
        var cursor = w.startMs.toDouble()
        for (idx in tokens.indices) {
            val sliceMs = totalDur * (weights[idx] / totalWeight)
            val segStart = if (idx == 0) w.startMs else cursor.toLong()
            val segEnd = if (idx == tokens.lastIndex) {
                maxOf(segStart + 20L, w.endMs)
            } else {
                maxOf(segStart + 20L, (cursor + sliceMs).toLong())
            }
            out.add(LyricWord(startMs = segStart, endMs = segEnd, text = tokens[idx]))
            cursor += sliceMs
        }
    }
    return out
}

private fun shouldSubdivide(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.length <= 1) return false
    // Multi-character CJK chunk (e.g. "我爱你" in one span) -> split per character
    var cjkCount = 0
    for (ch in trimmed) {
        if (isCjkChar(ch)) cjkCount++
    }
    if (cjkCount >= 2) return true
    // Multi-word space-separated Latin chunk (e.g. "in the night") -> split per word
    return trimmed.indexOf(' ') in 1 until trimmed.lastIndex
}

private fun splitIntoFineTokens(text: String): List<String> {
    val tokens = mutableListOf<String>()
    val buf = StringBuilder()
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (isCjkChar(ch)) {
            if (buf.isNotEmpty()) {
                tokens.add(buf.toString())
                buf.setLength(0)
            }
            // Attach trailing punctuation or spaces immediately following a CJK character
            val cjkToken = StringBuilder().append(ch)
            var j = i + 1
            while (j < text.length && isTrailingAttachable(text[j])) {
                cjkToken.append(text[j])
                j++
            }
            tokens.add(cjkToken.toString())
            i = j
        } else if (ch == ' ') {
            buf.append(ch)
            tokens.add(buf.toString())
            buf.setLength(0)
            i++
        } else {
            buf.append(ch)
            i++
        }
    }
    if (buf.isNotEmpty()) {
        tokens.add(buf.toString())
    }
    return tokens
}

private fun tokenWeight(token: String): Float {
    val core = token.trim()
    if (core.isEmpty()) return 0.25f
    var w = 0f
    for (ch in core) {
        w += when {
            isCjkChar(ch) -> 1.0f
            ch.isLetterOrDigit() -> 0.45f
            else -> 0.2f
        }
    }
    return w.coerceAtLeast(0.35f)
}

private fun isCjkChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x4E00..0x9FFF || // CJK Unified Ideographs
        code in 0x3400..0x4DBF || // CJK Extension A
        code in 0x3040..0x30FF || // Hiragana & Katakana
        code in 0xAC00..0xD7AF    // Hangul Syllables
}

private fun isTrailingAttachable(ch: Char): Boolean =
    ch == ' ' || ch in "，。！？、；：…,.!?;:」』】）》\"'’”"
