package com.music.nightingale.data.domestic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure protocol helpers for Soda Music (汽水音乐 / ByteDance Luna).
 *
 * Everything here is deliberately free of Android imports (org.json, Base64,
 * SharedPreferences, WebView) so the protocol rules — QR status mapping, cookie
 * jar merging, response parsing and feed-state transitions — can be exercised by
 * plain JVM JUnit tests. [SodaMusicClient] owns the network calls and storage.
 */

internal const val SODA_AID = "386088"
internal const val SODA_DEFAULT_IID = "27960026095955"
internal const val SODA_API_BASE = "https://api.qishui.com"
internal const val SODA_APP_BASE = "https://beta-luna.douyin.com"
internal const val SODA_QR_CREATE_PATH = "/passport/web/get_qrcode/"
internal const val SODA_QR_POLL_PATH = "/passport/web/check_qrconnect/"
private const val SODA_MAX_FEED_SEEDS = 30

private val BEIJING_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
private val ENTITLEMENT_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

// ---------------------------------------------------------------------------
// JSON helpers (kotlinx.serialization, real JVM implementation in unit tests)
// ---------------------------------------------------------------------------

internal fun parseSodaJsonObject(body: String): JsonObject? =
    if (body.isBlank()) null
    else runCatching { Json.parseToJsonElement(body.trim()) as? JsonObject }.getOrNull()

private fun JsonObject.stringValue(key: String): String {
    val e = this[key] ?: return ""
    return (e as? JsonPrimitive)?.contentOrNull.orEmpty()
}

private fun JsonObject.intValue(key: String): Int? {
    val raw = (this[key] as? JsonPrimitive)?.contentOrNull ?: return null
    return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
}

private fun JsonObject.longValue(key: String): Long? {
    val raw = (this[key] as? JsonPrimitive)?.contentOrNull ?: return null
    return raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
}

private fun JsonObject.boolValue(key: String): Boolean? {
    val raw = (this[key] as? JsonPrimitive)?.contentOrNull ?: return null
    return raw.toBooleanStrictOrNull()
}

internal fun resolveSodaCoverUrl(raw: JsonElement?): String? {
    if (raw is JsonPrimitive) {
        val s = raw.contentOrNull ?: return null
        if (s.startsWith("http://") || s.startsWith("https://")) return s
        if (s.isNotBlank()) return awemeCoverUrl(s)
        return null
    }
    val obj = raw as? JsonObject ?: return null
    val urls = obj["urls"] as? JsonArray
    var base = urls?.mapNotNull { el ->
        (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("http") }
    }?.firstOrNull()
    val uri = obj.stringValue("uri")
    if (base != null) {
        if (uri.isNotBlank() && !base.contains(uri)) base += uri
        if (!base.contains("~")) base += "~c5_400x400.jpg"
        return base.replaceFirst("http://", "https://")
    }
    return uri.takeIf { it.isNotBlank() }?.let(::awemeCoverUrl)
}

private fun awemeCoverUrl(uri: String): String {
    val clean = uri.trim().trimStart('/')
    val hasExt = Regex("""\.(jpe?g|png|webp|heic)$""", RegexOption.IGNORE_CASE).containsMatchIn(clean)
    return "https://p3.douyinpic.com/aweme/720x720/$clean" + if (hasExt) "" else ".jpeg"
}

// ---------------------------------------------------------------------------
// API error classification
// ---------------------------------------------------------------------------

data class SodaApiError(
    val code: Int,
    val message: String,
    val requiresLogin: Boolean = false,
    val riskControlled: Boolean = false,
)

internal fun sodaApiError(code: Int, detail: String = ""): SodaApiError {
    val login = code == 1000016 || code == 1000003
    val risk = code == 7 || code == 2046 || code == 2156 || code == 1000062
    val message = when {
        login -> "汽水音乐登录已失效，请重新登录" +
            if (detail.isNotBlank()) "（$detail）" else ""
        risk -> "汽水音乐风控/限流（$code），请稍后重试"
        else -> "汽水音乐接口错误（$code）" + if (detail.isNotBlank()) "：$detail" else ""
    }
    return SodaApiError(code, message, requiresLogin = login, riskControlled = risk)
}

