package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Encrypted credential & configuration store for Soda Music (汽水音乐 / Luna).
 */
object SodaMusicStore {
    private const val PREF_ENC = "nightingale_soda_music"
    private const val PREF_PLAIN = "nightingale_soda_music_plain"
    private const val KEY_COOKIE = "cookie"
    private const val KEY_PROXY = "proxy_base"
    private const val KEY_NICKNAME = "nickname"
    private const val KEY_AUTO_CHECKIN = "auto_checkin"
    private const val KEY_LAST_DAY = "last_day"
    private const val KEY_LAST_MSG = "last_msg"
    private const val KEY_IID = "install_id"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_CDID = "cdid"
    private const val KEY_DEVICE_TOKEN = "device_token"
    private const val KEY_SSID = "ssid"

    private var prefs: SharedPreferences? = null

    data class Config(
        val cookie: String = "",
        val customBaseUrl: String = "",
        val nickname: String = "",
        val autoCheckInEnabled: Boolean = true,
        val lastCheckInDay: String = "",
        val lastCheckInMessage: String = "",
        val installId: String = "",
        val deviceId: String = "",
        val cdid: String = "",
        val deviceToken: String = "",
        val ssid: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = sodaIsSessionCookie(cookie)
    }

    private val _state = MutableStateFlow(Config())
    val state: StateFlow<Config> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
        prefs = store
        _state.value = Config(
            cookie = store.getString(KEY_COOKIE, "").orEmpty(),
            customBaseUrl = store.getString(KEY_PROXY, "").orEmpty(),
            nickname = store.getString(KEY_NICKNAME, "").orEmpty(),
            autoCheckInEnabled = store.getBoolean(KEY_AUTO_CHECKIN, true),
            lastCheckInDay = store.getString(KEY_LAST_DAY, "").orEmpty(),
            lastCheckInMessage = store.getString(KEY_LAST_MSG, "").orEmpty(),
            installId = store.getString(KEY_IID, "").orEmpty(),
            deviceId = store.getString(KEY_DEVICE_ID, "").orEmpty(),
            cdid = store.getString(KEY_CDID, "").orEmpty(),
            deviceToken = store.getString(KEY_DEVICE_TOKEN, "").orEmpty(),
            ssid = store.getString(KEY_SSID, "").orEmpty(),
        )
    }

    fun saveCookie(rawCookie: String, customBaseUrl: String = _state.value.customBaseUrl) {
        val clean = rawCookie.trim()
        val cleanBase = customBaseUrl.trim().trimEnd('/')
        val old = _state.value
        val accountChanged = old.cookie.isNotBlank() &&
            sodaSessionKey(old.cookie) != sodaSessionKey(clean)
        val next = old.copy(
            cookie = clean,
            customBaseUrl = cleanBase,
            nickname = if (accountChanged) "" else old.nickname,
            lastCheckInDay = if (accountChanged) "" else old.lastCheckInDay,
            lastCheckInMessage = if (accountChanged) "" else old.lastCheckInMessage,
        )
        _state.value = next
        prefs?.edit()
            ?.putString(KEY_COOKIE, clean)
            ?.putString(KEY_PROXY, cleanBase)
            ?.putString(KEY_NICKNAME, next.nickname)
            ?.putString(KEY_LAST_DAY, next.lastCheckInDay)
            ?.putString(KEY_LAST_MSG, next.lastCheckInMessage)
            ?.apply()
        if (accountChanged) SodaMusicClient.resetFeedState()
    }

    /**
     * Stable per-install id used as the passport `iid`. The same value must be
     * pinned for a QR creation and all its polls; a persisted value also avoids
     * sharing one hard-coded iid across every device (which triggers risk
     * control / error 7).
     */
    fun installId(): String {
        val existing = _state.value.installId
        if (existing.isNotBlank()) return existing
        val generated = generateInstallId()
        _state.value = _state.value.copy(installId = generated)
        prefs?.edit()?.putString(KEY_IID, generated)?.apply()
        return generated
    }

    private fun generateInstallId(): String {
        val random = java.security.SecureRandom()
        val value = 1_000_000_000_000_000L + (random.nextLong() and Long.MAX_VALUE) % 9_000_000_000_000_000L
        return value.toString()
    }

    /** Stable desktop-client cdid used by the official device registration payload. */
    fun cdid(): String {
        val existing = _state.value.cdid
        if (existing.isNotBlank()) return existing
        val generated = java.util.UUID.randomUUID().toString()
        _state.value = _state.value.copy(cdid = generated)
        prefs?.edit()?.putString(KEY_CDID, generated)?.apply()
        return generated
    }

    fun saveDeviceIdentity(
        deviceId: String,
        installId: String,
        cdid: String,
        deviceToken: String,
        ssid: String,
    ) {
        val next = _state.value.copy(
            deviceId = deviceId.trim(),
            installId = installId.trim(),
            cdid = cdid.trim(),
            deviceToken = deviceToken.trim(),
            ssid = ssid.trim(),
        )
        _state.value = next
        prefs?.edit()
            ?.putString(KEY_DEVICE_ID, next.deviceId)
            ?.putString(KEY_IID, next.installId)
            ?.putString(KEY_CDID, next.cdid)
            ?.putString(KEY_DEVICE_TOKEN, next.deviceToken)
            ?.putString(KEY_SSID, next.ssid)
            ?.apply()
    }

    fun setAutoCheckInEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(autoCheckInEnabled = enabled)
        prefs?.edit()?.putBoolean(KEY_AUTO_CHECKIN, enabled)?.apply()
    }

    fun recordCheckIn(day: String, message: String, nickname: String = _state.value.nickname) {
        _state.value = _state.value.copy(
            lastCheckInDay = day,
            lastCheckInMessage = message,
            nickname = nickname,
        )
        prefs?.edit()
            ?.putString(KEY_LAST_DAY, day)
            ?.putString(KEY_LAST_MSG, message)
            ?.putString(KEY_NICKNAME, nickname)
            ?.apply()
    }

    fun clear() {
        val old = _state.value
        val auto = old.autoCheckInEnabled
        _state.value = Config(
            autoCheckInEnabled = auto,
            installId = old.installId,
            deviceId = old.deviceId,
            cdid = old.cdid,
            deviceToken = old.deviceToken,
            ssid = old.ssid,
        )
        // Keep the user's switch across clears; the old `clear()` reset it
        // to the default on the next launch.
        prefs?.edit()
            ?.clear()
            ?.putBoolean(KEY_AUTO_CHECKIN, auto)
            ?.putString(KEY_IID, old.installId)
            ?.putString(KEY_DEVICE_ID, old.deviceId)
            ?.putString(KEY_CDID, old.cdid)
            ?.putString(KEY_DEVICE_TOKEN, old.deviceToken)
            ?.putString(KEY_SSID, old.ssid)
            ?.apply()
        SodaMusicClient.resetFeedState()
    }
}

