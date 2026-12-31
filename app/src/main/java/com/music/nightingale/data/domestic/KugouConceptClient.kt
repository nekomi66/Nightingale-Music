package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.DebugLog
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
import java.util.concurrent.ConcurrentHashMap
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

    @Synchronized
    fun init(context: Context) {
        val store = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
        prefs = store
        var mid = store.getString(KEY_MID, "").orEmpty()
        val normalizedMid = if (mid.isBlank()) {
            kugouCalculateMid(UUID.randomUUID().toString())
        } else {
            kugouNormalizeMid(mid)
        }
        if (normalizedMid != mid) {
            mid = normalizedMid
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

    @Synchronized
    fun updateDfid(dfid: String) {
        val clean = dfid.trim()
        if (clean.isBlank() || clean == "-") return
        val old = _state.value
        if (old.dfid == clean) return
        _state.value = old.copy(dfid = clean)
        prefs?.edit()?.putString(KEY_DFID, clean)?.apply()
    }

    @Synchronized
    fun saveLogin(
        token: String,
        userid: String,
        dfid: String = _state.value.dfid,
        nickname: String = "",
        vipType: Int = 0,
        vipToken: String = "",
        /**
         * True for a token the server just issued (QR login); false for a
         * token imported from a cookie/paste whose age is unknown, so the
         * first authenticated request verifies/refreshes it instead of
         * trusting it for another six days.
         */
        tokenFresh: Boolean = true,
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
                if (tokenFresh) System.currentTimeMillis() else 0L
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
    @Synchronized
    fun applyTokenRefresh(
        token: String,
        userid: String,
        vipType: Int = 0,
        vipToken: String = "",
        /**
         * True when the response actually carried `vip_type`/`vip_token`.
         * An explicit 0/empty value must clear an expired VIP state; absent
         * fields keep the old value (the pre-existing behaviour).
         */
        vipTypePresent: Boolean = false,
        vipTokenPresent: Boolean = false,
    ) {
        val cleanToken = token.trim()
        val cleanUid = userid.trim().ifBlank { _state.value.userid }
        if (cleanToken.isBlank() || cleanUid.isBlank() || cleanUid == "0") return
        val old = _state.value
        val sameAccount = old.isLoggedIn && old.userid == cleanUid
        val base = if (sameAccount) {
            old
        } else {
            // Refreshing into a different account must not inherit the old
            // account's nickname, check-in day or VIP state.
            old.copy(
                nickname = "",
                vipType = 0,
                vipToken = "",
                lastCheckInDay = "",
                lastCheckInMessage = "",
            )
        }
        val next = base.copy(
            token = cleanToken,
            userid = cleanUid,
            vipType = when {
                vipTypePresent -> vipType.coerceAtLeast(0)
                vipType > 0 -> vipType
                else -> base.vipType
            },
            vipToken = when {
                vipTokenPresent -> vipToken.trim()
                vipToken.isNotBlank() -> vipToken.trim()
                else -> base.vipToken
            },
            lastTokenRefresh = System.currentTimeMillis(),
        )
        _state.value = next
        prefs?.edit()
            ?.putString(KEY_TOKEN, next.token)
            ?.putString(KEY_USERID, next.userid)
            ?.putString(KEY_NICKNAME, next.nickname)
            ?.putInt(KEY_VIP_TYPE, next.vipType)
            ?.putString(KEY_VIP_TOKEN, next.vipToken)
            ?.putString(KEY_LAST_DAY, next.lastCheckInDay)
            ?.putString(KEY_LAST_MSG, next.lastCheckInMessage)
            ?.putLong(KEY_LAST_TOKEN_REFRESH, next.lastTokenRefresh)
            ?.apply()
    }

    /**
     * Accepts raw cookie strings (including compound `KuGoo=KugooID=...&t=...&NickName=...`),
     * `token=...; userid=...`, `t=...; KugooID=...`, or `userid:token`.
     *
     * Parsing itself lives in [parseKugouCookieOrPair] so the source-group
     * rules can be unit tested without Android. Imported credentials age is
     * unknown, so they are stored with `tokenFresh = false` and the next
     * authenticated call refreshes/verifies them.
     */
    @Synchronized
    fun saveFromCookieOrPair(raw: String): Boolean {
        val parsed = parseKugouCookieOrPair(raw) ?: return false
        saveLogin(
            token = parsed.token,
            userid = parsed.userid,
            dfid = parsed.dfid.ifBlank { _state.value.dfid },
            nickname = parsed.nickname,
            vipType = parsed.vipType,
            vipToken = parsed.vipToken,
            tokenFresh = false,
        )
        return true
    }

    @Synchronized
    fun setAutoCheckInEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(autoCheckInEnabled = enabled)
        prefs?.edit()?.putBoolean(KEY_AUTO_CHECKIN, enabled)?.apply()
    }

    @Synchronized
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
    @Synchronized
    fun recordFailure(message: String) {
        _state.value = _state.value.copy(lastCheckInMessage = message)
        prefs?.edit()?.putString(KEY_LAST_MSG, message)?.apply()
    }

    @Synchronized
    fun clear() {
        val current = _state.value
        _state.value = Credentials(
            // dfid is a device-level identifier (like mid): keep it in memory
            // and on disk so a logout+login in the same process does not
            // degrade to "-" while a restart would read the old value back.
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

data class KugouCheckInResult(
    val success: Boolean,
    val summary: String,
    val receiveDay: String,
)

data class KugouTokenRefreshResult(
    val success: Boolean,
    val message: String,
    /** The server explicitly rejected the saved token (20017/20018/401/403). */
    val authInvalid: Boolean = false,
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
    private val BEIJING_ZONE = ZoneId.of("Asia/Shanghai")
    private val DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val claimMutex = Mutex()
    private val tokenRefreshMutex = Mutex()
    /** playlist listid/global_collection_id lookup, keyed by userid|id. */
    private val playlistCache = ConcurrentHashMap<String, KugouUserPlaylist>()

    fun beijingToday(): String = ZonedDateTime.now(BEIJING_ZONE).format(DAY_FMT)

    /** Headers used when playback fetches a Kugou CDN stream. */
    fun streamHeaders(): Map<String, String> = mapOf(
        "User-Agent" to ANDROID_UA,
        "Referer" to "https://www.kugou.com/",
    )

    fun signAndroid(params: Map<String, String>, body: String = ""): String {
        return kugouSignAndroid(params, body)
    }

    fun signWeb(params: Map<String, String>, body: String = ""): String {
        return kugouSignWeb(params, body)
    }

    private fun snapshot(creds: KugouConceptStore.Credentials): KugouAuthSnapshot =
        KugouAuthSnapshot(
            token = creds.token,
            userid = creds.userid,
            dfid = creds.dfid,
            mid = creds.mid,
            vipType = creds.vipType,
            vipToken = creds.vipToken,
        )

    private fun sameAccount(creds: KugouConceptStore.Credentials): Boolean {
        val current = KugouConceptStore.state.value
        return current.isLoggedIn && current.userid == creds.userid && current.token == creds.token
    }

    /**
     * Executes one signed gateway call and returns a structured result. A
     * non-2xx response or a Kugou business error still keeps its body so the
     * caller can read `error_code`/`msg`; only transport failures lose it.
     * The log line carries method/path, HTTP status, failure class, code and a
     * redacted message — never tokens, signatures or query strings.
     */
    private fun executeGatewayResult(
        baseUrl: String = "https://gateway.kugou.com",
        path: String,
        method: String = "GET",
        extraParams: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        formBody: Map<String, String>? = null,
        routerHost: String? = null,
        userAgent: String? = null,
        creds: KugouConceptStore.Credentials = KugouConceptStore.state.value,
    ): KugouGatewayResult {
        val request = buildKugouGatewayRequest(
            auth = snapshot(creds),
            path = path,
            nowSec = System.currentTimeMillis() / 1000L,
            method = method,
            baseUrl = baseUrl,
            extraParams = extraParams,
            jsonBody = jsonBody,
            formBody = formBody,
            routerHost = routerHost,
            userAgent = userAgent,
        )
        val result = runCatching {
            val reqBuilder = Request.Builder().url(request.url)
            request.headers.forEach { (key, value) -> reqBuilder.header(key, value) }
            if (request.method == "POST") {
                val mediaType = (request.contentType ?: "application/json; charset=utf-8").toMediaType()
                reqBuilder.post((request.body ?: "").toRequestBody(mediaType))
            } else {
                reqBuilder.get()
            }
            Http.apiClient.newCall(reqBuilder.build()).execute().use { resp ->
                val body = runCatching { resp.body.string() }.getOrNull()
                classifyKugouGatewayResponse(resp.code, body)
            }
        }.getOrElse { error ->
            classifyKugouGatewayException(error)
        }
        val logLine = "path=$path method=${request.method} ${result.describe()} " +
            "msg=${kugouRedactForLog(result.failureMessage ?: result.errorMessage.orEmpty())}"
        if (result.isSuccess) {
            DebugLog.d("KugouGateway", logLine)
        } else {
            DebugLog.w("KugouGateway", logLine)
        }
        return result
    }

    /** Searches Kugou Concept Edition songs (`/v3/search/song`, fallback `/v2/search/song`). */
    suspend fun searchSongs(keyword: String, limit: Int = 20): List<KugouTrack> = withContext(Dispatchers.IO) {
        ensureFreshLoginToken()
        val q = keyword.trim()
        if (q.isBlank()) return@withContext emptyList()

        // Primary: Concept Edition v3 signed gateway search (returns full Image + trans_param.union_cover)
        val gatewayBody = executeGatewayResult(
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
        val parsed = gatewayBody.body?.let(::parseKugouSearchLists).orEmpty()
        if (parsed.isNotEmpty()) return@withContext parsed

        // Fallback: v2 signed gateway search
        currentCoroutineContext().ensureActive()
        val v2Body = executeGatewayResult(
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
        v2Body.body?.let(::parseKugouSearchLists).orEmpty()
    }

    /**
     * Fetches Kugou Concept Edition recommendation feed.
     * - When logged in on page 1, tries Concept Edition everyday personalized recommendation
     *   (`/everydayrec.service/everyday_song_recommend`) first.
     * - Rotates across Kugou rank/radar feeds (`mobilecdnbj.kugou.com/api/v3/rank/song`) for
     *   pagination and guest mode so vertical Explore swiping never runs dry.
     */
    suspend fun getRecommendationFeed(limit: Int = 20, page: Int = 1): List<KugouTrack> = withContext(Dispatchers.IO) {
        ensureFreshLoginToken()
        val results = LinkedHashMap<String, KugouTrack>()
        val creds = KugouConceptStore.state.value
        if (page == 1 && creds.isLoggedIn) {
            val everyday = executeGatewayResult(
                path = "/everydayrec.service/everyday_song_recommend",
                method = "POST",
                extraParams = mapOf("platform" to "android"),
                jsonBody = """{"platform":"android","userid":${creds.userid.toLongOrNull() ?: 0L}}""",
            )
            everyday.body?.let(::parseKugouRecommendList).orEmpty().forEach { track ->
                results.putIfAbsent(track.hash.lowercase(), track)
            }
            if (results.size >= limit) return@withContext results.values.take(limit)
        }

        // Rotate across Kugou curated rank feeds with bounded page depth (1..4) so
        // infinite Explore pagination never requests out-of-range empty rank pages.
        val rankIds = intArrayOf(6666, 8888, 31308, 37361)
        val safePage = page.coerceAtLeast(1)
        val rankId = rankIds[(safePage - 1) % rankIds.size]
        val rankPage = (((safePage - 1) / rankIds.size) % 4) + 1
        fun fetchRankPage(p: Int): List<KugouTrack> {
            val url = "https://mobilecdnbj.kugou.com/api/v3/rank/song" +
                "?version=9108&ranktype=1&plat=0&pagesize=${limit.coerceIn(10, 30)}&area_code=1&page=$p&rankid=$rankId&with_res_tag=0"
            val body = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Android15-1070-11083-46-0-Discovery-wifi")
                    .get()
                    .build()
                Http.apiClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body.string() else null
                }
            }.getOrNull()
            return body?.let(::parseKugouRecommendList).orEmpty()
        }
        val primary = fetchRankPage(rankPage)
        val fetched = if (primary.isEmpty() && rankPage > 1) fetchRankPage(1) else primary
        fetched.forEach { track ->
            results.putIfAbsent(track.hash.lowercase(), track)
        }
        results.values.take(limit)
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
        /**
         * Upper bound from [com.music.nightingale.data.sources.StreamRequest.Capped].
         * The quality list, the request body and the parsed candidates all
         * respect it; Kugou's lowest tier is 128 kbps, so caps below 128 are
         * clamped to that floor. Null = no cap.
         */
        maxKbps: Int? = null,
    ): KugouStream? = withContext(Dispatchers.IO) {
        ensureFreshLoginToken()
        val creds = KugouConceptStore.state.value
        val cleanHash = hash.lowercase(Locale.ROOT)
        val cleanSq = sqHash?.trim()?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
        val cleanHq = hqHash?.trim()?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
        val uid = creds.userid.ifBlank { "0" }
        // Never inflate a logged-in account to VIP 6: the real store value is
        // what the server should judge (0 stays 0).
        val effectiveVip = kugouEffectiveVip(creds.isLoggedIn, creds.vipType)

        fun trackerKey(targetHash: String): String =
            KugouConceptStore.md5Hex("$targetHash$TRACKER_KEY_SALT$LITE_APPID${creds.mid}$uid")

        val plan = planKugouQualities(
            preferLossless = preferLossless,
            maxKbps = maxKbps,
            baseHash = cleanHash,
            sqHash = cleanSq,
            hqHash = cleanHq,
        )
        if (plan.isEmpty()) return@withContext null
        val requestedQualities = plan.map { it.apiQuality }.distinct()

        // 1. Primary: /v6/priv_url (Concept Edition multi-quality resolver)
        val hashesToQuery = plan.map { it.hash }.distinct()
        var bestStream: KugouStream? = null
        for (queryHash in hashesToQuery) {
            currentCoroutineContext().ensureActive()
            val payload = buildKugouPrivUrlPayload(
                hash = queryHash,
                albumAudioId = albumAudioId,
                qualities = requestedQualities,
                token = creds.token,
                vipType = effectiveVip,
                vipToken = creds.vipToken,
                mid = creds.mid,
                userId = uid,
                trackerKey = trackerKey(queryHash),
                collectTimeMs = System.currentTimeMillis(),
            )
            val privResp = executeGatewayResult(
                path = "/v6/priv_url",
                method = "POST",
                jsonBody = payload,
                routerHost = "tracker.kugou.com",
                creds = creds,
            )
            val candidate = privResp.body?.let { parseKugouPrivStream(it, expectedDurationSec, maxKbps) }
            if (candidate != null && !candidate.isPreview) {
                if (bestStream == null || candidate.isBetterThan(bestStream)) {
                    bestStream = candidate
                }
                if (bestStream.isLossless || !preferLossless || maxKbps != null) {
                    return@withContext bestStream
                }
            }
        }
        if (bestStream != null) return@withContext bestStream

        // 2. Fallback: /v5/url (Concept Edition trackercdn) — strictly full-length (IsFreePart = 0!)
        for (choice in plan) {
            currentCoroutineContext().ensureActive()
            val v5Resp = executeGatewayResult(
                path = "/v5/url",
                method = "GET",
                extraParams = buildKugouV5QueryParams(
                    albumId = albumId,
                    hash = choice.hash,
                    quality = choice.apiQuality,
                    albumAudioId = albumAudioId,
                    trackerKey = trackerKey(choice.hash),
                ),
                routerHost = "trackercdn.kugou.com",
                creds = creds,
            )
            val candidate = v5Resp.body?.let { parseKugouV5Stream(it, expectedDurationSec, maxKbps) }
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
            // Do not invent a placeholder nickname: saveLogin keeps the stored
            // name for the same account, and a brand-new account without one
            // stays blank (the dialog falls back to "已登录").
            val rawNickname = data.optString("nickname").trim()
            val stateBeforeSave = KugouConceptStore.state.value
            val nickname = kugouQrNickname(
                rawNickname = rawNickname,
                existingUserid = stateBeforeSave.userid,
                existingNickname = stateBeforeSave.nickname,
                newUserid = userid,
            )
            val dfid = data.optString("dfid").trim().ifBlank { KugouConceptStore.state.value.dfid }
            val vipType = data.optInt("vip_type", 0)
            val vipToken = data.optString("vip_token").trim()
            if (token.isNotBlank() && userid.isNotBlank() && userid != "0") {
                KugouConceptStore.saveLogin(
                    token = token,
                    userid = userid,
                    dfid = dfid,
                    nickname = rawNickname,
                    vipType = vipType,
                    vipToken = vipToken,
                )
                return@withContext 4 to nickname.ifBlank { null }
            }
            return@withContext -2 to null
        }
        status to null
    }

    private fun cachePlaylists(creds: KugouConceptStore.Credentials, playlists: List<KugouUserPlaylist>) {
        playlists.forEach { playlist ->
            if (playlist.id.isNotBlank()) playlistCache["${creds.userid}|${playlist.id}"] = playlist
            if (playlist.globalCollectionId.isNotBlank()) {
                playlistCache["${creds.userid}|${playlist.globalCollectionId}"] = playlist
            }
        }
    }

    private fun cachedPlaylist(creds: KugouConceptStore.Credentials, identifier: String): KugouUserPlaylist? =
        playlistCache["${creds.userid}|$identifier"]

    /**
     * Fetches the user's own playlists. The body follows
     * `module/user_playlist.js` (userid/token/total_ver/type/page/pagesize) and
     * the query carries the reference `plat=1` alongside userid/token, routed
     * through the cloudlist service.
     */
    private suspend fun fetchUserPlaylists(
        creds: KugouConceptStore.Credentials,
    ): KugouResult<List<KugouUserPlaylist>> {
        val result = executeGatewayResult(
            path = "/v7/get_all_list",
            method = "POST",
            extraParams = mapOf(
                "plat" to "1",
                "userid" to creds.userid,
                "token" to creds.token,
            ),
            jsonBody = buildKugouUserPlaylistPayload(creds.userid, creds.token, 1, 100),
            routerHost = KUGOU_PLAYLIST_ROUTER,
            creds = creds,
        )
        if (!result.isSuccess) return KugouResult.Failed(result)
        val playlists = parseKugouUserPlaylists(result.body.orEmpty())
        val outcome = kugouPlaylistOutcome(result, playlists, "账号下没有歌单")
        if (outcome is KugouResult.Success) cachePlaylists(creds, outcome.data)
        return outcome
    }

    /**
     * Structured user-playlist fetch: [KugouResult.NotLoggedIn],
     * [KugouResult.Failed] and [KugouResult.Empty] are distinct instead of all
     * collapsing into an empty list.
     */
    suspend fun getUserPlaylistsResult(): KugouResult<List<KugouUserPlaylist>> =
        withContext(Dispatchers.IO) {
            ensureFreshLoginToken()
            val creds = KugouConceptStore.state.value
            if (!creds.isLoggedIn) return@withContext KugouResult.NotLoggedIn
            fetchUserPlaylists(creds)
        }

    /** Fetches the logged-in Kugou user's own playlists & "我喜欢". */
    suspend fun getUserPlaylists(): List<KugouUserPlaylist> {
        return when (val result = getUserPlaylistsResult()) {
            is KugouResult.Success -> result.data
            KugouResult.NotLoggedIn -> emptyList()
            is KugouResult.Failed -> {
                DebugLog.w("KugouPlaylist", "getUserPlaylists failed: ${result.error.describe()}")
                emptyList()
            }
            is KugouResult.Empty -> emptyList()
        }
    }

    /**
     * Fetches tracks inside a Kugou user playlist across multiple pages.
     *
     * Callers may pass either a provider-native `listid` (numeric) or a
     * `global_collection_id` (`collection_...`). The newer
     * `/v4/get_list_all_file_v3` endpoint caps each page at 100 rows and
     * requires `listid`, so a global id is mapped through the cached/newly
     * fetched playlist list and paginated until exhausted or [limit] is reached.
     * The previous `/v4/get_list_all_file` (global_collection_id) stays as a
     * paginated compatibility fallback when v3 fails or yields no rows.
     */
    suspend fun getUserPlaylistTracksResult(
        globalCollectionId: String,
        limit: Int = 2000,
    ): KugouResult<List<KugouTrack>> = withContext(Dispatchers.IO) {
        ensureFreshLoginToken()
        val creds = KugouConceptStore.state.value
        if (!creds.isLoggedIn) return@withContext KugouResult.NotLoggedIn
        val cleanId = globalCollectionId.trim()
        if (cleanId.isBlank()) return@withContext KugouResult.Empty("歌单标识为空")
        val targetLimit = limit.coerceAtLeast(1)
        val maxPages = ((targetLimit + 99) / 100).coerceIn(1, 30)

        var entry = cachedPlaylist(creds, cleanId)
        var listId = entry?.id?.takeIf { it.isNotBlank() }
            ?: cleanId.takeIf { it.toLongOrNull() != null }
        var fetchFailure: KugouGatewayResult? = null
        if (listId == null) {
            when (val fetched = fetchUserPlaylists(creds)) {
                is KugouResult.Success -> {
                    val found = fetched.data.firstOrNull {
                        it.globalCollectionId == cleanId || it.id == cleanId
                    }
                    if (found != null) {
                        entry = found
                        listId = found.id
                    }
                }
                is KugouResult.Failed -> fetchFailure = fetched.error
                else -> Unit
            }
        }

        var v3Outcome: KugouResult<List<KugouTrack>>? = null
        if (listId != null) {
            val collected = ArrayList<KugouTrack>()
            val seen = HashSet<String>()
            var firstOutcome: KugouResult<List<KugouTrack>>? = null
            val pageSize = 100
            for (page in 1..maxPages) {
                if (collected.size >= targetLimit) break
                currentCoroutineContext().ensureActive()
                val result = executeGatewayResult(
                    path = "/v4/get_list_all_file_v3",
                    method = "POST",
                    jsonBody = buildKugouPlaylistTracksV3Payload(
                        listId = listId,
                        userId = creds.userid,
                        token = creds.token,
                        page = page,
                        pageSize = pageSize,
                        type = entry?.type ?: 0,
                    ),
                    routerHost = KUGOU_PLAYLIST_ROUTER,
                    creds = creds,
                )
                val pageTracks = parseKugouPlaylistTracks(result.body.orEmpty())
                val outcome = kugouPlaylistOutcome(result, pageTracks, "歌单为空")
                if (page == 1) firstOutcome = outcome
                if (outcome !is KugouResult.Success) break
                var added = 0
                for (track in pageTracks) {
                    val key = "${track.hash.lowercase()}|${track.albumAudioId}"
                    if (seen.add(key)) {
                        collected += track
                        added++
                        if (collected.size >= targetLimit) break
                    }
                }
                if (added == 0) break
            }
            v3Outcome = if (collected.isNotEmpty()) KugouResult.Success(collected) else firstOutcome
            val succeeded = v3Outcome
            if (succeeded is KugouResult.Success) return@withContext succeeded
        }

        // Compatibility fallback: the old endpoint keys on global_collection_id.
        val gcid = entry?.globalCollectionId?.takeIf { it.isNotBlank() }
            ?: cleanId.takeIf { it.toLongOrNull() == null }
        if (!gcid.isNullOrBlank()) {
            val collected = ArrayList<KugouTrack>()
            val seen = HashSet<String>()
            var firstOutcome: KugouResult<List<KugouTrack>>? = null
            val pageSize = 100
            for (page in 1..maxPages) {
                if (collected.size >= targetLimit) break
                currentCoroutineContext().ensureActive()
                val legacyResult = executeGatewayResult(
                    path = "/v4/get_list_all_file",
                    method = "POST",
                    jsonBody = buildKugouPlaylistTracksLegacyPayload(
                        globalCollectionId = gcid,
                        userId = creds.userid,
                        token = creds.token,
                        page = page,
                        pageSize = pageSize,
                    ),
                    routerHost = KUGOU_PLAYLIST_ROUTER,
                    creds = creds,
                )
                val legacyTracks = parseKugouPlaylistTracks(legacyResult.body.orEmpty())
                val outcome = kugouPlaylistOutcome(legacyResult, legacyTracks, "歌单为空")
                if (page == 1) firstOutcome = outcome
                if (outcome !is KugouResult.Success) break
                var added = 0
                for (track in legacyTracks) {
                    val key = "${track.hash.lowercase()}|${track.albumAudioId}"
                    if (seen.add(key)) {
                        collected += track
                        added++
                        if (collected.size >= targetLimit) break
                    }
                }
                if (added == 0) break
            }
            val legacyOutcome = if (collected.isNotEmpty()) KugouResult.Success(collected) else firstOutcome
            if (legacyOutcome is KugouResult.Success) return@withContext legacyOutcome
            // Prefer the v3 answer when it was a successful empty response or
            // failed; otherwise report the legacy result.
            val primary = v3Outcome
            if (primary is KugouResult.Empty || primary is KugouResult.Failed) {
                return@withContext primary
            }
            return@withContext legacyOutcome ?: KugouResult.Empty("歌单为空")
        }
        when (val outcome = v3Outcome) {
            is KugouResult.Success, is KugouResult.Failed, is KugouResult.Empty -> outcome
            is KugouResult.NotLoggedIn -> KugouResult.NotLoggedIn
            null -> fetchFailure?.let { KugouResult.Failed(it) }
                ?: KugouResult.Empty("未找到歌单或歌单为空")
        }
    }

    /** Legacy list-returning API; failures are logged and yield an empty list. */
    suspend fun getUserPlaylistTracks(globalCollectionId: String, limit: Int = 2000): List<KugouTrack> {
        return when (val result = getUserPlaylistTracksResult(globalCollectionId, limit)) {
            is KugouResult.Success -> result.data
            KugouResult.NotLoggedIn -> emptyList()
            is KugouResult.Failed -> {
                DebugLog.w("KugouPlaylist", "getUserPlaylistTracks failed: ${result.error.describe()}")
                emptyList()
            }
            is KugouResult.Empty -> emptyList()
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
        return kugouTokenRefreshDue(creds.lastTokenRefresh, System.currentTimeMillis())
    }

    /**
     * Refreshes the Concept Edition login token using Kugou's
     * `login_by_token` protocol (the lite app uses `/v4/login_by_token`).
     * Upstream serves this one endpoint over plain HTTP, so the manifest's
     * network security config allows cleartext only for this host.
     */
    suspend fun refreshLoginToken(): KugouTokenRefreshResult =
        tokenRefreshMutex.withLock { refreshLoginTokenLocked(KugouConceptStore.state.value) }

    /**
     * Single-flight refresh bound to the credentials it started with: a
     * response that arrives after logout/account switch is discarded instead
     * of writing the old token back.
     */
    private suspend fun refreshLoginTokenLocked(
        creds: KugouConceptStore.Credentials,
    ): KugouTokenRefreshResult = withContext(Dispatchers.IO) {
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
        val result = executeGatewayResult(
            baseUrl = LOGIN_USER_BASE,
            path = LOGIN_TOKEN_PATH,
            method = "POST",
            jsonBody = payload,
            routerHost = "login.user.kugou.com",
            creds = creds,
        )
        val body = result.body
        if (body.isNullOrBlank()) {
            val suffix = result.httpStatus?.let { "（HTTP $it）" }.orEmpty()
            return@withContext KugouTokenRefreshResult(false, "登录刷新请求失败$suffix")
        }
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return@withContext KugouTokenRefreshResult(false, "登录刷新响应解析失败")
        if (root.optInt("status", 0) != 1) {
            val code = root.optInt("error_code", 0).takeIf { it != 0 }
                ?: root.optInt("errcode", 0).takeIf { it != 0 }
                ?: result.errorCode?.takeIf { it != 0 }
                ?: root.optInt("status", 0)
            val msg = root.optString("error_msg").ifBlank { root.optString("msg") }
            val authInvalid = code == 20017 || code == 20018 || result.authInvalid
            return@withContext KugouTokenRefreshResult(
                false,
                "登录令牌刷新失败（$code）" +
                    (if (msg.isNotBlank()) "：$msg" else "") +
                    (if (authInvalid) "，请重新登录" else ""),
                authInvalid,
            )
        }
        val data = root.optJSONObject("data")
            ?: return@withContext KugouTokenRefreshResult(false, "登录刷新未返回账号信息")
        var token = data.optString("token").trim()
        var userid = data.optString("userid").trim().ifBlank { creds.userid }
        // null = field absent (keep the old value); explicit 0/"" clears an
        // expired VIP state after a refresh.
        var vipType: Int? = if (data.has("vip_type")) data.optInt("vip_type", 0) else null
        var vipToken: String? = if (data.has("vip_token")) data.optString("vip_token").trim() else null
        val secu = data.optString("secu_params").trim()
        if (secu.isNotBlank()) {
            val decrypted = aesDecryptWithGeneratedKey(secu, paramsKey)
            if (decrypted != null) {
                val secuJson = runCatching { JSONObject(decrypted) }.getOrNull()
                if (secuJson != null) {
                    token = secuJson.optString("token").trim().ifBlank { token }
                    userid = secuJson.optString("userid").trim().ifBlank { userid }
                    if (secuJson.has("vip_type")) vipType = secuJson.optInt("vip_type", 0)
                    if (secuJson.has("vip_token")) vipToken = secuJson.optString("vip_token").trim()
                } else if (decrypted.isNotBlank()) {
                    // Reference: plain-text secu_params replaces data.token.
                    token = decrypted
                }
            }
        }
        if (token.isBlank()) {
            return@withContext KugouTokenRefreshResult(false, "登录刷新未返回新令牌")
        }
        val current = KugouConceptStore.state.value
        if (!current.isLoggedIn || current.userid != creds.userid || current.token != creds.token) {
            return@withContext KugouTokenRefreshResult(false, "登录状态已变化，已丢弃刷新结果")
        }
        KugouConceptStore.applyTokenRefresh(
            token = token,
            userid = userid,
            vipType = vipType ?: 0,
            vipToken = vipToken.orEmpty(),
            vipTypePresent = vipType != null,
            vipTokenPresent = vipToken != null,
        )
        KugouTokenRefreshResult(true, "登录令牌已刷新")
    }

    /**
     * Keeps the Kugou token fresh before source requests. This is intentionally
     * independent of whether daily auto check-in is enabled. Concurrent callers
     * share one refresh instead of rotating the token twice.
     */
    suspend fun ensureFreshLoginToken(force: Boolean = false): KugouTokenRefreshResult? {
        val snapshot = KugouConceptStore.state.value
        if (!snapshot.isLoggedIn) return null
        if (!force && !tokenRefreshDue(snapshot)) return null
        return tokenRefreshMutex.withLock {
            val current = KugouConceptStore.state.value
            if (!current.isLoggedIn) return@withLock null
            if (!force && !tokenRefreshDue(current)) return@withLock null
            refreshLoginTokenLocked(current)
        }
    }

    /**
     * Registers a valid device `dfid` with Kugou's risk service when the stored
     * `dfid` is still `"-"`. Without a real `dfid`, `/youth/v1/ad/play_report`
     * and `/youth/v2/report/listen_song` frequently fail with parameter or
     * anti-fraud rejections.
     */
    private fun ensureRegisteredDfid(creds: KugouConceptStore.Credentials): KugouConceptStore.Credentials {
        if (creds.dfid.isNotBlank() && creds.dfid != "-") return creds
        val mid = kugouNormalizeMid(creds.mid)
        val payload = JSONObject().apply {
            put("mid", mid)
            put("uuid", "-")
            put("appid", KUGOU_LITE_APPID)
            put("userid", creds.userid.ifBlank { "0" })
        }.toString()
        val encoded = android.util.Base64.encodeToString(
            payload.toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP,
        )
        val resp = executeGatewayResult(
            baseUrl = "https://userservice.kugou.com",
            path = "/risk/v3/r_register_dev",
            method = "POST",
            extraParams = mapOf(
                "platid" to "4",
                "mid" to mid,
                "userid" to creds.userid.ifBlank { "0" },
            ),
            jsonBody = encoded,
            creds = creds,
        )
        val newDfid = resp.body?.let { raw ->
            runCatching {
                val root = JSONObject(raw)
                val data = root.optJSONObject("data")
                data?.optString("dfid").orEmpty()
                    .ifBlank { root.optString("dfid") }
                    .trim()
            }.getOrNull()
        }.orEmpty()
        if (newDfid.isNotBlank() && newDfid != "-") {
            KugouConceptStore.updateDfid(newDfid)
            return KugouConceptStore.state.value
        }
        return creds
    }

    /**
     * Kugou Concept Edition daily VIP claim:
     * 1. ensure a registered `dfid` and refresh the weekly login token when due;
     * 2. report a listened song + claim daily listen/upgrade VIP rewards;
     * 3. claim up to eight ad rewards at `/youth/v1/ad/play_report` with the
     *    DiscoveryDRADProtocol UA, live progress callbacks, and token/transient retries;
     * 4. read `/v1/get_union_vip` for the actual expiry.
     */
    suspend fun claimDailyVip(
        onProgress: ((String) -> Unit)? = null,
    ): KugouCheckInResult = claimMutex.withLock {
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
        onProgress?.invoke("正在校验酷狗设备与登录态…")
        ensureFreshLoginToken()?.let { refresh ->
            if (refresh.authInvalid) {
                KugouConceptStore.recordFailure(refresh.message)
                return@withContext KugouCheckInResult(false, refresh.message, today)
            }
            if (!refresh.success) notes += refresh.message
        }
        var creds = ensureRegisteredDfid(KugouConceptStore.state.value)
        if (!creds.isLoggedIn) {
            return@withContext KugouCheckInResult(false, "未登录酷狗概念版（请先粘贴 Cookie 或扫码登录）", today)
        }

        onProgress?.invoke("正在领取听歌VIP…")
        val listenResp = executeGatewayResult(
            path = "/youth/v2/report/listen_song",
            method = "POST",
            extraParams = mapOf("clientver" to "10566"),
            jsonBody = JSONObject().apply { put("mixsongid", 666075191L) }.toString(),
            userAgent = LISTEN_REPORT_UA,
            creds = creds,
        )
        val listen = parseKugouRewardResult(listenResp)
        // Also trigger daily listen-song VIP recharge & upgrade reward endpoints.
        val dailyRechargeResp = executeGatewayResult(
            path = "/youth/v1/recharge/receive_vip_listen_song",
            method = "POST",
            extraParams = mapOf(
                "source_id" to "90139",
                "receive_day" to today,
            ),
            formBody = emptyMap(),
            creds = creds,
        )
        val dailyRecharge = parseKugouRewardResult(dailyRechargeResp)
        runCatching {
            executeGatewayResult(
                path = "/youth/v1/listen_song/upgrade_vip_reward",
                method = "POST",
                extraParams = mapOf(
                    "kugouid" to creds.userid,
                    "ad_type" to "1",
                ),
                formBody = emptyMap(),
                creds = creds,
            )
        }
        val listenOk = listen.status == 1 || listen.code == 130012 ||
            dailyRecharge.status == 1 || dailyRecharge.code == 130012
        notes += when {
            listen.status == 1 || dailyRecharge.status == 1 -> "听歌VIP 已领取"
            listen.code == 130012 || dailyRecharge.code == 130012 -> "听歌VIP 今日已领取"
            else -> "听歌VIP 领取失败" + listen.errorSuffix()
        }

        var adCount = 0
        var adExhausted = false
        var adRiskBlocked = false
        var adFailure: String? = null
        var tokenRefreshedOnce = false
        for (i in 1..8) {
            currentCoroutineContext().ensureActive()
            if (!sameAccount(creds)) {
                return@withContext KugouCheckInResult(false, "登录账号已变化，已中止本次签到", today)
            }
            onProgress?.invoke("广告VIP 领取中 ($i/8)…")
            var attempt = 0
            var stepDone = false
            while (attempt < 2 && !stepDone) {
                attempt++
                val now = System.currentTimeMillis()
                val adResp = executeGatewayResult(
                    path = "/youth/v1/ad/play_report",
                    method = "POST",
                    jsonBody = JSONObject().apply {
                        put("ad_id", 12307537187L)
                        put("play_start", now - 30_000L)
                        put("play_end", now)
                    }.toString(),
                    userAgent = KUGOU_AD_PLAY_REPORT_UA,
                    creds = creds,
                )
                val ad = parseKugouRewardResult(adResp)
                when {
                    ad.status == 1 -> {
                        adCount++
                        stepDone = true
                        onProgress?.invoke("广告VIP 已领取 $adCount/8，等待冷却…")
                        if (i < 8) delay(30_000L)
                    }
                    ad.code == 30002 -> {
                        adExhausted = true
                        stepDone = true
                    }
                    (ad.code == 20017 || ad.code == 20018) && !tokenRefreshedOnce -> {
                        tokenRefreshedOnce = true
                        val refreshed = ensureFreshLoginToken(force = true)
                        if (refreshed?.success == true) {
                            creds = KugouConceptStore.state.value
                            continue
                        }
                        adFailure = "广告VIP 登录态已失效，请重新登录酷狗概念版"
                        stepDone = true
                    }
                    ad.code == 20028 -> {
                        adRiskBlocked = true
                        adFailure = "广告VIP 触发酷狗风控验证（20028），建议在酷狗概念版 App 内手动看一次广告解除"
                        stepDone = true
                    }
                    adResp.httpStatus == null && attempt < 2 -> {
                        delay(1_500L)
                        continue
                    }
                    else -> {
                        adFailure = "广告VIP 第${i}次领取失败" + ad.errorSuffix()
                        stepDone = true
                    }
                }
            }
            if (adExhausted || adFailure != null) break
        }
        when {
            adExhausted && adCount == 0 -> notes += "今日广告VIP次数已用光"
            adExhausted -> notes += "广告VIP 已领取 $adCount/8（今日次数已用光）"
            adCount > 0 -> notes += "广告VIP 已领取 $adCount/8"
        }
        adFailure?.let { notes += it }

        // Read the real union-VIP state. Only a confirmed VIP keeps a non-zero
        // vipType; an expired account must not stay "VIP".
        var resolvedVipType = creds.vipType
        val vipResp = executeGatewayResult(
            baseUrl = "https://kugouvip.kugou.com",
            path = "/v1/get_union_vip",
            method = "GET",
            extraParams = mapOf(
                "busi_type" to "concept",
                "opt_product_types" to "dvip,qvip",
                "product_type" to "svip",
            ),
            creds = creds,
        )
        vipResp.body?.takeIf { vipResp.isSuccess }?.let { resp ->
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

        // If listen VIP succeeded and ad VIP hit risk control (20028), treat as
        // partial success so daily listen VIP is still recorded instead of looping.
        val allDone = kugouIsDailyVipComplete(listenOk, adCount, adExhausted, adFailure) ||
            (listenOk && adRiskBlocked)
        val summary = notes.joinToString(" · ").ifBlank { "已完成签到请求" }
        if (!sameAccount(creds)) {
            return@withContext KugouCheckInResult(false, "登录账号已变化，已丢弃本次签到结果", today)
        }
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

    /**
     * Verifies a token/userid pair against Kugou before it is saved.
     *
     * Uses the authenticated `/v1/user_verify` endpoint with the same Android
     * signature as the rest of the client. The supplied pair is sent in a
     * request-local snapshot; the store is not modified. Tokens never appear
     * in the gateway log line.
     */
    suspend fun verifyLogin(token: String, userid: String): KugouLoginVerification =
        withContext(Dispatchers.IO) {
            val cleanToken = token.trim()
            val cleanUid = userid.trim()
            if (cleanToken.isBlank() || cleanUid.isBlank() || cleanUid == "0") {
                return@withContext KugouLoginVerification.Invalid(0, "缺少 token 或 userid")
            }
            val current = KugouConceptStore.state.value
            val creds = current.copy(token = cleanToken, userid = cleanUid)
            val result = executeGatewayResult(
                path = "/v1/user_verify",
                method = "GET",
                extraParams = mapOf("module_id" to "51"),
                routerHost = "trackercdngz.kugou.com",
                creds = creds,
            )
            parseKugouLoginVerification(result, expectedUserid = cleanUid)
        }

    /** Verifies the credentials currently in [KugouConceptStore]. */
    suspend fun verifyCurrentLogin(): KugouLoginVerification {
        val creds = KugouConceptStore.state.value
        if (!creds.isLoggedIn) return KugouLoginVerification.Invalid(0, "未登录酷狗概念版")
        return verifyLogin(creds.token, creds.userid)
    }
}