internal fun parseSodaApiError(root: JsonObject): SodaApiError? {
    val info = root["status_info"] as? JsonObject
    val data = root["data"] as? JsonObject
    val code = listOfNotNull(
        root.intValue("status_code"),
        root.intValue("error_code"),
        info?.intValue("status_code"),
        info?.intValue("code"),
        data?.intValue("error_code"),
        data?.intValue("status_code"),
    ).firstOrNull { it != 0 } ?: 0
    val msg = info?.stringValue("status_msg").orEmpty()
        .ifBlank { root.stringValue("toast") }
        .ifBlank { root.stringValue("message") }
        .ifBlank { root.stringValue("description") }
        .ifBlank { data?.stringValue("description").orEmpty() }
    if (code != 0) return sodaApiError(code, msg)
    if (msg.startsWith("ERR_")) return sodaApiError(-1, msg)
    return null
}

internal fun parseSodaApiError(body: String): SodaApiError? =
    parseSodaJsonObject(body)?.let(::parseSodaApiError)

// ---------------------------------------------------------------------------
// QR login: passport request construction, cookie jar, status mapping
// ---------------------------------------------------------------------------

/** `iid`, device id and cdid are pinned when the QR is created and reused for every poll. */
fun buildSodaQrCreateUrl(
    iid: String,
    base: String = SODA_API_BASE,
    deviceId: String = "",
    cdid: String = "",
): String =
    sodaPassportUrl(
        base = base,
        path = SODA_QR_CREATE_PATH,
        iid = iid,
        deviceId = deviceId,
        cdid = cdid,
        extra = linkedMapOf(
            "next" to base.trimEnd('/'),
            "need_logo" to "false",
            "need_short_url" to "false",
            "is_new_login" to "1",
        ),
    )

fun buildSodaQrPollUrl(
    iid: String,
    base: String = SODA_API_BASE,
    deviceId: String = "",
    cdid: String = "",
): String =
    sodaPassportUrl(
        base = base,
        path = SODA_QR_POLL_PATH,
        iid = iid,
        deviceId = deviceId,
        cdid = cdid,
    )

fun buildSodaQrPollForm(token: String): Map<String, String> = linkedMapOf(
    "need_logo" to "false",
    "need_short_url" to "false",
    // The server returns is_frontier=false at creation; polling must always
    // send true or it judges the client abnormal.
    "is_frontier" to "true",
    "token" to token,
    "is_new_login" to "1",
    "next" to SODA_API_BASE,
)

private fun sodaPassportUrl(
    base: String,
    path: String,
    iid: String,
    deviceId: String,
    cdid: String,
    extra: Map<String, String> = emptyMap(),
): String {
    val builder = base.trimEnd('/').toHttpUrlOrNull()?.newBuilder()?.encodedPath(path)
        ?: error("Invalid Soda passport base: $base")
    // Official desktop web/PC passport parameters (checked against the 2026
    // reference client): the server rejects missing account_sdk_source or an
    // outdated jssdk version as risk control / version too low.
    builder.addQueryParameter("passport_jssdk_version", "4.2.3")
    builder.addQueryParameter("passport_jssdk_type", "lite")
    builder.addQueryParameter("is_from_ttaccountsdk", "1")
    builder.addQueryParameter("account_sdk_source", "web")
    builder.addQueryParameter("aid", SODA_AID)
    builder.addQueryParameter("device_id", deviceId)
    builder.addQueryParameter("cdid", cdid)
    builder.addQueryParameter("device_platform", "PC")
    builder.addQueryParameter("version_code", "3.7.0")
    builder.addQueryParameter("version_name", "3.7.0")
    builder.addQueryParameter("channel", "official")
    builder.addQueryParameter("os", "Windows")
    builder.addQueryParameter("language", "zh")
    builder.addQueryParameter("iid", iid)
    extra.forEach { (key, value) -> builder.addQueryParameter(key, value) }
    return builder.build().toString()
}

