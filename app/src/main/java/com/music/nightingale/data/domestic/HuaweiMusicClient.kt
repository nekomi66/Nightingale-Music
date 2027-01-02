package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import com.music.nightingale.data.Http
import com.music.nightingale.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class HuaweiUserPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
)

/**
 * Persistent account store for Huawei Music (华为音乐) OAuth2 + PKCE session.
 *
 * Protocol flow adapted from MIT-licensed `muleos/huawei-music-byd`:
 * 1. Official Huawei OAuth2 + PKCE authorize page (`oauth-login.platform.hicloud.com`)
 * 2. Intercept `hms://redirect_uri?code=...&state=...` callback
 * 3. Exchange code at `oauth-login.cloud.huawei.com/oauth2/v3/token` -> `access_token`
 * 4. Exchange `access_token` at `api-drcn.music.dbankcloud.cn/music-odpapp-service/v5/service/userinfo/loginex` -> music session `token` & `snsUserID`
 */
object HuaweiMusicStore {
    private const val PREF_NAME = "nightingale_huawei_account"
    private var prefs: SharedPreferences? = null

    data class Credentials(
        val accessToken: String = "",
        val token: String = "",
        val snsUserId: String = "",
        val expireTime: String = "",
        val nickname: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = token.isNotBlank()
    }

    private val _state = MutableStateFlow(Credentials())
    val state: StateFlow<Credentials> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        _state.value = Credentials(
            accessToken = store.getString("access_token", "").orEmpty(),
            token = store.getString("token", "").orEmpty(),
            snsUserId = store.getString("sns_user_id", "").orEmpty(),
            expireTime = store.getString("expire_time", "").orEmpty(),
            nickname = store.getString("nickname", "").orEmpty(),
        )
    }

    fun saveSession(
        accessToken: String,
        token: String,
        snsUserId: String,
        expireTime: String = "",
        nickname: String = "",
    ) {
        val next = Credentials(
            accessToken = accessToken.trim(),
            token = token.trim(),
            snsUserId = snsUserId.trim(),
            expireTime = expireTime.trim(),
            nickname = nickname.trim().ifBlank { "华为音乐" },
        )
        _state.value = next
        prefs?.edit()
            ?.putString("access_token", next.accessToken)
            ?.putString("token", next.token)
            ?.putString("sns_user_id", next.snsUserId)
            ?.putString("expire_time", next.expireTime)
            ?.putString("nickname", next.nickname)
            ?.apply()
    }

    fun saveManualToken(raw: String) {
        val cleaned = raw.trim()
        val pairs = cleaned.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val tok = pairs["token"] ?: pairs["music_token"] ?: if (!cleaned.contains('=')) cleaned else ""
        val uid = pairs["snsUserID"] ?: pairs["snsUserId"] ?: pairs["userId"] ?: ""
        val nick = pairs["nickName"] ?: pairs["nickname"] ?: "华为音乐"
        if (tok.isNotBlank()) {
            saveSession(accessToken = "", token = tok, snsUserId = uid, nickname = nick)
        }
    }

    fun clear() {
        _state.value = Credentials()
        prefs?.edit()?.clear()?.apply()
    }
}

/**
 * Pure OkHttp client for Huawei Music (华为音乐) official OAuth2+PKCE login,
 * `api-drcn.music.dbankcloud.cn` recommendations, personal favorites, recent history,
 * and created/collected playlists.
 *
 * Endpoint shapes and Digest header format referenced from MIT-licensed `muleos/huawei-music-byd`.
 */
object HuaweiMusicClient {

    const val AUTHORIZE_URL = "https://oauth-login.platform.hicloud.com/oauth2/v3/authorize"
    const val TOKEN_URL = "https://oauth-login.cloud.huawei.com/oauth2/v3/token"
    const val MUSIC_HOST = "https://api-drcn.music.dbankcloud.cn"
    const val CLIENT_ID = "101444301"
    const val REDIRECT_URI = "hms://redirect_uri"

    const val VIRTUAL_LIKED = "huawei:liked"
    const val VIRTUAL_HISTORY = "huawei:history"

    private const val OAUTH_EXPIRY_MS = 10 * 60_000L
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val secureRandom = SecureRandom()

    private data class PendingOAuth(val verifier: String, val state: String, val createdAtMs: Long)

    @Volatile
    private var pendingOAuth: PendingOAuth? = null

