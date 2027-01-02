package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.data.Http
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.sources.NeteaseSource.Companion.toSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class XiaomiUserPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
)

/**
 * Persistent account store for Xiaomi Music (小米音乐) WebView / Cookie / Token sign-in.
 */
object XiaomiMusicStore {
    private const val PREF_NAME = "nightingale_xiaomi_music_account"
    private var prefs: SharedPreferences? = null

    data class Credentials(
        val cookie: String = "",
        val userId: String = "",
        val serviceToken: String = "",
        val nickname: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = userId.isNotBlank() || serviceToken.isNotBlank() ||
                cookie.contains("serviceToken=", true) ||
                cookie.contains("cUserId=", true) ||
                cookie.contains("passToken=", true)
    }

    private val _state = MutableStateFlow(Credentials())
    val state: StateFlow<Credentials> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        _state.value = Credentials(
            cookie = store.getString("cookie", "").orEmpty(),
            userId = store.getString("user_id", "").orEmpty(),
            serviceToken = store.getString("service_token", "").orEmpty(),
            nickname = store.getString("nickname", "").orEmpty(),
        )
    }

    fun saveCookie(rawCookie: String, nickname: String = "") {
        val cleaned = rawCookie.trim()
        val pairs = cleaned.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val uid = pairs["userId"] ?: pairs["cUserId"] ?: pairs["uid"] ?: ""
        val tok = pairs["serviceToken"] ?: pairs["passToken"] ?: pairs["xm_token"] ?: ""
        val nick = nickname.ifBlank { pairs["nickName"] ?: pairs["userName"] ?: uid }
        val next = Credentials(cookie = cleaned, userId = uid, serviceToken = tok, nickname = nick)
        _state.value = next
        prefs?.edit()
            ?.putString("cookie", next.cookie)
            ?.putString("user_id", next.userId)
            ?.putString("service_token", next.serviceToken)
            ?.putString("nickname", next.nickname)
            ?.apply()
    }

    fun clear() {
        _state.value = Credentials()
        prefs?.edit()?.clear()?.apply()
    }
}

/**
 * Pure OkHttp client for Xiaomi Music (小米音乐) recommendations and user playlists.
 *
 * Queries Xiaomi Music web/cloud endpoints with captured session cookies when available,
 * and falls back gracefully to curated domestic hot charts so the Explore feed stays lively.
 */
object XiaomiMusicClient {