data class SodaQrCreate(
    val token: String = "",
    val scanContent: String = "",
    val isFrontier: Boolean = false,
    val expireAtSec: Long = 0L,
    val errorCode: Int = 0,
    val errorMessage: String = "",
) {
    val ok: Boolean
        get() = token.isNotBlank() && scanContent.startsWith("http") && errorCode == 0
}

fun parseSodaQrCreateResponse(body: String): SodaQrCreate {
    val root = parseSodaJsonObject(body)
        ?: return SodaQrCreate(errorCode = -1, errorMessage = "汽水音乐返回了无法解析的登录数据")
    val data = root["data"] as? JsonObject ?: root
    val error = parseSodaApiError(root)
    if (error != null) return SodaQrCreate(errorCode = error.code, errorMessage = error.message)
    val token = data.stringValue("token").trim()
    val indexUrl = data.stringValue("qrcode_index_url").trim()
    // The official QR encodes qrcode_index_url verbatim. Do not rewrite it to
    // the old light/invoke/scan_login deep link: that URL now 302s to
    // scan_error.html when opened with a token.
    val scanContent = indexUrl.takeIf {
        it.startsWith("https://") || it.startsWith("http://")
    }.orEmpty()
    if (token.isBlank() || scanContent.isBlank()) {
        return SodaQrCreate(
            token = token,
            scanContent = scanContent,
            errorCode = 1,
            errorMessage = "汽水音乐未返回有效的登录二维码",
        )
    }
    return SodaQrCreate(
        token = token,
        scanContent = scanContent,
        isFrontier = data.boolValue("is_frontier") == true,
        expireAtSec = data.longValue("expire_time") ?: 0L,
    )
}

enum class SodaQrStatus {
    WAITING,
    SCANNED,
    CONFIRMED,
    EXPIRED,
    RATE_LIMITED,
    VERIFICATION_REQUIRED,
    VERIFICATION_FAILED,
    ERROR,
}

data class SodaQrDecision(
    val status: SodaQrStatus,
    val errorCode: Int = 0,
    val message: String = "",
    val redirectUrl: String? = null,
)

/** Names whose value identifies a logged-in session cookie. */
internal val SODA_SESSION_COOKIE_NAMES = listOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt")

/**
 * A session credential that appeared or changed compared with the QR's
 * pre-login cookie jar. The server may return it together with `error_code=7`;
 * in that case the credential still wins and the login is complete.
 */
internal fun sodaSessionCredential(
    cookies: Map<String, String>,
    initialCookies: Map<String, String>,
): String? = SODA_SESSION_COOKIE_NAMES.firstNotNullOfOrNull { name ->
    cookies[name]?.takeIf { it.isNotBlank() && it != initialCookies[name] }
}

/**
 * Parses `Set-Cookie` headers into a name → value jar. Empty / expired cookies
 * remove the previous value, matching the server's logout instructions.
 */
internal fun sodaAbsorbCookies(
    current: Map<String, String>,
    setCookieHeaders: List<String>,
    nowMs: Long = System.currentTimeMillis(),
): Map<String, String> {
    val map = LinkedHashMap(current)
    for (header in setCookieHeaders) {
        val first = header.substringBefore(';').trim()
        val idx = first.indexOf('=')
        if (idx <= 0) continue
        val name = first.substring(0, idx).trim()
        val value = first.substring(idx + 1).trim()
        if (name.isEmpty()) continue
        if (value.isEmpty()) {
            map.remove(name)
            continue
        }
        val lower = header.lowercase(Locale.ROOT)
        val maxAgeZero = Regex("""max-age\s*=\s*-?\d+""").find(lower)?.value
            ?.substringAfter('=')?.trim()?.toLongOrNull()?.let { it <= 0L } == true
        val expiresPast = lower.contains("expires=thu, 01 jan 1970") ||
            lower.contains("expires=wed, 31 dec 1969")
        if (maxAgeZero || expiresPast) {
            map.remove(name)
        } else {
            map[name] = value
        }
    }
    return map
}

internal fun sodaCookieHeader(cookies: Map<String, String>): String =
    cookies.entries.filter { it.value.isNotBlank() }
        .joinToString("; ") { "${it.key}=${it.value}" }

