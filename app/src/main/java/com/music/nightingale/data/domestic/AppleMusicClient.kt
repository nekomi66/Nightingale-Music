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
import java.net.URLEncoder

data class AppleUserPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
)

/**
 * Persistent account store for Apple Music WebView / Cookie / Media-User-Token sign-in.
 */
object AppleMusicStore {
    private const val PREF_NAME = "nightingale_apple_music_account"
    private var prefs: SharedPreferences? = null

    data class Credentials(
        val cookie: String = "",
        val mediaUserToken: String = "",
        val developerToken: String = "",
        val nickname: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = mediaUserToken.isNotBlank() ||
                cookie.contains("media-user-token=", true) ||
                cookie.contains("myacinfo=", true) ||
                cookie.contains("itua=", true)
    }

    private val _state = MutableStateFlow(Credentials())
    val state: StateFlow<Credentials> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        _state.value = Credentials(
            cookie = store.getString("cookie", "").orEmpty(),
            mediaUserToken = store.getString("media_user_token", "").orEmpty(),
            developerToken = store.getString("developer_token", "").orEmpty(),
            nickname = store.getString("nickname", "").orEmpty(),
        )
    }

    fun saveCookie(rawCookie: String, nickname: String = "") {
        val cleaned = rawCookie.trim()
        val pairs = cleaned.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val mut = pairs["media-user-token"]
            ?: pairs["MEDIA_USER_TOKEN"]
            ?: pairs["Music-User-Token"]
            ?: pairs["music_user_token"]
            ?: if (!cleaned.contains('=') && cleaned.length >= 24) cleaned else ""
        val devTok = pairs["developer-token"] ?: pairs["Authorization"]?.removePrefix("Bearer ")?.trim() ?: ""
        val nick = nickname.ifBlank { pairs["apple_id"] ?: if (mut.isNotBlank()) "Apple Music" else "" }
        val next = Credentials(
            cookie = cleaned,
            mediaUserToken = mut,
            developerToken = devTok,
            nickname = nick,
        )
        _state.value = next
        prefs?.edit()
            ?.putString("cookie", next.cookie)
            ?.putString("media_user_token", next.mediaUserToken)
            ?.putString("developer_token", next.developerToken)
            ?.putString("nickname", next.nickname)
            ?.apply()
    }

    fun clear() {
        _state.value = Credentials()
        prefs?.edit()?.clear()?.apply()
    }
}

/**
 * Pure OkHttp client for Apple Music charts/recommendation feed and user library playlists.
 */
object AppleMusicClient {

    private const val WEB_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Safari/605.1.15"

    private val STOREFRONTS = listOf("cn", "hk", "tw", "jp", "us")

    @Volatile
    private var cachedWebDevToken: String = ""

    private fun fetchWebDeveloperToken(): String {
        val existing = AppleMusicStore.state.value.developerToken.ifBlank { cachedWebDevToken }
        if (existing.isNotBlank()) return existing
        return runCatching {
            val html = Http.apiClient.newCall(
                Request.Builder()
                    .url("https://music.apple.com/cn/new")
                    .header("User-Agent", WEB_UA)
                    .get()
                    .build(),
            ).execute().use { resp -> if (resp.isSuccessful) resp.body.string() else null }
                ?: return@runCatching ""
            val jsPath = Regex("""assets/index[^"']+\.js""").find(html)?.value ?: return@runCatching ""
            val jsUrl = if (jsPath.startsWith("http")) jsPath else "https://music.apple.com/${jsPath.trimStart('/')}"
            val jsBody = Http.apiClient.newCall(
                Request.Builder()
                    .url(jsUrl)
                    .header("User-Agent", WEB_UA)
                    .get()
                    .build(),
            ).execute().use { resp -> if (resp.isSuccessful) resp.body.string() else null }
                ?: return@runCatching ""
            val jwt = Regex("""eyJ[A-Za-z0-9_-]{20,}\.eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}""")
                .find(jsBody)?.value.orEmpty()
            if (jwt.isNotBlank()) cachedWebDevToken = jwt
            jwt
        }.getOrDefault("")
    }

    private fun buildAmpRequest(url: String): Request {
        val creds = AppleMusicStore.state.value
        val devToken = creds.developerToken.ifBlank { fetchWebDeveloperToken() }
        return Request.Builder()
            .url(url)
            .header("User-Agent", WEB_UA)
            .header("Origin", "https://music.apple.com")
            .header("Referer", "https://music.apple.com/")
            .header("Accept", "application/json")
            .apply {
                if (creds.cookie.isNotBlank()) header("Cookie", creds.cookie)
                if (creds.mediaUserToken.isNotBlank()) header("Music-User-Token", creds.mediaUserToken)
                if (devToken.isNotBlank()) header("Authorization", "Bearer $devToken")
            }
            .get()
            .build()
    }

    private fun upgradeArtwork(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url
            .replace("{w}", "600")
            .replace("{h}", "600")
            .replace("100x100bb", "600x600bb")
            .replace("200x200bb", "600x600bb")
    }

    suspend fun getRecommendationFeed(page: Int = 1, limit: Int = 25): List<Song> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val storefront = STOREFRONTS[(safePage - 1) % STOREFRONTS.size]
        val count = limit.coerceIn(10, 50)

