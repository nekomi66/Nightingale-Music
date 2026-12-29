package nya.nekomi.music.tv

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.URLEncoder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class TvTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String,
    val durationMs: Long,
    val source: String = "netease",
    val kugouHash: String = "",
)

data class TvPlaylist(
    val id: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String,
)

data class TvLyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String = "",
)

data class TvResolvedStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val source: String = "netease",
    val qualityScore: Int = 0,
    val qualityLabel: String = "",
)

object TvSessionStore {
    private const val PREFS = "nightingale_tv_prefs"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    var neteaseCookie: String
        get() = if (::prefs.isInitialized) prefs.getString("netease_cookie", "").orEmpty() else ""
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putString("netease_cookie", value).apply()
        }

    var neteaseUid: Long
        get() = if (::prefs.isInitialized) prefs.getLong("netease_uid", 0L) else 0L
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putLong("netease_uid", value).apply()
        }

    var neteaseNickname: String
        get() = if (::prefs.isInitialized) prefs.getString("netease_nick", "").orEmpty() else ""
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putString("netease_nick", value).apply()
        }

    val isLoggedIn: Boolean
        get() = neteaseCookie.contains("MUSIC_U=")

    fun clearAccount() {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .remove("netease_cookie")
            .remove("netease_uid")
            .remove("netease_nick")
            .apply()
    }

    fun getFavorites(): List<TvTrack> {
        if (!::prefs.isInitialized) return emptyList()
        val raw = prefs.getString("favorites_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                TvTrack(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    coverUrl = o.optString("coverUrl"),
                    durationMs = o.optLong("durationMs"),
                    source = o.optString("source", "netease"),
                    kugouHash = o.optString("kugouHash"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun isFavorite(trackId: String): Boolean = getFavorites().any { it.id == trackId }

    fun toggleFavorite(track: TvTrack): Boolean {
        val current = getFavorites().toMutableList()
        val idx = current.indexOfFirst { it.id == track.id }
        val liked = if (idx >= 0) {
            current.removeAt(idx)
            false
        } else {
            current.add(0, track)
            true
        }
        val arr = JSONArray()
        current.take(200).forEach { t ->
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("artist", t.artist)
                    put("album", t.album)
                    put("coverUrl", t.coverUrl)
                    put("durationMs", t.durationMs)
                    put("source", t.source)
                    put("kugouHash", t.kugouHash)
                },
            )
        }
        if (::prefs.isInitialized) {
            prefs.edit().putString("favorites_json", arr.toString()).apply()
        }
        return liked
    }
}

/**
 * Pure Java / API-19-safe Netease WEAPI AES-128-CBC + RSA encryption helper.
 */
private object TvNeteaseWeapi {
    private const val PRESET_KEY = "0CoJUm6Qyw8W8jud"
    private const val IV = "0102030405060708"
    private const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val RSA_MODULUS =
        "00e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629" +
            "ec4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424" +
            "d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7"
    private const val RSA_EXPONENT = "010001"
    private val random = SecureRandom()

    fun encrypt(jsonPayload: String): Pair<String, String> {
        val secretKey = CharArray(16) { BASE62[random.nextInt(BASE62.length)] }.concatToString()
        val firstPass = aesEncrypt(jsonPayload, PRESET_KEY)
        val params = aesEncrypt(firstPass, secretKey)
        val encSecKey = rsaEncrypt(secretKey.reversed())
        return params to encSecKey
    }

    private fun aesEncrypt(text: String, key: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(IV.toByteArray(Charsets.UTF_8)),
        )
        val encrypted = cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    private fun rsaEncrypt(text: String): String {
        val biText = BigInteger(1, text.toByteArray(Charsets.UTF_8))
        val biMod = BigInteger(RSA_MODULUS, 16)
        val biExp = BigInteger(RSA_EXPONENT, 16)
        val res = biText.modPow(biExp, biMod).toString(16)
        return res.padStart(256, '0')
    }
}

object TvDomesticBackend {
    private const val UA_DESKTOP =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val NETEASE_REFERER = "https://music.163.com/"

    val CHARTS: List<Pair<String, String>> = listOf(
        "热歌榜" to "3778678",
        "飙升榜" to "19723756",
        "新歌榜" to "3779629",
        "原创榜" to "2884035",
    )

