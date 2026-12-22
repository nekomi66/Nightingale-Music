package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import com.music.nightingale.data.neri.NeteaseClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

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

    private var prefs: SharedPreferences? = null

    data class Config(
        val cookie: String = "",
        val customBaseUrl: String = "",
        val nickname: String = "",
        val autoCheckInEnabled: Boolean = true,
        val lastCheckInDay: String = "",
        val lastCheckInMessage: String = "",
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
        val auto = _state.value.autoCheckInEnabled
        _state.value = Config(autoCheckInEnabled = auto)
        // Keep the user's switch across clears; the old `clear()` reset it
        // to the default on the next launch.
        prefs?.edit()?.clear()?.putBoolean(KEY_AUTO_CHECKIN, auto)?.apply()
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

private fun sodaSessionKey(raw: String): String =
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
    private const val LUNA_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) SodaMusic/3.7.0 Chrome/120.0.0.0 Safari/537.36"
    private const val PC_UA = "LunaPC/3.0.0(290101097)"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val BEIJING_ZONE = ZoneId.of("Asia/Shanghai")
    private val DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    private fun apiBase(): String =
        SodaMusicStore.state.value.customBaseUrl.takeIf { it.startsWith("http") } ?: DEFAULT_API_HOST

    /** Headers used when playback fetches a ByteDance/Soda CDN stream. */
    fun streamHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "LunaPC/3.7.0(452316191)",
        "Accept-Encoding" to "identity",
    )

    private fun requestLuna(
        path: String,
        query: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        hostOverride: String? = null,
        cookieOverride: String? = null,
        userAgent: String = LUNA_UA,
    ): String? {
        val base = hostOverride ?: apiBase()
        val urlBuilder = "$base$path".toHttpUrl().newBuilder()
        query.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        val cookie = cookieOverride ?: SodaMusicStore.state.value.cookie
        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", userAgent)
            .header("Referer", "https://music.douyin.com/")
            .header("Origin", "https://music.douyin.com")
            .header("Accept", "application/json, text/plain, */*")
        if (cookie.isNotBlank()) {
            reqBuilder.header("Cookie", cookie)
        }
        if (jsonBody != null) {
            reqBuilder.post(jsonBody.toRequestBody(JSON_MEDIA))
            reqBuilder.header("X-SS-STUB", md5Hex(jsonBody).uppercase(Locale.ROOT))
        } else {
            reqBuilder.get()
        }
        return runCatching {
            Http.apiClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body.string().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun md5Hex(value: String): String =
        java.security.MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** Searches Soda Music tracks (`/luna/pc/search/track`). */
    suspend fun searchTracks(query: String, limit: Int = 20): List<SodaTrack> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isBlank()) return@withContext emptyList()
        val raw = requestLuna(
            path = "/luna/pc/search/track",
            query = mapOf("q" to q, "cursor" to "", "search_method" to "input"),
        ) ?: run {
            currentCoroutineContext().ensureActive()
            requestLuna(
                path = "/luna/pc/search/track",
                query = mapOf("q" to q, "cursor" to "", "search_method" to "input"),
                hostOverride = FALLBACK_API_HOST,
            )
        }
        val tracks = raw?.let(::parseSearchTracks).orEmpty()
        tracks.take(limit)
    }

    /** Fetches Soda Music recommendation feed (`/luna/pc/feed/song-tab`: default / familiar / fresh). */
    suspend fun getRecommendationFeed(mode: String = "default", limit: Int = 20): List<SodaTrack> =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("is_first_request", true)
                put("played_media", org.json.JSONArray())
                put("is_did_first_request", false)
                put("feed_counts", JSONObject().put("mix_session_count", 1))
                if (mode == "familiar" || mode == "fresh") {
                    put("feed_preference", JSONObject().put("preference_mode", mode))
                }
            }.toString()
            val raw = requestLuna("/luna/pc/feed/song-tab", jsonBody = body)
                ?: run {
                    currentCoroutineContext().ensureActive()
                    requestLuna("/luna/pc/feed/song-tab", jsonBody = body, hostOverride = FALLBACK_API_HOST)
                }
                ?: return@withContext emptyList()
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: return@withContext emptyList()
            val arr = root.optJSONArray("media") ?: root.optJSONArray("items") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(::parseTrackEntity)?.let(::add)
                }
            }.take(limit)
        }

    /**
     * Resolves a Soda Music stream URL via `/luna/pc/track_v2` (unencrypted direct stream).
     * Returns null on previews or when ByteDance gates playback so [SourceResolver] can pick
     * the highest-quality full-length stream across all domestic platforms in parallel.
     */
    suspend fun resolveStream(
        trackId: String,
        fallbackTitle: String = "",
        fallbackArtist: String = "",
        preferLossless: Boolean = true,
        expectedDurationSec: Int = 0,
    ): SodaStream? = withContext(Dispatchers.IO) {
        val raw = requestLuna(
            path = "/luna/pc/track_v2",
            query = mapOf("track_id" to trackId),
        ) ?: run {
            currentCoroutineContext().ensureActive()
            requestLuna(
                path = "/luna/pc/track_v2",
                query = mapOf("track_id" to trackId),
                hostOverride = FALLBACK_API_HOST,
            )
        }

        if (raw != null) {
            extractDirectStream(raw, preferLossless, expectedDurationSec)?.let { return@withContext it }
        }
        // The signed PC endpoint is gated for anonymous clients. The public H5
        // endpoint still returns a playable track for some catalogue entries;
        // only accept it when it is a full, unencrypted stream.
        currentCoroutineContext().ensureActive()
        val h5Raw = requestLuna(
            path = "/luna/h5/seo_track",
            query = mapOf("track_id" to trackId, "device_platform" to "web"),
            cookieOverride = "",
        ) ?: run {
            currentCoroutineContext().ensureActive()
            requestLuna(
                path = "/luna/h5/seo_track",
                query = mapOf("track_id" to trackId, "device_platform" to "web"),
                hostOverride = FALLBACK_API_HOST,
                cookieOverride = "",
            )
        }
        h5Raw?.let { extractDirectStream(it, preferLossless, expectedDurationSec) }
            ?.takeIf { !it.isPreview }
    }

    /**
     * Validates the Cookie against the real account endpoint. A non-empty
     * `sessionid` is not proof of login: Douyin also sets device cookies such
     * as `ttwid` that would otherwise be mistaken for a session.
     */
    suspend fun verifySession(
        cookie: String = SodaMusicStore.state.value.cookie,
    ): SodaSession? = withContext(Dispatchers.IO) {
        if (cookie.isBlank()) return@withContext null
        val raw = requestLuna(
            path = "/luna/pc/me",
            query = mapOf("aid" to "386088"),
            cookieOverride = cookie,
            userAgent = PC_UA,
        ) ?: run {
            currentCoroutineContext().ensureActive()
            requestLuna(
                path = "/luna/pc/me",
                query = mapOf("aid" to "386088"),
                hostOverride = FALLBACK_API_HOST,
                cookieOverride = cookie,
                userAgent = PC_UA,
            )
        } ?: return@withContext null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return@withContext null
        val code = when {
            root.has("status_code") -> root.optInt("status_code", 0)
            root.has("error_code") -> root.optInt("error_code", 0)
            else -> root.optJSONObject("status_info")?.optInt("code", 0) ?: 0
        }
        if (code != 0) return@withContext null
        val info = root.optJSONObject("my_info")
            ?: root.optJSONObject("user")
            ?: root.optJSONObject("data")?.optJSONObject("my_info")
            ?: root.optJSONObject("data")?.optJSONObject("user")
            ?: return@withContext null
        val id = info.optString("id").trim()
        if (!Regex("\\d+").matches(id)) return@withContext null
        SodaSession(
            id = id,
            nickname = info.optString("nickname").trim(),
            isVip = info.optBoolean("is_vip", false),
            vipStage = info.optString("vip_stage").trim(),
        )
    }

    /** Reads the current account's commerce entitlements (membership, free-listening reward, activity VIP). */
    private suspend fun fetchCommerceInfo(cookie: String): JSONObject? {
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
        val raw = requestLuna(
            path = "/luna/pc/commerce/v2/commerce_info",
            query = mapOf("aid" to "386088"),
            jsonBody = payload,
            cookieOverride = cookie,
            userAgent = PC_UA,
        ) ?: run {
            currentCoroutineContext().ensureActive()
            requestLuna(
                path = "/luna/pc/commerce/v2/commerce_info",
                query = mapOf("aid" to "386088"),
                jsonBody = payload,
                hostOverride = FALLBACK_API_HOST,
                cookieOverride = cookie,
                userAgent = PC_UA,
            )
        }
        val root = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val code = when {
            root.has("status_code") -> root.optInt("status_code", 0)
            root.has("error_code") -> root.optInt("error_code", 0)
            else -> root.optJSONObject("status_info")?.optInt("code", 0) ?: 0
        }
        if (code != 0) return null
        return root.optJSONObject("data") ?: root
    }

    private fun normalizeEpochMs(raw: Long): Long =
        if (raw > 0L && raw < 10_000_000_000L) raw * 1000L else raw

    /**
     * Daily entitlement check + best-effort activity VIP claim.
     *
     * Soda's phone-only "watch an ad for VIP listening time" reward is issued
     * by the Pangle ad SDK and cannot be obtained through a pure HTTP call.
     * The only claim-like public endpoint is the activity free-VIP endpoint;
     * it is attempted only for a verified session and is considered successful
     * only when the account state confirms it (or the endpoint explicitly
     * acknowledges the application). Failures are deliberately not recorded
     * as today's completed check-in.
     */
    suspend fun dailyCheckIn(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val today = ZonedDateTime.now(BEIJING_ZONE).format(DAY_FMT)
        val cfg = SodaMusicStore.state.value
        if (!cfg.isLoggedIn) {
            return@withContext false to "未配置汽水音乐 Cookie（游客搜索直连可用）"
        }
        val session = verifySession(cfg.cookie)
            ?: return@withContext false to "汽水音乐登录已失效，请重新登录"

        val commerce = fetchCommerceInfo(cfg.cookie)
            ?: return@withContext false to "汽水音乐权益查询失败（网络或接口错误），未尝试领取"
        val activity = commerce?.optJSONObject("activity_free_vip")
        val latestApply = activity?.optString("latest_apply_date").orEmpty()
        val already = latestApply == today
        val membership = commerce?.optJSONObject("membership")
        val membershipType = membership?.optString("membership_type").orEmpty().lowercase(Locale.ROOT)
        val membershipExpire = membership?.optLong("expire_time", 0L) ?: 0L
        val memberActive = membership?.optBoolean("is_membership", false) == true &&
            membershipType in setOf("svip", "vip", "free_vip") &&
            membershipExpire >= 0L &&
            (membershipExpire == 0L || normalizeEpochMs(membershipExpire) > System.currentTimeMillis())
        val commerceHasMembership = commerce?.has("membership") == true
        val playExpire = commerce?.optJSONObject("play_entitlements")
            ?.optLong("expire_at", 0L) ?: 0L
        val freeExpire = normalizeEpochMs(playExpire)
        if (already) {
            val msg = "今日活动VIP已领取"
            SodaMusicStore.recordCheckIn(today, msg, session.nickname)
            return@withContext true to msg
        }
        if (if (commerceHasMembership) memberActive else session.isVip) {
            val msg = "汽水音乐会员有效"
            SodaMusicStore.recordCheckIn(today, msg, session.nickname)
            return@withContext true to msg
        }
        if (freeExpire > System.currentTimeMillis()) {
            val until = java.time.Instant.ofEpochMilli(freeExpire)
                .atZone(BEIJING_ZONE)
                .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
            val msg = "今日畅听权益有效至 $until"
            SodaMusicStore.recordCheckIn(today, msg, session.nickname)
            return@withContext true to msg
        }

        // Best-effort activity free VIP. If the activity is not available the
        // endpoint answers with a business error and we report it honestly.
        val applyRaw = requestLuna(
            path = "/luna/commerce/v2/apply_free_vip",
            query = mapOf("aid" to "386088"),
            jsonBody = "{}",
            cookieOverride = cfg.cookie,
            userAgent = PC_UA,
        )
        val applyRoot = applyRaw?.let { runCatching { JSONObject(it) }.getOrNull() }
        val applyCode = applyRoot?.optInt(
            "status_code",
            applyRoot.optInt("error_code", -1),
        ) ?: -1
        val applyMsg = applyRoot?.optString("toast").orEmpty()
        if (applyCode == 0) {
            // The envelope succeeding is not proof that the benefit landed.
            // Re-read account state before marking today's check-in complete.
            val after = fetchCommerceInfo(cfg.cookie)
            val afterActivity = after?.optJSONObject("activity_free_vip")
            val afterApply = afterActivity?.optString("latest_apply_date").orEmpty()
            val afterExpire = normalizeEpochMs(
                after?.optJSONObject("play_entitlements")?.optLong("expire_at", 0L) ?: 0L,
            )
            return@withContext if (afterApply == today || afterExpire > System.currentTimeMillis()) {
                val okMsg = "今日活动VIP领取成功${if (applyMsg.isNotBlank()) " · $applyMsg" else ""}"
                SodaMusicStore.recordCheckIn(today, okMsg, session.nickname)
                true to okMsg
            } else {
                false to "活动VIP请求已提交，但权益尚未确认，请稍后重试"
            }
        }
        val msg = when {
            applyCode == 1000016 || applyCode == 1000003 -> "汽水音乐登录已失效，请重新登录"
            applyCode == 7 || applyCode == 2046 || applyCode == 2156 ->
                "汽水音乐风控/限流（$applyCode），请稍后重试"
            else -> "暂无可领取活动VIP（${applyMsg.ifBlank { "status=$applyCode" }}）"
        }
        false to msg
    }

    private fun parseSearchTracks(body: String): List<SodaTrack> {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val groups = root.optJSONArray("result_groups") ?: return emptyList()
        val out = LinkedHashMap<String, SodaTrack>()
        for (gIdx in 0 until groups.length()) {
            val group = groups.optJSONObject(gIdx) ?: continue
            val data = group.optJSONArray("data") ?: continue
            for (i in 0 until data.length()) {
                data.optJSONObject(i)?.let(::parseTrackEntity)?.let { t ->
                    out.putIfAbsent(t.id, t)
                }
            }
        }
        return out.values.toList()
    }

    private fun parseTrackEntity(raw: JSONObject): SodaTrack? {
        val entity = raw.optJSONObject("entity")?.optJSONObject("track")
            ?: raw.optJSONObject("entity")?.optJSONObject("track_wrapper")?.optJSONObject("track")
            ?: raw.optJSONObject("track")
            ?: raw
        val id = entity.optString("id").ifBlank { entity.optString("track_id") }.trim()
        val title = entity.optString("name").ifBlank { entity.optString("title") }.trim()
        if (id.isBlank() || title.isBlank()) return null

        val artistsArr = entity.optJSONArray("artists")
        val artist = buildList {
            if (artistsArr != null) {
                for (i in 0 until artistsArr.length()) {
                    artistsArr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.joinToString(" / ").ifBlank { "未知歌手" }

        val albumObj = entity.optJSONObject("album")
        val albumName = albumObj?.optString("name")?.takeIf { it.isNotBlank() }
        val cover = resolveLunaCover(albumObj?.opt("url_cover") ?: entity.opt("url_cover"))
        val durationMs = entity.optLong("duration", 0L)

        return SodaTrack(
            id = id,
            title = title,
            artist = artist,
            album = albumName,
            durationMs = durationMs,
            coverUrl = cover,
        )
    }

    /** Resolves ByteDance Luna CDN cover descriptors (`urls[0] + uri + ~c5_400x400.jpg`). */
    private fun resolveLunaCover(raw: Any?): String? {
        if (raw is String && raw.startsWith("http")) return raw
        val obj = raw as? JSONObject ?: return null
        val urls = obj.optJSONArray("urls") ?: return null
        var base = (0 until urls.length()).mapNotNull { urls.optString(it).takeIf { u -> u.startsWith("http") } }
            .firstOrNull() ?: return null
        val uri = obj.optString("uri")
        if (uri.isNotBlank() && !base.contains(uri)) {
            base += uri
        }
        if (!base.contains("~")) {
            base += "~c5_400x400.jpg"
        }
        return base.replaceFirst("http://", "https://")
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
