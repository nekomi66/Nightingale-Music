package com.music.nightingale.data.neri

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import com.music.nightingale.data.sources.DeviceCodecs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted Bilibili cookie store + automatic anonymous buvid3/buvid4 fingerprint session,
 * ported from NeriPlayer.
 */
object BiliCookieStore {
    private const val PREF_ENC = "nightingale_neri_bili"
    private const val PREF_PLAIN = "nightingale_neri_bili_plain"
    private const val KEY_COOKIE = "cookie"

    private var prefs: SharedPreferences? = null
    private val _cookies = MutableStateFlow<Map<String, String>>(emptyMap())
    val cookies: StateFlow<Map<String, String>> = _cookies.asStateFlow()

    @Volatile
    private var anonCookies: Map<String, String> = emptyMap()

    @Volatile
    private var anonFetchedAtMs: Long = 0L

    val isLoggedIn: Boolean
        get() = !_cookies.value["SESSDATA"].isNullOrBlank()

    fun init(context: Context) {
        val store = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
        prefs = store
        _cookies.value = NeteaseCookieStore.parseCookieHeader(store.getString(KEY_COOKIE, "").orEmpty())
    }

    fun saveCookieString(raw: String) {
        val parsed = NeteaseCookieStore.parseCookieHeader(raw)
        val header = parsed.entries.joinToString("; ") { "${it.key}=${it.value}" }
        _cookies.value = parsed
        prefs?.edit()?.putString(KEY_COOKIE, header)?.apply()
    }

    fun clear() {
        _cookies.value = emptyMap()
        prefs?.edit()?.clear()?.apply()
    }

    fun effectiveCookieHeader(): String {
        val merged = buildMap {
            putAll(anonCookies)
            putAll(_cookies.value)
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun ensureAnonFingerprint() {
        val now = System.currentTimeMillis()
        if (anonCookies.isNotEmpty() && now - anonFetchedAtMs < 3_600_000L) return
        runCatching {
            val req = Request.Builder()
                .url("https://api.bilibili.com/x/frontend/finger/spi")
                .header("User-Agent", BiliClient.USER_AGENT)
                .header("Referer", BiliClient.REFERER)
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val data = JSONObject(resp.body.string()).optJSONObject("data") ?: return@use
                val b3 = data.optString("b_3")
                val b4 = data.optString("b_4")
                if (b3.isNotBlank()) {
                    anonCookies = buildMap {
                        put("buvid3", b3)
                        if (b4.isNotBlank()) put("buvid4", b4)
                    }
                    anonFetchedAtMs = now
                }
            }
        }
    }
}

data class BiliTrack(
    val bvid: String,
    val cid: Long,
    val title: String,
    val artist: String,
    val durationSec: Int,
    val coverUrl: String?,
)

data class BiliAudioStream(
    val url: String,
    val bandwidth: Long,
    val mimeType: String,
    val codec: String,
    val isLossless: Boolean,
    val headers: Map<String, String>,
    val durationSec: Int = 0,
    val isPreview: Boolean = false,
    val sampleRateHz: Int? = null,
    /** Remaining CDN URLs from `backupUrl`, ordered for playback failover. */
    val fallbackUrls: List<String> = emptyList(),
)

data class BiliSubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * Ported from NeriPlayer (GPL-3.0): Bilibili WBI client for music search, charts,
 * DASH FLAC/Dolby/High-bitrate audio stream resolution, HTML5 fallback, and CC subtitles.
 */
object BiliClient {

    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    const val REFERER = "https://www.bilibili.com/"

    val STREAM_HEADERS = mapOf(
        "User-Agent" to USER_AGENT,
        "Referer" to REFERER,
        "Origin" to "https://www.bilibili.com",
    )

    private val MIXIN_KEY_ENC_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
    )

    private val wbiMutex = Mutex()
    @Volatile
    private var cachedMixinKey: String? = null
    @Volatile
    private var cachedMixinAtMs: Long = 0L

