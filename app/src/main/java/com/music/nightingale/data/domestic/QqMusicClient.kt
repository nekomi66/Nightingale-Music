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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class QqUserPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
)

/**
 * Persistent account store for QQ Music (QQ 音乐) WebView / Cookie sign-in.
 */
object QqMusicStore {
    private const val PREF_NAME = "nightingale_qq_account"
    private var prefs: SharedPreferences? = null

    data class Credentials(
        val cookie: String = "",
        val uin: String = "",
        val keyst: String = "",
        val nickname: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = uin.isNotBlank() && uin != "0" && (keyst.isNotBlank() || cookie.contains("qm_keyst=", true) || cookie.contains("qqmusic_key=", true))
    }

    private val _state = MutableStateFlow(Credentials())
    val state: StateFlow<Credentials> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        _state.value = Credentials(
            cookie = store.getString("cookie", "").orEmpty(),
            uin = store.getString("uin", "").orEmpty(),
            keyst = store.getString("keyst", "").orEmpty(),
            nickname = store.getString("nickname", "").orEmpty(),
        )
    }

    fun saveCookie(rawCookie: String, nickname: String = "") {
        val cleaned = rawCookie.trim()
        val pairs = cleaned.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val rawUin = pairs["uin"] ?: pairs["p_uin"] ?: pairs["wxuin"] ?: pairs["euin"] ?: ""
        val uin = rawUin.trimStart('o', 'O', '0').ifBlank { rawUin }
        val keyst = pairs["qm_keyst"] ?: pairs["qqmusic_key"] ?: pairs["p_skey"] ?: ""
        val next = Credentials(
            cookie = cleaned,
            uin = uin,
            keyst = keyst,
            nickname = nickname.ifBlank { pairs["nick"] ?: uin },
        )
        _state.value = next
        prefs?.edit()
            ?.putString("cookie", next.cookie)
            ?.putString("uin", next.uin)
            ?.putString("keyst", next.keyst)
            ?.putString("nickname", next.nickname)
            ?.apply()
    }

    fun clear() {
        _state.value = Credentials()
        prefs?.edit()?.clear()?.apply()
    }
}

/**
 * Pure OkHttp client for QQ Music (QQ 音乐) recommendations, charts, and user playlists.
 */
object QqMusicClient {

    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private fun coverForAlbumMid(albumMid: String?): String? {
        val mid = albumMid?.trim().orEmpty()
        if (mid.isEmpty()) return null
        return "https://y.gtimg.cn/music/photo_new/T002R300x300M000$mid.jpg"
    }

    private fun formatSec(sec: Int): String? {
        if (sec <= 0) return null
        return "%d:%02d".format(sec / 60, sec % 60)
    }