    val HOT_SEARCH_TAGS = listOf(
        "周杰伦", "陈奕迅", "林俊杰", "邓紫棋", "毛不易", "告五人", "方大同", "陶喆",
    )

    private fun postWeapi(path: String, payload: JSONObject, captureSetCookies: MutableList<String>? = null): JSONObject? {
        return runCatching {
            val (params, encSecKey) = TvNeteaseWeapi.encrypt(payload.toString())
            val body = FormBody.Builder()
                .add("params", params)
                .add("encSecKey", encSecKey)
                .build()
            val reqBuilder = Request.Builder()
                .url("https://music.163.com$path")
                .post(body)
                .header("User-Agent", UA_DESKTOP)
                .header("Referer", NETEASE_REFERER)
                .header("Origin", "https://music.163.com")
            val cookie = TvSessionStore.neteaseCookie
            if (cookie.isNotBlank()) {
                reqBuilder.header("Cookie", cookie)
            }
            TvHttp.client.newCall(reqBuilder.build()).execute().use { resp ->
                captureSetCookies?.addAll(resp.headers("Set-Cookie"))
                val text = resp.body()?.string().orEmpty()
                if (text.isBlank()) null else JSONObject(text)
            }
        }.getOrNull()
    }

    private fun getJson(url: String, referer: String = NETEASE_REFERER): JSONObject? {
        return runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", UA_DESKTOP)
                .header("Referer", referer)
            val cookie = TvSessionStore.neteaseCookie
            if (cookie.isNotBlank() && url.contains("163.com")) {
                reqBuilder.header("Cookie", cookie)
            }
            TvHttp.client.newCall(reqBuilder.build()).execute().use { resp ->
                val text = resp.body()?.string().orEmpty()
                if (text.isBlank()) null else JSONObject(text)
            }
        }.getOrNull()
    }

    suspend fun fetchRecommendedPlaylists(): List<TvPlaylist> = withContext(Dispatchers.IO) {
        val json = postWeapi(
            "/weapi/personalized/playlist",
            JSONObject().put("limit", 18).put("total", true).put("n", 18),
        )
        val arr = json?.optJSONArray("result") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id").takeIf { it > 0 }?.toString() ?: continue
                val count = o.optLong("playCount", 0L)
                val playLabel = when {
                    count >= 100_000_000L -> "${count / 100_000_000L}亿播放"
                    count >= 10_000L -> "${count / 10_000L}万播放"
                    else -> "精选歌单"
                }
                add(
                    TvPlaylist(
                        id = id,
                        title = o.optString("name"),
                        subtitle = playLabel,
                        coverUrl = fixHttps(o.optString("picUrl")),
                    ),
                )
            }
        }
    }

    suspend fun fetchPlaylistTracks(playlistId: String): List<TvTrack> = withContext(Dispatchers.IO) {
        val weapi = postWeapi(
            "/weapi/v6/playlist/detail",
            JSONObject().put("id", playlistId).put("n", 100).put("s", 8),
        )
        val tracks = weapi?.optJSONObject("playlist")?.optJSONArray("tracks")
            ?: getJson("https://music.163.com/api/playlist/detail?id=$playlistId")
                ?.optJSONObject("result")?.optJSONArray("tracks")
            ?: return@withContext emptyList()

        buildList {
            for (i in 0 until minOf(tracks.length(), 80)) {
                val t = tracks.optJSONObject(i) ?: continue
                parseNeteaseTrack(t)?.let(::add)
            }
        }
    }

    suspend fun fetchUserPlaylists(): List<TvPlaylist> = withContext(Dispatchers.IO) {
        val uid = TvSessionStore.neteaseUid
        if (!TvSessionStore.isLoggedIn || uid <= 0L) return@withContext emptyList()
        val json = postWeapi(
            "/weapi/user/playlist",
            JSONObject().put("uid", uid).put("limit", 40).put("offset", 0),
        )
        val arr = json?.optJSONArray("playlist") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id").takeIf { it > 0 }?.toString() ?: continue
                add(
                    TvPlaylist(
                        id = id,
                        title = o.optString("name"),
                        subtitle = "${o.optInt("trackCount")} 首歌曲",
                        coverUrl = fixHttps(o.optString("coverImgUrl")),
                    ),
                )
            }
        }
    }

    suspend fun searchTracks(keyword: String): List<TvTrack> = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (q.isBlank()) return@withContext emptyList()
        val results = mutableListOf<TvTrack>()
        // 1. Netease CloudSearch
        val neJson = postWeapi(
            "/weapi/cloudsearch/get/web",
            JSONObject().put("s", q).put("type", 1).put("limit", 30).put("offset", 0),
        )
        val songs = neJson?.optJSONObject("result")?.optJSONArray("songs")
        if (songs != null) {
            for (i in 0 until songs.length()) {
                songs.optJSONObject(i)?.let(::parseNeteaseTrack)?.let(results::add)
            }
        }
        // 2. Kugou search fallback if Netease returns empty
        if (results.isEmpty()) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val kg = getJson(
                "http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=$encoded&page=1&pagesize=25&showtype=1",
                referer = "https://www.kugou.com/",
            )
            val info = kg?.optJSONObject("data")?.optJSONArray("info")
            if (info != null) {
                for (i in 0 until info.length()) {
                    val o = info.optJSONObject(i) ?: continue
                    val hash = o.optString("hash")
                    if (hash.isBlank()) continue
                    results += TvTrack(
                        id = "kg_$hash",
                        title = o.optString("songname").ifBlank { o.optString("filename") },
                        artist = o.optString("singername").ifBlank { "未知歌手" },
                        album = o.optString("album_name"),
                        coverUrl = "",
                        durationMs = o.optLong("duration", 0L) * 1000L,
                        source = "kugou",
                        kugouHash = hash,
                    )
                }
            }
        }
        results
    }

    suspend fun resolveStream(
        track: TvTrack,
        excludeSources: Set<String> = emptySet(),
    ): TvResolvedStream? = withContext(Dispatchers.IO) {
        val candidates = coroutineScope {
            val neJob = if ("netease" !in excludeSources) {
                async { withTimeoutOrNull(5_500L) { resolveNeteaseFull(track) } }
            } else null
            val kgJob = if ("kugou" !in excludeSources) {
                async { withTimeoutOrNull(5_500L) { resolveKugouFallback(track) } }
            } else null
            val biliJob = if ("bilibili" !in excludeSources) {
                async { withTimeoutOrNull(5_500L) { resolveBilibiliFallback(track) } }
            } else null
            listOfNotNull(neJob?.await(), kgJob?.await(), biliJob?.await())
        }
        candidates.maxByOrNull { it.qualityScore }
    }

    private fun isShortTrial(actualMs: Long, expectedMs: Long, fileSizeBytes: Long = 0L, kbps: Int = 128): Boolean {
        if (expectedMs >= 75_000L) {
            if (actualMs in 1L..48_000L) return true
            if (expectedMs >= 110_000L && actualMs in 1L..65_000L) return true
            if (actualMs > 0L && actualMs < (expectedMs * 55L / 100L)) return true
            if (fileSizeBytes > 0L) {
                val floorKbps = maxOf(64, (kbps.coerceAtLeast(128) * 55) / 100)
                val mostSec = fileSizeBytes * 8.0 / (floorKbps * 1000.0)
                if (mostSec < (expectedMs / 1000.0) - 15.0) return true
            }
        }
        return false
    }

    private fun resolveNeteaseFull(track: TvTrack): TvResolvedStream? {
        val songId = if (track.source == "netease" && track.id.all(Char::isDigit)) {
            track.id
        } else {
            runCatching {
                val q = URLEncoder.encode("${track.title} ${track.artist}".trim(), "UTF-8")
                val search = getJson("https://music.163.com/api/cloudsearch/pc?s=$q&type=1&limit=3")
                search?.optJSONObject("result")?.optJSONArray("songs")?.optJSONObject(0)?.optLong("id", 0L)
                    ?.takeIf { it > 0L }?.toString()
            }.getOrNull()
        } ?: return null

        val levels = listOf("jymaster", "hires", "lossless", "exhigh", "higher", "standard")
        for (level in levels) {
            val weapi = postWeapi(
                "/weapi/song/enhance/player/url/v1",
                JSONObject()
                    .put("ids", "[$songId]")
                    .put("level", level)
                    .put("encodeType", "flac"),
            ) ?: continue
            val item = weapi.optJSONArray("data")?.optJSONObject(0) ?: continue
            val url = item.optString("url").orEmpty()
            if (!url.startsWith("http")) continue
            val freeTrialObj = item.optJSONObject("freeTrialInfo")
            val hasFreeTrial = freeTrialObj != null && (
                freeTrialObj.optLong("end", 0L) > freeTrialObj.optLong("start", 0L) &&
                    freeTrialObj.optLong("end", 0L) > 0L
                )
            val br = item.optInt("br", 0) / 1000
            val timeMs = item.optLong("time", 0L)
            val sizeBytes = item.optLong("size", 0L)
            val fee = item.optInt("fee", 0)
            if (hasFreeTrial || isShortTrial(timeMs, track.durationMs, sizeBytes, br)) {
                if (fee == 1 || fee == 4) return null
                continue
            }
            val type = item.optString("type", "mp3").lowercase()
            val resolvedLevel = item.optString("level", level)
            val isLossless = type == "flac" || resolvedLevel in setOf("jymaster", "hires", "lossless")
            val score = when {
                isLossless && resolvedLevel in setOf("jymaster", "hires") -> 8500
                isLossless -> 6500
                else -> 1000 + br.coerceAtLeast(128) * 2
            }
            return TvResolvedStream(
                url = fixHttps(url),
                headers = mapOf("User-Agent" to UA_DESKTOP, "Referer" to NETEASE_REFERER),
                source = "netease",
                qualityScore = score,
                qualityLabel = if (isLossless) "网易云无损 FLAC" else "网易云 ${br}kbps",
            )
        }
        return null
    }

    private fun resolveKugouFallback(track: TvTrack): TvResolvedStream? {
        return runCatching {
            val hash = track.kugouHash.ifBlank {
                val q = URLEncoder.encode("${track.title} ${track.artist}".trim(), "UTF-8")
                val kg = getJson(
                    "http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=$q&page=1&pagesize=5&showtype=1",
                    referer = "https://www.kugou.com/",
                )
                kg?.optJSONObject("data")?.optJSONArray("info")?.optJSONObject(0)?.optString("hash").orEmpty()
            }
            if (hash.isBlank()) return@runCatching null
            val info = getJson(
                "https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=$hash",
                referer = "https://m.kugou.com/",
            ) ?: return@runCatching null
            val privilege = info.optInt("privilege", 0)
            val failProcess = info.optInt("fail_process", 0)
            val isFreePart = info.optInt("is_free_part", 0)
            if (privilege >= 8 || failProcess == 4 || failProcess == 12 || isFreePart == 1) {
                return@runCatching null
            }
            val playUrl = info.optString("url").orEmpty()
            if (!playUrl.startsWith("http")) return@runCatching null
            val timeSec = info.optInt("timeLength", info.optInt("duration", 0))
            val fileSize = info.optLong("fileSize", info.optLong("filesize", 0L))
            val rawBr = info.optInt("bitRate", 128_000)
            val kbps = if (rawBr > 10_000) rawBr / 1000 else rawBr
            if (isShortTrial(timeSec * 1000L, track.durationMs, fileSize, kbps)) {
                return@runCatching null
            }
            val ext = info.optString("extName", "mp3").lowercase()
            val isLossless = ext == "flac" || kbps >= 700
            val score = if (isLossless) 6400 else 1000 + kbps.coerceAtLeast(128) * 2
            TvResolvedStream(
                url = fixHttps(playUrl),
                headers = mapOf("User-Agent" to UA_DESKTOP, "Referer" to "https://m.kugou.com/"),
                source = "kugou",
                qualityScore = score,
                qualityLabel = if (isLossless) "酷狗无损 FLAC" else "酷狗 ${kbps}kbps",
            )
        }.getOrNull()
    }

    private fun resolveBilibiliFallback(track: TvTrack): TvResolvedStream? {
        return runCatching {
            val q = URLEncoder.encode("${track.title} ${track.artist}".trim(), "UTF-8")
            val search = getJson(
                "https://api.bilibili.com/x/web-interface/search/type?search_type=video&tids=3&keyword=$q&page=1&page_size=6",
                referer = "https://www.bilibili.com/",
            )
            val results = search?.optJSONObject("data")?.optJSONArray("result") ?: return@runCatching null
            val targetTitleLower = track.title.lowercase()
            val noise = listOf("翻唱", "伴奏", "消音", "鬼畜", "教学", "试听", "片段", "cover", "karaoke", "reaction")
            var chosenBvid = ""
            for (i in 0 until results.length()) {
                val cand = results.optJSONObject(i) ?: continue
                val t = cand.optString("title").replace(Regex("<[^>]+>"), "").lowercase()
                if (noise.any { kw -> t.contains(kw) && !targetTitleLower.contains(kw) }) continue
                val b = cand.optString("bvid")
                if (b.isNotBlank()) {
                    chosenBvid = b
                    break
                }
            }
            if (chosenBvid.isBlank()) return@runCatching null
            val view = getJson(
                "https://api.bilibili.com/x/web-interface/view?bvid=$chosenBvid",
                referer = "https://www.bilibili.com/",
            )
            val viewData = view?.optJSONObject("data")
            val cid = viewData?.optLong("cid", 0L) ?: 0L
            val viewDurMs = (viewData?.optLong("duration", 0L) ?: 0L) * 1000L
            if (cid <= 0L || isShortTrial(viewDurMs, track.durationMs)) return@runCatching null

            val play = getJson(
                "https://api.bilibili.com/x/player/playurl?bvid=$chosenBvid&cid=$cid&qn=80&fnval=4048&fourk=1",
                referer = "https://www.bilibili.com/",
            )
            val data = play?.optJSONObject("data") ?: return@runCatching null
            if (data.optBoolean("is_preview", false) || data.optInt("is_preview", 0) == 1) {
                return@runCatching null
            }
            val dash = data.optJSONObject("dash")
            // Check Hi-Res FLAC first (on API 19+, MediaPlayer handles FLAC natively!)
            val flacAudio = dash?.optJSONObject("flac")?.optJSONObject("audio")
            val flacUrl = flacAudio?.optString("baseUrl")?.takeIf { it.startsWith("http") }
                ?: flacAudio?.optString("base_url")?.takeIf { it.startsWith("http") }
            if (!flacUrl.isNullOrBlank()) {
                return@runCatching TvResolvedStream(
                    url = flacUrl,
                    headers = mapOf("User-Agent" to UA_DESKTOP, "Referer" to "https://www.bilibili.com/"),
                    source = "bilibili",
                    qualityScore = 7600,
                    qualityLabel = "B站 Hi-Res FLAC",
                )
            }
            val audioArr = dash?.optJSONArray("audio")
            var bestUrl = ""
            var bestBw = -1
            if (audioArr != null) {
                for (i in 0 until audioArr.length()) {
                    val a = audioArr.optJSONObject(i) ?: continue
                    val u = a.optString("baseUrl").ifBlank { a.optString("base_url") }
                    val bw = a.optInt("bandwidth", 0)
                    if (u.startsWith("http") && bw > bestBw) {
                        bestBw = bw
                        bestUrl = u
                    }
                }
            }
            if (bestUrl.isNotBlank()) {
                val kbps = (bestBw / 1000).coerceAtLeast(128)
                TvResolvedStream(
                    url = bestUrl,
                    headers = mapOf("User-Agent" to UA_DESKTOP, "Referer" to "https://www.bilibili.com/"),
                    source = "bilibili",
                    qualityScore = 1020 + kbps * 2,
                    qualityLabel = "B站 DASH AAC · ${kbps}kbps",
                )
            } else null
        }.getOrNull()
    }

    suspend fun fetchLyrics(track: TvTrack): List<TvLyricLine> = withContext(Dispatchers.IO) {
        val songId = if (track.source == "netease" && track.id.all(Char::isDigit)) {
            track.id
        } else {
            val match = searchTracks("${track.title} ${track.artist}").firstOrNull { it.source == "netease" }
            match?.id ?: return@withContext emptyList()
        }
        val json = getJson("https://music.163.com/api/song/lyric?id=$songId&lv=1&tv=1")
            ?: return@withContext emptyList()
        val mainLrc = json.optJSONObject("lrc")?.optString("lyric").orEmpty()
        val transLrc = json.optJSONObject("tlyric")?.optString("lyric").orEmpty()
        parseLrc(mainLrc, transLrc)
    }

    suspend fun createNeteaseQrKey(): String? = withContext(Dispatchers.IO) {
        val json = postWeapi("/weapi/login/qrcode/unikey", JSONObject().put("type", 1))
        json?.optString("unikey")?.takeIf { it.isNotBlank() }
    }

    /**
     * Returns status code:
     * 800 = expired, 801 = waiting scan, 802 = scanned waiting confirm, 803 = logged in!
     */
    suspend fun pollNeteaseQr(key: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        val cookies = mutableListOf<String>()
        val json = postWeapi(
            "/weapi/login/qrcode/client/login",
            JSONObject().put("type", 1).put("key", key),
            captureSetCookies = cookies,
        ) ?: return@withContext -1 to "网络异常"
        val code = json.optInt("code", -1)
        val msg = json.optString("message")
        if (code == 803) {
            val cookieStr = cookies
                .map { it.substringBefore(';').trim() }
                .filter { it.contains('=') }
                .distinct()
                .joinToString("; ")
            if (cookieStr.contains("MUSIC_U=")) {
                TvSessionStore.neteaseCookie = cookieStr
                refreshAccountProfile()
            }
        }
        code to msg
    }

    suspend fun refreshAccountProfile() = withContext(Dispatchers.IO) {
        val json = postWeapi("/weapi/nuser/account/get", JSONObject())
        val profile = json?.optJSONObject("profile") ?: return@withContext
        TvSessionStore.neteaseUid = profile.optLong("userId", 0L)
        TvSessionStore.neteaseNickname = profile.optString("nickname", "网易云用户")
    }

    /**
     * Lazy-loaded paginated multi-source Explore feed for TV (NetEase + Kugou rotating charts/new songs).
     */
    suspend fun fetchExploreBatch(page: Int, seenIds: Set<String> = emptySet()): List<TvTrack> =
        withContext(Dispatchers.IO) {
            val safePage = page.coerceAtLeast(1)
            val chartIds = listOf("3778678", "19723756", "3779629", "2884035")
            val chartId = chartIds[(safePage - 1) % chartIds.size]
            val kugouRanks = intArrayOf(6666, 8888, 31308, 37361)
            val kugouRank = kugouRanks[(safePage - 1) % kugouRanks.size]
            val kugouPage = ((safePage - 1) / kugouRanks.size) + 1

            val (neList, kgList) = coroutineScope {
                val ne = async {
                    withTimeoutOrNull(6_500L) {
                        val all = fetchPlaylistTracks(chartId)
                        val offset = (((safePage - 1) / chartIds.size) * 20)
                        if (all.size > offset) all.drop(offset).take(20) else all.shuffled().take(20)
                    }.orEmpty()
                }
                val kg = async {
                    withTimeoutOrNull(6_500L) {
                        val url = "http://mobilecdnbj.kugou.com/api/v3/rank/song" +
                            "?version=9108&ranktype=1&plat=0&pagesize=20&area_code=1&page=$kugouPage&rankid=$kugouRank&with_res_tag=0"
                        val json = getJson(url, referer = "https://www.kugou.com/")
                        val info = json?.optJSONObject("data")?.optJSONArray("info") ?: return@withTimeoutOrNull emptyList()
                        buildList {
                            for (i in 0 until info.length()) {
                                val o = info.optJSONObject(i) ?: continue
                                val hash = o.optString("hash")
                                if (hash.isBlank()) continue
                                val rawName = o.optString("filename")
                                val parts = rawName.split(" - ", limit = 2)
                                val artist = o.optString("singername").ifBlank {
                                    if (parts.size == 2) parts[0].trim() else "未知歌手"
                                }
                                val title = o.optString("songname").ifBlank {
                                    if (parts.size == 2) parts[1].trim() else rawName
                                }
                                if (title.isBlank()) continue
                                val cover = o.optString("album_sizable_cover")
                                    .replace("{size}", "400")
                                    .let(::fixHttps)
                                add(
                                    TvTrack(
                                        id = "kg_$hash",
                                        title = title,
                                        artist = artist,
                                        album = o.optString("remark"),
                                        coverUrl = cover,
                                        durationMs = o.optLong("duration", 0L) * 1000L,
                                        source = "kugou",
                                        kugouHash = hash,
                                    ),
                                )
                            }
                        }
                    }.orEmpty()
                }
                ne.await() to kg.await()
            }

            val out = ArrayList<TvTrack>(30)
            val seen = HashSet<String>(seenIds)
            val maxLen = maxOf(neList.size, kgList.size)
            for (i in 0 until maxLen) {
                neList.getOrNull(i)?.let { t ->
                    if (seen.add(t.id)) out += t
                }
                kgList.getOrNull(i)?.let { t ->
                    if (seen.add(t.id)) out += t
                }
            }
            if (out.isEmpty()) (neList + kgList).shuffled().take(20) else out
        }

    /**
     * Syncs a favorite (heart/like) toggle to the logged-in NetEase Cloud Music account.
     */
    suspend fun syncNeteaseFavorite(track: TvTrack, like: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!TvSessionStore.isLoggedIn) return@withContext false
        val songId = if (track.source == "netease" && track.id.all(Char::isDigit)) {
            track.id
        } else {
            runCatching {
                val q = URLEncoder.encode("${track.title} ${track.artist}".trim(), "UTF-8")
                val search = getJson("https://music.163.com/api/cloudsearch/pc?s=$q&type=1&limit=1")
                search?.optJSONObject("result")?.optJSONArray("songs")?.optJSONObject(0)?.optLong("id", 0L)
                    ?.takeIf { it > 0L }?.toString()
            }.getOrNull()
        } ?: return@withContext false

        val res = postWeapi(
            "/weapi/radio/like",
            JSONObject()
                .put("alg", "itembased")
                .put("trackId", songId)
                .put("like", like)
                .put("time", 3),
        )
        res?.optInt("code", -1) == 200
    }

    /**
     * Checks latest Nightingale Music release version for TV and returns
     * `(versionName, cloudflareDownloadUrl)`.
     */
    suspend fun checkLatestTvRelease(): Pair<String, String>? = withContext(Dispatchers.IO) {
        val json = getJson(
            "https://api.github.com/repos/nekomi66/Nightingale-Music/releases/latest",
            referer = "https://github.com/",
        ) ?: return@withContext null
        val tag = json.optString("tag_name").trim()
        if (tag.isBlank()) return@withContext null
        val ver = tag.removePrefix("v").removeSuffix("-nightingale")
        ver to "https://music.7319520.xyz/dl/tv"
    }

    private fun parseNeteaseTrack(o: JSONObject): TvTrack? {
        val id = o.optLong("id", 0L)
        if (id <= 0L) return null
        val title = o.optString("name").ifBlank { return null }
        val ar = o.optJSONArray("ar") ?: o.optJSONArray("artists")
        val artists = buildList {
            if (ar != null) {
                for (i in 0 until ar.length()) {
                    ar.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.joinToString(" / ").ifBlank { "未知歌手" }
        val al = o.optJSONObject("al") ?: o.optJSONObject("album")
        val album = al?.optString("name").orEmpty()
        val pic = fixHttps(al?.optString("picUrl").orEmpty())
        val dur = o.optLong("dt", o.optLong("duration", 0L))
        return TvTrack(
            id = id.toString(),
            title = title,
            artist = artists,
            album = album,
            coverUrl = if (pic.isNotBlank()) "$pic?param=400y400" else "",
            durationMs = dur,
            source = "netease",
        )
    }

    private fun fixHttps(url: String): String =
        if (url.startsWith("http://")) "https://${url.removePrefix("http://")}" else url

    private val TIME_TAG = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")

    private fun parseLrc(mainRaw: String, transRaw: String): List<TvLyricLine> {
        val transMap = HashMap<Long, String>()
        transRaw.lineSequence().forEach { line ->
            val matches = TIME_TAG.findAll(line).toList()
            if (matches.isEmpty()) return@forEach
            val text = line.substring(matches.last().range.last + 1).trim()
            if (text.isBlank()) return@forEach
            matches.forEach { m ->
                transMap[parseTimeMs(m)] = text
            }
        }
        val lines = mutableListOf<TvLyricLine>()
        mainRaw.lineSequence().forEach { line ->
            val matches = TIME_TAG.findAll(line).toList()
            if (matches.isEmpty()) return@forEach
            val text = line.substring(matches.last().range.last + 1).trim()
            if (text.isBlank()) return@forEach
            matches.forEach { m ->
                val ms = parseTimeMs(m)
                val trans = transMap[ms]
                    ?: transMap.entries.firstOrNull { kotlin.math.abs(it.key - ms) <= 350L }?.value
                    ?: ""
                lines += TvLyricLine(ms, text, if (trans == text) "" else trans)
            }
        }
        return lines.sortedBy { it.timeMs }
    }

    private fun parseTimeMs(m: MatchResult): Long {
        val min = m.groupValues[1].toLongOrNull() ?: 0L
        val sec = m.groupValues[2].toLongOrNull() ?: 0L
        val fracStr = m.groupValues[3]
        val ms = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return min * 60_000L + sec * 1_000L + ms
    }
}