/**
 * Determines the QR state from one `check_qrconnect` response.
 *
 * `data.status` is numeric in the get_qrcode vocabulary and string in the
 * passport web vocabulary; both are accepted. An appearing session cookie is
 * checked first because the API can reply with `error_code=7` at the same time
 * as setting the login cookie.
 */
fun classifySodaQrPoll(
    body: String,
    cookies: Map<String, String>,
    initialCookies: Map<String, String>,
    redirected: Boolean = false,
    location: String? = null,
    httpCode: Int = 200,
): SodaQrDecision {
    if (sodaSessionCredential(cookies, initialCookies) != null) {
        return SodaQrDecision(SodaQrStatus.CONFIRMED)
    }
    val root = parseSodaJsonObject(body)
    if (root == null) {
        if (httpCode !in 200..399) {
            return SodaQrDecision(SodaQrStatus.ERROR, message = "汽水音乐登录请求失败：HTTP $httpCode")
        }
        if (redirected && !location.isNullOrBlank()) {
            return SodaQrDecision(SodaQrStatus.CONFIRMED)
        }
        return SodaQrDecision(SodaQrStatus.ERROR, message = "汽水音乐返回了无法解析的登录数据")
    }
    val data = root["data"] as? JsonObject ?: root
    val redirectUrl = data.stringValue("redirect_url").trim().takeIf { it.isNotBlank() }
    val error = parseSodaApiError(root)
    if (error != null) {
        return when (error.code) {
            2 -> SodaQrDecision(SodaQrStatus.EXPIRED, 2, "二维码已过期")
            7 -> SodaQrDecision(SodaQrStatus.RATE_LIMITED, 7, "汽水音乐登录请求被限流，请稍后刷新二维码重试")
            2046 -> SodaQrDecision(
                SodaQrStatus.VERIFICATION_REQUIRED,
                2046,
                "汽水音乐要求安全验证，请在汽水音乐 App 内完成确认",
            )
            else -> SodaQrDecision(SodaQrStatus.ERROR, error.code, error.message)
        }
    }
    val status = data.stringValue("status").trim().lowercase(Locale.ROOT)
    val loggedIn = data.boolValue("logged_in") == true
    if (loggedIn || status in setOf("3", "confirmed", "confirm", "success")) {
        return SodaQrDecision(SodaQrStatus.CONFIRMED, redirectUrl = redirectUrl)
    }
    if (status in setOf("4", "expired", "expire", "timeout", "cancelled", "canceled", "refused")) {
        return SodaQrDecision(SodaQrStatus.EXPIRED)
    }
    if (status in setOf("2", "scanned", "scaned", "scan")) {
        return SodaQrDecision(SodaQrStatus.SCANNED)
    }
    if (status.isBlank() && redirected && !location.isNullOrBlank()) {
        return SodaQrDecision(SodaQrStatus.CONFIRMED, redirectUrl = redirectUrl)
    }
    if (status in setOf("", "1", "new", "waiting")) {
        return SodaQrDecision(SodaQrStatus.WAITING)
    }
    return SodaQrDecision(SodaQrStatus.WAITING)
}

/** Callback hosts the passport SSO may jump to during QR login. HTTPS only. */
internal fun isTrustedSodaCallbackHost(host: String): Boolean {
    val h = host.lowercase(Locale.ROOT)
    return h == "qishui.com" || h.endsWith(".qishui.com") ||
        h == "douyin.com" || h.endsWith(".douyin.com")
}

/**
 * Resolves a passport callback `Location` against the current request URL.
 * Returns null when the target is not HTTPS, has embedded credentials, or
 * leaves the trusted qishui.com / douyin.com domains.
 */
fun resolveSodaCallbackUrl(baseUrl: String, location: String): String? {
    val base = baseUrl.toHttpUrlOrNull() ?: return null
    val target = base.resolve(location) ?: return null
    if (!target.isHttps) return null
    if (target.username.isNotEmpty() || target.password.isNotEmpty()) return null
    if (!isTrustedSodaCallbackHost(target.host)) return null
    return target.toString()
}

// ---------------------------------------------------------------------------
// Search / stream / playlist request builders
// ---------------------------------------------------------------------------