    suspend fun getRecommendationFeed(page: Int = 1, limit: Int = 25): List<Song> = withContext(Dispatchers.IO) {
        // Hot (26), New (27), Pop Index (4), Soaring (62), Viral (60)
        val topIds = intArrayOf(26, 27, 4, 62, 60)
        val safePage = page.coerceAtLeast(1)
        val topId = topIds[(safePage - 1) % topIds.size]
        val offset = (((safePage - 1) / topIds.size) % 4) * limit
        val payload = JSONObject().apply {
            put(
                "detail",
                JSONObject().apply {
                    put("module", "musicToplist.ToplistInfoServer")
                    put("method", "GetDetail")
                    put(
                        "param",
                        JSONObject().apply {
                            put("topId", topId)
                            put("offset", offset)
                            put("num", limit.coerceIn(10, 40))
                        },
                    )
                },
            )
        }.toString()

        val body = runCatching {
            val req = Request.Builder()
                .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://y.qq.com/")
                .apply {
                    val cookie = QqMusicStore.state.value.cookie
                    if (cookie.isNotBlank()) header("Cookie", cookie)
                }
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull() ?: return@withContext emptyList()

        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext emptyList()
        val data = root.optJSONObject("detail")?.optJSONObject("data") ?: return@withContext emptyList()
        val songInfoList = data.optJSONArray("songInfoList") ?: return@withContext emptyList()
        val out = ArrayList<Song>(songInfoList.length())
        for (i in 0 until songInfoList.length()) {
            val obj = songInfoList.optJSONObject(i) ?: continue
            val mid = obj.optString("mid").ifBlank { obj.optString("id") }
            val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
            if (mid.isBlank() || title.isBlank()) continue
            val singers = obj.optJSONArray("singer")
            val artist = buildString {
                if (singers != null) {
                    for (s in 0 until singers.length()) {
                        val name = singers.optJSONObject(s)?.optString("name").orEmpty().trim()
                        if (name.isNotBlank()) {
                            if (isNotEmpty()) append(" / ")
                            append(name)
                        }
                    }
                }
            }.ifBlank { "QQ 音乐" }
            val albumObj = obj.optJSONObject("album")
            val albumName = albumObj?.optString("name")?.takeIf { it.isNotBlank() }
            val albumMid = albumObj?.optString("mid")
            val interval = obj.optInt("interval", 0)
            out += Song(
                videoId = "qq:$mid",
                title = title,
                artist = artist,
                thumbnailUrl = coverForAlbumMid(albumMid),
                durationText = formatSec(interval),
                albumName = albumName,
                playbackSource = "QQ 音乐",
            )
        }
        out
    }

    private fun computeGtk(cookie: String, fallbackKey: String): Int {
        val pairs = cookie.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val key = pairs["qm_keyst"]
            ?: pairs["qqmusic_key"]
            ?: pairs["p_skey"]
            ?: pairs["skey"]
            ?: fallbackKey
        var hash = 5381
        for (ch in key) {
            hash += (hash shl 5) + ch.code
        }
        return hash and 0x7fffffff
    }

    suspend fun getUserPlaylists(): List<QqUserPlaylist> = withContext(Dispatchers.IO) {
        val creds = QqMusicStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        val out = LinkedHashMap<String, QqUserPlaylist>()
        val gtk = computeGtk(creds.cookie, creds.qmKeyst)

        // 1) Created playlists + favorites via profile homepage
        runCatching {
            val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?format=json&inCharset=utf8&outCharset=utf-8&cid=205360838&userid=${creds.uin}&reqfrom=1&reqtype=0&g_tk=$gtk"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://y.qq.com/")
                .header("Cookie", creds.cookie)
                .get()
                .build()
            val body = Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching
            val data = JSONObject(body).optJSONObject("data") ?: return@runCatching
            // Liked songs ("我喜欢")
            val myMusic = data.optJSONArray("mymusic")
            if (myMusic != null && myMusic.length() > 0) {
                val fav = myMusic.optJSONObject(0)
                val favId = fav?.optString("id").orEmpty()
                if (favId.isNotBlank() && favId != "0") {
                    out[favId] = QqUserPlaylist(
                        id = favId,
                        name = fav?.optString("title")?.ifBlank { "我喜欢" } ?: "我喜欢",
                        coverUrl = fav?.optString("laypic")?.takeIf { it.isNotBlank() },
                        trackCount = fav?.optString("num0")?.toIntOrNull() ?: 0,
                    )
                }
            }
            val myDiss = data.optJSONObject("mydiss")?.optJSONArray("list")
            if (myDiss != null) {
                for (i in 0 until myDiss.length()) {
                    val item = myDiss.optJSONObject(i) ?: continue
                    val id = item.optString("dissid").ifBlank { continue }
                    val name = item.optString("title").ifBlank { "QQ 歌单" }
                    val pic = item.optString("picurl").takeIf { it.isNotBlank() }
                    val count = item.optString("subtitle").filter { it.isDigit() }.toIntOrNull() ?: 0
                    out[id] = QqUserPlaylist(id = id, name = name, coverUrl = pic, trackCount = count)
                }
            }
        }

        // 2) Collected playlists
        runCatching {
            val url = "https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg?format=json&inCharset=utf8&outCharset=utf-8&cid=205360956&userid=${creds.uin}&reqtype=3&sin=0&ein=50&g_tk=$gtk"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://y.qq.com/")
                .header("Cookie", creds.cookie)
                .get()
                .build()
            val body = Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching
            val cdlist = JSONObject(body).optJSONObject("data")?.optJSONArray("cdlist") ?: return@runCatching
            for (i in 0 until cdlist.length()) {
                val item = cdlist.optJSONObject(i) ?: continue
                val id = item.optString("dissid").ifBlank { continue }
                if (id in out) continue
                val name = item.optString("dissname").ifBlank { "QQ 收藏歌单" }
                val pic = item.optString("logo").takeIf { it.isNotBlank() }
                val count = item.optInt("songnum", 0)
                out[id] = QqUserPlaylist(id = id, name = name, coverUrl = pic, trackCount = count)
            }
        }

        out.values.toList()
    }

    suspend fun getPlaylistTracks(dissid: String, limit: Int = 500): List<Song> = withContext(Dispatchers.IO) {
        val creds = QqMusicStore.state.value
        val url = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&disstid=$dissid&format=json&inCharset=utf8&outCharset=utf-8"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://y.qq.com/")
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
        val cd = root.optJSONArray("cdlist")?.optJSONObject(0) ?: return@withContext emptyList()
        val list = cd.optJSONArray("songlist") ?: return@withContext emptyList()
        val out = ArrayList<Song>(minOf(list.length(), limit))
        for (i in 0 until minOf(list.length(), limit)) {
            val obj = list.optJSONObject(i) ?: continue
            val mid = obj.optString("songmid").ifBlank { obj.optString("mid") }
            val title = obj.optString("songname").ifBlank { obj.optString("name") }.trim()
            if (mid.isBlank() || title.isBlank()) continue
            val singers = obj.optJSONArray("singer")
            val artist = buildString {
                if (singers != null) {
                    for (s in 0 until singers.length()) {
                        val n = singers.optJSONObject(s)?.optString("name").orEmpty().trim()
                        if (n.isNotBlank()) {
                            if (isNotEmpty()) append(" / ")
                            append(n)
                        }
                    }
                }
            }.ifBlank { "QQ 音乐" }
            val albumMid = obj.optString("albummid")
            val albumName = obj.optString("albumname").takeIf { it.isNotBlank() }
            val interval = obj.optInt("interval", 0)
            out += Song(
                videoId = "qq:$mid",
                title = title,
                artist = artist,
                thumbnailUrl = coverForAlbumMid(albumMid),
                durationText = formatSec(interval),
                albumName = albumName,
                playbackSource = "QQ 音乐",
            )
        }
        out
    }
}
