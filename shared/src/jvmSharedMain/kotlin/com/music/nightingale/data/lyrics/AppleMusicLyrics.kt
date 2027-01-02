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
                    val runs = buildList {
                        for (part in lineTextParts) {
                            val po = part as? JsonObject ?: continue
                            val wText = (po["text"] as? JsonPrimitive)?.contentOrNull ?: continue
                            val wStart = (po["timestamp"] as? JsonPrimitive)?.longOrNull ?: continue
                            val wEnd = (po["endtime"] as? JsonPrimitive)?.longOrNull
                                ?: (wStart + 250L)
                            val partFlag = (po["part"] as? JsonPrimitive)?.contentOrNull == "true"
                            val raw = if (partFlag || wText.endsWith(" ")) wText else "$wText "
                            add(TimedRun(wStart, maxOf(wStart + 20L, wEnd), raw))
                        }
                    }
                    val words = wordsFromRuns(runs, spacingIsExplicit = true)
                    val startMs = (obj["timestamp"] as? JsonPrimitive)?.longOrNull
                        ?: words.firstOrNull()?.startMs
                        ?: continue
                    val endMs = (obj["endtime"] as? JsonPrimitive)?.longOrNull
                        ?: words.lastOrNull()?.endMs
                    val full = runs.joinToString("") { it.raw }.trim()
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
