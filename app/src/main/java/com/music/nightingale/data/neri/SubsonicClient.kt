package com.music.nightingale.data.neri

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

@Serializable
data class SubsonicCredentials(
    val serverUrl: String,
    val username: String,
    val password: String,
)

/**
 * Encrypted multi-server Navidrome / OpenSubsonic credentials store keyed by SourceConfig.id.
 */
object SubsonicProfileStore {
    private const val PREF_ENC = "nightingale_neri_subsonic"
    private const val PREF_PLAIN = "nightingale_neri_subsonic_plain"
    private var prefs: SharedPreferences? = null
    private val json = Json { ignoreUnknownKeys = true }

    fun init(context: Context) {
        prefs = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
    }

    fun get(configId: String): SubsonicCredentials? {
        val raw = prefs?.getString("profile_$configId", null) ?: return null
        return runCatching { json.decodeFromString(SubsonicCredentials.serializer(), raw) }.getOrNull()
    }

    fun save(configId: String, creds: SubsonicCredentials) {
        prefs?.edit()?.putString("profile_$configId", json.encodeToString(SubsonicCredentials.serializer(), creds))?.apply()
    }

    fun remove(configId: String) {
        prefs?.edit()?.remove("profile_$configId")?.apply()
    }
}

data class SubsonicTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int,
    val coverArtId: String?,
    val suffix: String?,
    val bitRate: Int?,
)

/**
 * Ported from NeriPlayer (GPL-3.0): Navidrome / OpenSubsonic API 1.16.1 client.
 */
object SubsonicClient {
    private val random = SecureRandom()

    fun buildRequestUrl(
        creds: SubsonicCredentials,
        method: String,
        params: Map<String, String> = emptyMap(),
    ): HttpUrl? {
        val base = creds.serverUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        val salt = ByteArray(16).also(random::nextBytes).toHex()
        val token = MessageDigest.getInstance("MD5")
            .digest((creds.password + salt).toByteArray(Charsets.UTF_8))
            .toHex()
        return base.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("$method.view")
            .addQueryParameter("u", creds.username)
            .addQueryParameter("t", token)
            .addQueryParameter("s", salt)
            .addQueryParameter("v", "1.16.1")
            .addQueryParameter("c", "夜莺音乐")
            .addQueryParameter("f", "json")
            .apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
    }

    suspend fun ping(creds: SubsonicCredentials): Boolean = withContext(Dispatchers.IO) {
        call(creds, "ping") != null
    }

    suspend fun searchSongs(creds: SubsonicCredentials, query: String, limit: Int = 25): List<SubsonicTrack> =
        withContext(Dispatchers.IO) {
            val resp = call(
                creds,
                "search3",
                mapOf("query" to query, "songCount" to limit.toString(), "albumCount" to "0", "artistCount" to "0"),
            ) ?: return@withContext emptyList()
            val songs = resp.optJSONObject("searchResult3")?.optJSONArray("song") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until songs.length()) {
                    parseTrack(songs.optJSONObject(i) ?: continue)?.let(::add)
                }
            }
        }

    suspend fun getRandomSongs(creds: SubsonicCredentials, limit: Int = 20): List<SubsonicTrack> =
        withContext(Dispatchers.IO) {
            val resp = call(creds, "getRandomSongs", mapOf("size" to limit.toString()))
                ?: return@withContext emptyList()
            val songs = resp.optJSONObject("randomSongs")?.optJSONArray("song") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until songs.length()) {
                    parseTrack(songs.optJSONObject(i) ?: continue)?.let(::add)
                }
            }
        }

    fun streamUrl(creds: SubsonicCredentials, songId: String, raw: Boolean = true): String? {
        val params = buildMap {
            put("id", songId)
            if (raw) put("format", "raw")
        }
        return buildRequestUrl(creds, "stream", params)?.toString()
    }

    fun coverArtUrl(creds: SubsonicCredentials, coverArtId: String, size: Int = 600): String? =
        buildRequestUrl(creds, "getCoverArt", mapOf("id" to coverArtId, "size" to size.toString()))?.toString()

    /** OpenSubsonic structured lyrics with legacy getLyrics fallback. */
    suspend fun getLyrics(creds: SubsonicCredentials, songId: String, artist: String, title: String): String? =
        withContext(Dispatchers.IO) {
            val structured = call(creds, "getLyricsBySongId", mapOf("id" to songId))
                ?.optJSONObject("lyricsList")
                ?.optJSONArray("structuredLyrics")
                ?.optJSONObject(0)
            if (structured != null) {
                val lines = structured.optJSONArray("line")
                if (lines != null && lines.length() > 0) {
                    val sb = StringBuilder()
                    for (i in 0 until lines.length()) {
                        val line = lines.optJSONObject(i) ?: continue
                        val start = line.optLong("start", -1L)
                        val value = line.optString("value").trim()
                        if (value.isBlank()) continue
                        if (start >= 0L) {
                            val m = start / 60_000L
                            val s = (start % 60_000L) / 1_000L
                            val cs = (start % 1_000L) / 10L
                            sb.append("[%02d:%02d.%02d]%s\n".format(m, s, cs, value))
                        } else {
                            sb.append(value).append('\n')
                        }
                    }
                    if (sb.isNotBlank()) return@withContext sb.toString().trim()
                }
            }
            call(creds, "getLyrics", mapOf("artist" to artist, "title" to title))
                ?.optJSONObject("lyrics")
                ?.optString("value")
                ?.takeIf { it.isNotBlank() }
        }

    private fun call(creds: SubsonicCredentials, method: String, params: Map<String, String> = emptyMap()): JSONObject? {
        val url = buildRequestUrl(creds, method, params) ?: return null
        val req = Request.Builder().url(url).build()
        return runCatching {
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = JSONObject(resp.body.string()).optJSONObject("subsonic-response") ?: return@use null
                if (root.optString("status") != "ok") return@use null
                root
            }
        }.getOrNull()
    }

    private fun parseTrack(obj: JSONObject): SubsonicTrack? {
        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return null
        val title = obj.optString("title").takeIf { it.isNotBlank() } ?: return null
        return SubsonicTrack(
            id = id,
            title = title,
            artist = obj.optString("artist").ifBlank { "Unknown Artist" },
            album = obj.optString("album").takeIf { it.isNotBlank() },
            durationSec = obj.optInt("duration", 0),
            coverArtId = obj.optString("coverArt").takeIf { it.isNotBlank() },
            suffix = obj.optString("suffix").takeIf { it.isNotBlank() },
            bitRate = obj.optInt("bitRate", 0).takeIf { it > 0 },
        )
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
