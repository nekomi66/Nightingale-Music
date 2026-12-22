package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted credential store for Kugou Music Concept Edition (酷狗音乐概念版 / appid=3116).
 */
object KugouConceptStore {
    private const val PREF_ENC = "nightingale_kugou_concept"
    private const val PREF_PLAIN = "nightingale_kugou_concept_plain"

    private const val KEY_TOKEN = "token"
    private const val KEY_USERID = "userid"
    private const val KEY_DFID = "dfid"
    private const val KEY_MID = "mid"
    private const val KEY_NICKNAME = "nickname"
    private const val KEY_VIP_TYPE = "vip_type"
    private const val KEY_VIP_TOKEN = "vip_token"
    private const val KEY_AUTO_CHECKIN = "auto_checkin"
    private const val KEY_LAST_DAY = "last_checkin_day"
    private const val KEY_LAST_MSG = "last_checkin_msg"
    private const val KEY_LAST_TOKEN_REFRESH = "last_token_refresh"

    private var prefs: SharedPreferences? = null

    data class Credentials(
        val token: String = "",
        val userid: String = "",
        val dfid: String = "-",
        val mid: String = "",
        val nickname: String = "",
        val vipType: Int = 0,
        val vipToken: String = "",
        val autoCheckInEnabled: Boolean = true,
        val lastCheckInDay: String = "",
        val lastCheckInMessage: String = "",
        val lastTokenRefresh: Long = 0L,
    ) {
        val isLoggedIn: Boolean get() = token.isNotBlank() && userid.isNotBlank() && userid != "0"
    }

