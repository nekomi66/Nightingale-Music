package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.data.Http
import com.music.nightingale.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

data class MiguUserPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
)

/**
 * Persistent account store for Migu Music (咪咕音乐) WebView / Cookie sign-in.
 */
object MiguMusicStore {
    private const val PREF_NAME = "nightingale_migu_account"
    private var prefs: SharedPreferences? = null

    data class Credentials(
        val cookie: String = "",
        val uid: String = "",
        val sid: String = "",
        val nickname: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = uid.isNotBlank() || sid.isNotBlank() ||
                cookie.contains("pacmtoken=", true) ||
                cookie.contains("migu_music_sid=", true)
    }

    private val _state = MutableStateFlow(Credentials())
    val state: StateFlow<Credentials> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        _state.value = Credentials(
            cookie = store.getString("cookie", "").orEmpty(),
            uid = store.getString("uid", "").orEmpty(),
            sid = store.getString("sid", "").orEmpty(),
            nickname = store.getString("nickname", "").orEmpty(),
        )
    }

    fun saveCookie(rawCookie: String, nickname: String = "") {
        val cleaned = rawCookie.trim()
        val pairs = cleaned.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val uid = pairs["migu_music_uid"] ?: pairs["uid"] ?: pairs["migu_music_passid"] ?: ""
        val sid = pairs["pacmtoken"] ?: pairs["migu_music_sid"] ?: pairs["SESSION"] ?: pairs["migu_music_status"] ?: ""
        val nick = nickname.ifBlank { pairs["migu_music_nickname"] ?: uid }
        val next = Credentials(cookie = cleaned, uid = uid, sid = sid, nickname = nick)
        _state.value = next
        prefs?.edit()
            ?.putString("cookie", next.cookie)
            ?.putString("uid", next.uid)
            ?.putString("sid", next.sid)
            ?.putString("nickname", next.nickname)
            ?.apply()
    }

    fun clear() {
        _state.value = Credentials()
        prefs?.edit()?.clear()?.apply()
    }
}

/**
 * Pure OkHttp client for Migu Music (咪咕音乐) charts, recommendations, and user playlists.
 */
object MiguMusicClient {

    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private fun normalizeUrl(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return null
        return when {
            t.startsWith("https://") -> t
            t.startsWith("http://") -> t.replaceFirst("http://", "https://")
            t.startsWith("//") -> "https:$t"
            else -> t
        }
    }

    suspend fun getRecommendationFeed(page: Int = 1, limit: Int = 25): List<Song> = withContext(Dispatchers.IO) {
        // Migu live-verified rankIds: Hot (83048887), New (83048888), Soaring (83048889), Original (83048890)
        val rankIds = arrayOf("83048887", "83048888", "83048889", "83048890")
        val safePage = page.coerceAtLeast(1)
        val rankId = rankIds[(safePage - 1) % rankIds.size]
        val pageNo = (((safePage - 1) / rankIds.size) % 3) + 1
        val url = "https://app.c.nf.migu.cn/bmw/rank/rank-info/v1.0?pageNo=$pageNo&rankId=$rankId"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://music.migu.cn/")
                .apply {
                    val cookie = MiguMusicStore.state.value.cookie
                    if (cookie.isNotBlank()) header("Cookie", cookie)
                }
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull() ?: return@withContext emptyList()

        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext emptyList()
        val arr = root.optJSONObject("data")?.optJSONArray("contents") ?: return@withContext emptyList()
        val out = ArrayList<Song>(arr.length().coerceAtMost(limit))
        for (i in 0 until arr.length()) {
            if (out.size >= limit) break
            val item = arr.optJSONObject(i) ?: continue
            val cid = item.optString("copyrightId").ifBlank { item.optString("songId") }.ifBlank { item.optString("resId") }
            val title = item.optString("txt").trim()
            if (cid.isBlank() || title.isBlank()) continue
            val artist = item.optString("txt2").trim().ifBlank { "咪咕音乐" }
            val album = item.optString("txt3").trim().takeIf { it.isNotBlank() }
            val cover = normalizeUrl(item.optString("img"))
            out += Song(
                videoId = "migu:$cid",
                title = title,
                artist = artist,
                thumbnailUrl = cover,
                albumName = album,
                playbackSource = "咪咕音乐",
            )
        }
        out
    }

    suspend fun getUserPlaylists(): List<MiguUserPlaylist> = withContext(Dispatchers.IO) {
        val creds = MiguMusicStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        val out = LinkedHashMap<String, MiguUserPlaylist>()
        val endpoints = listOf(
            "https://app.c.nf.migu.cn/user/h5/user/collection/v1.0?pageNo=1&type=1&OPType=03&pageSize=30&resourceType=2021",
            "https://music.migu.cn/v3/api/my/playlist?pageNo=1&pageSize=50",
            "https://music.migu.cn/v3/api/my/collectPlaylist?pageNo=1&pageSize=50",
        )
        for (url in endpoints) {
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", WEB_UA)
                    .header("Referer", "https://music.migu.cn/v5/")
                    .header("Cookie", creds.cookie)
                    .get()
                    .build()
                val body = Http.apiClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body.string() else null
                } ?: return@runCatching
                val root = JSONObject(body)
                val arr = root.optJSONObject("data")?.optJSONArray("list")
                    ?: root.optJSONObject("data")?.optJSONArray("contents")
                    ?: root.optJSONArray("data")
                    ?: root.optJSONArray("playLists")
                    ?: return@runCatching
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("playListId").ifBlank { item.optString("id") }
                    if (id.isBlank() || id in out) continue
                    val name = item.optString("playListName").ifBlank { item.optString("name").ifBlank { "咪咕歌单" } }
                    val cover = normalizeUrl(item.optString("image").ifBlank { item.optString("imgUrl") })
                    val count = item.optInt("musicNum", item.optInt("songCount", 0))
                    out[id] = MiguUserPlaylist(id = id, name = name, coverUrl = cover, trackCount = count)
                }
            }
        }
        out.values.toList()
    }

    suspend fun getPlaylistTracks(playlistId: String, limit: Int = 200): List<Song> = withContext(Dispatchers.IO) {
        val creds = MiguMusicStore.state.value
        val url = "https://m.music.migu.cn/migu/remoting/playlist_byid_tag?playListId=$playlistId&pageNo=1&pageSize=${limit.coerceIn(10, 200)}"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://m.music.migu.cn/")
                .apply {
                    if (creds.cookie.isNotBlank()) header("Cookie", creds.cookie)
                }
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull() ?: return@withContext emptyList()

        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext emptyList()
        val arr = root.optJSONObject("rsp")?.optJSONArray("songList")
            ?: root.optJSONArray("songList")
            ?: return@withContext emptyList()
        val out = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val cid = obj.optString("copyrightId").ifBlank { obj.optString("songId") }
            val title = obj.optString("songName").ifBlank { obj.optString("name") }.trim()
            if (cid.isBlank() || title.isBlank()) continue
            val artist = obj.optString("singer").ifBlank { obj.optString("singerName") }.ifBlank { "咪咕音乐" }
            val cover = normalizeUrl(obj.optString("albumImg").ifBlank { obj.optString("picL") })
            val album = obj.optString("albumName").takeIf { it.isNotBlank() }
            out += Song(
                videoId = "migu:$cid",
                title = title,
                artist = artist,
                thumbnailUrl = cover,
                albumName = album,
                playbackSource = "咪咕音乐",
            )
        }
        out
    }
}
