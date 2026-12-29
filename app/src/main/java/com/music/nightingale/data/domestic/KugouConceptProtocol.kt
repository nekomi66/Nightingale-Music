package com.music.nightingale.data.domestic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.InterruptedIOException
import java.math.BigInteger
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure protocol helpers for Kugou Concept Edition (酷狗音乐概念版, appid=3116).
 *
 * Deliberately free of Android imports and org.json so request construction and
 * response parsing can be exercised by plain JVM unit tests. [KugouConceptClient]
 * owns the network calls and storage.
 */

internal const val KUGOU_LITE_APPID = "3116"
internal const val KUGOU_LITE_CLIENTVER = "11440"
internal const val KUGOU_LITE_ANDROID_SALT = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
internal const val KUGOU_WEB_SALT = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
internal const val KUGOU_DEFAULT_GATEWAY = "https://gateway.kugou.com"
internal const val KUGOU_ANDROID_UA = "Android12-AndroidPhone-11440-201-0-KugouLite-wifi"
internal const val KUGOU_AD_PLAY_REPORT_UA = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"
internal const val KUGOU_TOKEN_REFRESH_INTERVAL_MS = 6L * 24 * 60 * 60 * 1000L
internal const val KUGOU_PLAYLIST_ROUTER = "cloudlist.service.kugou.com"

// ---------------------------------------------------------------------------
// Public data structures
// ---------------------------------------------------------------------------

/**
 * A Kugou catalogue row.
 *
 * [privilege], [payType] and [failProcess] are the raw upper-case fields the
 * search/playlist APIs report (`Privilege`, `PayType`, `FailProcess`), with
 * `-1` used for a non-empty `fail_process` array/object (the server's blocked
 * reasons list). The booleans are the normalised interpretation:
 *
 * - [vipRequired]: the row needs a VIP/paid entitlement for full playback
 *   (`PayType != 0`, or a positive `Privilege` other than 8, which is Kugou's
 *   "free copyright" marker).
 * - [paid]: `PayType != 0`.
 * - [trialOnly]: `FailProcess != 0` or `trans_param.hash_offset` shortens the
 *   track (a 60 s trial row).
 */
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
    val privilege: Int = 0,
    val payType: Int = 0,
    val failProcess: Int = 0,
    val sqPrivilege: Int = 0,
    val hqPrivilege: Int = 0,
    val hashOffsetEndMs: Int = 0,
    val vipRequired: Boolean = false,
    val paid: Boolean = false,
    val trialOnly: Boolean = false,
) {
    val sqNeedsVip: Boolean get() = sqPrivilege > 0 && sqPrivilege != 8
    val hqNeedsVip: Boolean get() = hqPrivilege > 0 && hqPrivilege != 8

    /** False when the row can be played in full without a VIP/paid entitlement. */
    val fullyPlayableWithoutVip: Boolean get() = !vipRequired && !paid && !trialOnly
}

data class KugouStream(
    val url: String,
    val bitrateKbps: Int,
    val codec: String,
    val isLossless: Boolean,
    val durationSec: Int = 0,
    val fileSizeBytes: Long = 0L,
    val isPreview: Boolean = false,
    /** Every other usable CDN address from the same response, primary first. */
    val fallbackUrls: List<String> = emptyList(),
) {
    val allUrls: List<String> get() = listOf(url) + fallbackUrls.filter { it != url }
}

data class KugouUserPlaylist(
    val id: String,
    val globalCollectionId: String,
    val name: String,
    val coverUrl: String?,
    val count: Int,
    val isLikeList: Boolean = false,
    val type: Int = 0,
)

/** One signed gateway request, ready to send or inspect in a unit test. */
data class KugouGatewayRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String?,
    val contentType: String?,
    val queryParams: Map<String, String>,
)

enum class KugouGatewayFailure { NETWORK, TIMEOUT, HTTP, PARSE, API }

/**
 * Structured result of one gateway call. [body] is preserved for non-2xx and
 * business-error responses so callers can still read `error_code`/`msg`; only
 * transport-level failures have no body.
 */
data class KugouGatewayResult(
    val httpStatus: Int? = null,
    val body: String? = null,
    val apiStatus: Int? = null,
    val errorCode: Int? = null,
    val errorMessage: String? = null,
    val failure: KugouGatewayFailure? = null,
    val failureMessage: String? = null,
    val exceptionType: String? = null,
) {
    val isSuccess: Boolean get() = failure == null
    val httpOk: Boolean get() = httpStatus != null && httpStatus in 200..299
    val authInvalid: Boolean
        get() = httpStatus == 401 || httpStatus == 403 || errorCode == 20017 || errorCode == 20018

    fun describe(): String = buildString {
        append("http=").append(httpStatus ?: "-")
        append(" status=").append(apiStatus ?: "-")
        append(" code=").append(errorCode ?: "-")
        append(" failure=").append(failure ?: "none")
        if (!failureMessage.isNullOrBlank()) append(" msg=").append(failureMessage)
    }
}

/** Result that tells "not signed in", "request failed" and "empty" apart. */
sealed interface KugouResult<out T> {
    data class Success<T>(val data: T) : KugouResult<T>
    data object NotLoggedIn : KugouResult<Nothing>
    data class Failed(val error: KugouGatewayResult) : KugouResult<Nothing>
    data class Empty(val message: String = "歌单为空") : KugouResult<Nothing>
}

/** Verification result for credentials captured from a cookie or pasted by hand. */
sealed interface KugouLoginVerification {
    val message: String

    data class Valid(
        val nickname: String = "",
        val vipType: Int = 0,
        override val message: String = "登录凭证有效",
    ) : KugouLoginVerification

    data class Invalid(
        val code: Int = 0,
        override val message: String,
    ) : KugouLoginVerification

    data class Unavailable(
        override val message: String,
    ) : KugouLoginVerification
}

internal data class KugouRewardInfo(
    val status: Int,
    val code: Int,
    val message: String,
) {
    fun errorSuffix(): String =
        "（${if (code != 0) code else status}）" + if (message.isNotBlank()) "：$message" else ""
}

internal data class KugouAuthSnapshot(
    val token: String = "",
    val userid: String = "",
    val dfid: String = "-",
    val mid: String = "",
    val vipType: Int = 0,
    val vipToken: String = "",
) {
    val isLoggedIn: Boolean get() = token.isNotBlank() && userid.isNotBlank() && userid != "0"
}

internal data class KugouQualityChoice(
    val apiQuality: String,
    val nominalKbps: Int,
    val hash: String,
)

internal data class KugouCookieLogin(
    val token: String,
    val userid: String,
    val dfid: String = "",
    val nickname: String = "",
    val vipType: Int = 0,
    val vipToken: String = "",
)