/** Cookie names that actually identify a logged-in Douyin/Qishui session. */
private fun sodaIsSessionCookie(raw: String): Boolean {
    if (raw.isBlank()) return false
    val names = HashSet<String>()
    raw.split(';').forEach { part ->
        val idx = part.indexOf('=')
        if (idx <= 0) return@forEach
        val name = part.substring(0, idx).trim().lowercase(Locale.ROOT)
        val value = part.substring(idx + 1).trim()
        if (value.isNotBlank()) names += name
    }
    return listOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard").any { it in names }
}

internal fun sodaHasSessionCookie(raw: String): Boolean = sodaIsSessionCookie(raw)

internal fun sodaCookieValue(raw: String, key: String): String {
    val wanted = key.lowercase(Locale.ROOT)
    raw.split(';').forEach { part ->
        val idx = part.indexOf('=')
        if (idx > 0 && part.substring(0, idx).trim().lowercase(Locale.ROOT) == wanted) {
            return part.substring(idx + 1).trim()
        }
    }
    return ""
}

internal fun sodaSessionKey(raw: String): String =
    listOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard")
        .map { sodaCookieValue(raw, it) }
        .firstOrNull { it.isNotBlank() }
        .orEmpty()

data class SodaTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    val directPlayUrl: String? = null,
)

data class SodaStream(
    val url: String,
    val codec: String = "aac",
    val bitrateKbps: Int = 192,
    val isLossless: Boolean = false,
    val durationSec: Int = 0,
    val sizeBytes: Long = 0L,
    val isPreview: Boolean = false,
)

data class SodaSession(
    val id: String,
    val nickname: String,
    val isVip: Boolean,
    val vipStage: String,
)

data class SodaSearchResult(
    val tracks: List<SodaTrack>,
    val error: String? = null,
    val requiresLogin: Boolean = false,
    val rateLimited: Boolean = false,
)

data class SodaUserPlaylistsResult(
    val playlists: List<SodaPlaylist>,
    val error: String? = null,
    val requiresLogin: Boolean = false,
    val rateLimited: Boolean = false,
)

data class SodaPlaylistTracksResult(
    val playlistId: String,
    val title: String? = null,
    val tracks: List<SodaTrack>,
    val nextCursor: String = "",
    val hasMore: Boolean = false,
    val total: Int = 0,
    val error: String? = null,
    val requiresLogin: Boolean = false,
    val rateLimited: Boolean = false,
)

/**
 * One in-flight QR login. [cookies] is the isolated cookie jar for this QR
 * attempt (never the app-wide CookieManager), and [initialCookies] is the
 * snapshot used to tell a newly issued session cookie from stale ones.
 */
data class SodaQrLoginHandle(
    val token: String,
    val scanContent: String,
    val iid: String,
    val cookies: Map<String, String>,
    val initialCookies: Map<String, String> = cookies,
    val expiresAtSec: Long = 0L,
    val deviceId: String = "",
    val cdid: String = "",
)

data class SodaQrCreateResult(
    val handle: SodaQrLoginHandle? = null,
    val error: String = "",
)

data class SodaQrPollResult(
    val status: SodaQrStatus,
    val cookies: Map<String, String> = emptyMap(),
    val session: SodaSession? = null,
    val message: String = "",
)

/**
 * Soda Music (汽水音乐 / ByteDance Luna) Kotlin client.
 *
 * Open-source protocol references:
 * - `lladlam/MeloX-Android` (`docs/QISHUI.md`): `/luna/pc/search/track`, `feed/song-tab`, `playlist/detail`
 * - `DaviRain-Su/mygo-music-qishui` & `lane128/mygo-music-qishui`: `url_cover` CDN resolution
 *   (`~c5_400x400.jpg`), `video_model.video_list` parsing, and `spade_a` key transport decoding.
 *
 * Includes resilient playback fallback to domestic lossless sources (Netease / Kugou Concept)
 * whenever an unauthenticated guest session encounters ByteDance anti-bot risk gating.
 */
object SodaMusicClient {