    private fun randomUrlSafe(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        secureRandom.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun pkceChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    /** Builds a fresh Huawei OAuth2 + PKCE authorization URL for WebView login. */
    fun beginOAuth(): String {
        val verifier = randomUrlSafe(48)
        val state = randomUrlSafe(32)
        pendingOAuth = PendingOAuth(verifier = verifier, state = state, createdAtMs = System.currentTimeMillis())
        val params = linkedMapOf(
            "client_id" to CLIENT_ID,
            "redirect_uri" to REDIRECT_URI,
            "response_type" to "code",
            "access_type" to "offline",
            "scope" to "openid",
            "state" to state,
            "code_challenge" to pkceChallenge(verifier),
            "code_challenge_method" to "S256",
            "countryCode" to "cn",
            "ui_locales" to "zh-cn",
        )
        return AUTHORIZE_URL + "?" + params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
    }

    /** Completes Huawei OAuth2 + PKCE login from intercepted `hms://redirect_uri?code=...` callback. */
    suspend fun completeOAuth(callbackUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val attempt = pendingOAuth ?: error("登录会话已失效，请重新打开华为登录页")
            if (System.currentTimeMillis() - attempt.createdAtMs > OAUTH_EXPIRY_MS) {
                pendingOAuth = null
                error("登录超时，请重新登录")
            }
            val uri = Uri.parse(callbackUrl)
            val code = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() }
                ?: error(uri.getQueryParameter("error_description") ?: uri.getQueryParameter("error") ?: "授权回调缺少授权码")
            val state = uri.getQueryParameter("state").orEmpty()
            if (state != attempt.state) error("授权状态校验失败，请重试")
            pendingOAuth = null

            val form = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("client_id", CLIENT_ID)
                .add("redirect_uri", REDIRECT_URI)
                .add("code", code)
                .add("code_verifier", attempt.verifier)
                .build()
            val tokenReq = Request.Builder().url(TOKEN_URL).post(form).build()
            val tokenBody = Http.apiClient.newCall(tokenReq).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) error("华为账号换取令牌失败（HTTP ${resp.code}）")
                text
            }
            val accessToken = JSONObject(tokenBody).optString("access_token")
                .takeIf { it.isNotBlank() }
                ?: error("华为账号未返回 access_token")

            val session = postJson(
                path = "/music-odpapp-service/v5/service/userinfo/loginex",
                body = JSONObject().put("accessToken", accessToken),
                authenticated = false,
            ) ?: error("华为音乐会话交换失败")

            val musicToken = session.optString("token").takeIf { it.isNotBlank() }
                ?: error("华为音乐未返回会话令牌")
            val snsUserId = session.optString("snsUserID").ifBlank { session.optString("snsUserId") }
            val expireTime = session.optString("expireTime")
            val nickname = session.optString("nickName")
                .ifBlank { session.optString("nickname") }
                .ifBlank { "华为音乐" }

            HuaweiMusicStore.saveSession(
                accessToken = accessToken,
                token = musicToken,
                snsUserId = snsUserId,
                expireTime = expireTime,
                nickname = nickname,
            )
            nickname
        }
    }

    private fun digestHeader(token: String?): String {
        val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())
        val nonce = randomUrlSafe(24)
        return "Digest username=app-music-baseline, nonce=$nonce, created=$created" +
            if (token.isNullOrBlank()) "" else ", token=$token"
    }

    private fun postJson(path: String, body: JSONObject, authenticated: Boolean = false): JSONObject? {
        val token = if (authenticated) {
            HuaweiMusicStore.state.value.token.takeIf { it.isNotBlank() } ?: return null
        } else null
        return runCatching {
            val req = Request.Builder()
                .url(MUSIC_HOST + path)
                .header("Content-Type", "application/json")
                .header("Authorization", digestHeader(token))
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val json = JSONObject(resp.body.string())
                val code = json.optJSONObject("result")?.optString("resultCode").orEmpty()
                if (code.isNotEmpty() && code != "000000") null else json
            }
        }.getOrNull()
    }

    private fun getJson(path: String, authenticated: Boolean = false): JSONObject? {
        val token = if (authenticated) {
            HuaweiMusicStore.state.value.token.takeIf { it.isNotBlank() } ?: return null
        } else null
        return runCatching {
            val req = Request.Builder()
                .url(MUSIC_HOST + path)
                .header("Content-Type", "application/json")
                .header("Authorization", digestHeader(token))
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val json = JSONObject(resp.body.string())
                val code = json.optJSONObject("result")?.optString("resultCode").orEmpty()
                if (code.isNotEmpty() && code != "000000") null else json
            }
        }.getOrNull()
    }

    private fun extractDurationSec(obj: JSONObject): Int {
        val exRaw = obj.optString("contentExInfo")
        if (exRaw.isNotBlank()) {
            val sec = runCatching {
                val infos = JSONObject(exRaw).optJSONObject("completeFileInfos") ?: return@runCatching 0
                val keys = infos.keys()
                while (keys.hasNext()) {
                    val s = infos.optJSONObject(keys.next())?.optString("duration")?.toIntOrNull()
                    if (s != null && s > 0) return@runCatching s
                }
                0
            }.getOrDefault(0)
            if (sec > 0) return sec
        }
        val direct = obj.optInt("duration", 0)
        return if (direct > 10_000) direct / 1000 else direct
    }

    private fun parseSong(obj: JSONObject?): Song? {
        if (obj == null) return null
        val id = obj.optString("contentID")
            .ifBlank { obj.optString("contentId") }
            .ifBlank { obj.optString("songCode") }
            .ifBlank { obj.optString("songId") }
        val title = obj.optString("contentName")
            .ifBlank { obj.optString("songName") }
            .ifBlank { obj.optString("name") }
            .trim()
        if (id.isBlank() || title.isBlank()) return null
        val artist = obj.optString("artistName")
            .ifBlank { obj.optString("singerName") }
            .ifBlank { "华为音乐" }
        val album = obj.optString("albumName")
            .ifBlank { obj.optJSONObject("albumNamePair")?.optString("name").orEmpty() }
            .takeIf { it.isNotBlank() }
        val cover = obj.optJSONObject("picture")?.let { p ->
            p.optString("bigImgURL").ifBlank { p.optString("middleImgURL") }.ifBlank { p.optString("smallImgURL") }
        }?.takeIf { it.startsWith("http") }
            ?: obj.optString("albumCover").takeIf { it.startsWith("http") }
        val durSec = extractDurationSec(obj)
        return Song(
            videoId = "huawei:$id",
            title = title,
            artist = artist,
            thumbnailUrl = cover,
            durationText = durSec.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60, it % 60) },
            albumName = album,
            playbackSource = "华为音乐",
        )
    }

    private fun parseSongs(arr: JSONArray?): List<Song> {
        if (arr == null) return emptyList()
        val out = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            parseSong(arr.optJSONObject(i))?.let(out::add)
        }
        return out
    }

    private fun contentTypeOf(obj: JSONObject): String =
        obj.optString("contentType").ifBlank { obj.optJSONObject("contentInfo")?.optString("contentType").orEmpty() }

    private fun searchSongs(query: String, limit: Int, offset: Int = 0): List<Song> {
        val body = JSONObject()
            .put("contentType", "1")
            .put("correct", "1")
            .put("queryWord", query.trim().take(80))
            .put("start", offset.toString())
            .put("limit", limit.coerceIn(10, 50).toString())
        val root = postJson("/music-search-service/v10/service/fuzzysearch", body) ?: return emptyList()
        return parseSongs(root.optJSONArray("songSimpleInfos"))
    }

    private fun searchPublicPlaylistIds(query: String, limit: Int = 6): List<String> {
        val body = JSONObject()
            .put("contentType", "4")
            .put("correct", "1")
            .put("queryWord", query)
            .put("start", "0")
            .put("limit", limit.toString())
        val root = postJson("/music-search-service/v10/service/fuzzysearch", body) ?: return emptyList()
        val arr = root.optJSONArray("musicListSimpleInfos") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("contentID")
                    .ifBlank { item.optString("musicListID") }
                    .ifBlank { item.optString("playListID") }
                if (id.isNotBlank()) add(id)
            }
        }
    }

    /** Public Huawei Music recommendation feed via real `api-drcn.music.dbankcloud.cn` charts & hot playlists. */
    suspend fun getRecommendationFeed(page: Int = 1, limit: Int = 25): List<Song> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val queries = arrayOf("热歌榜", "飙升榜", "新歌榜", "华语流行", "Hi-Res 精选")
        val query = queries[(safePage - 1) % queries.size]
        val offset = ((safePage - 1) / queries.size) * limit

        // 1) Try real Huawei public playlist tracks for the selected chart/theme
        val playlistIds = searchPublicPlaylistIds(query, limit = 5)
        val pickId = playlistIds.getOrNull((safePage - 1) % playlistIds.size.coerceAtLeast(1))
        if (!pickId.isNullOrBlank()) {
            val songs = fetchPublicPlaylistPage(pickId, start = offset, limit = limit)
            if (songs.isNotEmpty()) return@withContext songs
        }

        // 2) Direct Huawei fuzzysearch for curated keywords
        val fallbackWords = arrayOf("热门金曲", "华语热歌", "流行精选", "抖音热歌", "治愈系")
        searchSongs(fallbackWords[(safePage - 1) % fallbackWords.size], limit = limit, offset = offset)
    }

    /** Personal liked tracks ("我喜欢的") from authenticated Huawei Music account. */
    suspend fun getFavoriteTracks(limit: Int = 500): List<Song> = withContext(Dispatchers.IO) {
        val creds = HuaweiMusicStore.state.value
        if (!creds.isLoggedIn || creds.snsUserId.isBlank()) return@withContext emptyList()
        val root = postJson(
            path = "/music-userbehavior-service/v3/service/favorite/simple/all",
            body = JSONObject()
                .put("targetSnsUserID", creds.snsUserId)
                .put("start", 0)
                .put("limit", limit.coerceIn(20, 500))
                .put("contentTypes", JSONArray().put("1")),
            authenticated = true,
        ) ?: return@withContext emptyList()
        parseSongs(root.optJSONArray("favoriteInfos") ?: root.optJSONArray("contentSimpleInfos"))
            .distinctBy { it.videoId }
    }

    /** Recent listening history ("最近播放") from authenticated Huawei Music account. */
    suspend fun getHistoryTracks(): List<Song> = withContext(Dispatchers.IO) {
        if (!HuaweiMusicStore.isLoggedIn) return@withContext emptyList()
        val root = getJson(
            path = "/music-userbehavior-service/v1/service/recentlyplayed/query?contentType=1",
            authenticated = true,
        ) ?: return@withContext emptyList()
        parseSongs(root.optJSONArray("contentSimpleInfos")).distinctBy { it.videoId }
    }

    /**
     * Fetches authenticated user's virtual favorites/history + created (`5`), collected (`4`),
     * and chart (`7`) playlists from Huawei Music.
     */
    suspend fun getUserPlaylists(): List<HuaweiUserPlaylist> = withContext(Dispatchers.IO) {
        val creds = HuaweiMusicStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        val out = LinkedHashMap<String, HuaweiUserPlaylist>()

        // 1) Virtual "我喜欢的" & "最近播放"
        val favs = getFavoriteTracks(limit = 200)
        if (favs.isNotEmpty()) {
            out[VIRTUAL_LIKED] = HuaweiUserPlaylist(
                id = VIRTUAL_LIKED,
                name = "我喜欢的",
                coverUrl = favs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl,
                trackCount = favs.size,
            )
        }
        val history = getHistoryTracks()
        if (history.isNotEmpty()) {
            out[VIRTUAL_HISTORY] = HuaweiUserPlaylist(
                id = VIRTUAL_HISTORY,
                name = "最近播放",
                coverUrl = history.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl,
                trackCount = history.size,
            )
        }

        if (creds.snsUserId.isBlank()) return@withContext out.values.toList()

        // 2) Created (5), collected (4), chart (7) playlists — probe both int and string contentTypes
        val entries = ArrayList<JSONObject>()
        val seen = HashSet<String>()
        fun pull(types: List<Any>) {
            val root = postJson(
                path = "/music-userbehavior-service/v3/service/favorite/simple/all",
                body = JSONObject()
                    .put("targetSnsUserID", creds.snsUserId)
                    .put("start", 0)
                    .put("limit", 999)
                    .put("contentTypes", JSONArray().apply { types.forEach { put(it) } }),
                authenticated = true,
            ) ?: return
            val items = root.optJSONArray("favoriteInfos") ?: root.optJSONArray("contentSimpleInfos") ?: return
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val type = contentTypeOf(item)
                val cid = item.optString("contentID")
                    .ifBlank { item.optString("contentId") }
                    .ifBlank { item.optString("playListID") }
                    .ifBlank { item.optString("musicListID") }
                if (cid.isBlank()) continue
                if (seen.add("$type:$cid")) entries += item
            }
        }

        pull(listOf(1, 4, 5, 7))
        if (entries.none { contentTypeOf(it) !in setOf("", "1") }) {
            pull(listOf("1", "4", "5", "7"))
        }
        val presentTypes = entries.map { contentTypeOf(it) }.toSet()
        for (type in listOf("5", "4", "7")) {
            if (type in presentTypes) continue
            pull(listOf(type.toInt()))
            if (type !in entries.map { contentTypeOf(it) }.toSet()) {
                pull(listOf(type))
            }
        }

        for (item in entries) {
            val type = contentTypeOf(item)
            if (type == "1") continue
            val realId = item.optString("contentID")
                .ifBlank { item.optString("contentId") }
                .ifBlank { item.optString("playListID") }
                .ifBlank { item.optString("musicListID") }
            if (realId.isBlank()) continue
            val name = item.optString("contentName")
                .ifBlank { item.optString("name") }
                .ifBlank { item.optString("listName") }
                .ifBlank { item.optString("playListName") }
                .ifBlank { "华为音乐歌单" }
            val cover = item.optJSONObject("picture")?.let { p ->
                p.optString("bigImgURL").ifBlank { p.optString("middleImgURL") }.ifBlank { p.optString("smallImgURL") }
            }?.takeIf { it.startsWith("http") }
            val count = item.optString("totalCount").toIntOrNull()
                ?: item.optString("songCount").toIntOrNull()
                ?: item.optString("count").toIntOrNull()
                ?: item.optString("songNum").toIntOrNull()
                ?: item.optString("listSongNum").toIntOrNull()
                ?: 0
            val prefix = when (type) {
                "5" -> "own:"
                "7" -> "chart:"
                else -> "col:"
            }
            val key = "$prefix$realId"
            out[key] = HuaweiUserPlaylist(id = key, name = name, coverUrl = cover, trackCount = count)
        }
        out.values.toList()
    }

    private fun fetchPublicPlaylistPage(playlistId: String, start: Int, limit: Int): List<Song> {
        val body = JSONObject()
            .put("musicListID", playlistId)
            .put("copyrightSwitch", "1")
            .put("start", start)
            .put("limit", limit.coerceIn(10, 100))
        val root = postJson("/music-operation-service/v2/service/musiclist/detail/bymusiclistid", body)
            ?: return emptyList()
        return parseSongs(root.optJSONObject("musicListInfoEx")?.optJSONArray("songSimpleInfos"))
    }

    private fun fetchPersonalPlaylistPage(playlistId: String, start: Int, limit: Int): List<Song> {
        val root = getJson(
            path = "/music-userbehavior-service/v1/service/playlist/detail/all?start=$start&limit=${limit.coerceIn(10, 50)}&playListID=${enc(playlistId)}",
            authenticated = true,
        ) ?: return emptyList()
        return parseSongs(root.optJSONObject("playListInfoEx")?.optJSONArray("playListSongInfoList"))
    }

    suspend fun getPlaylistTracks(playlistId: String, limit: Int = 200): List<Song> = withContext(Dispatchers.IO) {
        when {
            playlistId == VIRTUAL_LIKED -> getFavoriteTracks(limit = limit.coerceAtLeast(200))
            playlistId == VIRTUAL_HISTORY -> getHistoryTracks()
            playlistId.startsWith("own:") -> {
                val id = playlistId.removePrefix("own:")
                val all = ArrayList<Song>()
                var start = 0
                while (all.size < limit) {
                    val page = fetchPersonalPlaylistPage(id, start = start, limit = 50)
                    if (page.isEmpty()) break
                    all += page
                    if (page.size < 50) break
                    start += 50
                }
                if (all.isNotEmpty()) all.distinctBy { it.videoId } else fetchPublicPlaylistPage(id, 0, limit.coerceAtMost(100))
            }
            playlistId.startsWith("col:") || playlistId.startsWith("chart:") -> {
                val id = playlistId.substringAfter(':')
                val pub = fetchPublicPlaylistPage(id, 0, limit.coerceAtMost(100))
                if (pub.isNotEmpty()) pub else fetchPersonalPlaylistPage(id, 0, 50)
            }
            else -> {
                val pub = fetchPublicPlaylistPage(playlistId, 0, limit.coerceAtMost(100))
                if (pub.isNotEmpty()) pub else fetchPersonalPlaylistPage(playlistId, 0, 50)
            }
        }
    }
}