// ---------------------------------------------------------------------------
// Signing and request construction
// ---------------------------------------------------------------------------

internal fun kugouMd5Hex(input: String): String =
    MessageDigest.getInstance("MD5")
        .digest(input.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

internal fun kugouSignAndroid(params: Map<String, String>, body: String = ""): String {
    val sorted = params.keys.sorted().joinToString("") { key -> "$key=${params[key].orEmpty()}" }
    return kugouMd5Hex("$KUGOU_LITE_ANDROID_SALT$sorted$body$KUGOU_LITE_ANDROID_SALT")
}

internal fun kugouSignWeb(params: Map<String, String>, body: String = ""): String {
    val sorted = params.keys.sorted().joinToString("") { key -> "$key=${params[key].orEmpty()}" }
    return kugouMd5Hex("$KUGOU_WEB_SALT$sorted$body$KUGOU_WEB_SALT")
}

internal fun kugouCalculateMid(seed: String): String {
    val bytes = MessageDigest.getInstance("MD5").digest(seed.toByteArray(Charsets.UTF_8))
    return BigInteger(1, bytes).toString(10)
}

internal fun kugouNormalizeMid(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return kugouCalculateMid("nightingale")
    if (trimmed.all { it in '0'..'9' }) return trimmed
    // Migrate legacy 32-char hex mid to unsigned base-10 integer string.
    if (trimmed.length == 32 && trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
        return runCatching { BigInteger(trimmed, 16).toString(10) }
            .getOrElse { kugouCalculateMid(trimmed) }
    }
    return kugouCalculateMid(trimmed)
}

internal fun kugouDefaultAndroidParams(
    auth: KugouAuthSnapshot,
    nowSec: Long,
    extra: Map<String, String> = emptyMap(),
): LinkedHashMap<String, String> {
    val mid = kugouNormalizeMid(auth.mid)
    return linkedMapOf<String, String>().apply {
        put("dfid", auth.dfid.ifBlank { "-" })
        put("mid", mid)
        put("uuid", "-")
        put("appid", KUGOU_LITE_APPID)
        put("clientver", KUGOU_LITE_CLIENTVER)
        put("clienttime", nowSec.toString())
        if (auth.isLoggedIn) {
            put("userid", auth.userid)
            put("token", auth.token)
        }
        putAll(extra)
    }
}

private fun encodeForm(form: Map<String, String>): String =
    form.entries.joinToString("&") { (key, value) ->
        URLEncoder.encode(key, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8")
    }

/**
 * Builds the complete signed request without touching the network. The body is
 * built *before* signing, so form/JSON bodies are signed exactly as sent
 * (previously the form branch signed an empty body).
 */
internal fun buildKugouGatewayRequest(
    auth: KugouAuthSnapshot,
    path: String,
    nowSec: Long,
    method: String = "GET",
    baseUrl: String = KUGOU_DEFAULT_GATEWAY,
    extraParams: Map<String, String> = emptyMap(),
    jsonBody: String? = null,
    formBody: Map<String, String>? = null,
    routerHost: String? = null,
    userAgent: String? = null,
): KugouGatewayRequest {
    val params = kugouDefaultAndroidParams(auth, nowSec, extraParams)
    val upperMethod = method.uppercase(Locale.ROOT)
    val body: String?
    val contentType: String?
    when {
        upperMethod == "POST" && jsonBody != null -> {
            body = jsonBody
            contentType = "application/json; charset=utf-8"
        }
        upperMethod == "POST" && formBody != null -> {
            body = encodeForm(formBody)
            contentType = "application/x-www-form-urlencoded"
        }
        upperMethod == "POST" -> {
            body = ""
            contentType = "application/x-www-form-urlencoded"
        }
        else -> {
            body = null
            contentType = null
        }
    }
    val signature = kugouSignAndroid(params, body.orEmpty())
    val urlBuilder = "$baseUrl$path".toHttpUrl().newBuilder()
    params.forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
    urlBuilder.addQueryParameter("signature", signature)
    val headers = linkedMapOf<String, String>().apply {
        put("User-Agent", userAgent ?: KUGOU_ANDROID_UA)
        put("dfid", auth.dfid.ifBlank { "-" })
        put("mid", params["mid"].orEmpty())
        put("clienttime", params["clienttime"].orEmpty())
        // Same internal markers the reference client sends on every request.
        put("kg-rc", "1")
        put("kg-thash", "5d816a0")
        put("kg-rec", "1")
        put("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
    }
    if (!routerHost.isNullOrBlank()) headers["x-router"] = routerHost
    val query = LinkedHashMap(params).apply { put("signature", signature) }
    return KugouGatewayRequest(
        method = upperMethod,
        url = urlBuilder.build().toString(),
        headers = headers,
        body = body,
        contentType = contentType,
        queryParams = query,
    )
}

// ---------------------------------------------------------------------------
// Gateway result classification and safe logging
// ---------------------------------------------------------------------------

internal fun kugouRedactForLog(raw: String, maxLength: Int = 160): String {
    if (raw.isBlank()) return ""
    var sanitized = raw.replace(
        Regex("(?i)(token|signature|viptoken|vip_token|authorization|auth|key|p)=([^&\\s]+)"),
    ) { match -> "${match.groupValues[1]}=***" }
    sanitized = sanitized.replace(Regex("(?i)(https?://[^\\s?]+)\\?[^\\s]*")) { match ->
        "${match.groupValues[1]}?***"
    }
    sanitized = sanitized.replace(Regex("[\\r\\n\\t]+"), " ").trim()
    return if (sanitized.length > maxLength) sanitized.take(maxLength) + "…" else sanitized
}

private fun kugouIntFlag(element: JsonElement?): Int = when (element) {
    null, is JsonNull -> 0
    is JsonPrimitive -> element.content.toIntOrNull()
        ?: element.content.toDoubleOrNull()?.toInt()
        ?: when (element.content.lowercase(Locale.ROOT)) {
            "true" -> 1
            "false" -> 0
            "" -> 0
            else -> 1
        }
    is JsonArray -> if (element.isNotEmpty()) -1 else 0
    is JsonObject -> if (element.isNotEmpty()) -1 else 0
}

internal fun kugouFailProcessFlag(element: JsonElement?): Int = kugouIntFlag(element)

internal fun parseKugouJsonObject(body: String): JsonObject? =
    runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()

private fun JsonObject.objectAt(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.arrayAt(key: String): JsonArray? = this[key] as? JsonArray

private fun JsonObject.objectOrJsonString(key: String): JsonObject? = when (val value = this[key]) {
    is JsonObject -> value
    is JsonPrimitive -> if (value.isString) parseKugouJsonObject(value.content) else null
    else -> null
}

private fun JsonObject.stringAt(vararg keys: String): String {
    for (key in keys) {
        val value = this[key] ?: continue
        if (value is JsonNull) continue
        val primitive = value as? JsonPrimitive ?: continue
        if (primitive.content.isNotBlank() && primitive.content != "null") return primitive.content
    }
    return ""
}

private fun JsonObject.intAt(vararg keys: String): Int? {
    for (key in keys) {
        val value = this[key] ?: continue
        if (value is JsonNull) continue
        val primitive = value as? JsonPrimitive ?: continue
        primitive.content.toIntOrNull()?.let { return it }
        primitive.content.toDoubleOrNull()?.let { return it.toInt() }
        when (primitive.content.lowercase(Locale.ROOT)) {
            "true" -> return 1
            "false" -> return 0
        }
    }
    return null
}

private fun JsonObject.longAt(vararg keys: String): Long? {
    for (key in keys) {
        val value = this[key] ?: continue
        if (value is JsonNull) continue
        val primitive = value as? JsonPrimitive ?: continue
        primitive.content.toLongOrNull()?.let { return it }
        primitive.content.toDoubleOrNull()?.let { return it.toLong() }
    }
    return null
}

private fun JsonObject.firstPresent(vararg keys: String): JsonElement? {
    for (key in keys) {
        val value = this[key] ?: continue
        if (value is JsonNull) continue
        return value
    }
    return null
}

internal fun classifyKugouGatewayResponse(httpStatus: Int, body: String?): KugouGatewayResult {
    val text = body?.trim().orEmpty()
    val json = if (text.startsWith("{")) parseKugouJsonObject(text) else null
    val apiStatus = json?.let { it["status"]?.let { element -> kugouIntFlagOrNull(element) } }
    val errorCode = json?.let {
        it["error_code"]?.let { element -> kugouIntFlagOrNull(element) }
            ?: it["errcode"]?.let { element -> kugouIntFlagOrNull(element) }
    }
    val errorMessage = json?.let {
        it.stringAt("error_msg", "msg", "message", "status_msg").takeIf(String::isNotBlank)
    }
    val hasApiFailure = (apiStatus != null && apiStatus != 1) ||
        (errorCode != null && errorCode != 0)
    val failure: KugouGatewayFailure?
    val failureMessage: String?
    when {
        httpStatus !in 200..299 -> {
            failure = KugouGatewayFailure.HTTP
            failureMessage = "HTTP $httpStatus" + if (!errorMessage.isNullOrBlank()) "：$errorMessage" else ""
        }
        text.isEmpty() -> {
            failure = KugouGatewayFailure.PARSE
            failureMessage = "空响应"
        }
        json == null -> {
            failure = KugouGatewayFailure.PARSE
            failureMessage = "响应不是 JSON"
        }
        hasApiFailure -> {
            failure = KugouGatewayFailure.API
            failureMessage = errorMessage?.takeIf(String::isNotBlank)
                ?: "业务错误（${errorCode?.takeIf { it != 0 } ?: apiStatus ?: 0}）"
        }
        else -> {
            failure = null
            failureMessage = null
        }
    }
    return KugouGatewayResult(
        httpStatus = httpStatus,
        body = body,
        apiStatus = apiStatus,
        errorCode = errorCode,
        errorMessage = errorMessage,
        failure = failure,
        failureMessage = failureMessage,
    )
}

private fun kugouIntFlagOrNull(element: JsonElement): Int? = when (element) {
    is JsonNull -> null
    is JsonPrimitive -> element.content.toIntOrNull()
        ?: element.content.toDoubleOrNull()?.toInt()
        ?: element.content.toBooleanStrictOrNull()?.let { if (it) 1 else 0 }
    else -> null
}

internal fun classifyKugouGatewayException(error: Throwable): KugouGatewayResult {
    val message = error.message.orEmpty()
    val timedOut = error is SocketTimeoutException ||
        error is InterruptedIOException ||
        error.javaClass.simpleName.contains("Timeout", ignoreCase = true) ||
        message.contains("timeout", ignoreCase = true) ||
        message.contains("timed out", ignoreCase = true)
    val type = error.javaClass.simpleName.ifBlank { "Exception" }
    return KugouGatewayResult(
        failure = if (timedOut) KugouGatewayFailure.TIMEOUT else KugouGatewayFailure.NETWORK,
        failureMessage = kugouRedactForLog(message).ifBlank { type },
        exceptionType = type,
    )
}

// ---------------------------------------------------------------------------
// Stream planning and parsing
// ---------------------------------------------------------------------------

internal fun kugouEffectiveVip(isLoggedIn: Boolean, vipType: Int): Int =
    if (isLoggedIn) vipType.coerceAtLeast(0) else 0

/**
 * Ordered high-to-low quality choices. Kugou's lowest redeemable tier is 128 kbps,
 * so a cap below 128 is clamped to 128 as the closest available tier; nothing above
 * the cap is ever requested for caps >= 128.
 */
internal fun planKugouQualities(
    preferLossless: Boolean,
    maxKbps: Int?,
    baseHash: String,
    sqHash: String?,
    hqHash: String?,
): List<KugouQualityChoice> {
    val choices = buildList {
        if (preferLossless) {
            add(KugouQualityChoice("flac", 1000, sqHash?.takeIf(String::isNotBlank) ?: baseHash))
        }
        add(KugouQualityChoice("320", 320, hqHash?.takeIf(String::isNotBlank) ?: baseHash))
        add(KugouQualityChoice("128", 128, baseHash))
    }
    if (maxKbps == null) return choices
    val cap = maxKbps.coerceAtLeast(128)
    return choices.filter { choice ->
        val losslessAllowed = choice.apiQuality != "flac" || maxKbps >= 1000
        losslessAllowed && choice.nominalKbps <= cap
    }
}

internal fun kugouBitrateAllowed(bitrateKbps: Int, isLossless: Boolean, maxKbps: Int?): Boolean {
    if (maxKbps == null) return true
    val cap = maxKbps.coerceAtLeast(128)
    if (isLossless && maxKbps < 1000) return false
    return bitrateKbps <= cap
}

internal fun kugouIsTrial(
    isFreePart: Int,
    failProcess: Int,
    durationSec: Int,
    fileSizeBytes: Long,
    bitrateKbps: Int,
    expectedDurationSec: Int,
): Boolean {
    if (isFreePart == 1) return true
    if (failProcess != 0) return true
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

internal fun buildKugouPrivUrlPayload(
    hash: String,
    albumAudioId: String,
    qualities: List<String>,
    token: String,
    vipType: Int,
    vipToken: String,
    mid: String,
    userId: String,
    trackerKey: String,
    collectTimeMs: Long,
): String = buildJsonObject {
    put("area_code", "1")
    put("behavior", "play")
    put("qualities", JsonArray(qualities.map { JsonPrimitive(it) }))
    putJsonObject("resource") {
        // v6/priv_url unmarshals album_audio_id as a JSON string.
        put("album_audio_id", (albumAudioId.toLongOrNull() ?: 0L).toString())
        put("collect_list_id", "3")
        put("collect_time", collectTimeMs)
        put("hash", hash)
        put("id", 0)
        put("page_id", 1)
        put("type", "audio")
    }
    put("token", token)
    putJsonObject("tracker_param") {
        put("all_m", 1)
        put("auth", "")
        put("is_free_part", 0)
        put("key", trackerKey)
        put("module_id", 0)
        put("need_climax", 0)
        put("need_xcdn", 1)
        put("open_time", "")
        put("pid", "411")
        put("pidversion", "3001")
        put("priv_vip_type", "6")
        put("viptoken", vipToken)
    }
    put("userid", userId)
    put("vip", vipType)
}.toString()

internal fun buildKugouV5QueryParams(
    albumId: String,
    hash: String,
    quality: String,
    albumAudioId: String,
    trackerKey: String,
): Map<String, String> = linkedMapOf(
    "album_id" to (albumId.toLongOrNull() ?: 0L).toString(),
    "area_code" to "1",
    "hash" to hash,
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
    "key" to trackerKey,
)

internal fun normalizeKugouCoverUrl(raw: String?): String? {
    val clean = raw?.trim().orEmpty()
    if (clean.isBlank()) return null
    return clean
        .replace("{size}", "480")
        .replaceFirst("http://imge.kugou.com", "https://imgessl.kugou.com")
        .replaceFirst("https://imge.kugou.com", "https://imgessl.kugou.com")
        .replaceFirst("http://", "https://")
}

private fun kugouHttpUrls(vararg elements: JsonElement?): List<String> {
    val out = mutableListOf<String>()
    fun visit(value: JsonElement?) {
        when (value) {
            is JsonArray -> value.forEach(::visit)
            is JsonPrimitive -> {
                if (!value.isString) return
                val url = value.content.trim()
                if (url.startsWith("http://") || url.startsWith("https://")) out += url
            }
            else -> Unit
        }
    }
    elements.forEach(::visit)
    return out.distinct()
}

private fun kugouFirstNonBlank(vararg values: String?): String =
    values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

private fun kugouCleanText(raw: String): String =
    raw.replace(Regex("<[^>]+>"), "").trim()

private fun kugouCoverUrl(obj: JsonObject, albumInfo: JsonObject?): String? {
    val candidates = mutableListOf<String>()
    listOf("Image", "AlbumImage", "cover", "Cover", "cover_url", "img", "pic", "sizable_cover")
        .forEach { key -> obj.stringAt(key).takeIf(String::isNotBlank)?.let(candidates::add) }
    albumInfo?.let { album ->
        listOf("sizable_cover", "cover", "img", "pic")
            .forEach { key -> album.stringAt(key).takeIf(String::isNotBlank)?.let(candidates::add) }
    }
    listOf(obj.objectOrJsonString("trans_param"), albumInfo?.objectOrJsonString("trans_param"))
        .forEach { trans ->
            trans?.stringAt("union_cover", "cover")?.takeIf(String::isNotBlank)?.let(candidates::add)
        }
    return candidates
        .filterNot { it.startsWith("{") }
        .mapNotNull(::normalizeKugouCoverUrl)
        .firstOrNull()
}

private fun kugouReadPrivilege(obj: JsonObject): Int {
    val element = obj.firstPresent("Privilege", "privilege", "privilege_level", "Privileges", "privileges")
    return when (element) {
        is JsonPrimitive -> kugouIntFlag(element)
        is JsonObject -> element.intAt("privilege", "level", "pl") ?: 0
        is JsonArray -> (element.firstOrNull() as? JsonObject)?.intAt("privilege", "level", "pl") ?: 0
        else -> 0
    }
}

private fun kugouReadPayType(obj: JsonObject): Int {
    val direct = obj.firstPresent("PayType", "pay_type", "paytype")
    if (direct != null) return kugouIntFlag(direct)
    val privilege = obj.objectAt("privilege")
    if (privilege != null) privilege.intAt("pay_type", "PayType")?.let { return it }
    val privileges = obj.arrayAt("privileges")?.firstOrNull() as? JsonObject
    return privileges?.intAt("pay_type", "PayType") ?: 0
}

private fun kugouReadFailProcess(obj: JsonObject): Int {
    val direct = obj.firstPresent("FailProcess", "fail_process", "failprocess")
    if (direct != null) return kugouFailProcessFlag(direct)
    val privilege = obj.objectAt("privilege")
    if (privilege != null) privilege.firstPresent("fail_process", "FailProcess")?.let {
        return kugouFailProcessFlag(it)
    }
    val privileges = obj.arrayAt("privileges")?.firstOrNull() as? JsonObject
    return privileges?.let { kugouFailProcessFlag(it["fail_process"] ?: it["FailProcess"]) } ?: 0
}

private fun kugouHashOffsetEndMs(obj: JsonObject): Int {
    val trans = obj.objectOrJsonString("trans_param") ?: return 0
    val hashOffset = when (val value = trans["hash_offset"]) {
        is JsonObject -> value
        is JsonPrimitive -> if (value.isString) parseKugouJsonObject(value.content) else null
        else -> null
    } ?: return 0
    return hashOffset.intAt("end_ms", "endMs") ?: 0
}

private data class KugouAccess(
    val privilege: Int,
    val payType: Int,
    val failProcess: Int,
    val sqPrivilege: Int,
    val hqPrivilege: Int,
    val hashOffsetEndMs: Int,
    val vipRequired: Boolean,
    val paid: Boolean,
    val trialOnly: Boolean,
)

private fun kugouAccess(
    obj: JsonObject,
    sq: JsonObject?,
    hq: JsonObject?,
    durationSec: Int,
): KugouAccess {
    val privilege = kugouReadPrivilege(obj)
    val payType = kugouReadPayType(obj)
    val failProcess = kugouReadFailProcess(obj)
    val sqPrivilege = sq?.let(::kugouReadPrivilege) ?: 0
    val hqPrivilege = hq?.let(::kugouReadPrivilege) ?: 0
    val endMs = kugouHashOffsetEndMs(obj)
    val trialByOffset = endMs > 0 && (durationSec <= 0 || endMs.toLong() < durationSec.toLong() * 1000L * 9L / 10L)
    val paid = payType != 0
    val vipRequired = paid || (privilege > 0 && privilege != 8)
    return KugouAccess(
        privilege = privilege,
        payType = payType,
        failProcess = failProcess,
        sqPrivilege = sqPrivilege,
        hqPrivilege = hqPrivilege,
        hashOffsetEndMs = endMs,
        vipRequired = vipRequired,
        paid = paid,
        trialOnly = failProcess != 0 || trialByOffset,
    )
}

private fun kugouSqHash(obj: JsonObject, audioInfo: JsonObject?): String? {
    val flat = kugouFirstNonBlank(
        obj.stringAt("SQFileHash", "sqhash", "sq_hash"),
        audioInfo?.stringAt("sqhash", "sq_hash"),
    )
    if (flat.isNotBlank()) return flat
    return obj.objectAt("SQ")?.stringAt("Hash", "hash")?.trim()?.takeIf(String::isNotBlank)
}

private fun kugouHqHash(obj: JsonObject, audioInfo: JsonObject?): String? {
    val flat = kugouFirstNonBlank(
        obj.stringAt("HQFileHash", "hqhash", "hq_hash", "320hash"),
        audioInfo?.stringAt("hqhash", "hq_hash", "320hash"),
    )
    if (flat.isNotBlank()) return flat
    return obj.objectAt("HQ")?.stringAt("Hash", "hash")?.trim()?.takeIf(String::isNotBlank)
}

internal fun parseKugouSearchLists(body: String): List<KugouTrack> {
    val root = parseKugouJsonObject(body) ?: return emptyList()
    val data = root.objectAt("data") ?: return emptyList()
    val lists = data.arrayAt("lists") ?: return emptyList()
    return lists.mapNotNull { element ->
        (element as? JsonObject)?.let(::parseKugouSearchItem)
    }
}

internal fun parseKugouRecommendList(body: String): List<KugouTrack> {
    val root = parseKugouJsonObject(body) ?: return emptyList()
    val data = root.objectAt("data") ?: return emptyList()
    val lists = data.arrayAt("song_list")
        ?: data.arrayAt("info")
        ?: data.arrayAt("lists")
        ?: return emptyList()
    return lists.mapNotNull { element ->
        (element as? JsonObject)?.let(::parseKugouSearchItem)
    }
}

private fun parseKugouSearchItem(obj: JsonObject): KugouTrack? {
    val audioInfo = obj.objectAt("audio_info")
    val sqObj = obj.objectAt("SQ")
    val hqObj = obj.objectAt("HQ")
    val hash = kugouFirstNonBlank(
        obj.stringAt("FileHash", "Hash", "hash", "filehash"),
        audioInfo?.stringAt("hash", "Hash"),
    )
    if (hash.isBlank()) return null
    val sqHash = kugouSqHash(obj, audioInfo)
    val hqHash = kugouHqHash(obj, audioInfo)
    val fullName = kugouCleanText(obj.stringAt("FileName", "filename"))
    val baseTitle = kugouCleanText(obj.stringAt("SongName", "OriSongName", "songname", "song_name", "name"))
    val suffix = obj.stringAt("Suffix", "suffix").trim()
    val title = run {
        val base = baseTitle.ifBlank {
            val parts = fullName.split(" - ", limit = 2)
            if (parts.size == 2) parts[1].trim() else fullName
        }
        if (suffix.isNotBlank() && !base.contains(suffix, ignoreCase = true)) "$base $suffix".trim() else base
    }
    if (title.isBlank()) return null
    val fullParts = fullName.split(" - ", limit = 2)
    val rawArtist = kugouCleanText(obj.stringAt("SingerName", "singername", "author_name", "SingerName2"))
    val artist = rawArtist
        .ifBlank { if (fullParts.size == 2) fullParts[0].trim() else "" }
        .replace("、", " / ")
        .trim()
        .ifBlank { "未知歌手" }
    val albumInfo = obj.objectAt("album_info")
    val album = obj.stringAt("AlbumName", "album_name", "albumname")
        .ifBlank { albumInfo?.stringAt("album_name", "AlbumName").orEmpty() }
        .takeIf(String::isNotBlank)
    val cover = kugouCoverUrl(obj, albumInfo)
    val albumId = kugouFirstNonBlank(
        obj.stringAt("AlbumID", "album_id", "albumid"),
        albumInfo?.stringAt("album_id", "AlbumID"),
    ).ifBlank { "0" }
    val albumAudioId = kugouFirstNonBlank(
        obj.stringAt("MixSongID", "mixsongid", "album_audio_id", "audio_id", "Audioid", "Scid"),
        audioInfo?.stringAt("audio_id", "mixsongid"),
    ).ifBlank { "0" }
    val rawDuration = obj.intAt("Duration", "duration")
    val durationSec = when {
        rawDuration != null -> rawDuration
        else -> {
            val ms = obj.intAt("timelength", "timelen")
            if (ms != null && ms > 1000) ms / 1000 else (ms ?: 0)
        }
    }
    val flags = kugouAccess(obj, sqObj, hqObj, durationSec)
    return KugouTrack(
        hash = hash,
        sqHash = sqHash,
        hqHash = hqHash,
        albumId = albumId,
        albumAudioId = albumAudioId,
        title = title,
        artist = artist,
        album = album,
        durationSec = durationSec,
        coverUrl = cover,
        privilege = flags.privilege,
        payType = flags.payType,
        failProcess = flags.failProcess,
        sqPrivilege = flags.sqPrivilege,
        hqPrivilege = flags.hqPrivilege,
        hashOffsetEndMs = flags.hashOffsetEndMs,
        vipRequired = flags.vipRequired,
        paid = flags.paid,
        trialOnly = flags.trialOnly,
    )
}

internal fun parseKugouPrivStream(
    body: String,
    expectedDurationSec: Int,
    maxKbps: Int? = null,
): KugouStream? {
    val root = parseKugouJsonObject(body) ?: return null
    val data = root.arrayAt("data") ?: return null
    val candidates = data.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        if ((item.intAt("status") ?: 1) == 0) return@mapNotNull null
        val info = item.objectAt("info") ?: item
        val trackerType = info.stringAt("tracker_type").lowercase(Locale.ROOT)
        if (trackerType == "part" || trackerType == "preview") return@mapNotNull null
        val urls = kugouHttpUrls(info["tracker_url"], item["url"])
        if (urls.isEmpty()) return@mapNotNull null
        val isFreePart = listOf(
            item["is_free_part"], info["is_free_part"], item["free_part"], info["free_part"],
        ).any { kugouIntFlag(it) != 0 }
        val failProcess = listOf(item["fail_process"], info["fail_process"])
            .map { kugouFailProcessFlag(it) }
            .firstOrNull { it != 0 } ?: 0
        val rawDuration = info.intAt("duration") ?: item.intAt("duration") ?: info.intAt("timelength") ?: 0
        val durationSec = if (rawDuration > 3600) rawDuration / 1000 else rawDuration
        val fileSize = maxOf(
            info.longAt("filesize", "fileSize") ?: 0L,
            item.longAt("filesize", "fileSize") ?: 0L,
        )
        val ext = kugouFirstNonBlank(
            info.stringAt("extname", "extName", "ext"),
            item.stringAt("extName", "extname", "ext"),
            "mp3",
        ).lowercase(Locale.ROOT)
        val rawBr = info.intAt("bitrate", "bitRate") ?: item.intAt("bitRate", "bitrate") ?: 128
        val br = if (rawBr > 10_000) rawBr / 1000 else rawBr
        val lossless = ext == "flac" || br >= 700
        if (kugouIsTrial(if (isFreePart) 1 else 0, failProcess, durationSec, fileSize, br, expectedDurationSec)) {
            return@mapNotNull null
        }
        if (!kugouBitrateAllowed(br, lossless, maxKbps)) return@mapNotNull null
        KugouStream(
            url = urls.first(),
            bitrateKbps = br,
            codec = ext,
            isLossless = lossless,
            durationSec = durationSec,
            fileSizeBytes = fileSize,
            isPreview = false,
            fallbackUrls = urls.drop(1),
        )
    }
    return candidates.sortedWith(
        compareByDescending<KugouStream> { it.isLossless }.thenByDescending { it.bitrateKbps },
    ).firstOrNull()
}

internal fun parseKugouV5Stream(
    body: String,
    expectedDurationSec: Int,
    maxKbps: Int? = null,
): KugouStream? {
    val root = parseKugouJsonObject(body) ?: return null
    if ((root.intAt("status") ?: 0) != 1) return null
    val urls = kugouHttpUrls(root["url"], root["backupUrl"], root["backup_url"])
    if (urls.isEmpty()) return null
    val isFreePart = listOf(root["is_free_part"], root["free_part"]).any { kugouIntFlag(it) != 0 }
    val failProcess = listOf(root["fail_process"]).map { kugouFailProcessFlag(it) }.firstOrNull { it != 0 } ?: 0
    // v5/url reports timeLength in seconds even for tracks longer than an hour.
    val durationSec = root.intAt("timeLength", "duration") ?: 0
    val fileSize = maxOf(root.longAt("fileSize", "filesize") ?: 0L, 0L)
    val ext = root.stringAt("extName", "extname", "ext").ifBlank { "mp3" }.lowercase(Locale.ROOT)
    val rawBr = root.intAt("bitRate", "bitrate") ?: 128_000
    val br = if (rawBr > 10_000) rawBr / 1000 else rawBr
    val lossless = ext == "flac" || br >= 700
    if (kugouIsTrial(if (isFreePart) 1 else 0, failProcess, durationSec, fileSize, br, expectedDurationSec)) {
        return null
    }
    if (!kugouBitrateAllowed(br, lossless, maxKbps)) return null
    return KugouStream(
        url = urls.first(),
        bitrateKbps = br,
        codec = ext,
        isLossless = lossless,
        durationSec = durationSec,
        fileSizeBytes = fileSize,
        isPreview = false,
        fallbackUrls = urls.drop(1),
    )
}

// ---------------------------------------------------------------------------
// User playlist request bodies and parsers
// ---------------------------------------------------------------------------

internal fun buildKugouUserPlaylistPayload(
    userId: String,
    token: String,
    page: Int,
    pageSize: Int,
): String = buildJsonObject {
    put("userid", userId.toLongOrNull() ?: 0L)
    put("token", token)
    put("total_ver", 979)
    put("type", 2)
    put("page", page)
    put("pagesize", pageSize)
}.toString()

internal fun buildKugouPlaylistTracksV3Payload(
    listId: String,
    userId: String,
    token: String,
    page: Int,
    pageSize: Int,
    type: Int,
): String = buildJsonObject {
    put("listid", listId)
    put("userid", userId)
    put("type", type)
    put("page", page)
    put("pagesize", pageSize)
    put("area_code", 1)
    put("allplatform", 1)
    put("show_cover", 1)
    put("token", token)
}.toString()

internal fun buildKugouPlaylistTracksLegacyPayload(
    globalCollectionId: String,
    userId: String,
    token: String,
    page: Int,
    pageSize: Int,
): String = buildJsonObject {
    put("userid", userId.toLongOrNull() ?: 0L)
    put("token", token)
    put("global_collection_id", globalCollectionId)
    put("page", page)
    put("pagesize", pageSize)
    put("need_sort", 1)
    put("module", "CloudMusic")
}.toString()

internal fun parseKugouUserPlaylists(body: String): List<KugouUserPlaylist> {
    val root = parseKugouJsonObject(body) ?: return emptyList()
    val data = root["data"]
    val info = when (data) {
        is JsonArray -> data
        is JsonObject -> data.arrayAt("info") ?: data.arrayAt("list") ?: root.arrayAt("info")
        else -> root.arrayAt("info")
    } ?: return emptyList()
    return info.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val gcid = obj.stringAt(
            "list_create_gid", "global_collection_id", "global_specialid", "specialid",
        )
        val listId = obj.stringAt("listid", "list_id", "id")
        val name = obj.stringAt("name", "listname", "list_name", "specialname", "title").trim()
        if (name.isBlank() || (gcid.isBlank() && listId.isBlank())) return@mapNotNull null
        val cover = kugouCoverUrl(obj, obj.objectAt("album_info"))
        val count = obj.intAt("count", "song_count", "songcount", "song_num") ?: 0
        val type = obj.intAt("type") ?: 0
        KugouUserPlaylist(
            id = listId,
            globalCollectionId = gcid.ifBlank { listId },
            name = name,
            coverUrl = cover,
            count = count,
            isLikeList = name == "我喜欢" || type == 1,
            type = type,
        )
    }
}

internal fun parseKugouPlaylistTracks(body: String): List<KugouTrack> {
    val root = parseKugouJsonObject(body) ?: return emptyList()
    val data = root["data"]
    val info = when (data) {
        is JsonArray -> data
        is JsonObject -> {
            data.arrayAt("info")
                ?: data.arrayAt("songs")
                ?: data.arrayAt("list")
                ?: data.objectAt("info")?.arrayAt("songs")
                ?: data.objectAt("info")?.arrayAt("info")
                ?: root.arrayAt("info")
        }
        else -> root.arrayAt("info") ?: root.arrayAt("songs")
    } ?: return emptyList()
    return info.mapNotNull { element ->
        (element as? JsonObject)?.let(::parseKugouPlaylistTrackItem)
    }
}

private fun parseKugouPlaylistTrackItem(obj: JsonObject): KugouTrack? {
    val audioInfo = obj.objectAt("audio_info")
    val albumInfo = obj.objectAt("album_info")
    val merged = if (audioInfo != null) {
        JsonObject(audioInfo.toMap() + obj.toMap())
    } else {
        obj
    }
    val sqObj = obj.objectAt("SQ") ?: audioInfo?.objectAt("SQ")
    val hqObj = obj.objectAt("HQ") ?: audioInfo?.objectAt("HQ")
    val hash = kugouFirstNonBlank(
        obj.stringAt("hash", "Hash", "FileHash", "filehash"),
        audioInfo?.stringAt("hash", "Hash"),
    )
    if (hash.isBlank()) return null
    val sqHash = kugouSqHash(obj, audioInfo)
    val hqHash = kugouHqHash(obj, audioInfo)
    val fullName = kugouCleanText(obj.stringAt("name", "filename", "FileName"))
    val rawTitle = kugouCleanText(obj.stringAt("songname", "SongName", "audio_name", "AudioName"))
    val rawArtist = kugouCleanText(obj.stringAt("singername", "SingerName", "author_name", "AuthorName"))
    val parts = fullName.split(" - ", limit = 2)
    val baseTitle = rawTitle.ifBlank {
        if (parts.size == 2) parts[1].trim() else fullName
    }
    val suffix = obj.stringAt("Suffix", "suffix").trim()
    val title = if (suffix.isNotBlank() && !baseTitle.contains(suffix, ignoreCase = true)) {
        "$baseTitle $suffix".trim()
    } else {
        baseTitle
    }
    if (title.isBlank()) return null
    val artist = rawArtist
        .ifBlank { if (parts.size == 2) parts[0].trim() else "" }
        .replace("、", " / ")
        .trim()
        .ifBlank { "未知歌手" }
    val album = kugouFirstNonBlank(
        obj.stringAt("album_name", "AlbumName", "albumname", "albuminfo"),
        albumInfo?.stringAt("album_name", "AlbumName"),
    ).takeIf { it.isNotBlank() && !it.startsWith("{") }
    val albumId = kugouFirstNonBlank(
        obj.stringAt("album_id", "AlbumID", "albumid"),
        albumInfo?.stringAt("album_id", "AlbumID"),
    ).ifBlank { "0" }
    val albumAudioId = kugouFirstNonBlank(
        obj.stringAt("mixsongid", "MixSongID", "album_audio_id", "audio_id", "Audioid", "AlbumAudioID"),
        audioInfo?.stringAt("audio_id", "mixsongid"),
    ).ifBlank { "0" }
    val durationSec = kugouPlaylistDurationSeconds(obj, audioInfo)
    val cover = kugouCoverUrl(obj, albumInfo)
    val flags = kugouAccess(merged, sqObj, hqObj, durationSec)
    return KugouTrack(
        hash = hash,
        sqHash = sqHash,
        hqHash = hqHash,
        albumId = albumId,
        albumAudioId = albumAudioId,
        title = title,
        artist = artist,
        album = album,
        durationSec = durationSec,
        coverUrl = cover,
        privilege = flags.privilege,
        payType = flags.payType,
        failProcess = flags.failProcess,
        sqPrivilege = flags.sqPrivilege,
        hqPrivilege = flags.hqPrivilege,
        hashOffsetEndMs = flags.hashOffsetEndMs,
        vipRequired = flags.vipRequired,
        paid = flags.paid,
        trialOnly = flags.trialOnly,
    )
}

private fun kugouPlaylistDurationSeconds(obj: JsonObject, audioInfo: JsonObject?): Int {
    val ms = obj.intAt("timelen", "timelength", "time_length", "timeLength")
        ?: audioInfo?.intAt("timelength", "timelen", "time_length")
    if (ms != null) {
        return if (ms > 1000) ms / 1000 else ms
    }
    val raw = obj.intAt("duration", "Duration")
        ?: audioInfo?.intAt("duration", "Duration")
        ?: return 0
    return if (raw > 100_000) raw / 1000 else raw
}

internal fun <T> kugouPlaylistOutcome(
    result: KugouGatewayResult,
    parsed: List<T>,
    emptyMessage: String = "歌单为空",
): KugouResult<List<T>> = when {
    !result.isSuccess -> KugouResult.Failed(result)
    parsed.isEmpty() -> KugouResult.Empty(emptyMessage)
    else -> KugouResult.Success(parsed)
}

// ---------------------------------------------------------------------------
// Cookie / pasted credential parsing
// ---------------------------------------------------------------------------

private fun kugouDecodeComponent(value: String): String = runCatching {
    // URLDecoder turns '+' into a space; Kugou tokens can contain '+'.
    URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
}.getOrDefault(value)

/**
 * Parses `KuGoo=KugooID=...&t=...` compound cookies, independent cookies
 * (`token=...; userid=...`) or `userid:token`.
 *
 * A credential pair is always taken from one source: if the compound `KuGoo`
 * cookie carries any credential field, both token and userid must come from
 * it; stale independent cookies are never mixed in. Composite values are
 * URL-decoded exactly once.
 */
internal fun parseKugouCookieOrPair(raw: String): KugouCookieLogin? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null

    // userid:token can contain '=' in the token; check the pair shape first.
    val colonIndex = trimmed.indexOf(':')
    if (!trimmed.contains(';') && colonIndex > 0) {
        val left = trimmed.substring(0, colonIndex)
        if (!left.contains('=') && left.none { it.isWhitespace() }) {
            val uid = left.trim()
            val token = kugouDecodeComponent(trimmed.substring(colonIndex + 1).trim())
            if (uid.isNotBlank() && uid != "0" && token.isNotBlank()) {
                return KugouCookieLogin(token = token, userid = uid)
            }
        }
    }

    if (!trimmed.contains('=')) return null
    val composite = LinkedHashMap<String, String>()
    val independent = LinkedHashMap<String, String>()
    trimmed.split(';').forEach { part ->
        val index = part.indexOf('=')
        if (index <= 0) return@forEach
        val key = part.substring(0, index).trim().lowercase(Locale.ROOT)
        // Decode the outer value once. Composite sub-values are already plain
        // after this pass and must not be decoded a second time.
        val value = kugouDecodeComponent(part.substring(index + 1).trim())
        if (key.isEmpty() || value.isEmpty()) return@forEach
        if (key == "kugoo" || (value.contains('&') && value.contains('='))) {
            value.split('&').forEach { sub ->
                val subIndex = sub.indexOf('=')
                if (subIndex > 0) {
                    val subKey = sub.substring(0, subIndex).trim().lowercase(Locale.ROOT)
                    val subValue = sub.substring(subIndex + 1).trim()
                    if (subKey.isNotEmpty() && subValue.isNotEmpty()) composite[subKey] = subValue
                }
            }
        } else {
            independent[key] = value
        }
    }

    fun tokenOf(map: Map<String, String>): String =
        map["token"]?.takeIf(String::isNotBlank) ?: map["t"]?.takeIf(String::isNotBlank) ?: ""

    fun userIdOf(map: Map<String, String>): String =
        listOf("userid", "kugooid", "kugouid")
            .firstNotNullOfOrNull { key -> map[key]?.takeIf { it.isNotBlank() && it != "0" } }
            ?: ""

    val compositeHasCredentialKey = listOf("token", "t", "userid", "kugooid", "kugouid")
        .any {
            val value = composite[it]
            value != null
        }
    val token: String
    val userid: String
    val metadata: Map<String, String>
    if (compositeHasCredentialKey) {
        token = tokenOf(composite)
        userid = userIdOf(composite)
        if (token.isBlank() || userid.isBlank()) return null
        metadata = composite
    } else {
        token = tokenOf(independent)
        userid = userIdOf(independent)
        if (token.isBlank() || userid.isBlank()) return null
        metadata = LinkedHashMap<String, String>().apply {
            putAll(independent)
            putAll(composite)
        }
    }
    val dfid = (metadata["dfid"] ?: metadata["kg_dfid"])
        ?.takeIf { it.isNotBlank() && it != "-" }
        .orEmpty()
    val nickname = listOf("nickname", "ku_nick", "nick")
        .firstNotNullOfOrNull { key -> metadata[key]?.takeIf(String::isNotBlank) }
        .orEmpty()
    val vipToken = metadata["vip_token"].orEmpty()
    val vipType = metadata["vip_type"]?.toIntOrNull() ?: 0
    return KugouCookieLogin(
        token = token,
        userid = userid,
        dfid = dfid,
        nickname = nickname,
        vipType = vipType,
        vipToken = vipToken,
    )
}

// ---------------------------------------------------------------------------
// Token refresh, QR nickname, reward and login verification helpers
// ---------------------------------------------------------------------------

internal fun kugouTokenRefreshDue(lastTokenRefresh: Long, nowMs: Long): Boolean =
    lastTokenRefresh <= 0L || nowMs - lastTokenRefresh >= KUGOU_TOKEN_REFRESH_INTERVAL_MS

/**
 * The QR API's nickname is optional. Keep the stored name only when the QR
 * response belongs to the same account; a new account without a nickname stays
 * blank so the UI can show a neutral "已登录" instead of a placeholder.
 */
internal fun kugouQrNickname(
    rawNickname: String,
    existingUserid: String,
    existingNickname: String,
    newUserid: String,
): String {
    val raw = rawNickname.trim()
    if (raw.isNotBlank()) return raw
    return if (existingUserid.isNotBlank() && existingUserid == newUserid) existingNickname.trim() else ""
}

internal fun parseKugouRewardResult(result: KugouGatewayResult): KugouRewardInfo {
    val json = result.body?.let(::parseKugouJsonObject)
    if (json == null) {
        val message = when (result.failure) {
            KugouGatewayFailure.NETWORK, KugouGatewayFailure.TIMEOUT -> "请求未返回"
            KugouGatewayFailure.PARSE -> "响应解析失败"
            KugouGatewayFailure.HTTP -> "HTTP ${result.httpStatus}" +
                (result.errorMessage?.takeIf(String::isNotBlank)?.let { "：$it" } ?: "")
            else -> result.failureMessage ?: "请求未返回"
        }
        return KugouRewardInfo(
            status = 0,
            code = result.errorCode ?: -1,
            message = message,
        )
    }
    return KugouRewardInfo(
        status = json.intAt("status") ?: 0,
        code = json.intAt("error_code", "errcode") ?: 0,
        message = json.stringAt("error_msg", "status_msg", "msg", "message"),
    )
}

internal fun kugouIsDailyVipComplete(
    listenOk: Boolean,
    adCount: Int,
    adExhausted: Boolean,
    adFailure: String?,
): Boolean = listenOk && adFailure == null && (adCount > 0 || adExhausted)

internal fun parseKugouLoginVerification(
    result: KugouGatewayResult,
    expectedUserid: String = "",
): KugouLoginVerification {
    when (result.failure) {
        KugouGatewayFailure.NETWORK, KugouGatewayFailure.TIMEOUT ->
            return KugouLoginVerification.Unavailable("网络请求失败，无法验证登录凭证，请检查网络后重试")
        KugouGatewayFailure.HTTP -> {
            if (result.httpStatus == 401 || result.httpStatus == 403) {
                return KugouLoginVerification.Invalid(
                    result.errorCode ?: result.httpStatus,
                    "登录凭证无效或已过期",
                )
            }
            return KugouLoginVerification.Unavailable("登录验证服务异常（HTTP ${result.httpStatus}）")
        }
        KugouGatewayFailure.PARSE ->
            return KugouLoginVerification.Unavailable("登录验证响应解析失败")
        else -> Unit
    }
    val json = result.body?.let(::parseKugouJsonObject)
        ?: return KugouLoginVerification.Unavailable("登录验证响应解析失败")
    val status = json.intAt("status")
    val code = json.intAt("error_code", "errcode")
    if (result.failure == KugouGatewayFailure.API || status == 0 || (code != null && code != 0)) {
        val fallback = "登录凭证无效（${code?.takeIf { it != 0 } ?: status ?: 0}）"
        val message = json.stringAt("error_msg", "msg", "message").ifBlank { fallback }
        return KugouLoginVerification.Invalid(code?.takeIf { it != 0 } ?: status ?: 0, message)
    }
    val data = json.objectAt("data")
        ?: return KugouLoginVerification.Invalid(0, "酷狗未确认登录凭证有效")
    val valid = data.intAt("valid") ?: 0
    val auth = data.stringAt("auth")
    val returnedUser = data.stringAt("userid")
    if (expectedUserid.isNotBlank() && returnedUser.isNotBlank() && returnedUser != expectedUserid) {
        return KugouLoginVerification.Invalid(0, "登录账号与填写的不一致")
    }
    if (valid == 1 || auth.isNotBlank()) {
        return KugouLoginVerification.Valid(
            nickname = data.stringAt("nickname"),
            vipType = data.intAt("vip_type") ?: 0,
        )
    }
    return KugouLoginVerification.Invalid(0, "酷狗未确认登录凭证有效")
}