/**
 * Query for the official search endpoint `/luna/search/track`.
 *
 * The anonymous official endpoint lives at the non-pc path. The pc variant
 * returns `200 + 0 bytes`, and sending `debug_params` (even `{}`) yields
 * `1000004`; neither may be added here.
 */
fun buildSodaSearchQuery(
    query: String,
    cursor: String = "0",
    searchId: String,
    searchMethod: String = "input",
): Map<String, String> = linkedMapOf(
    "aid" to SODA_AID,
    "search_type" to "track",
    "q" to query.trim(),
    "cursor" to cursor,
    "search_id" to searchId,
    "search_method" to searchMethod,
)

fun buildSodaH5TrackQuery(trackId: String): Map<String, String> = linkedMapOf(
    "track_id" to trackId,
    "device_platform" to "web",
)

fun buildSodaUserPlaylistsQuery(iid: String = SODA_DEFAULT_IID): Map<String, String> = linkedMapOf(
    "aid" to SODA_AID,
    "iid" to iid,
    "version_code" to "30020100",
)

fun buildSodaPlaylistDetailBody(
    playlistId: String,
    count: Int,
    cursor: String = "",
): String = buildJsonObject {
    put("playlist_id", playlistId)
    put("count", count)
    if (cursor.isNotBlank()) put("cursor", cursor)
}.toString()

// ---------------------------------------------------------------------------
// Track / search / playlist parsing
// ---------------------------------------------------------------------------

internal fun parseSodaTrack(node: JsonObject): SodaTrack? {
    val entity = node["entity"] as? JsonObject
    val track = (entity?.get("track") as? JsonObject)
        ?: ((entity?.get("track_wrapper") as? JsonObject)?.get("track") as? JsonObject)
        ?: (node["track"] as? JsonObject)
        ?: node
    val id = track.stringValue("id").ifBlank { track.stringValue("track_id") }.trim()
    val title = track.stringValue("name").ifBlank { track.stringValue("title") }.trim()
    if (id.isBlank() || title.isBlank()) return null
    val artists = (track["artists"] as? JsonArray)?.mapNotNull { el ->
        (el as? JsonObject)?.stringValue("name")?.takeIf { it.isNotBlank() }
    }.orEmpty().joinToString(" / ").ifBlank { "未知歌手" }
    val album = track["album"] as? JsonObject
    val albumName = album?.stringValue("name")?.takeIf { it.isNotBlank() }
    val cover = resolveSodaCoverUrl(album?.get("url_cover") ?: track["url_cover"])
    val duration = track.longValue("duration") ?: track.longValue("duration_ms") ?: 0L
    return SodaTrack(
        id = id,
        title = title,
        artist = artists,
        album = albumName,
        durationMs = duration,
        coverUrl = cover,
    )
}

data class SodaSearchParse(
    val tracks: List<SodaTrack>,
    val error: SodaApiError? = null,
    val nextCursor: String = "",
    val hasMore: Boolean = false,
)

internal fun parseSodaSearchResponse(body: String): SodaSearchParse {
    val root = parseSodaJsonObject(body)
        ?: return SodaSearchParse(emptyList(), SodaApiError(-1, "汽水音乐搜索返回了无法解析的数据"))
    parseSodaApiError(root)?.let { return SodaSearchParse(emptyList(), it) }
    val out = LinkedHashMap<String, SodaTrack>()
    var firstCursor = ""
    var anyMore = false
    val groups = root["result_groups"] as? JsonArray
    if (groups != null) {
        for (g in groups) {
            val group = g as? JsonObject ?: continue
            if (firstCursor.isBlank()) firstCursor = group.stringValue("next_cursor")
            if (group.boolValue("has_more") == true) anyMore = true
            // Official /luna/search/<type> puts entities in items[];
            // legacy /luna/pc/search responses used a top-level data[] array.
            for (arrayName in listOf("items", "data")) {
                val arr = group[arrayName] as? JsonArray ?: continue
                for (el in arr) {
                    val obj = el as? JsonObject ?: continue
                    parseSodaTrack(obj)?.let { out.putIfAbsent(it.id, it) }
                }
            }
        }
    }
    (root["tracks"] as? JsonArray)?.forEach { el ->
        (el as? JsonObject)?.let(::parseSodaTrack)?.let { out.putIfAbsent(it.id, it) }
    }
    val nextCursor = root.stringValue("next_cursor").ifBlank { firstCursor }
    val hasMore = root.boolValue("has_more") ?: (anyMore || nextCursor.isNotBlank())
    return SodaSearchParse(out.values.toList(), null, nextCursor, hasMore)
}