        // 1) Official Apple Marketing Tools public Most-Played chart JSON
        val rssSongs = runCatching {
            val url = "https://rss.marketingtools.apple.com/api/v2/$storefront/music/most-played/$count/songs.json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Accept", "application/json")
                .get()
                .build()
            val body = Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching emptyList()
            val results = JSONObject(body)
                .optJSONObject("feed")
                ?.optJSONArray("results")
                ?: return@runCatching emptyList()
            val out = ArrayList<Song>(results.length())
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val id = item.optString("id")
                val title = item.optString("name").trim()
                if (title.isBlank()) continue
                val artist = item.optString("artistName").ifBlank { "Apple Music" }
                val cover = upgradeArtwork(item.optString("artworkUrl100"))
                val album = item.optString("collectionName").takeIf { it.isNotBlank() }
                out += Song(
                    videoId = if (id.isNotBlank()) "apple:$id" else "apple:${title.hashCode()}",
                    title = title,
                    artist = artist,
                    thumbnailUrl = cover,
                    albumName = album,
                    playbackSource = "Apple Music",
                )
            }
            out
        }.getOrDefault(emptyList())
        if (rssSongs.isNotEmpty()) return@withContext rssSongs

        // 2) Fallback: iTunes public search API for curated Chinese/global pop terms
        val terms = listOf("华语流行", "Mandopop", "周杰伦", "J-Pop", "Pop Hits")
        val term = URLEncoder.encode(terms[(safePage - 1) % terms.size], "UTF-8")
        val itunesSongs = runCatching {
            val url = "https://itunes.apple.com/search?term=$term&media=music&entity=song&country=$storefront&limit=$count"
            val req = Request.Builder().url(url).header("User-Agent", WEB_UA).get().build()
            val body = Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching emptyList()
            val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching emptyList()
            val out = ArrayList<Song>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optLong("trackId", 0L).takeIf { it > 0L }?.toString().orEmpty()
                val title = item.optString("trackName").trim()
                if (title.isBlank()) continue
                val artist = item.optString("artistName").ifBlank { "Apple Music" }
                val cover = upgradeArtwork(item.optString("artworkUrl100"))
                val album = item.optString("collectionName").takeIf { it.isNotBlank() }
                val durSec = (item.optLong("trackTimeMillis", 0L) / 1000L).toInt()
                out += Song(
                    videoId = if (id.isNotBlank()) "apple:$id" else "apple:${title.hashCode()}",
                    title = title,
                    artist = artist,
                    thumbnailUrl = cover,
                    durationText = durSec.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60, it % 60) },
                    albumName = album,
                    playbackSource = "Apple Music",
                )
            }
            out
        }.getOrDefault(emptyList())
        if (itunesSongs.isNotEmpty()) return@withContext itunesSongs

        // 3) Final fallback
        runCatching {
            NeteaseClient.getPlaylistTracks(3778678L, limit = limit).map {
                it.toSong("netease").copy(playbackSource = "Apple Music")
            }
        }.getOrDefault(emptyList())
    }

    suspend fun getUserPlaylists(): List<AppleUserPlaylist> = withContext(Dispatchers.IO) {
        val creds = AppleMusicStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        runCatching {
            val url = "https://amp-api.music.apple.com/v1/me/library/playlists?l=zh-Hans-CN&limit=50"
            val body = Http.apiClient.newCall(buildAmpRequest(url)).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching emptyList()
            val arr = JSONObject(body).optJSONArray("data") ?: return@runCatching emptyList()
            val out = ArrayList<AppleUserPlaylist>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id")
                if (id.isBlank()) continue
                val attrs = item.optJSONObject("attributes")
                val name = attrs?.optString("name").orEmpty().ifBlank { "Apple Music 歌单" }
                val cover = upgradeArtwork(attrs?.optJSONObject("artwork")?.optString("url"))
                out += AppleUserPlaylist(id = id, name = name, coverUrl = cover, trackCount = 0)
            }
            out
        }.getOrDefault(emptyList())
    }

    suspend fun getPlaylistTracks(playlistId: String, limit: Int = 100): List<Song> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://amp-api.music.apple.com/v1/me/library/playlists/$playlistId/tracks?l=zh-Hans-CN&limit=${limit.coerceIn(10, 100)}"
            val body = Http.apiClient.newCall(buildAmpRequest(url)).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            } ?: return@runCatching emptyList()
            val arr = JSONObject(body).optJSONArray("data") ?: return@runCatching emptyList()
            parseAmpSongs(arr)
        }.getOrDefault(emptyList())
    }

    private fun parseAmpSongs(arr: JSONArray): List<Song> {
        val out = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val attrs = item.optJSONObject("attributes") ?: continue
            val title = attrs.optString("name").trim()
            if (title.isBlank()) continue
            val artist = attrs.optString("artistName").ifBlank { "Apple Music" }
            val album = attrs.optString("albumName").takeIf { it.isNotBlank() }
            val cover = upgradeArtwork(attrs.optJSONObject("artwork")?.optString("url"))
            val durSec = (attrs.optLong("durationInMillis", 0L) / 1000L).toInt()
            out += Song(
                videoId = if (id.isNotBlank()) "apple:$id" else "apple:${title.hashCode()}",
                title = title,
                artist = artist,
                thumbnailUrl = cover,
                durationText = durSec.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60, it % 60) },
                albumName = album,
                playbackSource = "Apple Music",
            )
        }
        return out
    }
}