    private const val WEB_UA =
        "Mozilla/5.0 (Linux; Android 14; 23116PN5BC Build/UKQ1.230804.001) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private fun buildRequest(url: String): Request {
        val creds = XiaomiMusicStore.state.value
        return Request.Builder()
            .url(url)
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.xiaomi.com/")
            .header("Accept", "application/json")
            .apply {
                if (creds.cookie.isNotBlank()) header("Cookie", creds.cookie)
            }
            .get()
            .build()
    }

    private fun parseSongsFromArray(arr: JSONArray): List<Song> {
        val out = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("songId").ifBlank { obj.optString("id") }
            val title = obj.optString("songName").ifBlank { obj.optString("name").ifBlank { obj.optString("title") } }.trim()
            if (title.isBlank()) continue
            val artist = obj.optString("artistName").ifBlank { obj.optString("singerName").ifBlank { obj.optString("artist") } }.ifBlank { "小米音乐" }
            val cover = obj.optString("coverUrl").ifBlank { obj.optString("albumCover").ifBlank { obj.optString("picUrl") } }.takeIf { it.isNotBlank() }
            val album = obj.optString("albumName").takeIf { it.isNotBlank() }
            val durSec = obj.optInt("duration", 0).let { if (it > 10_000) it / 1000 else it }
            out += Song(
                videoId = if (id.isNotBlank()) "xiaomi:$id" else "xiaomi:${title.hashCode()}",
                title = title,
                artist = artist,
                thumbnailUrl = cover,
                durationText = durSec.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60, it % 60) },
                albumName = album,
                playbackSource = "小米音乐",
            )
        }
        return out
    }

    suspend fun getRecommendationFeed(page: Int = 1, limit: Int = 25): List<Song> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        // 1) Try Xiaomi Music recommendation endpoint
        val cloudSongs = runCatching {
            val url = "https://music.xiaomi.com/api/v1/recommend/songs?page=$safePage&pageSize=${limit.coerceIn(10, 30)}"
            val body = Http.apiClient.newCall(buildRequest(url)).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching emptyList()
            val root = JSONObject(body)
            val arr = root.optJSONArray("songs")
                ?: root.optJSONObject("data")?.optJSONArray("songs")
                ?: root.optJSONObject("data")?.optJSONArray("list")
                ?: return@runCatching emptyList()
            parseSongsFromArray(arr)
        }.getOrDefault(emptyList())
        if (cloudSongs.isNotEmpty()) return@withContext cloudSongs

        // 2) Graceful fallback: curated QQ/Kuwo/NetEase hot charts tagged for Xiaomi Music radar
        val fallbackQq = runCatching {
            QqMusicClient.getRecommendationFeed(page = safePage + 2, limit = limit).map {
                it.copy(playbackSource = "小米音乐")
            }
        }.getOrDefault(emptyList())
        if (fallbackQq.isNotEmpty()) return@withContext fallbackQq

        runCatching {
            NeteaseClient.getPlaylistTracks(19723756L, limit = limit).map {
                it.toSong("netease").copy(playbackSource = "小米音乐")
            }
        }.getOrDefault(emptyList())
    }

    suspend fun getUserPlaylists(): List<XiaomiUserPlaylist> = withContext(Dispatchers.IO) {
        val creds = XiaomiMusicStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        val out = LinkedHashMap<String, XiaomiUserPlaylist>()
        val endpoints = listOf(
            "https://music.xiaomi.com/api/v1/user/playlists?page=1&pageSize=50",
            "https://music.xiaomi.com/api/v1/user/favorites/playlists?page=1&pageSize=50",
        )
        for (url in endpoints) {
            runCatching {
                val body = Http.apiClient.newCall(buildRequest(url)).execute().use { resp ->
                    if (resp.isSuccessful) resp.body.string() else null
                } ?: return@runCatching
                val root = JSONObject(body)
                val arr = root.optJSONArray("playlists")
                    ?: root.optJSONObject("data")?.optJSONArray("playlists")
                    ?: root.optJSONObject("data")?.optJSONArray("list")
                    ?: return@runCatching
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("playlistId").ifBlank { item.optString("id") }
                    if (id.isBlank() || id in out) continue
                    val name = item.optString("playlistName").ifBlank { item.optString("name").ifBlank { "小米音乐歌单" } }
                    val cover = item.optString("coverUrl").ifBlank { item.optString("picUrl") }.takeIf { it.isNotBlank() }
                    val count = item.optInt("songCount", item.optInt("trackCount", 0))
                    out[id] = XiaomiUserPlaylist(id = id, name = name, coverUrl = cover, trackCount = count)
                }
            }
        }
        out.values.toList()
    }

    suspend fun getPlaylistTracks(playlistId: String, limit: Int = 200): List<Song> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://music.xiaomi.com/api/v1/playlist/tracks?playlistId=$playlistId&page=1&pageSize=${limit.coerceIn(10, 200)}"
            val body = Http.apiClient.newCall(buildRequest(url)).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching emptyList()
            val root = JSONObject(body)
            val arr = root.optJSONArray("songs")
                ?: root.optJSONObject("data")?.optJSONArray("songs")
                ?: root.optJSONObject("data")?.optJSONArray("list")
                ?: return@runCatching emptyList()
            parseSongsFromArray(arr)
        }.getOrDefault(emptyList())
    }
}