data class SodaFeedParse(
    val tracks: List<SodaTrack>,
    val error: SodaApiError? = null,
)

internal fun parseSodaFeedResponse(body: String): SodaFeedParse {
    val root = parseSodaJsonObject(body)
        ?: return SodaFeedParse(emptyList(), SodaApiError(-1, "汽水音乐推荐返回了无法解析的数据"))
    parseSodaApiError(root)?.let { return SodaFeedParse(emptyList(), it) }
    val arr = root["media"] as? JsonArray ?: root["items"] as? JsonArray
        ?: return SodaFeedParse(emptyList())
    val tracks = arr.mapNotNull { (it as? JsonObject)?.let(::parseSodaTrack) }
    return SodaFeedParse(tracks)
}

data class SodaPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
    val isLike: Boolean = false,
    val ownerId: String = "",
    val description: String? = null,
    val isPrivate: Boolean = false,
)

internal fun parseSodaPlaylist(node: JsonObject): SodaPlaylist? {
    val entity = node["entity"] as? JsonObject
    val playlist = (entity?.get("playlist") as? JsonObject) ?: node
    val base = (playlist["base_info"] as? JsonObject) ?: playlist
    val id = base.stringValue("id").ifBlank { playlist.stringValue("id") }.trim()
    val name = base.stringValue("title").ifBlank { base.stringValue("name") }
        .ifBlank { playlist.stringValue("title") }
        .ifBlank { playlist.stringValue("name") }.trim()
    if (id.isBlank() || name.isBlank()) return null
    val display = playlist["display_info"] as? JsonObject
    val cover = resolveSodaCoverUrl(
        display?.get("url_cover") ?: display?.get("cover_url")
            ?: playlist["url_cover"] ?: playlist["cover_url"] ?: playlist["cover"],
    )
    val trackCount = playlist.intValue("count_tracks")
        ?: playlist.intValue("track_count")
        ?: (playlist["resource_cnt"] as? JsonObject)?.intValue("track_cnt")
        ?: 0
    val type = playlist.intValue("type")
    val isLike = type == 1 || playlist.boolValue("is_like") == true || name == "我喜欢的音乐"
    val owner = playlist["owner"]
    val ownerId = when (owner) {
        is JsonObject -> owner.stringValue("id").ifBlank { owner.stringValue("user_id") }
        is JsonPrimitive -> owner.contentOrNull.orEmpty()
        else -> ""
    }.ifBlank { playlist.stringValue("owner_id") }
        .ifBlank { playlist.stringValue("user_id") }
        .trim()
    val description = base.stringValue("desc").ifBlank { playlist.stringValue("description") }
        .ifBlank { playlist.stringValue("intro") }.takeIf { it.isNotBlank() }
    val isPrivate = playlist.boolValue("is_private") ?: (playlist.intValue("privacy") == 1)
    return SodaPlaylist(
        id = id,
        name = name,
        coverUrl = cover,
        trackCount = trackCount.coerceAtLeast(0),
        isLike = isLike,
        ownerId = ownerId,
        description = description,
        isPrivate = isPrivate,
    )
}

data class SodaUserPlaylistsParse(
    val playlists: List<SodaPlaylist>,
    val error: SodaApiError? = null,
    val total: Int = 0,
)

internal fun parseSodaUserPlaylistsResponse(body: String): SodaUserPlaylistsParse {
    val root = parseSodaJsonObject(body)
        ?: return SodaUserPlaylistsParse(emptyList(), SodaApiError(-1, "汽水音乐歌单返回了无法解析的数据"))
    parseSodaApiError(root)?.let { return SodaUserPlaylistsParse(emptyList(), it) }
    val arr = root["playlists"] as? JsonArray
        ?: return SodaUserPlaylistsParse(emptyList())
    val out = LinkedHashMap<String, SodaPlaylist>()
    arr.forEach { el ->
        (el as? JsonObject)?.let(::parseSodaPlaylist)?.let { out.putIfAbsent(it.id, it) }
    }
    return SodaUserPlaylistsParse(
        playlists = out.values.toList(),
        total = root.intValue("total_num") ?: root.intValue("total") ?: out.size,
    )
}