    private const val DEFAULT_API_HOST = "https://api.qishui.com"
    private const val FALLBACK_API_HOST = "https://beta-luna.douyin.com"
    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val LUNA_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) SodaMusic/3.7.0 Chrome/120.0.0.0 Safari/537.36"
    private const val PC_UA = "LunaPC/3.7.0(official)"
    private const val PASSPORT_UA = "LunaPC/3.7.0(official)"
    private const val APP_UA = "Luna/19.1.0 Android"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val BEIJING_ZONE = ZoneId.of("Asia/Shanghai")
    private val DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val passportClient by lazy {
        Http.transportClient.newBuilder().followRedirects(false).build()
    }
    private val feedStates = ConcurrentHashMap<String, SodaFeedState>()
    private val feedLock = Any()
    @Volatile
    private var activeFeedIdentity: String? = null

    /** Clears per-account/mode feed cursors; called on account switch or logout. */
    fun resetFeedState() {
        synchronized(feedLock) {
            feedStates.clear()
            activeFeedIdentity = null
        }
    }

    private fun apiBase(): String =
        SodaMusicStore.state.value.customBaseUrl.takeIf { it.startsWith("http") } ?: DEFAULT_API_HOST

    /** Headers used when playback fetches a ByteDance/Soda CDN stream. */
    fun streamHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "LunaPC/3.7.0(452316191)",
        "Accept-Encoding" to "identity",
    )

    private data class LunaResult(
        val body: String?,
        val httpCode: Int = 0,
        val error: String? = null,
    )

    private fun executeLuna(
        path: String,
        query: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        hostOverride: String? = null,
        cookieOverride: String? = null,
        userAgent: String = PC_UA,
    ): LunaResult {
        val base = hostOverride ?: apiBase()
        // The official PC client sends its device identity and version on
        // every non-H5 request. Missing these fields is what made search and
        // post-login /luna/pc/me look like a suspicious old client.
        val common = if (path.startsWith("/luna/h5/")) {
            emptyMap()
        } else {
            val current = SodaMusicStore.state.value
            linkedMapOf(
                "aid" to SODA_AID,
                "app_name" to "luna_pc",
                "region" to "cn",
                "geo_region" to "cn",
                "os_region" to "cn",
                "sim_region" to "",
                "device_id" to current.deviceId,
                "cdid" to SodaMusicStore.cdid(),
                "iid" to SodaMusicStore.installId(),
                "version_name" to "3.7.0",
                "version_code" to "3.7.0",
                "channel" to "official",
                "build_mode" to "master",
                "network_carrier" to "",
                "ac" to "wifi",
                "tz_name" to "Asia/Shanghai",
                "resolution" to "",
                "device_platform" to "windows",
                "device_type" to "Windows",
                "os_version" to "Windows 10 Pro",
                "fp" to current.deviceId,
            )
        }
        val mergedQuery = common + query
        val url = runCatching {
            "$base$path".toHttpUrl().newBuilder().apply {
                mergedQuery.forEach { (k, v) -> addQueryParameter(k, v) }
            }.build()
        }.getOrElse {
            return LunaResult(null, error = "汽水音乐请求地址无效")
        }
        val cookie = cookieOverride ?: SodaMusicStore.state.value.cookie
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, text/plain, */*")
            .header("x-luna-is-local-user", if (cookie.isNotBlank()) "1" else "0")
        if (cookie.isNotBlank()) {
            reqBuilder.header("Cookie", cookie)
        }
        if (jsonBody != null) {
            reqBuilder.post(jsonBody.toRequestBody(JSON_MEDIA))
            reqBuilder.header("X-SS-STUB", md5Hex(jsonBody).uppercase(Locale.ROOT))
        } else {
            reqBuilder.get()
        }
        return try {
            Http.apiClient.newCall(reqBuilder.build()).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    LunaResult(null, resp.code, "汽水音乐请求失败：HTTP ${resp.code}")
                } else {
                    LunaResult(
                        body = text.takeIf { it.isNotBlank() },
                        httpCode = resp.code,
                        error = if (text.isBlank()) "汽水音乐返回了空响应（HTTP ${resp.code}）" else null,
                    )
                }
            }
        } catch (e: Exception) {
            LunaResult(null, error = e.message?.takeIf { it.isNotBlank() } ?: "汽水音乐网络请求失败")
        }
    }

    private fun requestLuna(
        path: String,
        query: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        hostOverride: String? = null,
        cookieOverride: String? = null,
        userAgent: String = PC_UA,
    ): String? = executeLuna(
        path = path,
        query = query,
        jsonBody = jsonBody,
        hostOverride = hostOverride,
        cookieOverride = cookieOverride,
        userAgent = userAgent,
    ).body

    private fun lunaWithFallback(
        path: String,
        query: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        cookieOverride: String? = null,
        userAgent: String = PC_UA,
    ): LunaResult {
        val first = executeLuna(
            path = path,
            query = query,
            jsonBody = jsonBody,
            cookieOverride = cookieOverride,
            userAgent = userAgent,
        )
        if (first.body != null) return first
        return executeLuna(
            path = path,
            query = query,
            jsonBody = jsonBody,
            hostOverride = FALLBACK_API_HOST,
            cookieOverride = cookieOverride,
            userAgent = userAgent,
        )
    }

    private fun md5Hex(value: String): String =
        java.security.MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * Searches Soda Music tracks via the official anonymous endpoint
     * `/luna/search/track` (the pc variant returns 200 + 0 bytes, and
     * `debug_params` must never be sent). The detailed overload exposes the
     * explicit login/risk error instead of silently returning an empty list.
     */
    suspend fun searchTracks(query: String, limit: Int = 20): List<SodaTrack> =
        searchTracksResult(query, limit).tracks

    suspend fun searchTracksResult(query: String, limit: Int = 20): SodaSearchResult =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isBlank()) return@withContext SodaSearchResult(emptyList())
            ensureDeviceIdentity()
            val params = buildSodaSearchQuery(
                query = q,
                cursor = "0",
                searchId = UUID.randomUUID().toString(),
            )
            var result = executeLuna("/luna/search/track", query = params)
            if (result.body == null) {
                currentCoroutineContext().ensureActive()
                result = executeLuna(
                    "/luna/search/track",
                    query = params,
                    hostOverride = FALLBACK_API_HOST,
                )
            }
            val raw = result.body ?: return@withContext SodaSearchResult(
                tracks = emptyList(),
                error = result.error ?: "汽水音乐搜索未返回数据（可能触发风控或需要登录）",
            )
            val parsed = parseSodaSearchResponse(raw)
            val error = parsed.error
            SodaSearchResult(
                tracks = parsed.tracks.take(limit),
                error = error?.message,
                requiresLogin = error?.requiresLogin == true,
                rateLimited = error?.riskControlled == true,
            )
        }

    /**
     * Fetches the logged-in account's playlists (`/luna/pc/me/playlist`).
     * The result distinguishes an empty library from an API/login error.
     */
    suspend fun getUserPlaylists(): SodaUserPlaylistsResult = withContext(Dispatchers.IO) {
        ensureDeviceIdentity()
        val cookie = SodaMusicStore.state.value.cookie
        if (!SodaMusicStore.isLoggedIn) {
            return@withContext SodaUserPlaylistsResult(
                playlists = emptyList(),
                error = "请先登录汽水音乐",
                requiresLogin = true,
            )
        }
        val result = lunaWithFallback(
            path = "/luna/pc/me/playlist",
            query = buildSodaUserPlaylistsQuery(SodaMusicStore.installId()),
            cookieOverride = cookie,
            userAgent = PC_UA,
        )
        val raw = result.body ?: return@withContext SodaUserPlaylistsResult(
            playlists = emptyList(),
            error = result.error ?: "汽水音乐歌单请求失败",
        )
        val parsed = parseSodaUserPlaylistsResponse(raw)
        val error = parsed.error
        SodaUserPlaylistsResult(
            playlists = parsed.playlists,
            error = error?.message,
            requiresLogin = error?.requiresLogin == true,
            rateLimited = error?.riskControlled == true,
        )
    }

    /**
     * Fetches a playlist's tracks (`POST /luna/playlist/detail`).
     * Works for public playlists and, with the account cookie, for the
     * personal "我喜欢的音乐" playlist (`type=1`). Pass the returned
     * [SodaPlaylistTracksResult.nextCursor] back as [cursor] for more pages.
     */
    suspend fun getPlaylistTracks(
        playlistId: String,
        limit: Int = 100,
        cursor: String = "",
    ): SodaPlaylistTracksResult = withContext(Dispatchers.IO) {
        ensureDeviceIdentity()
        val id = playlistId.trim()
        if (id.isBlank()) {
            return@withContext SodaPlaylistTracksResult(
                playlistId = id,
                tracks = emptyList(),
                error = "歌单 ID 为空",
            )
        }
        val count = limit.coerceIn(1, 200)
        val body = buildSodaPlaylistDetailBody(id, count, cursor)
        // Reference app clients POST app routes to beta-luna.douyin.com; fall
        // back to the public API host when that host is unreachable.
        var result = executeLuna(
            path = "/luna/playlist/detail",
            jsonBody = body,
            hostOverride = FALLBACK_API_HOST,
            userAgent = APP_UA,
        )
        if (result.body == null) {
            currentCoroutineContext().ensureActive()
            result = executeLuna(
                path = "/luna/playlist/detail",
                jsonBody = body,
                userAgent = APP_UA,
            )
        }
        val raw = result.body ?: return@withContext SodaPlaylistTracksResult(
            playlistId = id,
            tracks = emptyList(),
            error = result.error ?: "汽水音乐歌单详情请求失败",
        )
        val parsed = parseSodaPlaylistDetailResponse(raw, requestedCursor = cursor)
        val error = parsed.error
        SodaPlaylistTracksResult(
            playlistId = id,
            title = parsed.title,
            tracks = parsed.tracks,
            nextCursor = parsed.nextCursor,
            hasMore = parsed.hasMore,
            total = parsed.total,
            error = error?.message,
            requiresLogin = error?.requiresLogin == true,
            rateLimited = error?.riskControlled == true,
        )
    }

    /**
     * Walks cursor pagination on `/luna/playlist/detail` until exhausted or
     * [maxTracks] is reached (capped at 25 pages). Deduplicates by track ID.
     */
    suspend fun getAllPlaylistTracks(
        playlistId: String,
        maxTracks: Int = 2000,
    ): SodaPlaylistTracksResult = withContext(Dispatchers.IO) {
        val target = maxTracks.coerceAtLeast(1)
        val collected = ArrayList<SodaTrack>()
        val seenIds = HashSet<String>()
        var cursor = ""
        var title: String? = null
        var total = 0
        var lastResult: SodaPlaylistTracksResult? = null

        for (page in 1..25) {
            currentCoroutineContext().ensureActive()
            val prevCursor = cursor
            val res = getPlaylistTracks(
                playlistId = playlistId,
                limit = minOf(100, target - collected.size),
                cursor = prevCursor,
            )
            lastResult = res
            if (title.isNullOrBlank() && !res.title.isNullOrBlank()) title = res.title
            if (total == 0 && res.total > 0) total = res.total

            if (page == 1 && res.tracks.isEmpty() && !res.error.isNullOrBlank()) {
                return@withContext res
            }

            var added = 0
            for (track in res.tracks) {
                if (seenIds.add(track.id)) {
                    collected += track
                    added++
                    if (collected.size >= target) break
                }
            }

            if (collected.size >= target ||
                !res.hasMore ||
                res.nextCursor.isBlank() ||
                res.nextCursor == prevCursor ||
                added == 0
            ) {
                return@withContext SodaPlaylistTracksResult(
                    playlistId = playlistId.trim(),
                    title = title,
                    tracks = collected,
                    nextCursor = res.nextCursor,
                    hasMore = res.hasMore && collected.size >= target,
                    total = maxOf(total, collected.size),
                    error = if (collected.isEmpty()) res.error else null,
                    requiresLogin = if (collected.isEmpty()) res.requiresLogin else false,
                    rateLimited = if (collected.isEmpty()) res.rateLimited else false,
                )
            }
            cursor = res.nextCursor
        }

        SodaPlaylistTracksResult(
            playlistId = playlistId.trim(),
            title = title,
            tracks = collected,
            nextCursor = cursor,
            hasMore = lastResult?.hasMore == true,
            total = maxOf(total, collected.size),
        )
    }

    /** Fetches Soda Music recommendation feed (`/luna/pc/feed/song-tab`: default / familiar / fresh). */
    suspend fun getRecommendationFeed(mode: String = "default", limit: Int = 20): List<SodaTrack> =
        withContext(Dispatchers.IO) {
            ensureDeviceIdentity()
            val accountKey = sodaSessionKey(SodaMusicStore.state.value.cookie).ifBlank { "guest" }
            val key = "$accountKey|$mode"
            val state = synchronized(feedLock) {
                if (activeFeedIdentity != accountKey) {
                    feedStates.clear()
                    activeFeedIdentity = accountKey
                }
                sodaFeedStateFor(feedStates[key], accountKey, mode)
            }
            val body = buildSodaFeedRequestBody(state)
            val result = lunaWithFallback(
                path = "/luna/pc/feed/song-tab",
                jsonBody = body,
            )
            val raw = result.body
            if (raw == null) {
                synchronized(feedLock) { feedStates.remove(key) }
                return@withContext emptyList()
            }
            val parsed = parseSodaFeedResponse(raw)
            if (parsed.error != null || parsed.tracks.isEmpty()) {
                synchronized(feedLock) { feedStates.remove(key) }
                return@withContext emptyList()
            }
            val tracks = parsed.tracks.take(limit)
            synchronized(feedLock) {
                if (activeFeedIdentity == accountKey) {
                    feedStates[key] = advanceSodaFeedState(
                        state = state,
                        returnedTrackIds = parsed.tracks.map { it.id },
                    )
                }
            }
            tracks
        }

    /**
     * Resolves a Soda Music stream URL.
     *
     * When logged in with [preferLossless], tries `/luna/pc/track_v2` first so
     * active VIP/畅听 accounts receive higher-bitrate / lossless streams, then
     * falls back to public `/luna/h5/track_v2` and `/luna/h5/seo_track`.
     */
    suspend fun resolveStream(
        trackId: String,
        fallbackTitle: String = "",
        fallbackArtist: String = "",
        preferLossless: Boolean = true,
        expectedDurationSec: Int = 0,
    ): SodaStream? = withContext(Dispatchers.IO) {
        val h5Query = buildSodaH5TrackQuery(trackId)
        val tryPcFirst = SodaMusicStore.isLoggedIn && preferLossless
        if (tryPcFirst) {
            val pcRaw = lunaWithFallback(
                path = "/luna/pc/track_v2",
                query = mapOf("track_id" to trackId),
            ).body
            if (pcRaw != null) {
                extractDirectStream(pcRaw, preferLossless, expectedDurationSec)?.let { return@withContext it }
            }
            currentCoroutineContext().ensureActive()
        }
        val h5Raw = lunaWithFallback(
            path = "/luna/h5/track_v2",
            query = h5Query,
            cookieOverride = "",
            userAgent = WEB_UA,
        ).body
        if (h5Raw != null) {
            extractDirectStream(h5Raw, preferLossless, expectedDurationSec)?.let { return@withContext it }
        }
        currentCoroutineContext().ensureActive()
        if (!tryPcFirst) {
            val pcRaw = lunaWithFallback(
                path = "/luna/pc/track_v2",
                query = mapOf("track_id" to trackId),
            ).body
            if (pcRaw != null) {
                extractDirectStream(pcRaw, preferLossless, expectedDurationSec)?.let { return@withContext it }
            }
            currentCoroutineContext().ensureActive()
        }
        val h5SeoRaw = lunaWithFallback(
            path = "/luna/h5/seo_track",
            query = h5Query,
            cookieOverride = "",
            userAgent = WEB_UA,
        ).body
        h5SeoRaw?.let { extractDirectStream(it, preferLossless, expectedDurationSec) }
            ?.takeIf { !it.isPreview }
    }

    /*
     * --- QR login ---
     * Flow adapted from MeloX-Android's QishuiApiClient and the
     * guowenye/qishui-api protocol notes:
     * - `GET /passport/web/get_qrcode/` with a pinned iid and is_new_login=1
     *   returns token + official qrcode_index_url (encoded verbatim)
     * - `POST /passport/web/check_qrconnect/` with the same iid and
     *   is_frontier=true; the response can carry the login cookie together
     *   with error_code=7, so a newly issued session cookie wins
     * - after confirmation follow trusted qishui.com/douyin.com callbacks,
     *   verify with `/luna/pc/me`, then persist via SodaMusicStore.saveCookie
     */
    private data class SodaDeviceIdentity(
        val deviceId: String,
        val installId: String,
        val cdid: String,
    )

    private data class SodaRegisteredDevice(
        val deviceId: String,
        val installId: String,
        val deviceToken: String,
        val ssid: String,
    )

    private suspend fun ensureDeviceIdentity(): SodaDeviceIdentity = withContext(Dispatchers.IO) {
        val current = SodaMusicStore.state.value
        val cdid = SodaMusicStore.cdid()
        if (current.deviceId.isNotBlank() && current.installId.isNotBlank() && current.cdid.isNotBlank()) {
            return@withContext SodaDeviceIdentity(current.deviceId, current.installId, current.cdid)
        }
        val registered = runCatching { registerSodaDevice(cdid, DEFAULT_API_HOST) }.getOrNull()
            ?: runCatching { registerSodaDevice(cdid, FALLBACK_API_HOST) }.getOrNull()
        val identity = if (registered != null) {
            SodaDeviceIdentity(registered.deviceId, registered.installId, cdid)
        } else {
            val iid = current.installId.ifBlank { SodaMusicStore.installId() }
            val fallbackDid = current.deviceId.ifBlank { generateFallbackDeviceId() }
            SodaDeviceIdentity(fallbackDid, iid, cdid)
        }
        SodaMusicStore.saveDeviceIdentity(
            deviceId = identity.deviceId,
            installId = identity.installId,
            cdid = identity.cdid,
            deviceToken = registered?.deviceToken ?: current.deviceToken,
            ssid = registered?.ssid ?: current.ssid,
        )
        identity
    }

    private fun generateFallbackDeviceId(): String {
        val random = java.security.SecureRandom()
        val value = 7_000_000_000_000_000L + (random.nextLong() and Long.MAX_VALUE) % 900_000_000_000_000L
        return value.toString()
    }

    private suspend fun registerSodaDevice(
        cdid: String,
        host: String = DEFAULT_API_HOST,
    ): SodaRegisteredDevice? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val header = JSONObject().apply {
                put("device_id", "")
                put("install_id", "")
                put("os", "Windows")
                put("device_platform", "PC")
                put("sdk_version", "1.0")
                put("sdk_version_code", 1)
                put("aid", 386088)
                put("mc", "00:00:00:00:00:00")
                put("channel", "official")
                put("package", "com.soda.music")
                put("language", "zh-CN")
                put("app_version", "3.7.0")
                put("os_version", "Windows 10: 10.0")
                put("device_model", "no detected")
                put("time_zone", "Asia/Shanghai")
                put("tz_name", "Asia/Shanghai")
                put("tz_offset", 0)
                put("resolution", "no detected")
                put("app_region", "cn")
                put("app_language", "zh-CN")
                put("display_name", "汽水音乐")
                put("pc_uuid", cdid)
                put("pc_serial", "")
            }
            val payload = JSONObject().apply {
                put("header", header)
                put("gen_time", now)
                put("magic_tag", "ss_app_log")
            }.toString()
            val url = (host + "/service/2/desktop/device_register/")
                .toHttpUrl().newBuilder()
                .addQueryParameter("aid", "386088")
                .addQueryParameter("channel", "official")
                .addQueryParameter("os", "Windows")
                .addQueryParameter("os_version", "Windows 10: 10.0")
                .addQueryParameter("device_platform", "PC")
                .addQueryParameter("app_version", "3.7.0")
                .build()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", PASSPORT_UA)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            val text = runCatching {
                Http.apiClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else response.body.string()
                }
            }.getOrNull() ?: return@withContext null
            val root = runCatching { JSONObject(text) }.getOrNull() ?: return@withContext null
            val deviceId = root.optString("device_id_str").ifBlank {
                root.optLong("device_id", 0L).takeIf { it > 0L }?.toString().orEmpty()
            }
            val installId = root.optString("install_id_str").ifBlank {
                root.optLong("install_id", 0L).takeIf { it > 0L }?.toString().orEmpty()
            }
            if (deviceId.isBlank() || installId.isBlank()) return@withContext null
            SodaRegisteredDevice(
                deviceId = deviceId,
                installId = installId,
                deviceToken = root.optString("device_token"),
                ssid = root.optString("ssid"),
            )
        }

    suspend fun createQrLogin(): SodaQrCreateResult = withContext(Dispatchers.IO) {
        val identity = ensureDeviceIdentity()
        val iid = identity.installId
        // Warm up ByteDance passport CSRF & ttwid cookies before requesting a QR code.
        var warmJar = emptyMap<String, String>()
        runCatching {
            val warm = passportRequest("https://music.douyin.com/", emptyMap(), callback = true)
            warmJar = sodaAbsorbCookies(warmJar, warm.setCookies, System.currentTimeMillis())
        }
        val url = buildSodaQrCreateUrl(
            iid = iid,
            deviceId = identity.deviceId,
            cdid = identity.cdid,
        )
        val response = passportRequest(url, warmJar)
        val jar = sodaAbsorbCookies(warmJar, response.setCookies, System.currentTimeMillis())
        val parsed = parseSodaQrCreateResponse(response.body)
        if (!parsed.ok) {
            val message = parsed.errorMessage.ifBlank {
                if (response.httpCode !in 200..299) "汽水音乐登录请求失败：HTTP ${response.httpCode}"
                else "汽水音乐未返回有效的登录二维码"
            }
            return@withContext SodaQrCreateResult(error = message)
        }
        SodaQrCreateResult(
            handle = SodaQrLoginHandle(
                token = parsed.token,
                scanContent = parsed.scanContent,
                iid = iid,
                cookies = jar,
                initialCookies = jar,
                expiresAtSec = parsed.expireAtSec,
                deviceId = identity.deviceId,
                cdid = identity.cdid,
            ),
        )
    }

    /**
     * Polls once for a QR login. On confirmation the callback chain is
     * followed (using the isolated jar), `/luna/pc/me` verifies the session,
     * and the cookie is saved to [SodaMusicStore]. The returned [SodaQrPollResult.cookies]
     * must be passed back into the next poll (use `handle.copy(cookies = …)`).
     */
    suspend fun pollQrLogin(handle: SodaQrLoginHandle): SodaQrPollResult = withContext(Dispatchers.IO) {
        var cookies = handle.cookies
        val pollUrl = buildSodaQrPollUrl(
            iid = handle.iid,
            deviceId = handle.deviceId,
            cdid = handle.cdid,
        )
        val form = buildSodaQrPollForm(handle.token)
        val response = passportRequest(pollUrl, cookies, form)
        cookies = sodaAbsorbCookies(cookies, response.setCookies, System.currentTimeMillis())
        val decision = classifySodaQrPoll(
            body = response.body,
            cookies = cookies,
            initialCookies = handle.initialCookies,
            redirected = response.redirected,
            location = response.location,
            httpCode = response.httpCode,
        )
        if (decision.status == SodaQrStatus.CONFIRMED) {
            var location = response.location ?: decision.redirectUrl
            var currentBase = pollUrl
            var hops = 0
            // Always follow trusted SSO redirect callbacks (up to 6 hops) so all
            // domain cookies (sessionid, sid_tt, sid_guard, uid_tt) are absorbed.
            while (!location.isNullOrBlank() && hops < 6) {
                val next = resolveSodaCallbackUrl(currentBase, location) ?: break
                val callback = passportRequest(next, cookies, callback = true)
                cookies = sodaAbsorbCookies(cookies, callback.setCookies, System.currentTimeMillis())
                currentBase = next
                location = callback.location
                hops++
            }
            val header = sodaCookieHeader(cookies)
            val hasSession = sodaSessionCredential(cookies, handle.initialCookies) != null ||
                sodaHasSessionCookie(header)
            if (!hasSession) {
                return@withContext SodaQrPollResult(
                    status = SodaQrStatus.VERIFICATION_FAILED,
                    cookies = cookies,
                    message = "扫码已确认，但未拿到有效的登录 Cookie，请刷新二维码或切换网页登录",
                )
            }
            val session = verifySession(header)
                ?: SodaSession(id = "cookie", nickname = "", isVip = false, vipStage = "")
            SodaMusicStore.saveCookie(header)
            if (session.nickname.isNotBlank()) {
                val cfg = SodaMusicStore.state.value
                SodaMusicStore.recordCheckIn(cfg.lastCheckInDay, cfg.lastCheckInMessage, session.nickname)
            }
            return@withContext SodaQrPollResult(
                status = SodaQrStatus.CONFIRMED,
                cookies = cookies,
                session = session,
                message = "汽水音乐登录成功" + session.nickname.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
            )
        }
        SodaQrPollResult(
            status = decision.status,
            cookies = cookies,
            message = decision.message,
        )
    }

    private data class PassportHttpResponse(
        val httpCode: Int,
        val body: String,
        val location: String?,
        val setCookies: List<String>,
    ) {
        val redirected: Boolean get() = httpCode in 300..399
    }

    private fun passportRequest(
        url: String,
        cookies: Map<String, String>,
        form: Map<String, String>? = null,
        callback: Boolean = false,
    ): PassportHttpResponse {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Origin", "https://music.douyin.com")
            .header("Referer", "https://music.douyin.com/")
            .header("User-Agent", PASSPORT_UA)
        val csrf = cookies["passport_csrf_token"]?.takeIf { it.isNotBlank() }
            ?: cookies["passport_csrf_token_default"]?.takeIf { it.isNotBlank() }
        if (csrf != null) {
            builder.header("x-tt-passport-csrf-token", csrf)
        }
        if (cookies.isNotEmpty()) builder.header("Cookie", sodaCookieHeader(cookies))
        if (form != null) {
            val body = FormBody.Builder().apply {
                form.forEach { (key, value) -> add(key, value) }
            }.build()
            builder.post(body)
        }
        return try {
            passportClient.newCall(builder.build()).execute().use { response ->
                val text = if (callback) "" else response.body.string()
                PassportHttpResponse(
                    httpCode = response.code,
                    body = text,
                    location = response.header("Location"),
                    setCookies = response.headers("Set-Cookie"),
                )
            }
        } catch (e: Exception) {
            PassportHttpResponse(0, "", null, emptyList())
        }
    }

    /**
     * Validates the Cookie against `/luna/pc/me` (default & fallback host) and
     * `/passport/web/account/info/` (both `api.qishui.com` and `sso.douyin.com`).
     */
    suspend fun verifySession(
        cookie: String = SodaMusicStore.state.value.cookie,
    ): SodaSession? = withContext(Dispatchers.IO) {
        if (cookie.isBlank()) return@withContext null
        val identity = ensureDeviceIdentity()
        val query = buildMap {
            put("aid", SODA_AID)
            if (identity.deviceId.isNotBlank()) put("device_id", identity.deviceId)
            if (identity.installId.isNotBlank()) put("iid", identity.installId)
            if (identity.cdid.isNotBlank()) put("cdid", identity.cdid)
            put("device_platform", "PC")
            put("version_code", "3.7.0")
            put("version_name", "3.7.0")
            put("channel", "official")
            put("os", "Windows")
        }
        val raw = requestLuna(
            path = "/luna/pc/me",
            query = query,
            cookieOverride = cookie,
            userAgent = PC_UA,
        ) ?: run {
            currentCoroutineContext().ensureActive()
            requestLuna(
                path = "/luna/pc/me",
                query = query,
                hostOverride = FALLBACK_API_HOST,
                cookieOverride = cookie,
                userAgent = PC_UA,
            )
        }
        raw?.let { parseLunaMeSession(it) }?.let { return@withContext it }

        // Fallback: verify directly via ByteDance passport account info endpoint
        val cookieMap = parseCookieHeaderToMap(cookie)
        for (passportHost in listOf(DEFAULT_API_HOST, "https://sso.douyin.com")) {
            currentCoroutineContext().ensureActive()
            val passportUrl = "$passportHost/passport/web/account/info/".toHttpUrl().newBuilder()
                .addQueryParameter("aid", SODA_AID)
                .addQueryParameter("device_id", identity.deviceId)
                .addQueryParameter("iid", identity.installId)
                .addQueryParameter("cdid", identity.cdid)
                .addQueryParameter("account_sdk_source", "web")
                .addQueryParameter("is_from_ttaccountsdk", "1")
                .build()
                .toString()
            val resp = passportRequest(
                url = passportUrl,
                cookies = cookieMap,
            )
            if (resp.httpCode in 200..299 && resp.body.isNotBlank()) {
                parsePassportAccountSession(resp.body)?.let { return@withContext it }
            }
        }
        null
    }

    private fun parseLunaMeSession(raw: String): SodaSession? {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val code = when {
            root.has("status_code") -> root.optInt("status_code", 0)
            root.has("error_code") -> root.optInt("error_code", 0)
            else -> root.optJSONObject("status_info")?.optInt("code", 0) ?: 0
        }
        if (code != 0) return null
        val data = root.optJSONObject("data")
        val info = root.optJSONObject("my_info")
            ?: root.optJSONObject("user")
            ?: data?.optJSONObject("my_info")
            ?: data?.optJSONObject("user")
            ?: data?.optJSONObject("user_info")
            ?: return null
        val id = listOf("id", "uid", "user_id", "user_id_str")
            .map { info.optString(it).trim() }
            .firstOrNull { Regex("\\d+").matches(it) && it != "0" }
            ?: return null
        val nickname = listOf("nickname", "name", "screen_name")
            .map { info.optString(it).trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        return SodaSession(
            id = id,
            nickname = nickname,
            isVip = info.optBoolean("is_vip", false),
            vipStage = info.optString("vip_stage").trim(),
        )
    }

    private fun parsePassportAccountSession(raw: String): SodaSession? {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val errCode = root.optInt("error_code", root.optInt("status_code", 0))
        if (errCode != 0) return null
        val data = root.optJSONObject("data") ?: return null
        val id = listOf("user_id_str", "user_id", "uid", "id")
            .map { data.optString(it).trim() }
            .firstOrNull { Regex("\\d+").matches(it) && it != "0" }
            ?: return null
        val nickname = listOf("name", "screen_name", "nickname")
            .map { data.optString(it).trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        return SodaSession(
            id = id,
            nickname = nickname,
            isVip = data.optBoolean("is_vip", false),
            vipStage = data.optString("vip_stage").trim(),
        )
    }

    private fun parseCookieHeaderToMap(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        raw.split(';').forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    /** Reads the current account's commerce entitlements (membership, free-listening reward, activity VIP). */
    private suspend fun fetchCommerceInfoRaw(cookie: String): String? {
        val payload = JSONObject().put(
            "includes",
            org.json.JSONArray(
                listOf(
                    "benefit_base",
                    "incentive",
                    "membership",
                    "activity_free_vip",
                    "play_entitlements",
                ),
            ),
        ).toString()
        for (path in listOf("/luna/pc/commerce/v2/commerce_info", "/luna/commerce/v2/commerce_info")) {
            val raw = lunaWithFallback(
                path = path,
                query = mapOf("aid" to SODA_AID),
                jsonBody = payload,
                cookieOverride = cookie,
                userAgent = PC_UA,
            ).body ?: continue
            val root = parseSodaJsonObject(raw) ?: continue
            if (parseSodaApiError(root) == null) return raw
        }
        return null
    }

    /** Attempts to claim eligible non-ad daily activity free-VIP (if offered to this account). */
    private suspend fun tryClaimActivityFreeVip(cookie: String) {
        val body = """{"scene":"pc_daily_checkin"}"""
        for (path in listOf("/luna/pc/commerce/v2/apply_free_vip", "/luna/commerce/v2/apply_free_vip")) {
            val raw = lunaWithFallback(
                path = path,
                query = mapOf("aid" to SODA_AID),
                jsonBody = body,
                cookieOverride = cookie,
                userAgent = PC_UA,
            ).body ?: continue
            val root = parseSodaJsonObject(raw) ?: continue
            if (parseSodaApiError(root) == null) return
        }
    }

    /**
     * Daily entitlement check & activity free-VIP claim.
     *
     * Checks real membership / free-listening entitlements, attempts to claim any
     * non-ad daily activity free-VIP if none is active yet, and re-verifies the
     * account's entitlement. Note: phone-only "watch an ad for VIP" rewards are
     * issued by ByteDance's Pangle ad SDK and still require the official Soda app.
     */
    suspend fun dailyCheckIn(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val today = ZonedDateTime.now(BEIJING_ZONE).format(DAY_FMT)
        val cfg = SodaMusicStore.state.value
        if (!cfg.isLoggedIn) {
            return@withContext false to "未配置汽水音乐 Cookie（游客搜索直连可用）"
        }
        val session = verifySession(cfg.cookie)
            ?: return@withContext false to "汽水音乐登录已失效，请重新登录"
        var raw = fetchCommerceInfoRaw(cfg.cookie)
        if (raw == null) {
            if (session.isVip) {
                val msg = "汽水音乐会员有效"
                SodaMusicStore.recordCheckIn(today, msg, session.nickname)
                return@withContext true to msg
            }
            return@withContext false to "汽水音乐权益查询失败（网络或接口错误）"
        }
        var entitlement = evaluateSodaEntitlement(
            commerceBody = raw,
            sessionIsVip = session.isVip,
            today = today,
            nowMs = System.currentTimeMillis(),
        )
        if (entitlement != null && !entitlement.active) {
            // Try claiming any eligible non-ad daily activity VIP, then re-verify real entitlement.
            runCatching { tryClaimActivityFreeVip(cfg.cookie) }
            fetchCommerceInfoRaw(cfg.cookie)?.let { refreshed ->
                raw = refreshed
                entitlement = evaluateSodaEntitlement(
                    commerceBody = refreshed,
                    sessionIsVip = session.isVip,
                    today = today,
                    nowMs = System.currentTimeMillis(),
                )
            }
        }
        val finalEntitlement = entitlement
            ?: return@withContext false to "汽水音乐权益查询失败（响应解析失败）"
        if (finalEntitlement.active) {
            SodaMusicStore.recordCheckIn(today, finalEntitlement.message, session.nickname)
        }
        finalEntitlement.active to finalEntitlement.message
    }

    private fun extractDirectStream(
        body: String,
        preferLossless: Boolean,
        expectedDurationSec: Int = 0,
    ): SodaStream? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val data = root.optJSONObject("data") ?: root
        val trackObj = data.optJSONObject("track")
            ?: data.optJSONObject("seo_track")?.optJSONObject("track")
        val player = data.optJSONObject("track_player") ?: root.optJSONObject("track_player") ?: return null
        val previewFlag = player.optBoolean("is_preview", false) ||
            data.optBoolean("is_preview", false) ||
            trackObj?.optBoolean("is_preview", false) == true ||
            player.optInt("video_model_type", 0) == 2 ||
            (player.optJSONObject("preview") != null && player.optJSONObject("preview")?.optInt("duration", 0)?.let { it > 0 } == true)
        if (previewFlag) return null

        val trackDurMs = trackObj?.optLong("duration", 0L) ?: 0L
        val effectiveExpectedSec = when {
            expectedDurationSec > 0 -> expectedDurationSec
            trackDurMs > 0L -> (trackDurMs / 1000L).toInt()
            else -> 0
        }

        val modelRaw = player.opt("video_model") ?: return null
        val modelJson = when (modelRaw) {
            is JSONObject -> modelRaw
            is String -> {
                val decoded = if (modelRaw.trim().startsWith("{")) modelRaw
                else runCatching { String(Base64.decode(modelRaw, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull()
                decoded?.let { runCatching { JSONObject(it) }.getOrNull() }
            }
            else -> null
        } ?: return null

        val modelDurationSec = modelJson.optDouble("video_duration", 0.0).toInt()
        val modelDurationMs = (modelJson.optDouble("video_duration", 0.0) * 1000.0).toLong()
        if (effectiveExpectedSec >= 75 && modelDurationSec in 1..65 && modelDurationSec < (effectiveExpectedSec * 55) / 100) {
            return null
        }
        if (trackDurMs > 0L && modelDurationMs > 0L && modelDurationMs + 2_000L < trackDurMs) {
            return null
        }

        val list = modelJson.optJSONArray("video_list") ?: return null
        val preferredOrder = if (preferLossless) {
            listOf("lossless", "sq", "highest", "higher", "medium")
        } else {
            listOf("highest", "higher", "medium")
        }
        val candidates = mutableListOf<Pair<Int, SodaStream>>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val enc = item.optJSONObject("encrypt_info")
            // Skip CENC-encrypted chunks on direct ExoPlayer path; unencrypted streams play natively
            if (enc?.optBoolean("encrypt", false) == true) continue
            if (!enc?.optString("spade_a").isNullOrBlank()) continue
            val mainUrlRaw = item.optString("main_url").takeIf { it.isNotBlank() } ?: continue
            val url = if (mainUrlRaw.startsWith("http")) mainUrlRaw
            else runCatching { String(Base64.decode(mainUrlRaw, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull()
            if (url.isNullOrBlank() || !url.startsWith("http")) continue
            val meta = item.optJSONObject("video_meta")
            val quality = meta?.optString("quality").orEmpty().lowercase(Locale.ROOT)
            val codecRaw = meta?.optString("codec_type", "aac").orEmpty().lowercase(Locale.ROOT)
            val vtype = meta?.optString("vtype", "m4a").orEmpty().lowercase(Locale.ROOT)
            val lossless = vtype == "flac" || codecRaw == "flac" || quality == "lossless" || quality == "sq"
            val rawBr = meta?.optInt("bitrate", 0) ?: 0
            val kbps = when {
                rawBr > 10_000 -> rawBr / 1000
                rawBr > 0 -> rawBr
                lossless -> 960
                quality == "highest" -> 320
                quality == "higher" -> 192
                else -> 128
            }
            val sizeBytes = meta?.optLong("size", 0L) ?: 0L
            if (effectiveExpectedSec >= 75 && sizeBytes > 0L) {
                val floorKbps = if (lossless) 200 else maxOf(64, (kbps * 55) / 100)
                val mostSec = sizeBytes * 8.0 / (floorKbps * 1000.0)
                if (mostSec < effectiveExpectedSec - 15.0) continue
            }
            val rank = preferredOrder.indexOf(quality).let { if (it < 0) 99 else it }
            candidates += rank to SodaStream(
                url = url.replaceFirst("http://", "https://"),
                codec = if (lossless) "flac" else "aac",
                bitrateKbps = kbps,
                isLossless = lossless,
                durationSec = modelDurationSec,
                sizeBytes = sizeBytes,
                isPreview = false,
            )
        }
        return candidates.sortedWith(
            compareByDescending<Pair<Int, SodaStream>> { if (preferLossless) it.second.isLossless else false }
                .thenByDescending { it.second.bitrateKbps }
                .thenBy { it.first },
        ).firstOrNull()?.second
    }
}