    private val _state = MutableStateFlow(Credentials())
    val state: StateFlow<Credentials> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
        prefs = store
        var mid = store.getString(KEY_MID, "").orEmpty()
        if (mid.isBlank()) {
            mid = md5Hex(UUID.randomUUID().toString())
            store.edit().putString(KEY_MID, mid).apply()
        }
        val dfid = store.getString(KEY_DFID, "-").orEmpty().ifBlank { "-" }
        _state.value = Credentials(
            token = store.getString(KEY_TOKEN, "").orEmpty(),
            userid = store.getString(KEY_USERID, "").orEmpty(),
            dfid = dfid,
            mid = mid,
            nickname = store.getString(KEY_NICKNAME, "").orEmpty(),
            vipType = store.getInt(KEY_VIP_TYPE, 0),
            vipToken = store.getString(KEY_VIP_TOKEN, "").orEmpty(),
            autoCheckInEnabled = store.getBoolean(KEY_AUTO_CHECKIN, true),
            lastCheckInDay = store.getString(KEY_LAST_DAY, "").orEmpty(),
            lastCheckInMessage = store.getString(KEY_LAST_MSG, "").orEmpty(),
            lastTokenRefresh = store.getLong(KEY_LAST_TOKEN_REFRESH, 0L),
        )
    }

    fun saveLogin(
        token: String,
        userid: String,
        dfid: String = _state.value.dfid,
        nickname: String = "",
        vipType: Int = 0,
        vipToken: String = "",
    ) {
        val cleanToken = token.trim()
        val cleanUid = userid.trim()
        val cleanDfid = dfid.trim().ifBlank { "-" }
        val old = _state.value
        val sameAccount = old.isLoggedIn && old.userid == cleanUid
        val tokenChanged = old.token != cleanToken
        val next = old.copy(
            token = cleanToken,
            userid = cleanUid,
            dfid = cleanDfid,
            nickname = nickname.trim().ifBlank { if (sameAccount) old.nickname else "" },
            vipType = if (sameAccount && vipType == 0) old.vipType else vipType,
            vipToken = vipToken.trim().ifBlank { if (sameAccount) old.vipToken else "" },
            lastCheckInDay = if (sameAccount) old.lastCheckInDay else "",
            lastCheckInMessage = if (sameAccount) old.lastCheckInMessage else "",
            lastTokenRefresh = if (!sameAccount || tokenChanged) {
                System.currentTimeMillis()
            } else {
                old.lastTokenRefresh
            },
        )
        _state.value = next
        prefs?.edit()
            ?.putString(KEY_TOKEN, next.token)
            ?.putString(KEY_USERID, next.userid)
            ?.putString(KEY_DFID, next.dfid)
            ?.putString(KEY_NICKNAME, next.nickname)
            ?.putInt(KEY_VIP_TYPE, next.vipType)
            ?.putString(KEY_VIP_TOKEN, next.vipToken)
            ?.putString(KEY_LAST_DAY, next.lastCheckInDay)
            ?.putString(KEY_LAST_MSG, next.lastCheckInMessage)
            ?.putLong(KEY_LAST_TOKEN_REFRESH, next.lastTokenRefresh)
            ?.apply()
    }

    /** Stores the token returned by Kugou's `/v4/login_by_token` refresh. */
    fun applyTokenRefresh(
        token: String,
        userid: String,
        vipType: Int = 0,
        vipToken: String = "",
    ) {
        val cleanToken = token.trim()
        val cleanUid = userid.trim().ifBlank { _state.value.userid }
        if (cleanToken.isBlank() || cleanUid.isBlank() || cleanUid == "0") return
        val old = _state.value
        val next = old.copy(
            token = cleanToken,
            userid = cleanUid,
            vipType = if (vipType > 0) vipType else old.vipType,
            vipToken = vipToken.trim().ifBlank { old.vipToken },
            lastTokenRefresh = System.currentTimeMillis(),
        )
        _state.value = next
        prefs?.edit()
            ?.putString(KEY_TOKEN, next.token)
            ?.putString(KEY_USERID, next.userid)
            ?.putInt(KEY_VIP_TYPE, next.vipType)
            ?.putString(KEY_VIP_TOKEN, next.vipToken)
            ?.putLong(KEY_LAST_TOKEN_REFRESH, next.lastTokenRefresh)
            ?.apply()
    }

    /**
     * Accepts raw cookie strings (including compound `KuGoo=KugooID=...&t=...&NickName=...`),
     * `token=...; userid=...`, `t=...; KugooID=...`, or `userid:token`.
     */
    fun saveFromCookieOrPair(raw: String): Boolean {
        fun decode(value: String): String = runCatching {
            // URLDecoder turns '+' into a space; Kugou tokens can contain '+'.
            java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(value)

        val trimmed = raw.trim()
        if (trimmed.contains("=")) {
            val independent = LinkedHashMap<String, String>()
            val composite = LinkedHashMap<String, String>()
            trimmed.split(';').forEach { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) return@forEach
                val key = part.substring(0, idx).trim().lowercase(Locale.ROOT)
                val value = decode(part.substring(idx + 1).trim())
                if (key.isEmpty() || value.isEmpty()) return@forEach
                if (key == "kugoo" || (value.contains('&') && value.contains('='))) {
                    // Compound KuGoo=KugooID=...&t=...&NickName=... is the
                    // freshest credential set; independent domain cookies can
                    // be stale leftovers from a previous account.
                    value.split('&').forEach { sub ->
                        val si = sub.indexOf('=')
                        if (si > 0) {
                            val sk = sub.substring(0, si).trim().lowercase(Locale.ROOT)
                            val sv = decode(sub.substring(si + 1).trim())
                            if (sk.isNotEmpty() && sv.isNotEmpty()) composite[sk] = sv
                        }
                    }
                } else {
                    independent[key] = value
                }
            }
            val map = LinkedHashMap<String, String>().apply {
                putAll(independent)
                putAll(composite)
            }
            // Composite alias names must win over any independent-domain
            // leftovers even when the field names differ (token vs t,
            // userid vs KugooID). Otherwise a new token can be paired with an
            // old userid from another cookie.
            val tok = listOf(composite["token"], composite["t"], independent["token"], independent["t"])
                .firstOrNull { !it.isNullOrBlank() } ?: ""
            val uid = listOf(
                composite["userid"],
                composite["kugooid"],
                composite["kugouid"],
                independent["userid"],
                independent["kugooid"],
                independent["kugouid"],
            ).firstOrNull { !it.isNullOrBlank() && it != "0" } ?: ""
            val dfid = map["dfid"]?.takeIf { it.isNotBlank() && it != "-" }
                ?: map["kg_dfid"]?.takeIf { it.isNotBlank() && it != "-" }
                ?: _state.value.dfid
            val vt = map["vip_token"] ?: ""
            val vtInt = map["vip_type"]?.toIntOrNull() ?: 0
            val nick = map["nickname"]?.takeIf { it.isNotBlank() }
                ?: map["ku_nick"]?.takeIf { it.isNotBlank() }
                ?: map["nick"]?.takeIf { it.isNotBlank() }
                ?: ""
            if (tok.isNotBlank() && uid.isNotBlank()) {
                saveLogin(token = tok, userid = uid, dfid = dfid, nickname = nick, vipToken = vt, vipType = vtInt)
                return true
            }
            return false
        } else if (trimmed.contains(":")) {
            val parts = trimmed.split(":", limit = 2)
            val uid = parts[0].trim()
            val tok = parts[1].trim()
            if (uid.isNotBlank() && uid != "0" && tok.isNotBlank()) {
                saveLogin(token = tok, userid = uid)
                return true
            }
        }
        return false
    }

    fun setAutoCheckInEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(autoCheckInEnabled = enabled)
        prefs?.edit()?.putBoolean(KEY_AUTO_CHECKIN, enabled)?.apply()
    }

    fun recordCheckIn(day: String, message: String, vipType: Int = _state.value.vipType) {
        _state.value = _state.value.copy(
            lastCheckInDay = day,
            lastCheckInMessage = message,
            vipType = vipType,
        )
        prefs?.edit()
            ?.putString(KEY_LAST_DAY, day)
            ?.putString(KEY_LAST_MSG, message)
            ?.putInt(KEY_VIP_TYPE, vipType)
            ?.apply()
    }

    /** Records a failed attempt without marking today as successfully claimed. */
    fun recordFailure(message: String) {
        _state.value = _state.value.copy(lastCheckInMessage = message)
        prefs?.edit()?.putString(KEY_LAST_MSG, message)?.apply()
    }

    fun clear() {
        val current = _state.value
        _state.value = Credentials(
            dfid = current.dfid,
            mid = current.mid,
            autoCheckInEnabled = current.autoCheckInEnabled,
        )
        prefs?.edit()
            ?.remove(KEY_TOKEN)
            ?.remove(KEY_USERID)
            ?.remove(KEY_NICKNAME)
            ?.remove(KEY_VIP_TYPE)
            ?.remove(KEY_VIP_TOKEN)
            ?.remove(KEY_LAST_DAY)
            ?.remove(KEY_LAST_MSG)
            ?.remove(KEY_LAST_TOKEN_REFRESH)
            ?.apply()
    }

    internal fun md5Hex(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        return md.digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

data class KugouTrack(
    val hash: String,
    val sqHash: String? = null,
    val hqHash: String? = null,
    val albumId: String = "0",
    val albumAudioId: String = "0",
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationSec: Int = 0,
    val coverUrl: String? = null,
)

data class KugouStream(
    val url: String,
    val bitrateKbps: Int,
    val codec: String,
    val isLossless: Boolean,
    val durationSec: Int = 0,
    val fileSizeBytes: Long = 0L,
    val isPreview: Boolean = false,
)

data class KugouCheckInResult(
    val success: Boolean,
    val summary: String,
    val receiveDay: String,
)

data class KugouTokenRefreshResult(
    val success: Boolean,
    val message: String,
)

/**
 * Kugou Music Concept Edition (酷狗音乐概念版 / `appid = 3116`, `clientver = 11440`) Kotlin client.
 *
 * Protocol references:
 * - MakcRe/KuGouMusicApi (concept edition `platform=lite`, Android/Web MD5 signing, `/v2/search/song`,
 *   `/v6/priv_url`, `/v5/url`, `/youth/v1/recharge/receive_vip_listen_song`,
 *   `/youth/v1/listen_song/upgrade_vip_reward`, `/youth/v1/ad/play_report`, `/v1/get_union_vip`).
 * - weixiao888/KuGouLiteVipAutoClaim & iAJue/MoeKoeMusic (Beijing time `receive_day` daily VIP claim).
 * - develop202/kgcheckin (Concept VIP daily sequence: weekly `login_by_token` refresh,
 *   `/youth/v2/report/listen_song`, then up to eight `/youth/v1/ad/play_report` claims
 *   with 30-second spacing; `error_code=30002` means today's quota is exhausted).
 */
object KugouConceptClient {

    private const val LITE_APPID = "3116"
    private const val LITE_CLIENTVER = "11440"
    private const val SRC_APPID = "2919"
    private const val LITE_ANDROID_SALT = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
    private const val WEB_SALT = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
    private const val TRACKER_KEY_SALT = "185672dd44712f60bb1736df5a377e82"
    private const val ANDROID_UA = "Android12-AndroidPhone-11440-201-0-KugouLite-wifi"
    private const val LISTEN_REPORT_UA =
        "Android13-1070-10566-201-0-ReportPlaySongToServerProtocol-wifi"
    private const val LOGIN_USER_BASE = "http://login.user.kugou.com"
    private const val LOGIN_TOKEN_PATH = "/v4/login_by_token"
    private const val LITE_AES_KEY = "c24f74ca2820225badc01946dba4fdf7"
    private const val LITE_AES_IV = "adc01946dba4fdf7"
    private const val LITE_RSA_PUBLIC_KEY =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDECi0Np2UR87scwrvTr72L6oO01rBbbBPriSDFPxr3Z5syug0O24QyQO8bg27+0+4kBzTBTBOZ/WWU0WryL1JSXRTXLgFVxtzIY41Pe7lPOgsfTCn5kZcvKhYKJesKnnJDNr5/abvTGf+rHG3YRwsCHcQ08/q6ifSioBszvb3QiwIDAQAB"
    private const val TOKEN_REFRESH_INTERVAL_MS = 6L * 24 * 60 * 60 * 1000
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val BEIJING_ZONE = ZoneId.of("Asia/Shanghai")
    private val DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val claimMutex = Mutex()

    fun beijingToday(): String = ZonedDateTime.now(BEIJING_ZONE).format(DAY_FMT)

    /** Headers used when playback fetches a Kugou CDN stream. */
    fun streamHeaders(): Map<String, String> = mapOf(
        "User-Agent" to ANDROID_UA,
        "Referer" to "https://www.kugou.com/",
    )

    fun signAndroid(params: Map<String, String>, body: String = ""): String {
        val sorted = params.keys.sorted().joinToString("") { k -> "$k=${params[k].orEmpty()}" }
        return KugouConceptStore.md5Hex("$LITE_ANDROID_SALT$sorted$body$LITE_ANDROID_SALT")
    }

    fun signWeb(params: Map<String, String>, body: String = ""): String {
        val sorted = params.keys.sorted().joinToString("") { k -> "$k=${params[k].orEmpty()}" }
        return KugouConceptStore.md5Hex("$WEB_SALT$sorted$body$WEB_SALT")
    }

    private fun defaultAndroidParams(extra: Map<String, String> = emptyMap()): LinkedHashMap<String, String> {
        val creds = KugouConceptStore.state.value
        val nowSec = (System.currentTimeMillis() / 1000L).toString()
        return linkedMapOf<String, String>().apply {
            put("dfid", creds.dfid.ifBlank { "-" })
            put("mid", creds.mid.ifBlank { KugouConceptStore.md5Hex("nightingale") })
            put("uuid", creds.mid.ifBlank { KugouConceptStore.md5Hex("nightingale") })
            put("appid", LITE_APPID)
            put("clientver", LITE_CLIENTVER)
            put("clienttime", nowSec)
            if (creds.isLoggedIn) {
                put("userid", creds.userid)
                put("token", creds.token)
            }
            putAll(extra)
        }
    }

    private fun executeGateway(
        baseUrl: String = "https://gateway.kugou.com",
        path: String,
        method: String = "GET",
        extraParams: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        formBody: Map<String, String>? = null,
        routerHost: String? = null,
        userAgent: String? = null,
    ): String? {
        val params = defaultAndroidParams(extraParams)
        val signPayload = jsonBody ?: ""
        val signature = signAndroid(params, signPayload)
        val urlBuilder = "$baseUrl$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        urlBuilder.addQueryParameter("signature", signature)

        val creds = KugouConceptStore.state.value
        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", userAgent ?: ANDROID_UA)
            .header("dfid", creds.dfid.ifBlank { "-" })
            .header("mid", creds.mid)
            .header("clienttime", params["clienttime"].orEmpty())
        if (!routerHost.isNullOrBlank()) {
            reqBuilder.header("x-router", routerHost)
        }

        when {
            method.equals("POST", ignoreCase = true) && jsonBody != null -> {
                reqBuilder.post(jsonBody.toRequestBody(JSON_MEDIA))
            }
            method.equals("POST", ignoreCase = true) -> {
                val fb = FormBody.Builder()
                formBody?.forEach { (k, v) -> fb.add(k, v) }
                reqBuilder.post(fb.build())
            }
            else -> reqBuilder.get()
        }

        return runCatching {
            Http.apiClient.newCall(reqBuilder.build()).execute().use { resp ->
                // Kugou may carry 130012/30002 in a non-2xx JSON body. Preserve
                // the body so the caller can still classify it.
                resp.body.string().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun normalizeCoverUrl(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isBlank()) return null
        return clean
            .replace("{size}", "480")
            .replaceFirst("http://imge.kugou.com", "https://imgessl.kugou.com")
            .replaceFirst("https://imge.kugou.com", "https://imgessl.kugou.com")
            .replaceFirst("http://", "https://")
    }

    /** Searches Kugou Concept Edition songs (`/v3/search/song`, fallback `/v2/search/song`). */
    suspend fun searchSongs(keyword: String, limit: Int = 20): List<KugouTrack> = withContext(Dispatchers.IO) {
        ensureFreshLoginToken()
        val q = keyword.trim()
        if (q.isBlank()) return@withContext emptyList()

        // Primary: Concept Edition v3 signed gateway search (returns full Image + trans_param.union_cover)
        val gatewayBody = executeGateway(
            path = "/v3/search/song",
            method = "GET",
            extraParams = mapOf(
                "keyword" to q,
                "page" to "1",
                "pagesize" to limit.coerceIn(1, 30).toString(),
                "platform" to "AndroidFilter",
                "iscorrection" to "1",
                "privilegefilter" to "0",
                "area_code" to "1",
                "dopicfull" to "1",
            ),
            routerHost = "complexsearch.kugou.com",
        )
        val parsed = gatewayBody?.let(::parseSearchLists).orEmpty()
        if (parsed.isNotEmpty()) return@withContext parsed

        // Fallback: v2 signed gateway search
        currentCoroutineContext().ensureActive()
        val v2Body = executeGateway(
            path = "/v2/search/song",
            method = "GET",
            extraParams = mapOf(
                "keyword" to q,
                "page" to "1",
                "pagesize" to limit.coerceIn(1, 30).toString(),
                "platform" to "AndroidFilter",
                "iscorrection" to "1",
                "privilegefilter" to "0",
                "area_code" to "1",
            ),
            routerHost = "complexsearch.kugou.com",
        )
        v2Body?.let(::parseSearchLists).orEmpty()
    }

    private fun parseSearchLists(body: String): List<KugouTrack> {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val lists = root.optJSONObject("data")?.optJSONArray("lists") ?: return emptyList()
        return buildList {
            for (i in 0 until lists.length()) {
                val obj = lists.optJSONObject(i) ?: continue
                val hash = obj.optString("FileHash").ifBlank { obj.optString("Hash") }.trim()
                if (hash.isBlank()) continue
                val sqHash = obj.optString("SQFileHash")
                    .ifBlank { obj.optJSONObject("SQ")?.optString("Hash").orEmpty() }
                    .takeIf { it.isNotBlank() }
                val hqHash = obj.optString("HQFileHash")
                    .ifBlank { obj.optJSONObject("HQ")?.optString("Hash").orEmpty() }
                    .takeIf { it.isNotBlank() }
                val baseTitle = obj.optString("SongName").ifBlank { obj.optString("OriSongName") }
                val suffix = obj.optString("Suffix")
                val title = (if (suffix.isNotBlank() && !baseTitle.contains(suffix)) {
                    baseTitle + suffix
                } else {
                    baseTitle
                })
                    .replace(Regex("<[^>]+>"), "").trim()
                if (title.isBlank()) continue
                val artist = obj.optString("SingerName").replace(Regex("<[^>]+>"), "")
                    .replace("、", " / ").trim().ifBlank { "未知歌手" }
                val album = obj.optString("AlbumName").takeIf { it.isNotBlank() }
                val rawCover = obj.optString("Image").takeIf { it.isNotBlank() }
                    ?: obj.optJSONObject("trans_param")?.optString("union_cover")?.takeIf { it.isNotBlank() }
                    ?: obj.optString("AlbumImage").takeIf { it.isNotBlank() }
                val cover = normalizeCoverUrl(rawCover)
                add(
                    KugouTrack(
                        hash = hash,
                        sqHash = sqHash,
                        hqHash = hqHash,
                        albumId = obj.optString("AlbumID", "0"),
                        albumAudioId = obj.optString("MixSongID", obj.optString("Scid", "0")),
                        title = title,
                        artist = artist,
                        album = album,
                        durationSec = obj.optInt("Duration", 0),
                        coverUrl = cover,
                    ),
                )
            }
        }
    }

    private fun parseMobileV3Search(body: String): List<KugouTrack> {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val info = root.optJSONObject("data")?.optJSONArray("info") ?: return emptyList()
        return buildList {
            for (i in 0 until info.length()) {
                val obj = info.optJSONObject(i) ?: continue
                val hash = obj.optString("hash").trim()
                if (hash.isBlank()) continue
                val title = obj.optString("songname").ifBlank { obj.optString("filename") }.trim()
                if (title.isBlank()) continue
                val artist = obj.optString("singername").replace("、", " / ").trim().ifBlank { "未知歌手" }
                add(
                    KugouTrack(
                        hash = hash,
                        sqHash = obj.optString("sqhash").takeIf { it.isNotBlank() },
                        hqHash = obj.optString("320hash").takeIf { it.isNotBlank() },
                        albumId = obj.optString("album_id", "0"),
                        albumAudioId = obj.optString("album_audio_id", "0"),
                        title = title,
                        artist = artist,
                        album = obj.optString("album_name").takeIf { it.isNotBlank() },
                        durationSec = obj.optInt("duration", 0),
                        coverUrl = null,
                    ),
                )
            }
        }
    }

    /** Resolves Kugou Concept Edition full-length audio stream URL (`/v6/priv_url` + `/v5/url` fallback). */
    suspend fun resolveStreamUrl(
        hash: String,
        albumId: String = "0",
        albumAudioId: String = "0",
        preferLossless: Boolean = true,
        sqHash: String? = null,
        hqHash: String? = null,
        expectedDurationSec: Int = 0,
    ): KugouStream? = withContext(Dispatchers.IO) {
        ensureFreshLoginToken()
        val creds = KugouConceptStore.state.value
        val cleanHash = hash.lowercase(Locale.ROOT)
        val cleanSq = sqHash?.trim()?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
        val cleanHq = hqHash?.trim()?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
        val uid = creds.userid.ifBlank { "0" }
        val effectiveVip = if (creds.isLoggedIn) maxOf(creds.vipType, 6) else creds.vipType

        fun trackerKey(targetHash: String): String =
            KugouConceptStore.md5Hex("$targetHash$TRACKER_KEY_SALT$LITE_APPID${creds.mid}$uid")

        val primaryHash = when {
            preferLossless && cleanSq != null -> cleanSq
            cleanHq != null -> cleanHq
            else -> cleanHash
        }

        // 1. Primary: /v6/priv_url (Concept Edition multi-quality resolver)
        val hashesToQuery = buildList {
            add(primaryHash)
            if (cleanHash != primaryHash) add(cleanHash)
        }
        var bestStream: KugouStream? = null
        for (queryHash in hashesToQuery) {
            currentCoroutineContext().ensureActive()
            val payload = JSONObject().apply {
                put("area_code", "1")
                put("behavior", "play")
                put("qualities", org.json.JSONArray(if (preferLossless) listOf("flac", "320", "128") else listOf("320", "128")))
                put(
                    "resource",
                    JSONObject().apply {
                        // v6/priv_url unmarshals album_audio_id as a JSON
                        // string. A number makes the whole request fail with
                        // error_code 20010 before any stream is resolved.
                        put("album_audio_id", (albumAudioId.toLongOrNull() ?: 0L).toString())
                        put("collect_list_id", "3")
                        put("collect_time", System.currentTimeMillis())
                        put("hash", queryHash)
                        put("id", 0)
                        put("page_id", 1)
                        put("type", "audio")
                    },
                )
                put("token", creds.token)
                put(
                    "tracker_param",
                    JSONObject().apply {
                        put("all_m", 1)
                        put("auth", "")
                        put("is_free_part", 0)
                        put("key", trackerKey(queryHash))
                        put("module_id", 0)
                        put("need_climax", 0)
                        put("need_xcdn", 1)
                        put("open_time", "")
                        put("pid", "411")
                        put("pidversion", "3001")
                        put("priv_vip_type", "6")
                        put("viptoken", creds.vipToken)
                    },
                )
                put("userid", uid)
                put("vip", effectiveVip)
            }.toString()

            val privResp = executeGateway(
                path = "/v6/priv_url",
                method = "POST",
                jsonBody = payload,
                routerHost = "tracker.kugou.com",
            )
            val candidate = privResp?.let { extractStreamFromPrivUrl(it, expectedDurationSec) }
            if (candidate != null && !candidate.isPreview) {
                if (bestStream == null || candidate.isBetterThan(bestStream)) {
                    bestStream = candidate
                }
                if (bestStream.isLossless || !preferLossless) return@withContext bestStream
            }
        }
        if (bestStream != null) return@withContext bestStream

        // 2. Fallback: /v5/url (Concept Edition trackercdn) — strictly full-length (IsFreePart = 0!)
        val v5Attempts = buildList {
            if (preferLossless) {
                add("flac" to (cleanSq ?: cleanHash))
            }
            add("320" to (cleanHq ?: cleanHash))
            add("128" to cleanHash)
        }.distinct()

        for ((quality, targetHash) in v5Attempts) {
            currentCoroutineContext().ensureActive()
            val v5Resp = executeGateway(
                path = "/v5/url",
                method = "GET",
                extraParams = mapOf(
                    "album_id" to (albumId.toLongOrNull() ?: 0L).toString(),
                    "area_code" to "1",
                    "hash" to targetHash,
                    "ssa_flag" to "is_fromtrack",
                    "version" to "11430",
                    "page_id" to "967177915",
                    "quality" to quality,
                    "album_audio_id" to (albumAudioId.toLongOrNull() ?: 0L).toString(),
                    "behavior" to "play",
                    "pid" to "411",
                    "cmd" to "26",
                    "pidversion" to "3001",
                    "IsFreePart" to "0",
                    "ppage_id" to "356753938,823673182,967485191",
                    "cdnBackup" to "1",
                    "module" to "",
                    "key" to trackerKey(targetHash),
                ),
                routerHost = "trackercdn.kugou.com",
            )
            val candidate = v5Resp?.let { extractStreamFromV5Url(it, expectedDurationSec) }
            if (candidate != null && !candidate.isPreview) {
                return@withContext candidate
            }
        }
        null
    }

    private fun KugouStream.isBetterThan(other: KugouStream): Boolean {
        if (isLossless != other.isLossless) return isLossless
        return bitrateKbps > other.bitrateKbps
    }

    private fun isKugouTrial(
        isFreePart: Int,
        failProcess: Int,
        durationSec: Int,
        fileSizeBytes: Long,
        bitrateKbps: Int,
        expectedDurationSec: Int,
    ): Boolean {
        if (isFreePart == 1) return true
        if (failProcess == 4 || failProcess == 12) return true
        if (expectedDurationSec >= 75) {
            if (durationSec in 1..48) return true
            if (expectedDurationSec >= 110 && durationSec in 1..65) return true
            if (durationSec > 0 && durationSec < (expectedDurationSec * 55) / 100) return true
            if (fileSizeBytes > 0L) {
                val floorKbps = maxOf(64, (bitrateKbps.coerceAtLeast(128) * 55) / 100)
                val mostSec = fileSizeBytes * 8.0 / (floorKbps * 1000.0)
                if (mostSec < expectedDurationSec - 15.0) return true
            }
        } else if (durationSec in 26..36 && fileSizeBytes in 1L..700_000L) {
            return true
        }
        return false
    }

    private fun extractStreamFromPrivUrl(body: String, expectedDurationSec: Int): KugouStream? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val dataArr = root.optJSONArray("data") ?: return null
        val candidates = mutableListOf<KugouStream>()
        for (i in 0 until dataArr.length()) {
            val item = dataArr.optJSONObject(i) ?: continue
            if (item.optInt("status", 1) == 0) continue
            val info = item.optJSONObject("info") ?: item
            if (info.optString("tracker_type").lowercase(Locale.ROOT) in setOf("part", "preview")) continue
            val urls = info.optJSONArray("tracker_url") ?: item.optJSONArray("url") ?: continue
            val url = (0 until urls.length()).mapNotNull { urls.optString(it).takeIf { u -> u.startsWith("http") } }
                .firstOrNull()
                ?: continue
            val isFreePart = maxOf(
                item.optInt("is_free_part", 0),
                info.optInt("is_free_part", 0),
                item.optInt("free_part", 0),
                info.optInt("free_part", 0),
            )
            val failProcess = maxOf(item.optInt("fail_process", 0), info.optInt("fail_process", 0))
            val rawDuration = info.optInt("duration", item.optInt("duration", info.optInt("timelength", 0)))
            val durationSec = if (rawDuration > 3600) rawDuration / 1000 else rawDuration
            val fileSize = maxOf(
                info.optLong("filesize", 0L),
                info.optLong("fileSize", 0L),
                item.optLong("filesize", 0L),
            )
            val ext = info.optString("extname", item.optString("extName", "mp3")).lowercase(Locale.ROOT)
            val rawBr = info.optInt("bitrate", item.optInt("bitRate", 128))
            val br = if (rawBr > 10_000) rawBr / 1000 else rawBr
            if (isKugouTrial(isFreePart, failProcess, durationSec, fileSize, br, expectedDurationSec)) {
                continue
            }
            val lossless = ext == "flac" || br >= 700
            candidates += KugouStream(
                url = url,
                bitrateKbps = br,
                codec = ext,
                isLossless = lossless,
                durationSec = durationSec,
                fileSizeBytes = fileSize,
                isPreview = false,
            )
        }
        return candidates.sortedWith(
            compareByDescending<KugouStream> { it.isLossless }.thenByDescending { it.bitrateKbps },
        ).firstOrNull()
    }

    private fun extractStreamFromV5Url(body: String, expectedDurationSec: Int): KugouStream? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (root.optInt("status", 1) != 1) return null
        val urls = root.optJSONArray("url") ?: return null
        val url = (0 until urls.length()).mapNotNull { urls.optString(it).takeIf { u -> u.startsWith("http") } }
            .firstOrNull()
            ?: return null
        val isFreePart = maxOf(root.optInt("is_free_part", 0), root.optInt("free_part", 0))
        val failProcess = root.optInt("fail_process", 0)
        // v5/url reports timeLength in seconds even for tracks longer than an
        // hour; only v6/priv_url reports milliseconds.
        val durationSec = root.optInt("timeLength", root.optInt("duration", 0))
        val fileSize = maxOf(root.optLong("fileSize", 0L), root.optLong("filesize", 0L))
        val ext = root.optString("extName", "mp3").lowercase(Locale.ROOT)
        val rawBr = root.optInt("bitRate", 128_000)
        val br = if (rawBr > 10_000) rawBr / 1000 else rawBr
        if (isKugouTrial(isFreePart, failProcess, durationSec, fileSize, br, expectedDurationSec)) {
            return null
        }
        return KugouStream(
            url = url,
            bitrateKbps = br,
            codec = ext,
            isLossless = ext == "flac" || br >= 700,
            durationSec = durationSec,
            fileSizeBytes = fileSize,
            isPreview = false,
        )
    }

    /** Creates a Kugou QR login session. Returns pair(qrcodeKey, qrUrl). */
    suspend fun createQrLoginKey(): Pair<String, String>? = withContext(Dispatchers.IO) {
        val mid = KugouConceptStore.state.value.mid.ifBlank { KugouConceptStore.md5Hex("nightingale") }
        val params = linkedMapOf(
            // Upstream /v2/qrcode expects the web appid; the QR content itself
            // still opens the Concept Edition login with appid=3116.
            "appid" to "1001",
            "type" to "1",
            "plat" to "4",
            "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=$LITE_APPID&",
            "srcappid" to SRC_APPID,
            "clientver" to LITE_CLIENTVER,
            "clienttime" to (System.currentTimeMillis() / 1000L).toString(),
            "mid" to mid,
            "uuid" to "-",
            "dfid" to KugouConceptStore.state.value.dfid.ifBlank { "-" },
        )
        val sig = signWeb(params)
        val url = "https://login-user.kugou.com/v2/qrcode".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
            addQueryParameter("signature", sig)
        }.build()
        val body = runCatching {
            Http.apiClient.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build())
                .execute().use { if (it.isSuccessful) it.body.string() else null }
        }.getOrNull() ?: return@withContext null
        val data = runCatching { JSONObject(body).optJSONObject("data") }.getOrNull() ?: return@withContext null
        val qrcode = data.optString("qrcode").takeIf { it.isNotBlank() } ?: return@withContext null
        val imgOrUrl = "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=$LITE_APPID&qrcode=$qrcode"
        qrcode to imgOrUrl
    }

    /** Polls Kugou QR login status: 0=expired, 1=waiting, 2=confirming, 4=success (auto-saves credentials). */
    suspend fun pollQrLogin(qrcodeKey: String): Pair<Int, String?> = withContext(Dispatchers.IO) {
        val mid = KugouConceptStore.state.value.mid.ifBlank { KugouConceptStore.md5Hex("nightingale") }
        val params = linkedMapOf(
            "plat" to "4",
            "appid" to LITE_APPID,
            "srcappid" to SRC_APPID,
            "qrcode" to qrcodeKey,
            "clientver" to LITE_CLIENTVER,
            "clienttime" to (System.currentTimeMillis() / 1000L).toString(),
            "mid" to mid,
            "uuid" to "-",
            "dfid" to KugouConceptStore.state.value.dfid.ifBlank { "-" },
        )
        val sig = signWeb(params)
        val url = "https://login-user.kugou.com/v2/get_userinfo_qrcode".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
            addQueryParameter("signature", sig)
        }.build()
        val body = runCatching {
            Http.apiClient.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build())
                .execute().use { if (it.isSuccessful) it.body.string() else null }
        }.getOrNull() ?: return@withContext -1 to null

        val data = runCatching { JSONObject(body).optJSONObject("data") }.getOrNull()
            ?: return@withContext -1 to null
        val status = data.optInt("status", -1)
        if (status == 4) {
            val token = data.optString("token").trim()
            val userid = data.optString("userid").trim()
            val nickname = data.optString("nickname").trim().ifBlank { "酷狗概念版用户" }
            val dfid = data.optString("dfid").trim().ifBlank { KugouConceptStore.state.value.dfid }
            val vipType = data.optInt("vip_type", 0)
            val vipToken = data.optString("vip_token").trim()
            if (token.isNotBlank() && userid.isNotBlank() && userid != "0") {
                KugouConceptStore.saveLogin(
                    token = token,
                    userid = userid,
                    dfid = dfid,
                    nickname = nickname,
                    vipType = vipType,
                    vipToken = vipToken,
                )
                return@withContext 4 to nickname
            }
            return@withContext -2 to null
        }
        status to null
    }

    data class KugouUserPlaylist(
        val id: String,
        val globalCollectionId: String,
        val name: String,
        val coverUrl: String?,
        val count: Int,
        val isLikeList: Boolean = false,
    )

    /** Fetches the logged-in Kugou user's own playlists & "我喜欢". */
    suspend fun getUserPlaylists(): List<KugouUserPlaylist> = withContext(Dispatchers.IO) {
        ensureFreshLoginToken()
        val creds = KugouConceptStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        val payload = JSONObject().apply {
            put("userid", creds.userid.toLongOrNull() ?: 0L)
            put("token", creds.token)
            put("total_ver", 979)
            put("type", 2)
            put("page", 1)
            put("pagesize", 50)
        }.toString()
        val body = executeGateway(
            path = "/v7/get_all_list",
            method = "POST",
            jsonBody = payload,
            routerHost = "cloudlist.service.kugou.com",
        ) ?: return@withContext emptyList()
        val info = runCatching { JSONObject(body).optJSONObject("data")?.optJSONArray("info") }.getOrNull()
            ?: return@withContext emptyList()
        buildList {
            for (i in 0 until info.length()) {
                val obj = info.optJSONObject(i) ?: continue
                val gcid = obj.optString("list_create_gid").ifBlank { obj.optString("global_collection_id") }
                val name = obj.optString("name").trim()
                val listId = obj.optString("listid").ifBlank { obj.optString("id") }
                if (name.isBlank() || (gcid.isBlank() && listId.isBlank())) continue
                val pic = normalizeCoverUrl(obj.optString("pic").ifBlank { obj.optString("img") })
                add(
                    KugouUserPlaylist(
                        id = listId,
                        globalCollectionId = gcid.ifBlank { listId },
                        name = name,
                        coverUrl = pic,
                        count = obj.optInt("count", 0),
                        isLikeList = name == "我喜欢" || obj.optInt("type", 0) == 1,
                    ),
                )
            }
        }
    }

    /** Fetches tracks inside a Kugou user playlist by `globalCollectionId`. */
    suspend fun getUserPlaylistTracks(globalCollectionId: String, limit: Int = 60): List<KugouTrack> =
        withContext(Dispatchers.IO) {
            ensureFreshLoginToken()
            val creds = KugouConceptStore.state.value
            if (!creds.isLoggedIn || globalCollectionId.isBlank()) return@withContext emptyList()
            val payload = JSONObject().apply {
                put("userid", creds.userid.toLongOrNull() ?: 0L)
                put("token", creds.token)
                put("global_collection_id", globalCollectionId)
                put("page", 1)
                put("pagesize", limit.coerceIn(1, 100))
                put("need_sort", 1)
                put("module", "CloudMusic")
            }.toString()
            val body = executeGateway(
                path = "/v4/get_list_all_file",
                method = "POST",
                jsonBody = payload,
                routerHost = "cloudlist.service.kugou.com",
            ) ?: return@withContext emptyList()
            val arr = runCatching { JSONObject(body).optJSONObject("data")?.optJSONArray("info") }.getOrNull()
                ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val hash = obj.optString("hash").trim()
                    if (hash.isBlank()) continue
                    val fullName = obj.optString("name").trim()
                    val parts = fullName.split(" - ", limit = 2)
                    val artist = if (parts.size == 2) parts[0].trim() else "未知歌手"
                    val title = if (parts.size == 2) parts[1].trim() else fullName
                    if (title.isBlank()) continue
                    val cover = normalizeCoverUrl(
                        obj.optString("cover").ifBlank { obj.optString("trans_param") },
                    )
                    add(
                        KugouTrack(
                            hash = hash,
                            albumId = obj.optString("album_id", "0"),
                            albumAudioId = obj.optString("mixsongid", "0"),
                            title = title,
                            artist = artist,
                            album = obj.optString("albuminfo").takeIf { it.isNotBlank() && !it.startsWith("{") },
                            durationSec = obj.optInt("timelen", 0) / 1000,
                            coverUrl = cover,
                        ),
                    )
                }
            }
        }

    private fun randomLowerKey(length: Int = 16): String {
        val alphabet = "1234567890abcdefghijklmnopqrstuvwxyz"
        val random = SecureRandom()
        return buildString(length) {
            repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
    }

    private fun aesEncryptHex(plain: String, key: String, iv: String): String? = runCatching {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(iv.toByteArray(Charsets.UTF_8)),
        )
        cipher.doFinal(plain.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun aesDecryptHex(hex: String, key: String, iv: String): String? = runCatching {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(iv.toByteArray(Charsets.UTF_8)),
        )
        val bytes = ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        String(cipher.doFinal(bytes), Charsets.UTF_8)
    }.getOrNull()

    private fun aesEncryptWithRandomKey(plain: String): Pair<String, String>? {
        val tempKey = randomLowerKey()
        val keyHex = KugouConceptStore.md5Hex(tempKey).take(32)
        val iv = keyHex.substring(16, 32)
        val encrypted = aesEncryptHex(plain, keyHex, iv) ?: return null
        return encrypted to tempKey
    }

    private fun aesDecryptWithGeneratedKey(hex: String, tempKey: String): String? {
        val keyHex = KugouConceptStore.md5Hex(tempKey).take(32)
        return aesDecryptHex(hex, keyHex, keyHex.substring(16, 32))
    }

    private fun rsaEncryptNoPadding(plain: String, publicKeyBase64: String): String? = runCatching {
        val key = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)),
        )
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val raw = plain.toByteArray(Charsets.UTF_8)
        require(raw.size <= 128)
        val block = ByteArray(128)
        System.arraycopy(raw, 0, block, 0, raw.size)
        cipher.doFinal(block).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun tokenRefreshDue(creds: KugouConceptStore.Credentials): Boolean {
        val last = creds.lastTokenRefresh
        return last <= 0L || System.currentTimeMillis() - last >= TOKEN_REFRESH_INTERVAL_MS
    }

    /**
     * Refreshes the Concept Edition login token using Kugou's
     * `login_by_token` protocol (the lite app uses `/v4/login_by_token`).
     * Upstream serves this one endpoint over plain HTTP, so the manifest's
     * network security config allows cleartext only for this host.
     */
    suspend fun refreshLoginToken(): KugouTokenRefreshResult = withContext(Dispatchers.IO) {
        val creds = KugouConceptStore.state.value
        if (!creds.isLoggedIn) {
            return@withContext KugouTokenRefreshResult(false, "未登录酷狗概念版")
        }
        val now = System.currentTimeMillis()
        val encryptedToken = aesEncryptHex(
            JSONObject().apply {
                put("clienttime", now / 1000L)
                put("token", creds.token)
            }.toString(),
            LITE_AES_KEY,
            LITE_AES_IV,
        ) ?: return@withContext KugouTokenRefreshResult(false, "登录令牌加密失败")
        val (encryptedParams, paramsKey) = aesEncryptWithRandomKey("{}")
            ?: return@withContext KugouTokenRefreshResult(false, "登录参数加密失败")
        val pk = rsaEncryptNoPadding(
            JSONObject().apply {
                put("clienttime_ms", now)
                put("key", paramsKey)
            }.toString(),
            LITE_RSA_PUBLIC_KEY,
        ) ?: return@withContext KugouTokenRefreshResult(false, "登录公钥加密失败")
        val payload = JSONObject().apply {
            put("dfid", creds.dfid.ifBlank { "-" })
            put("p3", encryptedToken)
            put("plat", 1)
            put("t1", 0)
            put("t2", 0)
            put("t3", "MCwwLDAsMCwwLDAsMCwwLDA=")
            put("pk", pk)
            put("params", encryptedParams)
            put("userid", creds.userid)
            put("clienttime_ms", now)
        }.toString()
        val body = executeGateway(
            baseUrl = LOGIN_USER_BASE,
            path = LOGIN_TOKEN_PATH,
            method = "POST",
            jsonBody = payload,
            routerHost = "login.user.kugou.com",
        ) ?: return@withContext KugouTokenRefreshResult(false, "登录刷新请求失败")
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return@withContext KugouTokenRefreshResult(false, "登录刷新响应解析失败")
        if (root.optInt("status", 0) != 1) {
            val code = root.optInt("error_code", root.optInt("status", 0))
            val msg = root.optString("error_msg").ifBlank { root.optString("msg") }
            return@withContext KugouTokenRefreshResult(
                false,
                "登录令牌刷新失败（$code）" + if (msg.isNotBlank()) "：$msg" else "",
            )
        }
        val data = root.optJSONObject("data")
            ?: return@withContext KugouTokenRefreshResult(false, "登录刷新未返回账号信息")
        var token = data.optString("token").trim()
        var userid = data.optString("userid").trim().ifBlank { creds.userid }
        var vipType = data.optInt("vip_type", 0)
        var vipToken = data.optString("vip_token").trim()
        val secu = data.optString("secu_params").trim()
        if (secu.isNotBlank()) {
            val decrypted = aesDecryptWithGeneratedKey(secu, paramsKey)
            if (decrypted != null) {
                val secuJson = runCatching { JSONObject(decrypted) }.getOrNull()
                if (secuJson != null) {
                    token = secuJson.optString("token").trim().ifBlank { token }
                    userid = secuJson.optString("userid").trim().ifBlank { userid }
                    if (secuJson.optInt("vip_type", 0) > 0) vipType = secuJson.optInt("vip_type", 0)
                    secuJson.optString("vip_token").trim()
                        .takeIf { it.isNotBlank() }
                        ?.let { vipToken = it }
                } else if (token.isBlank() && decrypted.isNotBlank()) {
                    token = decrypted
                }
            }
        }
        if (token.isBlank()) {
            return@withContext KugouTokenRefreshResult(false, "登录刷新未返回新令牌")
        }
        KugouConceptStore.applyTokenRefresh(token, userid, vipType, vipToken)
        KugouTokenRefreshResult(true, "登录令牌已刷新")
    }

    private suspend fun refreshLoginTokenIfDue(): KugouTokenRefreshResult? {
        val creds = KugouConceptStore.state.value
        if (!creds.isLoggedIn || !tokenRefreshDue(creds)) return null
        return refreshLoginToken()
    }

    /**
     * Keeps the Kugou token fresh before source requests. This is intentionally
     * independent of whether daily auto check-in is enabled.
     */
    suspend fun ensureFreshLoginToken(): KugouTokenRefreshResult? = refreshLoginTokenIfDue()

    /**
     * Kugou Concept Edition daily VIP claim, following develop202/kgcheckin:
     * 1. refresh the weekly login token when due;
     * 2. report a listened song to `/youth/v2/report/listen_song`;
     * 3. claim up to eight ad rewards at `/youth/v1/ad/play_report`, waiting
     *    30 seconds between successful claims (30002 = today's quota is done);
     * 4. read `/v1/get_union_vip` for the actual expiry.
     */
    suspend fun claimDailyVip(): KugouCheckInResult = claimMutex.withLock {
        withContext(Dispatchers.IO) {
        val today = beijingToday()
        val initial = KugouConceptStore.state.value
        if (!initial.isLoggedIn) {
            return@withContext KugouCheckInResult(
                success = false,
                summary = "未登录酷狗概念版（请先粘贴 Cookie 或扫码登录）",
                receiveDay = today,
            )
        }

        val notes = mutableListOf<String>()
        refreshLoginTokenIfDue()?.let { refresh ->
            if (!refresh.success) notes += refresh.message
        }
        val creds = KugouConceptStore.state.value

        val listenResp = executeGateway(
            path = "/youth/v2/report/listen_song",
            method = "POST",
            extraParams = mapOf("clientver" to "10566"),
            jsonBody = JSONObject().apply { put("mixsongid", 666075191L) }.toString(),
            userAgent = LISTEN_REPORT_UA,
        )
        val listen = parseKugouReward(listenResp)
        val listenOk = listen.status == 1 || listen.code == 130012
        notes += when {
            listen.status == 1 -> "听歌VIP 已领取"
            listen.code == 130012 -> "听歌VIP 今日已领取"
            else -> "听歌VIP 领取失败" + listen.errorSuffix()
        }

        var adCount = 0
        var adExhausted = false
        var adFailure: String? = null
        for (i in 1..8) {
            currentCoroutineContext().ensureActive()
            val now = System.currentTimeMillis()
            val adResp = executeGateway(
                path = "/youth/v1/ad/play_report",
                method = "POST",
                jsonBody = JSONObject().apply {
                    put("ad_id", 12307537187L)
                    put("play_start", now - 30_000L)
                    put("play_end", now)
                }.toString(),
            )
            val ad = parseKugouReward(adResp)
            when {
                ad.status == 1 -> {
                    adCount++
                    if (i < 8) delay(30_000L)
                }
                ad.code == 30002 -> {
                    adExhausted = true
                    break
                }
                else -> {
                    adFailure = "广告VIP 第${i}次领取失败" + ad.errorSuffix()
                    break
                }
            }
        }
        if (adExhausted && adCount == 0) notes += "今日广告VIP次数已用光"
        else if (adCount > 0) notes += "广告VIP 已领取 $adCount/8"
        adFailure?.let { notes += it }

        // Read the real union-VIP state. Only a confirmed VIP keeps a non-zero
        // vipType; an expired account must not stay "VIP".
        var resolvedVipType = creds.vipType
        val vipResp = executeGateway(
            baseUrl = "https://kugouvip.kugou.com",
            path = "/v1/get_union_vip",
            method = "GET",
            extraParams = mapOf(
                "busi_type" to "concept",
                "opt_product_types" to "dvip,qvip",
                "product_type" to "svip",
            ),
        )
        vipResp?.let { resp ->
            val root = runCatching { JSONObject(resp) }.getOrNull()
            val data = root?.optJSONObject("data")
            if (data != null) {
                val busiList = data.optJSONArray("busi_vip")
                var active = false
                if (busiList != null) {
                    for (i in 0 until busiList.length()) {
                        val item = busiList.optJSONObject(i) ?: continue
                        if (item.optInt("is_vip", 0) == 1 || item.optInt("is_paid_vip", 0) == 1) {
                            active = true
                            val endTime = item.optString("vip_end_time")
                                .ifBlank { item.optString("paid_vip_expire_time") }
                            if (endTime.isNotBlank()) notes += "有效期至 $endTime"
                            break
                        }
                    }
                }
                val rawType = data.optInt("vip_type", 0)
                resolvedVipType = if (active || rawType > 0) 6 else 0
                if (busiList == null && rawType == 0 && data.length() == 0) {
                    resolvedVipType = creds.vipType
                }
            }
        }

        // 30002 means the quota for today is already used up. Treat that as
        // done so a second launch does not keep retrying, but keep a genuine
        // listen/network failure retryable.
        // A partial success followed by an ad error must stay retryable;
        // otherwise today's remaining quota is silently lost.
        val adsOk = adFailure == null && (adCount > 0 || adExhausted)
        val allDone = listenOk && adsOk
        val summary = notes.joinToString(" · ").ifBlank { "已完成签到请求" }
        if (allDone) {
            KugouConceptStore.recordCheckIn(today, summary, resolvedVipType)
        } else {
            KugouConceptStore.recordFailure(summary)
        }
        KugouCheckInResult(
            success = allDone,
            summary = summary,
            receiveDay = if (allDone) today else KugouConceptStore.state.value.lastCheckInDay,
        )
        }
    }

    private data class KugouRewardResponse(
        val status: Int,
        val code: Int,
        val message: String,
    ) {
        fun errorSuffix(): String =
            "（${if (code != 0) code else status}）" + if (message.isNotBlank()) "：$message" else ""
    }

    private fun parseKugouReward(body: String?): KugouRewardResponse {
        if (body == null) return KugouRewardResponse(0, -1, "请求未返回")
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return KugouRewardResponse(0, -1, "响应解析失败")
        return KugouRewardResponse(
            status = json.optInt("status", 0),
            code = json.optInt("error_code", 0),
            message = json.optString("error_msg").ifBlank { json.optString("status_msg") },
        )
    }
}