data class SodaPlaylistDetailParse(
    val tracks: List<SodaTrack>,
    val title: String? = null,
    val nextCursor: String = "",
    val hasMore: Boolean = false,
    val total: Int = 0,
    val error: SodaApiError? = null,
)

internal fun parseSodaPlaylistDetailResponse(
    body: String,
    requestedCursor: String = "",
): SodaPlaylistDetailParse {
    val root = parseSodaJsonObject(body)
        ?: return SodaPlaylistDetailParse(emptyList(), error = SodaApiError(-1, "汽水音乐歌单详情返回了无法解析的数据"))
    parseSodaApiError(root)?.let { return SodaPlaylistDetailParse(emptyList(), error = it) }
    val arr = root["media_resources"] as? JsonArray ?: JsonArray(emptyList())
    val out = LinkedHashMap<String, SodaTrack>()
    arr.forEach { el ->
        (el as? JsonObject)?.let(::parseSodaTrack)?.let { out.putIfAbsent(it.id, it) }
    }
    val summary = root["playlist"] as? JsonObject
    val title = summary?.let {
        it.stringValue("title").ifBlank { it.stringValue("name") }.takeIf { t -> t.isNotBlank() }
    }
    val next = root.stringValue("next_cursor").trim()
    val serverHasMore = root.boolValue("has_more")
    val hasMore = next.isNotBlank() && next != requestedCursor && (serverHasMore ?: true) &&
        (out.isNotEmpty())
    val total = summary?.intValue("count_tracks") ?: summary?.intValue("track_count")
        ?: root.intValue("total_num") ?: out.size
    return SodaPlaylistDetailParse(
        tracks = out.values.toList(),
        title = title,
        nextCursor = next,
        hasMore = hasMore,
        total = total,
    )
}

// ---------------------------------------------------------------------------
// Daily recommendation feed state (per account + mode)
// ---------------------------------------------------------------------------

data class SodaFeedState(
    val accountKey: String = "",
    val mode: String = "default",
    val hasRequested: Boolean = false,
    val playedTrackIds: List<String> = emptyList(),
    val sessionCount: Int = 0,
)

fun sodaFeedStateFor(
    previous: SodaFeedState?,
    accountKey: String,
    mode: String,
): SodaFeedState {
    if (previous == null || previous.accountKey != accountKey || previous.mode != mode) {
        return SodaFeedState(accountKey = accountKey, mode = mode)
    }
    return previous
}

/**
 * Builds the `/luna/pc/feed/song-tab` body. The first request for an
 * account+mode is `is_first_request=true` with no seeds; subsequent requests
 * are false and carry every track id returned so far (bounded to the
 * documented 30-seed limit) so the server does not replay the same songs.
 */
fun buildSodaFeedRequestBody(state: SodaFeedState): String = buildJsonObject {
    put("is_first_request", !state.hasRequested)
    putJsonArray("played_media") {
        state.playedTrackIds.takeLast(SODA_MAX_FEED_SEEDS).forEach { id ->
            addJsonObject {
                put("type", "track")
                put("media_id", id)
                put("duration", 0)
                put("played_mills", -1)
            }
        }
    }
    put("is_did_first_request", false)
    putJsonObject("feed_counts") {
        put("mix_session_count", state.sessionCount.coerceAtLeast(1))
    }
    if (state.mode == "familiar" || state.mode == "fresh") {
        putJsonObject("feed_preference") {
            put("preference_mode", state.mode)
        }
    }
}.toString()

fun advanceSodaFeedState(
    state: SodaFeedState,
    returnedTrackIds: List<String>,
): SodaFeedState {
    val merged = LinkedHashSet<String>()
    state.playedTrackIds.forEach { merged += it }
    returnedTrackIds.filter { it.isNotBlank() }.forEach { merged += it }
    return state.copy(
        hasRequested = true,
        playedTrackIds = merged.toList().takeLast(SODA_MAX_FEED_SEEDS),
        sessionCount = state.sessionCount + 1,
    )
}