    suspend fun searchMusic(query: String, limit: Int = 20): List<BiliTrack> = withContext(Dispatchers.IO) {
        BiliCookieStore.ensureAnonFingerprint()
        currentCoroutineContext().ensureActive()
        val params = mapOf(
            "search_type" to "video",
            "keyword" to query,
            "tids" to "3", // Music zone
            "page" to "1",
            "page_size" to limit.coerceIn(1, 30).toString(),
        )
        val signed = signWbi(params)
        val url = "https://api.bilibili.com/x/web-interface/wbi/search/type".toHttpUrl().newBuilder()
            .apply { signed.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
        val body = getJson(url.toString()) ?: return@withContext emptyList()
        val results = body.optJSONObject("data")?.optJSONArray("result") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until minOf(results.length(), limit)) {
                val item = results.optJSONObject(i) ?: continue
                val bvid = item.optString("bvid").takeIf { it.isNotBlank() } ?: continue
                val rawTitle = item.optString("title")
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&amp;", "&")
                    .replace("&quot;", "\"")
                    .replace("&#39;", "'")
                    .trim()
                if (rawTitle.isBlank()) continue
                val author = item.optString("author").ifBlank { "Bilibili" }
                val pic = normalizeCover(item.optString("pic"))
                val durationSec = parseDuration(item.optString("duration"))
                add(BiliTrack(bvid = bvid, cid = 0L, title = rawTitle, artist = author, durationSec = durationSec, coverUrl = pic))
            }
        }
    }

    /** Fetches Bilibili Music Zone ranking (rid=3) for the Home feed. */
    suspend fun getMusicChart(limit: Int = 20): List<BiliTrack> = withContext(Dispatchers.IO) {
        BiliCookieStore.ensureAnonFingerprint()
        val signed = signWbi(mapOf("rid" to "3", "type" to "all"))
        val url = "https://api.bilibili.com/x/web-interface/ranking/v2".toHttpUrl().newBuilder()
            .apply { signed.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
        val body = getJson(url.toString()) ?: return@withContext emptyList()
        val list = body.optJSONObject("data")?.optJSONArray("list") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until minOf(list.length(), limit)) {
                val item = list.optJSONObject(i) ?: continue
                val bvid = item.optString("bvid").takeIf { it.isNotBlank() } ?: continue
                val title = item.optString("title").trim().ifBlank { continue }
                val owner = item.optJSONObject("owner")?.optString("name").orEmpty().ifBlank { "Bilibili" }
                val cid = item.optLong("cid", 0L)
                val durationSec = item.optInt("duration", 0)
                val cover = normalizeCover(item.optString("pic"))
                add(BiliTrack(bvid = bvid, cid = cid, title = title, artist = owner, durationSec = durationSec, coverUrl = cover))
            }
        }
    }

    suspend fun resolveAudioStream(bvid: String, knownCid: Long = 0L, preferLossless: Boolean = true): BiliAudioStream? =
        withContext(Dispatchers.IO) {
            BiliCookieStore.ensureAnonFingerprint()
            currentCoroutineContext().ensureActive()
            val cid = if (knownCid > 0L) knownCid else fetchFirstCid(bvid) ?: return@withContext null
            currentCoroutineContext().ensureActive()
            val params = mapOf(
                "bvid" to bvid,
                "cid" to cid.toString(),
                "fnval" to "4048", // DASH + Hi-Res FLAC + Dolby
                "fnver" to "0",
                "fourk" to "1",
            )
            val signed = signWbi(params)
            val url = "https://api.bilibili.com/x/player/wbi/playurl".toHttpUrl().newBuilder()
                .apply { signed.forEach { (k, v) -> addQueryParameter(k, v) } }
                .build()
            val root = getJson(url.toString())
            val data = root?.optJSONObject("data")
            val isPreview = data?.optBoolean("is_preview", false) == true || data?.optInt("is_preview", 0) == 1
            if (isPreview) return@withContext null

            val dash = data?.optJSONObject("dash")
            val durationSec = dash?.optInt("duration", 0)?.takeIf { it > 0 }
                ?: (data?.optInt("timelength", 0)?.div(1000) ?: 0)
            val candidates = mutableListOf<BiliAudioStream>()

            if (dash != null) {
                if (preferLossless) {
                    dash.optJSONObject("flac")?.optJSONObject("audio")?.let { flac ->
                        extractBestDashAudio(flac, isLossless = true, durationSec = durationSec)?.let(candidates::add)
                    }
                }
                dash.optJSONObject("dolby")?.optJSONArray("audio")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { extractBestDashAudio(it, isLossless = false, durationSec = durationSec) }
                            ?.let(candidates::add)
                    }
                }
                dash.optJSONArray("audio")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { extractBestDashAudio(it, isLossless = false, durationSec = durationSec) }
                            ?.let(candidates::add)
                    }
                }
            }

            if (candidates.isNotEmpty()) {
                return@withContext candidates.sortedWith(
                    compareByDescending<BiliAudioStream> { if (preferLossless) it.isLossless else false }
                        .thenByDescending { it.bandwidth },
                ).first()
            }

            // HTML5 progressive MP4 fallback when DASH is unavailable
            currentCoroutineContext().ensureActive()
            val fallbackUrl = "https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&qn=64&fnval=1&platform=html5"
            val fbData = getJson(fallbackUrl)?.optJSONObject("data")
            if (fbData?.optBoolean("is_preview", false) == true || fbData?.optInt("is_preview", 0) == 1) {
                return@withContext null
            }
            val fbDurationSec = fbData?.optInt("timelength", 0)?.div(1000) ?: durationSec
            val durlObj = fbData?.optJSONArray("durl")?.optJSONObject(0)
            val fbUrls = buildList {
                durlObj?.optString("url")?.let(::add)
                durlObj?.optJSONArray("backup_url")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).let(::add)
                }
                durlObj?.optJSONArray("backupUrl")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).let(::add)
                }
            }
            val (durl, fbFallbacks) = selectBiliStreamUrls(fbUrls) ?: return@withContext null
            BiliAudioStream(
                url = durl,
                bandwidth = 128_000L,
                mimeType = "audio/mp4",
                codec = "aac",
                isLossless = false,
                headers = STREAM_HEADERS,
                durationSec = fbDurationSec,
                isPreview = false,
                fallbackUrls = fbFallbacks,
            )
        }

    /** Fetches Bilibili CC subtitles for [bvid] so they can render as synced lyrics. */
    suspend fun getCcSubtitles(bvid: String, knownCid: Long = 0L): List<BiliSubtitleCue> =
        withContext(Dispatchers.IO) {
            BiliCookieStore.ensureAnonFingerprint()
            val cid = if (knownCid > 0L) knownCid else fetchFirstCid(bvid) ?: return@withContext emptyList()
            val signed = signWbi(mapOf("bvid" to bvid, "cid" to cid.toString()))
            val url = "https://api.bilibili.com/x/player/wbi/v2".toHttpUrl().newBuilder()
                .apply { signed.forEach { (k, v) -> addQueryParameter(k, v) } }
                .build()
            val subtitles = getJson(url.toString())
                ?.optJSONObject("data")
                ?.optJSONObject("subtitle")
                ?.optJSONArray("subtitles")
                ?: return@withContext emptyList()
            val firstSubUrl = (0 until subtitles.length())
                .mapNotNull { subtitles.optJSONObject(it)?.optString("subtitle_url")?.takeIf { u -> u.isNotBlank() } }
                .firstOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
                ?: return@withContext emptyList()
            val subJson = getJson(firstSubUrl) ?: return@withContext emptyList()
            val body = subJson.optJSONArray("body") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until body.length()) {
                    val cue = body.optJSONObject(i) ?: continue
                    val fromMs = (cue.optDouble("from", 0.0) * 1000.0).toLong()
                    val toMs = (cue.optDouble("to", 0.0) * 1000.0).toLong()
                    val text = cue.optString("content").trim()
                    if (text.isNotBlank()) add(BiliSubtitleCue(fromMs, maxOf(fromMs + 500L, toMs), text))
                }
            }
        }

    private fun extractBestDashAudio(obj: JSONObject, isLossless: Boolean, durationSec: Int = 0): BiliAudioStream? {
        val bw = obj.optLong("bandwidth", 0L)
        val rawCodec = obj.optString("codecs", "aac").lowercase(Locale.ROOT)
        val normalizedCodec = when {
            isLossless -> "flac"
            rawCodec.contains("ec-3") || rawCodec.contains("eac3") -> "eac3"
            rawCodec.contains("mp4a") -> "aac"
            else -> rawCodec.ifBlank { "aac" }
        }
        val mimeType = obj.optString("mimeType", obj.optString("mime_type", "audio/mp4"))
        // Dolby/E-AC-3 is licensed and its decoder ships with the vendor image,
        // not with Android. Offering it on a phone that cannot decode it ends
        // in a silently skipped track; skip it at the catalogue instead.
        if (!isAudioCodecPlayable(normalizedCodec, mimeType, ::platformSupportsAudioMime)) return null
        val urls = buildList {
            obj.optString("baseUrl").takeIf { it.startsWith("http") }?.let(::add)
            obj.optString("base_url").takeIf { it.startsWith("http") }?.let(::add)
            obj.optJSONArray("backupUrl")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.startsWith("http") }?.let(::add)
            }
            obj.optJSONArray("backup_url")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.startsWith("http") }?.let(::add)
            }
        }
        val (bestUrl, fallbackUrls) = selectBiliStreamUrls(urls) ?: return null
        val sr = when {
            isLossless && bw >= 1_500_000L -> 96_000
            isLossless -> 48_000
            else -> null
        }
        return BiliAudioStream(
            url = bestUrl,
            bandwidth = bw,
            mimeType = mimeType,
            codec = normalizedCodec,
            isLossless = isLossless,
            headers = STREAM_HEADERS,
            durationSec = durationSec,
            isPreview = false,
            sampleRateHz = sr,
            fallbackUrls = fallbackUrls,
        )
    }

    /**
     * Whether the platform can decode this audio rendition.
     *
     * Only Dolby/E-AC-3 is gated: its decoder is licensed and present only on
     * some vendor images, while AAC and FLAC ship with the platform. [supportsMime]
     * is injected so pure JVM tests can stand in for the device's codec list
     * without touching Android's MediaCodec APIs.
     */
    internal fun isAudioCodecPlayable(
        codec: String,
        mimeType: String,
        supportsMime: (String) -> Boolean,
    ): Boolean {
        val normalizedCodec = codec.lowercase(Locale.ROOT)
        val normalizedMime = mimeType.lowercase(Locale.ROOT)
        val dolby = normalizedCodec in DOLBY_CODECS ||
            normalizedMime.contains("eac3") ||
            normalizedMime.contains("ec-3") ||
            normalizedMime.contains("eac-3")
        if (!dolby) return true
        return DOLBY_MIMES.any(supportsMime)
    }

    private fun platformSupportsAudioMime(mime: String): Boolean = when (mime.lowercase(Locale.ROOT)) {
        "audio/eac3", "audio/eac3-joc" -> DeviceCodecs.playsDolbyAtmos
        else -> true
    }

    /**
     * Orders every URL for one rendition and splits the primary from the
     * backups. Bilibili's `backupUrl` array is the whole point: keeping only
     * the first entry throws away every other CDN the API offered.
     */
    internal fun selectBiliStreamUrls(urls: List<String>): Pair<String, List<String>>? {
        val ordered = prioritizeBiliUrls(urls.filter { it.startsWith("http") })
        val primary = ordered.firstOrNull() ?: return null
        return primary to ordered.drop(1)
    }

    private val DOLBY_MIMES = listOf("audio/eac3", "audio/eac3-joc")
    private val DOLBY_CODECS = setOf("eac3", "ec-3", "eac-3", "eac3-joc")

    /** Prefers fast upos-*.bilivideo.com/cn CDN nodes as in NeriPlayer's BiliStreamUrls. */
    private fun prioritizeBiliUrls(urls: List<String>): List<String> =
        urls.distinct().sortedBy { url ->
            val host = url.substringAfter("://").substringBefore('/').lowercase(Locale.ROOT)
            when {
                host.startsWith("upos-") && host.contains("bilivideo") -> 0
                host.contains("bilivideo") -> 1
                else -> 2
            }
        }

    private fun fetchFirstCid(bvid: String): Long? {
        val data = getJson("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
            ?.optJSONObject("data") ?: return null
        val cid = data.optLong("cid", 0L)
        if (cid > 0L) return cid
        return data.optJSONArray("pages")?.optJSONObject(0)?.optLong("cid", 0L)?.takeIf { it > 0L }
    }

    private suspend fun signWbi(params: Map<String, String>): Map<String, String> {
        val mixinKey = ensureMixinKey() ?: return params
        val sorted = sortedMapOf<String, String>()
        params.forEach { (k, v) -> sorted[k] = v.filterNot { it in "!'()*" } }
        sorted["wts"] = (System.currentTimeMillis() / 1000L).toString()
        val query = sorted.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8").replace("+", "%20")}=${URLEncoder.encode(v, "UTF-8").replace("+", "%20")}"
        }
        val wRid = md5Hex(query + mixinKey)
        return sorted + ("w_rid" to wRid)
    }

    private suspend fun ensureMixinKey(): String? = wbiMutex.withLock {
        val now = System.currentTimeMillis()
        cachedMixinKey?.takeIf { now - cachedMixinAtMs < 600_000L }?.let { return it }
        val nav = getJson("https://api.bilibili.com/x/web-interface/nav")
        val wbiImg = nav?.optJSONObject("data")?.optJSONObject("wbi_img")
        val imgUrl = wbiImg?.optString("img_url").orEmpty()
        val subUrl = wbiImg?.optString("sub_url").orEmpty()
        val imgKey = imgUrl.substringAfterLast('/').substringBefore('.')
        val subKey = subUrl.substringAfterLast('/').substringBefore('.')
        val raw = imgKey + subKey
        if (raw.length >= 64) {
            val mixed = MIXIN_KEY_ENC_TAB.take(32).map { raw[it] }.joinToString("")
            cachedMixinKey = mixed
            cachedMixinAtMs = now
            return mixed
        }
        // Fallback: GenWebTicket HMAC-SHA256
        val ts = (now / 1000L).toString()
        val hexSign = hmacSha256Hex("XgwSnGZ1p", "ts$ts")
        val ticketUrl = "https://api.bilibili.com/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket" +
            "?key_id=ec02&hexsign=$hexSign&context[ts]=$ts"
        val ticketReq = Request.Builder()
            .url(ticketUrl)
            .header("User-Agent", USER_AGENT)
            .post(okhttp3.FormBody.Builder().build())
            .build()
        val ticketJson = runCatching {
            Http.apiClient.newCall(ticketReq).execute().use { if (it.isSuccessful) JSONObject(it.body.string()) else null }
        }.getOrNull()
        val nav2 = ticketJson?.optJSONObject("data")?.optJSONObject("nav")
        val raw2 = nav2?.optString("img").orEmpty().substringAfterLast('/').substringBefore('.') +
            nav2?.optString("sub").orEmpty().substringAfterLast('/').substringBefore('.')
        if (raw2.length >= 64) {
            val mixed = MIXIN_KEY_ENC_TAB.take(32).map { raw2[it] }.joinToString("")
            cachedMixinKey = mixed
            cachedMixinAtMs = now
            return mixed
        }
        null
    }

    /**
     * 拿一段 cookie 问一次 nav：isLogin 且报得出昵称，才算真的登上了。
     * WebView 的 cookie 罐是共用的，上一次留下的过期 SESSDATA 也会在里面。
     */
    suspend fun verifyCookie(cookieHeader: String): String? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.bilibili.com/x/web-interface/nav")
            .header("User-Agent", USER_AGENT)
            .header("Referer", REFERER)
            .header("Cookie", cookieHeader)
            .build()
        val body = runCatching { Http.apiClient.newCall(req).execute().use { it.body.string() } }.getOrNull()
            ?: return@withContext null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
        val data = root.optJSONObject("data") ?: return@withContext null
        if (root.optInt("code", -1) != 0 || !data.optBoolean("isLogin")) return@withContext null
        data.optString("uname").takeIf { it.isNotBlank() } ?: "Bilibili 用户"
    }

    /** Creates an official Bilibili web QR login session. Returns Pair(qrcodeKey, qrUrl). */
    suspend fun createQrLoginKey(): Pair<String, String>? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://passport.bilibili.com/x/passport-login/web/qrcode/generate")
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://passport.bilibili.com/")
            .build()
        val body = runCatching { Http.apiClient.newCall(req).execute().use { it.body.string() } }.getOrNull()
            ?: return@withContext null
        val data = runCatching { JSONObject(body).optJSONObject("data") }.getOrNull() ?: return@withContext null
        val key = data.optString("qrcode_key").takeIf { it.isNotBlank() } ?: return@withContext null
        val url = data.optString("url").takeIf { it.isNotBlank() } ?: return@withContext null
        key to url
    }

    /**
     * Polls Bilibili QR login status:
     * returns Pair(code, nickname): 0=success, 86101=waiting, 86090=scanned, 86038=expired.
     */
    suspend fun pollQrLogin(qrcodeKey: String): Pair<Int, String?> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=$qrcodeKey")
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://passport.bilibili.com/")
            .build()
        val (body, setCookies) = runCatching {
            Http.apiClient.newCall(req).execute().use { resp ->
                resp.body.string() to resp.headers("Set-Cookie")
            }
        }.getOrNull() ?: return@withContext -1 to null
        val data = runCatching { JSONObject(body).optJSONObject("data") }.getOrNull() ?: return@withContext -1 to null
        val code = data.optInt("code", -1)
        if (code == 0) {
            val cookiePairs = LinkedHashMap<String, String>()
            setCookies.forEach { raw ->
                val pair = raw.substringBefore(';').trim()
                val idx = pair.indexOf('=')
                if (idx > 0) cookiePairs[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
            }
            // Fallback: extract params from callback URL if Set-Cookie omitted any
            val cbUrl = data.optString("url")
            if (cbUrl.contains("?")) {
                cbUrl.substringAfter('?').split('&').forEach { p ->
                    val idx = p.indexOf('=')
                    if (idx > 0) {
                        val k = p.substring(0, idx)
                        val v = java.net.URLDecoder.decode(p.substring(idx + 1), "UTF-8")
                        if (k in setOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5")) {
                            cookiePairs.putIfAbsent(k, v)
                        }
                    }
                }
            }
            val merged = cookiePairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
            if (merged.contains("SESSDATA=")) {
                BiliCookieStore.saveCookieString(merged)
                val nick = verifyCookie(merged) ?: "Bilibili 用户"
                return@withContext 0 to nick
            }
        }
        code to null
    }

    data class BiliFavFolder(
        val id: Long,
        val title: String,
        val mediaCount: Int,
        val coverUrl: String? = null,
    )

    /** Fetches the logged-in Bilibili user's created favorite folders (收藏夹). */
    suspend fun getUserFavFolders(): List<BiliFavFolder> = withContext(Dispatchers.IO) {
        if (!BiliCookieStore.isLoggedIn) return@withContext emptyList()
        val nav = getJson("https://api.bilibili.com/x/web-interface/nav") ?: return@withContext emptyList()
        val mid = nav.optJSONObject("data")?.optLong("mid", 0L) ?: 0L
        if (mid <= 0L) return@withContext emptyList()
        val res = getJson("https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=$mid")
            ?: return@withContext emptyList()
        val list = res.optJSONObject("data")?.optJSONArray("list") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until list.length()) {
                val obj = list.optJSONObject(i) ?: continue
                val id = obj.optLong("id", 0L)
                val title = obj.optString("title").trim()
                if (id <= 0L || title.isBlank()) continue
                add(
                    BiliFavFolder(
                        id = id,
                        title = title,
                        mediaCount = obj.optInt("media_count", 0),
                        coverUrl = normalizeCover(obj.optString("cover")),
                    ),
                )
            }
        }
    }

    /** Fetches tracks inside a Bilibili favorite folder (`media_id`) across pages. */
    suspend fun getFavFolderTracks(mediaId: Long, limit: Int = 1000): List<BiliTrack> =
        withContext(Dispatchers.IO) {
            if (mediaId <= 0L) return@withContext emptyList()
            val targetLimit = limit.coerceAtLeast(1)
            val maxPages = ((targetLimit + 19) / 20).coerceIn(1, 50)
            val collected = ArrayList<BiliTrack>()
            val seen = HashSet<String>()

            for (pn in 1..maxPages) {
                if (collected.size >= targetLimit) break
                val res = getJson("https://api.bilibili.com/x/v3/fav/resource/list?media_id=$mediaId&pn=$pn&ps=20")
                    ?: break
                val data = res.optJSONObject("data") ?: break
                val medias = data.optJSONArray("medias") ?: break
                if (medias.length() == 0) break
                var added = 0
                for (i in 0 until medias.length()) {
                    val obj = medias.optJSONObject(i) ?: continue
                    val bvid = obj.optString("bvid").trim()
                    val title = obj.optString("title").trim()
                    if (bvid.isBlank() || title.isBlank() || title == "已失效视频") continue
                    if (!seen.add(bvid)) continue
                    val author = obj.optJSONObject("upper")?.optString("name")?.ifBlank { "Bilibili UP" } ?: "Bilibili UP"
                    val cover = normalizeCover(obj.optString("cover"))
                    val dur = obj.optInt("duration", 0)
                    collected += BiliTrack(
                        bvid = bvid,
                        cid = 0L,
                        title = title,
                        artist = author,
                        durationSec = dur,
                        coverUrl = cover,
                    )
                    added++
                    if (collected.size >= targetLimit) break
                }
                if (added == 0 || !data.optBoolean("has_more", false)) break
            }
            collected
        }

    private fun getJson(url: String): JSONObject? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", REFERER)
            .apply {
                val cookie = BiliCookieStore.effectiveCookieHeader()
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
            .build()
        Http.apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            JSONObject(resp.body.string())
        }
    }.getOrNull()

    private fun normalizeCover(raw: String): String? = when {
        raw.isBlank() -> null
        raw.startsWith("//") -> "https:$raw"
        raw.startsWith("http://") -> raw.replaceFirst("http://", "https://")
        else -> raw
    }

    private fun parseDuration(text: String): Int {
        val parts = text.split(':').mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    private fun md5Hex(data: String): String =
        MessageDigest.getInstance("MD5").digest(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun hmacSha256Hex(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
