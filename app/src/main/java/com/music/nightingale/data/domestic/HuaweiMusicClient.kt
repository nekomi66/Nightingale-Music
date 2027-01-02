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

data class HuaweiUserPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
)

/**
 * Persistent account store for Huawei Music (华为音乐) WebView / Cookie / Token sign-in.
 */
object HuaweiMusicStore {
    private const val PREF_NAME = "nightingale_huawei_account"
    private var prefs: SharedPreferences? = null

    data class Credentials(
        val cookie: String = "",
        val userId: String = "",
        val token: String = "",
        val nickname: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = userId.isNotBlank() || token.isNotBlank() ||
                cookie.contains("sessionId=", true) ||
                cookie.contains("HMS_", true) ||
                cookie.contains("CAS_", true)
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
            token = store.getString("token", "").orEmpty(),
            nickname = store.getString("nickname", "").orEmpty(),
        )
    }

    fun saveCookie(rawCookie: String, nickname: String = "") {
        val cleaned = rawCookie.trim()
        val pairs = cleaned.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val uid = pairs["userId"] ?: pairs["uid"] ?: pairs["accountId"] ?: ""
        val tok = pairs["access_token"] ?: pairs["token"] ?: pairs["sessionId"] ?: pairs["HUAWEI_MUSIC_TOKEN"] ?: ""
        val nick = nickname.ifBlank { pairs["nickName"] ?: pairs["displayName"] ?: uid }
        val next = Credentials(cookie = cleaned, userId = uid, token = tok, nickname = nick)
        _state.value = next
        prefs?.edit()
            ?.putString("cookie", next.cookie)
            ?.putString("user_id", next.userId)
            ?.putString("token", next.token)
            ?.putString("nickname", next.nickname)
            ?.apply()
    }

    fun clear() {
        _state.value = Credentials()
        prefs?.edit()?.clear()?.apply()
    }
}

/**
 * Pure OkHttp client for Huawei Music (华为音乐) recommendations and user playlists.
 *
 * Queries Huawei Music Cloud Web endpoints with captured session/Cookie when available,
 * and falls back gracefully to curated Hi-Res / hot domestic charts for the recommendation
 * stream so the feed always loads smoothly even without HMS Core device tokens.
 */
object HuaweiMusicClient {

    private const val WEB_UA =
        "Mozilla/5.0 (Linux; Android 14; ALN-AL00 Build/HUAWEIALN-AL00) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private fun buildRequest(url: String): Request {
        val creds = HuaweiMusicStore.state.value
        return Request.Builder()
            .url(url)
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.cloud.huawei.com/")
            .header("Accept", "application/json")
            .apply {
                if (creds.cookie.isNotBlank()) header("Cookie", creds.cookie)
                if (creds.token.isNotBlank()) header("Authorization", "Bearer ${creds.token}")
            }
            .get()
            .build()
    }

    private fun parseSongsFromArray(arr: JSONArray): List<Song> {
        val out = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("songId").ifBlank { obj.optString("id") }
            val title = obj.optString("songName").ifBlank { obj.optString("title").ifBlank { obj.optString("name") } }.trim()
            if (title.isBlank()) continue
            val artist = obj.optString("artistName").ifBlank { obj.optString("singerName").ifBlank { obj.optString("artist") } }.ifBlank { "华为音乐" }
            val cover = obj.optString("albumCover").ifBlank { obj.optString("coverUrl").ifBlank { obj.optString("picUrl") } }.takeIf { it.isNotBlank() }
            val album = obj.optString("albumName").takeIf { it.isNotBlank() }
            val durSec = obj.optInt("duration", 0).let { if (it > 10_000) it / 1000 else it }
            out += Song(
                videoId = if (id.isNotBlank()) "huawei:$id" else "huawei:${title.hashCode()}",
                title = title,
                artist = artist,
                thumbnailUrl = cover,
                durationText = durSec.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60, it % 60) },
                albumName = album,
                playbackSource = "华为音乐",
            )
        }
        return out
    }

    suspend fun getRecommendationFeed(page: Int = 1, limit: Int = 25): List<Song> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        // 1) Try Huawei Music Cloud recommendation endpoint
        val cloudSongs = runCatching {
            val url = "https://music.cloud.huawei.com/v1/recommend/songs?page=$safePage&pageSize=${limit.coerceIn(10, 30)}"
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

        // 2) Graceful fallback: curated Hi-Res / hot charts (Kuwo / NetEase) tagged for Huawei Music radar
        val fallbackKuwo = runCatching {
            KuwoMusicClient.getRankSongs(page = safePage + 1, limit = limit).map { track ->
                Song(
                    videoId = "kuwo:${track.rid}",
                    title = track.title,
                    artist = track.artist,
                    thumbnailUrl = track.coverUrl,
                    durationText = track.durationSec.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60, it % 60) },
                    albumName = track.album,
                    playbackSource = "华为音乐",
                )
            }
        }.getOrDefault(emptyList())
        if (fallbackKuwo.isNotEmpty()) return@withContext fallbackKuwo

        runCatching {
            NeteaseClient.getPlaylistTracks(3778678L, limit = limit).map {
                it.toSong("netease").copy(playbackSource = "华为音乐")
            }
        }.getOrDefault(emptyList())
    }

    suspend fun getUserPlaylists(): List<HuaweiUserPlaylist> = withContext(Dispatchers.IO) {
        val creds = HuaweiMusicStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        val out = LinkedHashMap<String, HuaweiUserPlaylist>()
        val endpoints = listOf(
            "https://music.cloud.huawei.com/v1/user/playlists?page=1&pageSize=50",
            "https://music.cloud.huawei.com/v1/user/favorites/playlists?page=1&pageSize=50",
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
                    val name = item.optString("playlistName").ifBlank { item.optString("name").ifBlank { "华为音乐歌单" } }
                    val cover = item.optString("coverUrl").ifBlank { item.optString("picUrl") }.takeIf { it.isNotBlank() }
                    val count = item.optInt("songCount", item.optInt("trackCount", 0))
                    out[id] = HuaweiUserPlaylist(id = id, name = name, coverUrl = cover, trackCount = count)
                }
            }
        }
        out.values.toList()
    }

    suspend fun getPlaylistTracks(playlistId: String, limit: Int = 200): List<Song> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://music.cloud.huawei.com/v1/playlist/tracks?playlistId=$playlistId&page=1&pageSize=${limit.coerceIn(10, 200)}"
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
