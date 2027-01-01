package com.music.nightingale.data

import android.content.Context
import com.music.nightingale.data.domestic.KuwoMusicClient
import com.music.nightingale.data.lyrics.EmbeddedLyrics
import com.music.nightingale.data.lyrics.LyricLine
import com.music.nightingale.data.lyrics.refineWordTimings
import com.music.nightingale.data.lyrics.toEnhancedLrc
import com.music.nightingale.data.lyrics.toLrc
import com.music.nightingale.data.lyrics.withBackgroundVocals
import com.music.nightingale.data.neri.NeteaseClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Persistent one-time online matcher & disk cache for local audio tracks.
 *
 * Each local track (keyed by its local URI / track ID) is matched online at most
 * **once** for missing cover artwork and **once** for missing local lyrics:
 * - If local embedded or sidecar lyrics already exist, online lyrics matching is skipped.
 * - If an online match succeeds, word-by-word lyrics are saved as Enhanced LRC on disk
 *   and the cover URL is persisted in SharedPreferences.
 * - If an online match finds nothing, a `"NONE"` sentinel is persisted so the app never
 *   wastes network calls retrying on every playback.
 */
object LocalMatchCache {

    private const val PREFS_NAME = "nightingale_local_match_cache"
    private const val SENTINEL_NONE = "__NONE__"
    private const val PREFIX_COVER = "cover:"
    private const val PREFIX_LYRICS = "lyrics:"
    private const val LYRICS_DIR = "local_match_lyrics"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun hashKey(raw: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun lyricsFile(context: Context, key: String): File {
        val dir = File(context.applicationContext.filesDir, LYRICS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${hashKey(key)}.lrc")
    }

    /** Returns `true` if we have already tried matching lyrics online for [localKey]. */
    fun hasAttemptedLyrics(context: Context, localKey: String): Boolean =
        prefs(context).contains(PREFIX_LYRICS + hashKey(localKey))

    /** Reads previously matched & cached lyrics for [localKey], or null if none / missed. */
    suspend fun readCachedLyrics(context: Context, localKey: String): List<LyricLine>? =
        withContext(Dispatchers.IO) {
            val status = prefs(context).getString(PREFIX_LYRICS + hashKey(localKey), null)
                ?: return@withContext null
            if (status == SENTINEL_NONE) return@withContext null
            val file = lyricsFile(context, localKey)
            if (!file.isFile) return@withContext null
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: return@withContext null
            EmbeddedLyrics.linesOf(raw)?.refineWordTimings()?.withBackgroundVocals()
        }

    /** Persists the one-time online lyrics match result (including word-by-word timings). */
    suspend fun saveLyricsMatch(context: Context, localKey: String, lines: List<LyricLine>?) =
        withContext(Dispatchers.IO) {
            val h = hashKey(localKey)
            if (lines.isNullOrEmpty()) {
                prefs(context).edit().putString(PREFIX_LYRICS + h, SENTINEL_NONE).apply()
                return@withContext
            }
            val serialized = lines.toEnhancedLrc().ifBlank { lines.toLrc() }
            if (serialized.isBlank()) {
                prefs(context).edit().putString(PREFIX_LYRICS + h, SENTINEL_NONE).apply()
                return@withContext
            }
            runCatching {
                lyricsFile(context, localKey).writeText(serialized, Charsets.UTF_8)
                prefs(context).edit().putString(PREFIX_LYRICS + h, "OK").apply()
            }
        }

    /** Returns a cached online cover URL for [localKey] without hitting the network. */
    fun getCachedCoverUrl(context: Context, localKey: String): String? {
        val value = prefs(context).getString(PREFIX_COVER + hashKey(localKey), null) ?: return null
        return value.takeUnless { it == SENTINEL_NONE || it.isBlank() }
    }

    /**
     * Matches cover artwork online for a local track at most ONCE and caches the result
     * (or a `"NONE"` sentinel so future plays do not re-query).
     */
    suspend fun matchCoverOnce(
        context: Context,
        localKey: String,
        title: String,
        artist: String,
    ): String? = withContext(Dispatchers.IO) {
        val h = hashKey(localKey)
        val p = prefs(context)
        val existing = p.getString(PREFIX_COVER + h, null)
        if (existing != null) {
            return@withContext existing.takeUnless { it == SENTINEL_NONE || it.isBlank() }
        }
        // If the local audio file already carries embedded cover artwork, keep it and skip online search.
        val hasEmbeddedArt = runCatching {
            val artUri = android.net.Uri.parse(
                if (localKey.endsWith("/albumart")) localKey else "$localKey/albumart",
            )
            context.contentResolver.openInputStream(artUri)?.use { it.read() != -1 } ?: false
        }.getOrDefault(false)
        if (hasEmbeddedArt) {
            p.edit().putString(PREFIX_COVER + h, SENTINEL_NONE).apply()
            return@withContext null
        }
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim().takeUnless {
            it.equals("Unknown Artist", ignoreCase = true) || it == "未知艺术家" || it == "<unknown>"
        }.orEmpty()
        val query = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) {
            p.edit().putString(PREFIX_COVER + h, SENTINEL_NONE).apply()
            return@withContext null
        }

        val matchedUrl: String? = runCatching {
            val ne = NeteaseClient.searchSongs(query, limit = 5)
            ne.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
        }.getOrNull() ?: runCatching {
            val kw = KuwoMusicClient.searchSongs(query, limit = 5)
            kw.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
        }.getOrNull()

        val stored = matchedUrl?.takeIf { it.isNotBlank() } ?: SENTINEL_NONE
        p.edit().putString(PREFIX_COVER + h, stored).apply()
        matchedUrl?.takeIf { it.isNotBlank() }
    }
}