// ---------------------------------------------------------------------------
// Membership / free-listening entitlement evaluation
// ---------------------------------------------------------------------------

data class SodaEntitlement(
    val active: Boolean,
    val message: String,
)

internal fun sodaNormalizeEpochMs(raw: Long): Long =
    if (raw > 0L && raw < 10_000_000_000L) raw * 1000L else raw

private fun JsonObject.firstPositiveExpireMs(): Long {
    val raw = listOfNotNull(
        longValue("expire_at"),
        longValue("expire_time"),
        longValue("end_time"),
        longValue("valid_until"),
    ).firstOrNull { it > 0L } ?: 0L
    return sodaNormalizeEpochMs(raw)
}

/**
 * Evaluates real entitlements present in `commerce_info` (membership,
 * `activity_free_vip`, `play_entitlements`, `incentive`, and `benefit_base`).
 */
fun evaluateSodaEntitlement(
    commerceBody: String,
    sessionIsVip: Boolean,
    today: String,
    nowMs: Long,
): SodaEntitlement? {
    val root = parseSodaJsonObject(commerceBody) ?: return null
    if (parseSodaApiError(root) != null) return null
    val commerce = root["data"] as? JsonObject ?: root

    val activity = commerce["activity_free_vip"] as? JsonObject
    if (activity != null) {
        if (activity.stringValue("latest_apply_date") == today) {
            return SodaEntitlement(true, "今日活动VIP已领取")
        }
        val actExpire = activity.firstPositiveExpireMs()
        if (actExpire > nowMs) {
            val until = Instant.ofEpochMilli(actExpire).atZone(BEIJING_ZONE).format(ENTITLEMENT_TIME_FMT)
            return SodaEntitlement(true, "活动VIP有效至 $until")
        }
    }

    val membership = commerce["membership"] as? JsonObject
    val membershipHasData = membership != null && membership.isNotEmpty()
    val membershipType = membership?.stringValue("membership_type").orEmpty().lowercase(Locale.ROOT)
    val membershipExpire = membership?.firstPositiveExpireMs() ?: 0L
    val memberActive = membership?.boolValue("is_membership") == true &&
        (membershipType.isBlank() || membershipType != "none") &&
        (membershipExpire == 0L || membershipExpire > nowMs)
    if (if (membershipHasData) memberActive else sessionIsVip) {
        val until = if (membershipExpire > nowMs) {
            "至 " + Instant.ofEpochMilli(membershipExpire).atZone(BEIJING_ZONE).format(ENTITLEMENT_TIME_FMT)
        } else ""
        return SodaEntitlement(true, "汽水音乐会员有效$until")
    }

    // Check play_entitlements, incentive, and benefit_base (object or array forms)
    val freeCandidates = mutableListOf<Long>()
    for (key in listOf("play_entitlements", "incentive", "benefit_base")) {
        when (val node = commerce[key]) {
            is JsonObject -> {
                val exp = node.firstPositiveExpireMs()
                if (exp > 0L) freeCandidates += exp
                (node["items"] as? JsonArray)?.forEach { el ->
                    (el as? JsonObject)?.firstPositiveExpireMs()?.takeIf { it > 0L }?.let(freeCandidates::add)
                }
            }
            is JsonArray -> node.forEach { el ->
                (el as? JsonObject)?.firstPositiveExpireMs()?.takeIf { it > 0L }?.let(freeCandidates::add)
            }
            else -> Unit
        }
    }
    val bestFreeExpire = freeCandidates.maxOrNull() ?: 0L
    if (bestFreeExpire > nowMs) {
        val until = Instant.ofEpochMilli(bestFreeExpire).atZone(BEIJING_ZONE).format(ENTITLEMENT_TIME_FMT)
        return SodaEntitlement(true, "今日畅听权益有效至 $until")
    }
    return SodaEntitlement(false, "今日暂无有效会员/畅听权益（广告畅听需在汽水官方 App 内完成领取）")
}
