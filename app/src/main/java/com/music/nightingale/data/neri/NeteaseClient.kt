package com.music.nightingale.data.neri

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import com.music.nightingale.data.domestic.AutoCheckInManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.brotli.dec.BrotliInputStream
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Encrypted Netease Cloud Music cookie/session store backed by 夜莺音乐's [EncryptedPrefs].
 */
object NeteaseCookieStore {
    private const val PREF_ENC = "nightingale_neri_netease"
    private const val PREF_PLAIN = "nightingale_neri_netease_plain"
    private const val KEY_COOKIE = "cookie"
    private const val KEY_NICKNAME = "nickname"

    private var prefs: SharedPreferences? = null
    private val _cookies = MutableStateFlow<Map<String, String>>(emptyMap())
    val cookies: StateFlow<Map<String, String>> = _cookies.asStateFlow()

    private val _nickname = MutableStateFlow<String?>(null)
    val nickname: StateFlow<String?> = _nickname.asStateFlow()

    val isLoggedIn: Boolean
        get() = !_cookies.value["MUSIC_U"].isNullOrBlank()

    fun init(context: Context) {
        val store = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
        prefs = store
        _cookies.value = parseCookieHeader(store.getString(KEY_COOKIE, "").orEmpty())
        _nickname.value = store.getString(KEY_NICKNAME, null)
    }

    fun saveCookieString(raw: String, nickname: String? = null) {
        val parsed = parseCookieHeader(raw)
        val merged = defaultCookies() + parsed
        val header = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        _cookies.value = merged
        if (nickname != null) _nickname.value = nickname
        prefs?.edit()
            ?.putString(KEY_COOKIE, header)
            ?.apply { if (nickname != null) putString(KEY_NICKNAME, nickname) }
            ?.apply()
        // A different MUSIC_U is a different account; the previous account's
        // check-in day/message must not be shown or treated as done for this one.
        AutoCheckInManager.syncNeteaseAccount()
    }

    fun clear() {
        _cookies.value = emptyMap()
        _nickname.value = null
        prefs?.edit()?.clear()?.apply()
        AutoCheckInManager.syncNeteaseAccount()
    }

    fun effectiveCookies(): Map<String, String> = defaultCookies() + _cookies.value

    /** Opaque, stable key for the account behind the current cookies. */
    fun accountKey(): String = accountKeyFor(_cookies.value)

    /**
     * Hash of MUSIC_U, so AutoCheckInManager can keep its stored check-in
     * result tied to one account without persisting the session cookie itself.
     */
    internal fun accountKeyFor(cookies: Map<String, String>): String {
        val musicU = cookies["MUSIC_U"].orEmpty()
        if (musicU.isBlank()) return ""
        return MessageDigest.getInstance("SHA-256")
            .digest(musicU.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun defaultCookies(): Map<String, String> = mapOf(
        "os" to "pc",
        "appver" to "8.10.35",
        "NMTID" to NeteaseCrypto.randomHex(16),
        "_ntes_nuid" to NeteaseCrypto.randomHex(16),
    )

    private fun sanitizeHeaderToken(raw: String): String =
        raw.trim().filter { it.code in 0x20..0x7E }

    fun parseCookieHeader(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        raw.replace('\r', ';').replace('\n', ';').split(';').forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val k = sanitizeHeaderToken(part.substring(0, idx))
                val v = sanitizeHeaderToken(part.substring(idx + 1))
                if (k.isNotEmpty()) out[k] = v
            }
        }
        return out
    }
}

data class NeteaseTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long,
    val coverUrl: String?,
    val hasLossless: Boolean,
    val hasHiRes: Boolean,
    val mvId: Long = 0L,
)

data class NeteaseStream(
    val url: String,
    val bitrateKbps: Int,
    val type: String,
    val level: String,
    val isPreview: Boolean,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val sampleRateHz: Int = 0,
    val fee: Int = 0,
)

/**
 * Outcome of a daily check-in, including whether retrying makes sense.
 *
 * A missing HTTP response (timeout, network error, 5xx) is transient; a
 * business refusal such as "not today's task" is not, and retrying it would
 * only hammer the endpoint.
 */
data class NeteaseCheckInResult(
    val success: Boolean,
    val message: String,
    val retryable: Boolean = false,
)

data class NeteaseLyricPayload(
    val yrc: String?,
    val lrc: String?,
    val tlyric: String?,
    val romalrc: String?,
)

/**
 * Ported from NeriPlayer (GPL-3.0): Netease Cloud Music API client.
 * Supports anonymous & logged-in search (with overseas cipher decode), playlists/charts,
 * multi-tier lossless stream URL resolution, YRC/LRC/translation lyrics, and QR login.
 */
object NeteaseClient {

    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    private const val EAPI_UA =
        "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/2.10.6.200601"

    private val h1Client by lazy {
        Http.apiClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .build()
    }

    /** Quality fallback chain mirroring NeriPlayer's NeteasePlaybackUrls. */
    val QUALITY_LADDER = listOf("jymaster", "hires", "lossless", "exhigh", "higher", "standard")

    suspend fun searchSongs(query: String, limit: Int = 25, offset: Int = 0): List<NeteaseTrack> =
        withContext(Dispatchers.IO) {
            val payload = mapOf(
                "s" to query,
                "type" to 1,
                "limit" to limit,
                "offset" to offset,
                "total" to true,
            )
            val weapi = runCatching {
                postWeApi("https://music.163.com/weapi/cloudsearch/get/web", payload)
            }.getOrNull()?.takeIf { body ->
                runCatching { JSONObject(body).optInt("code", -1) == 200 }.getOrDefault(false)
            }
            val body = weapi ?: run {
                // A cancelled search must not walk the fallback ladder; the
                // blocking call has a short callTimeout, and this stops the
                // next request as soon as that call returns.
                currentCoroutineContext().ensureActive()
                runCatching {
                    postEApi(
                        url = "https://interface.music.163.com/eapi/cloudsearch/pc",
                        apiPath = "/api/cloudsearch/pc",
                        payload = payload,
                    )
                }.getOrNull()
            } ?: return@withContext emptyList()

            parseSearchTracks(body)
        }

    /** Fetches tracks from a Netease playlist (resolving all `trackIds` in chunks when `tracks` is truncated). */
    suspend fun getPlaylistTracks(playlistId: Long, limit: Int = 2000): List<NeteaseTrack> =
        withContext(Dispatchers.IO) {
            val safeLimit = limit.coerceAtLeast(1)
            val detailN = safeLimit.coerceIn(1, 1000)
            val body = runCatching {
                postWeApi(
                    "https://music.163.com/weapi/v6/playlist/detail",
                    mapOf("id" to playlistId, "n" to detailN, "s" to 0),
                )
            }.getOrNull().orEmpty()

            var parsed = parsePlaylistDetail(body, safeLimit)
            if (parsed.tracksById.isEmpty() && parsed.trackIds.isEmpty()) {
                // Some user-created/liked playlists answer the weapi detail
                // endpoint without tracks or trackIds. The plain v6 detail endpoint
                // accepts the same session cookie and is a reliable fallback.
                currentCoroutineContext().ensureActive()
                val direct = runCatching {
                    getPlain("https://music.163.com/api/v6/playlist/detail?id=$playlistId")
                }.getOrNull()
                parsed = parsePlaylistDetail(direct.orEmpty(), safeLimit)
            }

            val tracksById = LinkedHashMap(parsed.tracksById)
            val trackIds = parsed.trackIds
            val missingIds = missingPlaylistTrackIds(trackIds, tracksById)

            if (missingIds.isNotEmpty()) {
                for (chunk in missingIds.chunked(PLAYLIST_DETAIL_CHUNK_SIZE)) {
                    currentCoroutineContext().ensureActive()
                    val resolved = resolveSongDetailsChunk(chunk)
                    resolved.forEach { tracksById.putIfAbsent(it.id, it) }
                }
            }

            if (trackIds.isNotEmpty()) {
                trackIds.mapNotNull { tracksById[it] }.take(safeLimit)
            } else {
                tracksById.values.take(safeLimit)
            }
        }

    private fun resolveSongDetailsChunk(chunk: List<Long>): List<NeteaseTrack> {
        if (chunk.isEmpty()) return emptyList()
        val cJson = chunk.joinToString(",", "[", "]") { "{\"id\":$it}" }
        val weApiSongs = runCatching {
            val body = postWeApi(
                "https://music.163.com/weapi/v3/song/detail",
                mapOf("c" to cJson),
            )
            parseSongsArray(body)
        }.getOrDefault(emptyList())
        if (weApiSongs.isNotEmpty()) return weApiSongs

        // Fallback to plain GET in sub-chunks of 100 to avoid HTTP 414 URI Too Long.
        return buildList {
            for (sub in chunk.chunked(PLAYLIST_PLAIN_CHUNK_SIZE)) {
                val plainSongs = runCatching {
                    val body = getPlain(
                        "https://music.163.com/api/song/detail/?ids=%5B${sub.joinToString(",")}%5D",
                    )
                    parseSongsArray(body)
                }.getOrDefault(emptyList())
                addAll(plainSongs)
            }
        }
    }

    private fun parseSongsArray(body: String): List<NeteaseTrack> {
        val songs = runCatching { JSONObject(body).optJSONArray("songs") }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until songs.length()) {
                parseTrackObject(songs.optJSONObject(i) ?: continue)?.let(::add)
            }
        }
    }

    private fun parsePlaylistDetail(body: String, limit: Int): NeteasePlaylistDetail {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return NeteasePlaylistDetail()
        val playlist = root.optJSONObject("playlist") ?: return NeteasePlaylistDetail()
        val tracksById = LinkedHashMap<Long, NeteaseTrack>()
        val tracks = playlist.optJSONArray("tracks")
        if (tracks != null) {
            for (i in 0 until tracks.length()) {
                val parsed = parseTrackObject(tracks.optJSONObject(i) ?: continue) ?: continue
                tracksById.putIfAbsent(parsed.id, parsed)
            }
        }
        val ids = playlist.optJSONArray("trackIds")
        val trackIds = if (ids != null) {
            val seen = HashSet<Long>()
            buildList {
                for (i in 0 until ids.length()) {
                    if (size >= limit) break
                    val obj = ids.optJSONObject(i) ?: continue
                    val id = obj.optLong("id", 0L)
                    if (id > 0L && seen.add(id)) add(id)
                }
            }
        } else {
            emptyList()
        }
        return NeteasePlaylistDetail(tracksById = tracksById, trackIds = trackIds)
    }

    private data class NeteasePlaylistDetail(
        val tracksById: Map<Long, NeteaseTrack> = emptyMap(),
        val trackIds: List<Long> = emptyList(),
    )

    internal fun missingPlaylistTrackIds(trackIds: List<Long>, tracksById: Map<Long, *>): List<Long> =
        trackIds.filter { it !in tracksById }

    private val PLAYLIST_DETAIL_CHUNK_SIZE = 300
    private val PLAYLIST_PLAIN_CHUNK_SIZE = 100

    private fun getPlain(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", cookieHeader())
            .get()
            .build()
        h1Client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Netease HTTP ${resp.code}")
            return decodeBody(resp)
        }
    }

    /**
     * Netease Cloud Music Similar Songs (`/weapi/v1/discovery/simiSong`).
     * Works both logged-in and anonymously for domestic similar-track recommendations.
     */
    suspend fun getSimiSongs(songId: Long, limit: Int = 20): List<NeteaseTrack> =
        withContext(Dispatchers.IO) {
            val body = runCatching {
                postWeApi(
                    "https://music.163.com/weapi/v1/discovery/simiSong",
                    mapOf("songid" to songId, "limit" to limit, "offset" to 0),
                )
            }.getOrNull() ?: return@withContext emptyList()
            val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext emptyList()
            val songs = root.optJSONArray("songs") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until minOf(songs.length(), limit)) {
                    parseTrackObject(songs.optJSONObject(i) ?: continue)?.let(::add)
                }
            }
        }

    /**
     * Netease Personalized New Songs (`/weapi/personalized/newsong`) — works anonymously!
     */
    suspend fun getPersonalizedNewSongs(limit: Int = 20): List<NeteaseTrack> =
        withContext(Dispatchers.IO) {
            val body = runCatching {
                postWeApi(
                    "https://music.163.com/weapi/personalized/newsong",
                    mapOf("type" to "recommend", "limit" to limit, "areaId" to 0),
                )
            }.getOrNull() ?: return@withContext emptyList()
            val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext emptyList()
            val items = root.optJSONArray("result") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until minOf(items.length(), limit)) {
                    val item = items.optJSONObject(i) ?: continue
                    val songObj = item.optJSONObject("song") ?: item
                    val parsed = parseTrackObject(songObj) ?: continue
                    val pic = item.optString("picUrl").takeIf { it.isNotBlank() }
                        ?.replaceFirst("http://", "https://")
                    add(if (parsed.coverUrl.isNullOrBlank() && pic != null) parsed.copy(coverUrl = pic) else parsed)
                }
            }
        }

    /**
     * Netease Daily Recommended Songs when logged in, falling back to Personalized New Songs for guests.
     */
    suspend fun getDailyRecommendedSongs(limit: Int = 25): List<NeteaseTrack> =
        withContext(Dispatchers.IO) {
            if (NeteaseCookieStore.isLoggedIn) {
                val body = runCatching {
                    postWeApi("https://music.163.com/weapi/v3/discovery/recommend/songs", emptyMap())
                }.getOrNull()
                val daily = body?.let { raw ->
                    val arr = runCatching { JSONObject(raw) }.getOrNull()
                        ?.optJSONObject("data")
                        ?.optJSONArray("dailySongs")
                        ?: return@let emptyList()
                    buildList {
                        for (i in 0 until minOf(arr.length(), limit)) {
                            parseTrackObject(arr.optJSONObject(i) ?: continue)?.let(::add)
                        }
                    }
                }.orEmpty()
                if (daily.isNotEmpty()) return@withContext daily
            }
            getPersonalizedNewSongs(limit)
        }

    /**
     * Netease Personal FM (`/weapi/v1/radio/get`) — returns fresh personalized radio tracks per call.
     */
    suspend fun getPersonalFm(limit: Int = 10): List<NeteaseTrack> = withContext(Dispatchers.IO) {
        val body = runCatching {
            postWeApi("https://music.163.com/weapi/v1/radio/get", emptyMap())
        }.getOrNull() ?: return@withContext emptyList()
        val arr = runCatching { JSONObject(body) }.getOrNull()
            ?.optJSONArray("data")
            ?: return@withContext emptyList()
        buildList {
            for (i in 0 until minOf(arr.length(), limit)) {
                parseTrackObject(arr.optJSONObject(i) ?: continue)?.let(::add)
            }
        }
    }

    /**
     * Netease Cloud Music Heartbeat Mode (心动模式 / `/api/playmode/intelligence/list`).
     * Uses EAPI intelligence mode when logged in, and seamlessly blends `getSimiSongs` +
     * `getPersonalizedNewSongs` + artist search when in guest mode so Heartbeat Mode always works!
     */
    suspend fun getHeartbeatSongs(
        seedSongId: Long,
        playlistId: Long = 3778678L,
        limit: Int = 25,
    ): List<NeteaseTrack> = withContext(Dispatchers.IO) {
        val result = LinkedHashMap<Long, NeteaseTrack>()

        if (NeteaseCookieStore.isLoggedIn && seedSongId > 0L) {
            val body = runCatching {
                postEApi(
                    url = "https://interface3.music.163.com/eapi/playmode/intelligence/list",
                    apiPath = "/api/playmode/intelligence/list",
                    payload = mapOf(
                        "songId" to seedSongId,
                        "type" to "fromPlayOne",
                        "playlistId" to playlistId,
                        "startMusicId" to seedSongId,
                        "count" to limit,
                    ),
                )
            }.getOrNull()
            if (body != null) {
                val data = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull()
                if (data != null) {
                    for (i in 0 until data.length()) {
                        val songInfo = data.optJSONObject(i)?.optJSONObject("songInfo") ?: continue
                        parseTrackObject(songInfo)?.let { t ->
                            if (t.id != seedSongId) result.putIfAbsent(t.id, t)
                        }
                    }
                }
            }
        }

        // Always enrich / fallback with real Netease similar songs (works in guest mode too!)
        if (result.size < limit && seedSongId > 0L) {
            val simi = getSimiSongs(seedSongId, limit = limit)
            simi.forEach { t -> if (t.id != seedSongId) result.putIfAbsent(t.id, t) }
            // Second-hop similarity expansion for richer Heartbeat radio queues
            val secondSeed = simi.firstOrNull()?.id
            if (result.size < limit && secondSeed != null && secondSeed != seedSongId) {
                getSimiSongs(secondSeed, limit = 15).forEach { t ->
                    if (t.id != seedSongId) result.putIfAbsent(t.id, t)
                }
            }
        }

        if (result.size < 8) {
            getPersonalizedNewSongs(limit).forEach { t ->
                if (t.id != seedSongId) result.putIfAbsent(t.id, t)
            }
        }

        result.values.take(limit)
    }

    /** Resolves a Netease songId for any Song (direct if Netease track, or smart search match). */
    suspend fun resolveSongIdFor(videoId: String, title: String, artist: String): Long? =
        withContext(Dispatchers.IO) {
            val direct = com.music.nightingale.data.sources.SourceRegistry.parseTrackKey(videoId)
                ?.let { (cfgId, trackId) ->
                    val kind = com.music.nightingale.data.sources.SourceRegistry.config(cfgId)?.kind
                    if (kind == com.music.nightingale.data.sources.SourceKind.NETEASE) trackId.toLongOrNull() else null
                }
            if (direct != null) return@withContext direct
            val cleanQuery = "$title $artist".trim()
            if (cleanQuery.isBlank()) return@withContext null
            searchSongs(cleanQuery, limit = 5).firstOrNull()?.id
        }

    suspend fun resolveStreamUrl(
        songId: Long,
        preferredLevel: String = "lossless",
        expectedDurationMs: Long = 0L,
        allowPreview: Boolean = false,
    ): NeteaseStream? =
        withContext(Dispatchers.IO) {
            resolveStreamUrlWith(
                songId = songId,
                preferredLevel = preferredLevel,
                expectedDurationMs = expectedDurationMs,
                allowPreview = allowPreview,
            ) { id, level, expected -> requestSongUrl(id, level, expected) }
        }

    /**
     * Resolves the best full-length tier in parallel.
     *
     * The quality ladder used to be walked one request at a time, so six
     * seven-second call timeouts meant the first stream could not arrive inside
     * playback's budget at all. Every tier from [preferredLevel] down is now
     * asked at once: the first full-length answer at the highest tier wins, and
     * lower tiers are cancelled as soon as nothing still running can outrank an
     * answer in hand. A preview at fee 1/4 (VIP-only / paid album) cancels the
     * lower tiers because they can only return previews too.
     *
     * [request] is injectable so this concurrency and priority logic is covered
     * by pure JVM tests without touching the network. Cancellation propagates
     * and cancels every in-flight tier.
     */
    internal suspend fun resolveStreamUrlWith(
        songId: Long,
        preferredLevel: String,
        expectedDurationMs: Long,
        allowPreview: Boolean,
        request: suspend (Long, String, Long) -> NeteaseStream?,
    ): NeteaseStream? = coroutineScope {
        val startIdx = QUALITY_LADDER.indexOf(preferredLevel).takeIf { it >= 0 } ?: 2
        val levels = QUALITY_LADDER.drop(startIdx)
        val pending = levels.mapIndexed { index, level ->
            index to async { request(songId, level, expectedDurationMs) }
        }.toMutableList()
        var best: NeteaseStream? = null
        var bestIndex = Int.MAX_VALUE
        var preview: NeteaseStream? = null
        var previewIndex = Int.MAX_VALUE
        try {
            while (pending.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val (index, candidate) = select<Pair<Int, NeteaseStream?>> {
                    pending.forEach { attempt -> attempt.second.onAwait { attempt.first to it } }
                }
                pending.removeAll { it.first == index }
                if (candidate == null) continue
                if (!candidate.isPreview) {
                    if (index < bestIndex) {
                        best = candidate
                        bestIndex = index
                    }
                } else {
                    if (index < previewIndex) {
                        preview = candidate
                        previewIndex = index
                    }
                    // VIP-only (fee=1) or paid album (fee=4): every lower tier
                    // also returns a 30s/33s preview, so stop asking them.
                    if (candidate.fee == 1 || candidate.fee == 4) {
                        pending.filter { it.first > index }.forEach { it.second.cancel() }
                        pending.removeAll { it.first > index }
                    }
                }
                // No still-running tier can outrank the best non-preview answer.
                if (best != null && pending.none { it.first < bestIndex }) break
            }
        } finally {
            pending.forEach { it.second.cancel() }
        }
        best ?: if (allowPreview) preview else null
    }

    private fun requestSongUrl(songId: Long, level: String, expectedDurationMs: Long = 0L): NeteaseStream? {
        val payload = mapOf(
            "ids" to "[$songId]",
            "level" to level,
            "encodeType" to "flac",
        )
        val body = runCatching {
            postEApi(
                url = "https://interface3.music.163.com/eapi/song/enhance/player/url/v1",
                apiPath = "/api/song/enhance/player/url/v1",
                payload = payload,
            )
        }.getOrNull() ?: return null

        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val item = root.optJSONArray("data")?.optJSONObject(0) ?: return null
        val url = item.optString("url").takeIf { it.startsWith("http") }
            ?.replaceFirst("http://", "https://")
            ?: return null
        val br = item.optInt("br", 0) / 1000
        val type = item.optString("type", "mp3").lowercase(Locale.ROOT)
        val resolvedLevel = item.optString("level", level)
        val timeMs = item.optLong("time", 0L)
        val sizeBytes = item.optLong("size", 0L)
        val sampleRateHz = item.optInt("sr", 0)
        val fee = item.optInt("fee", 0)
        val freeTrialObj = item.optJSONObject("freeTrialInfo")
        val hasFreeTrial = freeTrialObj != null &&
            freeTrialObj.optLong("end", 0L) > freeTrialObj.optLong("start", 0L) &&
            freeTrialObj.optLong("end", 0L) > 0L
        val shortTime = when {
            expectedDurationMs >= 75_000L && timeMs in 1L..65_000L && timeMs < (expectedDurationMs * 55L / 100L) -> true
            expectedDurationMs <= 0L && timeMs in 26_000L..36_000L && (fee == 1 || fee == 4) -> true
            else -> false
        }
        val shortSize = if (expectedDurationMs >= 75_000L && sizeBytes > 0L && br > 0) {
            val floorKbps = maxOf(64, (br * 55) / 100)
            val mostSec = sizeBytes * 8.0 / (floorKbps * 1000.0)
            mostSec < (expectedDurationMs / 1000.0) - 15.0
        } else {
            false
        }
        val isPreview = hasFreeTrial || shortTime || shortSize
        return NeteaseStream(
            url = url,
            bitrateKbps = br,
            type = type,
            level = resolvedLevel,
            isPreview = isPreview,
            durationMs = timeMs,
            sizeBytes = sizeBytes,
            sampleRateHz = sampleRateHz,
            fee = fee,
        )
    }

    suspend fun getLyrics(songId: Long): NeteaseLyricPayload? = withContext(Dispatchers.IO) {
        val payload = mapOf(
            "id" to songId,
            "cp" to false,
            "tv" to 0,
            "lv" to 0,
            "rv" to 0,
            "kv" to 0,
            "yv" to 0,
            "ytv" to 0,
            "yrv" to 0,
        )
        val body = runCatching {
            postEApi(
                url = "https://interface3.music.163.com/eapi/song/lyric/v1",
                apiPath = "/api/song/lyric/v1",
                payload = payload,
            )
        }.getOrNull() ?: return@withContext null

        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
        val yrc = root.optJSONObject("yrc")?.optString("lyric")?.takeIf { it.isNotBlank() }
        val lrc = root.optJSONObject("lrc")?.optString("lyric")?.takeIf { it.isNotBlank() }
        val tlyric = (root.optJSONObject("ytlrc")?.optString("lyric")?.takeIf { it.isNotBlank() }
            ?: root.optJSONObject("tlyric")?.optString("lyric")?.takeIf { it.isNotBlank() })
        val romalrc = (root.optJSONObject("yromalrc")?.optString("lyric")?.takeIf { it.isNotBlank() }
            ?: root.optJSONObject("romalrc")?.optString("lyric")?.takeIf { it.isNotBlank() })

        if (yrc == null && lrc == null) return@withContext null
        NeteaseLyricPayload(yrc = yrc, lrc = lrc, tlyric = tlyric, romalrc = romalrc)
    }

    /** Creates a Netease QR login unikey. Returns pair(unikey, qrUrl). */
    suspend fun createQrLoginKey(): Pair<String, String>? = withContext(Dispatchers.IO) {
        val body = runCatching {
            postWeApi("https://music.163.com/weapi/login/qrcode/unikey", mapOf("type" to 1))
        }.getOrNull() ?: return@withContext null
        val key = runCatching { JSONObject(body).optString("unikey") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return@withContext null
        key to "https://music.163.com/login?codekey=$key"
    }

    /**
     * Polls QR login status: 800=expired, 801=waiting, 802=confirming, 803=success (auto-saves cookies).
     */
    suspend fun pollQrLogin(unikey: String): Pair<Int, String?> = withContext(Dispatchers.IO) {
        val encrypted = NeteaseCrypto.weApiEncrypt(mapOf("type" to 1, "key" to unikey))
        val form = FormBody.Builder()
            .add("params", encrypted["params"].orEmpty())
            .add("encSecKey", encrypted["encSecKey"].orEmpty())
            .build()
        val request = Request.Builder()
            .url("https://music.163.com/weapi/login/qrcode/client/login")
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", cookieHeader())
            .post(form)
            .build()
        runCatching {
            h1Client.newCall(request).execute().use { resp ->
                val text = decodeBody(resp)
                val root = runCatching { JSONObject(text) }.getOrNull() ?: return@use -1 to null
                val code = root.optInt("code", -1)
                val nick = root.optString("nickname").takeIf { it.isNotBlank() }
                if (code == 803) {
                    val setCookies = resp.headers("Set-Cookie")
                        .mapNotNull { it.substringBefore(';').takeIf { pair -> '=' in pair } }
                        .joinToString("; ")
                    if (setCookies.isNotBlank()) {
                        NeteaseCookieStore.saveCookieString(setCookies, nick)
                    }
                }
                code to nick
            }
        }.getOrElse { -1 to null }
    }

    /**
     * 拿一段 cookie 去问一次账号接口：能问出昵称，才算真的登上了。
     *
     * 只看有没有 MUSIC_U 会误报——WebView 的 cookie 罐是共用的，上一次
     * 登录留下的过期 cookie 还躺在里面，页面一打开就会被当成"登录成功"。
     */
    suspend fun verifyCookie(cookieHeader: String): String? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://music.163.com/api/nuser/account/get")
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", cookieHeader)
            .get()
            .build()
        val body = runCatching { h1Client.newCall(request).execute().use { decodeBody(it) } }.getOrNull()
            ?: return@withContext null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
        if (root.optInt("code", -1) != 200) return@withContext null
        root.optJSONObject("profile")?.optString("nickname")?.takeIf { it.isNotBlank() }
    }

    /** Returns the logged-in Netease user ID (`account.id` / `profile.userId`), or null if not logged in. */
    suspend fun getAccountUid(): Long? = withContext(Dispatchers.IO) {
        if (!NeteaseCookieStore.isLoggedIn) return@withContext null
        val request = Request.Builder()
            .url("https://music.163.com/api/nuser/account/get")
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", cookieHeader())
            .get()
            .build()
        val body = runCatching { h1Client.newCall(request).execute().use { decodeBody(it) } }.getOrNull()
            ?: return@withContext null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
        if (root.optInt("code", -1) != 200) return@withContext null
        val uid = root.optJSONObject("profile")?.optLong("userId", 0L)
            ?.takeIf { it > 0L }
            ?: root.optJSONObject("account")?.optLong("id", 0L)?.takeIf { it > 0L }
        uid
    }

    /** Fetches the logged-in Netease user's own playlists (first entry is "我喜欢的音乐"). */
    suspend fun getUserPlaylists(uid: Long, limit: Int = 50): List<NeteasePlaylistSummary> =
        withContext(Dispatchers.IO) {
            if (uid <= 0L) return@withContext emptyList()
            val body = runCatching {
                postWeApi(
                    "https://music.163.com/weapi/user/playlist",
                    mapOf("uid" to uid, "limit" to limit, "offset" to 0, "includeVideo" to true),
                )
            }.getOrNull() ?: return@withContext emptyList()
            val arr = runCatching { JSONObject(body).optJSONArray("playlist") }.getOrNull()
                ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optLong("id", 0L)
                    val name = obj.optString("name").trim()
                    if (id <= 0L || name.isBlank()) continue
                    val cover = obj.optString("coverImgUrl").takeIf { it.isNotBlank() }
                        ?.replaceFirst("http://", "https://")
                    val creator = obj.optJSONObject("creator")?.optString("nickname").orEmpty()
                    val desc = obj.optString("description").orEmpty()
                    add(
                        NeteasePlaylistSummary(
                            id = id,
                            name = name,
                            coverUrl = cover,
                            trackCount = obj.optInt("trackCount", 0),
                            creatorName = creator,
                            description = desc,
                        ),
                    )
                }
            }
        }

    private fun parseSearchTracks(rawBody: String): List<NeteaseTrack> {
        val root = runCatching { JSONObject(rawBody) }.getOrNull() ?: return emptyList()
        val resultObj = if (root.optBoolean("abroad", false)) {
            val encryptedHex = root.optString("result").takeIf { it.isNotBlank() } ?: return emptyList()
            val decrypted = runCatching { NeteaseAbroadCipher.decryptSearchResult(encryptedHex) }
                .getOrNull() ?: return emptyList()
            runCatching { JSONObject(decrypted) }.getOrNull() ?: return emptyList()
        } else {
            root.optJSONObject("result") ?: return emptyList()
        }
        val songs = resultObj.optJSONArray("songs") ?: return emptyList()
        return buildList {
            for (i in 0 until songs.length()) {
                parseTrackObject(songs.optJSONObject(i) ?: continue)?.let(::add)
            }
        }
    }

    private fun parseTrackObject(song: JSONObject): NeteaseTrack? {
        val id = song.optLong("id", 0L)
        if (id <= 0L) return null
        val title = song.optString("name").trim().ifBlank { return null }
        val ar = song.optJSONArray("ar") ?: song.optJSONArray("artists")
        val artist = buildList {
            if (ar != null) {
                for (i in 0 until ar.length()) {
                    ar.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.joinToString(" / ").ifBlank { "未知歌手" }
        val al = song.optJSONObject("al") ?: song.optJSONObject("album")
        val album = al?.optString("name")?.takeIf { it.isNotBlank() }
        val cover = al?.optString("picUrl")?.takeIf { it.isNotBlank() }
            ?.replaceFirst("http://", "https://")
        val durationMs = song.optLong("dt", song.optLong("duration", 0L))
        val hasHiRes = song.optJSONObject("hr") != null
        val hasLossless = hasHiRes || song.optJSONObject("sq") != null
        val mvId = song.optLong("mv", 0L).takeIf { it > 0L } ?: song.optLong("mvid", 0L)
        return NeteaseTrack(
            id = id,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            coverUrl = cover,
            hasLossless = hasLossless,
            hasHiRes = hasHiRes,
            mvId = mvId,
        )
    }

    /** Fetches Netease Cloud Music official dynamic cover video URL (`/weapi/song/dynamic/cover`). */
    suspend fun getDynamicCoverUrl(songId: Long): String? = withContext(Dispatchers.IO) {
        if (songId <= 0L) return@withContext null
        val body = runCatching {
            postWeApi("https://music.163.com/weapi/song/dynamic/cover", mapOf("songId" to songId.toString()))
        }.getOrNull() ?: return@withContext null
        runCatching {
            val data = JSONObject(body).optJSONObject("data") ?: return@runCatching null
            val url = data.optString("videoPlayUrl").trim()
                .ifBlank { data.optString("playUrl").trim() }
            url.takeIf { it.startsWith("http") }?.replaceFirst("http://", "https://")
        }.getOrNull()
    }

    data class NeteasePlaylistSummary(
        val id: Long,
        val name: String,
        val coverUrl: String?,
        val trackCount: Int = 0,
        val creatorName: String = "",
        val description: String = "",
    )

    data class NeteaseArtistInfo(
        val id: Long,
        val name: String,
        val coverUrl: String?,
        val description: String = "",
        val topSongs: List<NeteaseTrack> = emptyList(),
    )

    /** Domestic search typeahead suggestions from Netease Cloud Music. */
    suspend fun searchSuggestions(keyword: String): List<String> = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (q.isBlank()) return@withContext emptyList()
        val body = runCatching {
            postWeApi("https://music.163.com/weapi/search/suggest/web", mapOf("s" to q))
        }.getOrNull() ?: return@withContext emptyList()
        val result = runCatching { JSONObject(body).optJSONObject("result") }.getOrNull()
            ?: return@withContext emptyList()
        val out = LinkedHashSet<String>()
        result.optJSONArray("songs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val artist = obj.optJSONArray("artists")?.optJSONObject(0)?.optString("name")?.trim().orEmpty()
                if (name.isNotBlank()) out += if (artist.isNotBlank()) "$name $artist" else name
            }
        }
        result.optJSONArray("artists")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("name")?.trim()?.takeIf { it.isNotBlank() }?.let { out += it }
            }
        }
        result.optJSONArray("albums")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("name")?.trim()?.takeIf { it.isNotBlank() }?.let { out += it }
            }
        }
        out.take(10)
    }

    /** Netease category hot playlists (`/weapi/playlist/list`) for Moods, Genres & Domestic Radio stations. */
    suspend fun getTopPlaylistsByCategory(cat: String = "全部", limit: Int = 18): List<NeteasePlaylistSummary> =
        withContext(Dispatchers.IO) {
            val body = runCatching {
                postWeApi(
                    "https://music.163.com/weapi/playlist/list",
                    mapOf(
                        "cat" to cat,
                        "order" to "hot",
                        "limit" to limit,
                        "offset" to 0,
                        "total" to true,
                    ),
                )
            }.getOrNull() ?: return@withContext emptyList()
            val arr = runCatching { JSONObject(body).optJSONArray("playlists") }.getOrNull()
                ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optLong("id", 0L)
                    val name = obj.optString("name").trim()
                    if (id <= 0L || name.isBlank()) continue
                    val cover = obj.optString("coverImgUrl").takeIf { it.isNotBlank() }
                        ?.replaceFirst("http://", "https://")
                    val creator = obj.optJSONObject("creator")?.optString("nickname").orEmpty()
                    val desc = obj.optString("description").orEmpty()
                    add(
                        NeteasePlaylistSummary(
                            id = id,
                            name = name,
                            coverUrl = cover,
                            trackCount = obj.optInt("trackCount", 0),
                            creatorName = creator,
                            description = desc,
                        ),
                    )
                }
            }
        }

    /** Search Netease playlists (`type=1000`). */
    suspend fun searchPlaylists(keyword: String, limit: Int = 15): List<NeteasePlaylistSummary> =
        withContext(Dispatchers.IO) {
            val body = runCatching {
                postWeApi(
                    "https://music.163.com/weapi/cloudsearch/get/web",
                    mapOf(
                        "s" to keyword,
                        "type" to 1000,
                        "limit" to limit,
                        "offset" to 0,
                        "total" to true,
                    ),
                )
            }.getOrNull() ?: return@withContext emptyList()
            val arr = runCatching {
                JSONObject(body).optJSONObject("result")?.optJSONArray("playlists")
            }.getOrNull() ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optLong("id", 0L)
                    val name = obj.optString("name").trim()
                    if (id <= 0L || name.isBlank()) continue
                    val cover = obj.optString("coverImgUrl").takeIf { it.isNotBlank() }
                        ?.replaceFirst("http://", "https://")
                    val creator = obj.optJSONObject("creator")?.optString("nickname").orEmpty()
                    add(
                        NeteasePlaylistSummary(
                            id = id,
                            name = name,
                            coverUrl = cover,
                            trackCount = obj.optInt("trackCount", 0),
                            creatorName = creator,
                        ),
                    )
                }
            }
        }

    /** Search Netease artists (`type=100`). */
    suspend fun searchArtists(keyword: String, limit: Int = 10): List<NeteaseArtistInfo> =
        withContext(Dispatchers.IO) {
            val body = runCatching {
                postWeApi(
                    "https://music.163.com/weapi/cloudsearch/get/web",
                    mapOf(
                        "s" to keyword,
                        "type" to 100,
                        "limit" to limit,
                        "offset" to 0,
                        "total" to true,
                    ),
                )
            }.getOrNull() ?: return@withContext emptyList()
            val arr = runCatching {
                JSONObject(body).optJSONObject("result")?.optJSONArray("artists")
            }.getOrNull() ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optLong("id", 0L)
                    val name = obj.optString("name").trim()
                    if (id <= 0L || name.isBlank()) continue
                    val cover = obj.optString("img1v1Url").ifBlank { obj.optString("picUrl") }
                        .takeIf { it.isNotBlank() }?.replaceFirst("http://", "https://")
                    add(NeteaseArtistInfo(id = id, name = name, coverUrl = cover))
                }
            }
        }

    /** Fetches Netease artist profile + hot songs (`/weapi/v1/artist/<id>`). */
    suspend fun getArtistDetail(artistId: Long): NeteaseArtistInfo? = withContext(Dispatchers.IO) {
        val body = runCatching {
            postWeApi("https://music.163.com/weapi/v1/artist/$artistId", emptyMap())
        }.getOrNull() ?: return@withContext null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
        val artistObj = root.optJSONObject("artist") ?: return@withContext null
        val name = artistObj.optString("name").trim().ifBlank { "未知歌手" }
        val cover = artistObj.optString("picUrl").ifBlank { artistObj.optString("img1v1Url") }
            .takeIf { it.isNotBlank() }?.replaceFirst("http://", "https://")
        val desc = artistObj.optString("briefDesc").trim()
        val hotArr = root.optJSONArray("hotSongs")
        val songs = buildList {
            if (hotArr != null) {
                for (i in 0 until hotArr.length()) {
                    hotArr.optJSONObject(i)?.let(::parseTrackObject)?.let(::add)
                }
            }
        }
        NeteaseArtistInfo(id = artistId, name = name, coverUrl = cover, description = desc, topSongs = songs)
    }

    /** Fetches single song metadata by Netease ID. */
    suspend fun getSongDetail(songId: Long): NeteaseTrack? = withContext(Dispatchers.IO) {
        val body = runCatching {
            postWeApi(
                "https://music.163.com/weapi/v3/song/detail",
                mapOf("c" to "[{\"id\":$songId}]"),
            )
        }.getOrNull() ?: return@withContext null
        val song = runCatching {
            JSONObject(body).optJSONArray("songs")?.optJSONObject(0)
        }.getOrNull() ?: return@withContext null
        parseTrackObject(song)
    }

    /** Netease Cloud Music daily check-in (Android client type=0 + Web type=1). */
    suspend fun dailySignIn(): Pair<Boolean, String> {
        val result = dailySignInDetailed()
        return result.success to result.message
    }

    /**
     * Daily check-in that also says whether a failure is worth retrying.
     *
     * Network/timeout failures and 5xx responses are marked [NeteaseCheckInResult.retryable];
     * a business refusal with a server message is not, so the worker never
     * loops on something that cannot succeed today.
     */
    suspend fun dailySignInDetailed(): NeteaseCheckInResult = withContext(Dispatchers.IO) {
        if (!NeteaseCookieStore.isLoggedIn) {
            return@withContext NeteaseCheckInResult(false, "未登录网易云音乐")
        }
        var ok = false
        var networkFailure = false
        val msgs = mutableListOf<String>()
        for ((type, label) in listOf(0 to "客户端", 1 to "网页端")) {
            currentCoroutineContext().ensureActive()
            val body = try {
                postWeApi("https://music.163.com/weapi/point/dailyTask", mapOf("type" to type))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                networkFailure = true
                null
            } catch (e: Exception) {
                null
            }
            if (body == null) {
                if (msgs.isEmpty()) msgs += "$label:网络异常"
                continue
            }
            val json = runCatching { JSONObject(body) }.getOrNull()
            val code = json?.optInt("code", -1) ?: -1
            when (code) {
                200 -> {
                    ok = true
                    val point = json?.optInt("point", 0) ?: 0
                    msgs += "${label}签到成功${if (point > 0) "+$point" else ""}"
                }
                -2 -> {
                    ok = true
                    msgs += "${label}今日已签"
                }
                else -> {
                    val m = json?.optString("msg").orEmpty()
                    if (m.isNotBlank()) msgs += "$label:$m" else msgs += "$label:签到失败"
                }
            }
        }
        NeteaseCheckInResult(
            success = ok,
            message = msgs.joinToString(" · ").ifBlank { if (ok) "网易云签到完成" else "网易云签到失败" },
            retryable = !ok && networkFailure,
        )
    }

    /** Likes or unlikes a track on the logged-in NetEase Cloud Music account. */
    suspend fun likeSong(songId: Long, like: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!NeteaseCookieStore.isLoggedIn || songId <= 0L) return@withContext false
        runCatching {
            val body = postWeApi(
                "https://music.163.com/weapi/radio/like",
                mapOf(
                    "alg" to "itembased",
                    "trackId" to songId,
                    "like" to like,
                    "time" to 3,
                ),
            )
            JSONObject(body).optInt("code", -1) == 200
        }.getOrDefault(false)
    }

    private fun postWeApi(url: String, payload: Map<String, Any>): String {
        val cookies = NeteaseCookieStore.effectiveCookies()
        val csrf = cookies["__csrf"].orEmpty()
        val enriched = payload + mapOf("csrf_token" to csrf)
        val encrypted = NeteaseCrypto.weApiEncrypt(enriched)
        val form = FormBody.Builder()
            .add("params", encrypted["params"].orEmpty())
            .add("encSecKey", encrypted["encSecKey"].orEmpty())
            .build()
        val finalUrl = if (csrf.isNotBlank()) "$url?csrf_token=$csrf" else url
        val request = Request.Builder()
            .url(finalUrl)
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com/")
            .header("Origin", "https://music.163.com")
            .header("Accept-Encoding", "gzip, br")
            .header("Cookie", cookieHeader(cookies))
            .post(form)
            .build()
        h1Client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Netease HTTP ${resp.code}")
            return decodeBody(resp)
        }
    }

    private fun postEApi(url: String, apiPath: String, payload: Map<String, Any>): String {
        val cookies = NeteaseCookieStore.effectiveCookies()
        val headerObj = mapOf(
            "osver" to "14",
            "deviceId" to NeteaseCrypto.randomHex(16),
            "appver" to "8.10.35",
            "versioncode" to "140",
            "buildver" to (System.currentTimeMillis() / 1000).toString(),
            "resolution" to "1920x1080",
            "__csrf" to cookies["__csrf"].orEmpty(),
            "os" to "android",
            "channel" to "xiaomi",
            "requestId" to "${System.currentTimeMillis()}_${(1000..9999).random()}",
            "MUSIC_U" to cookies["MUSIC_U"].orEmpty(),
        )
        val enriched = payload + mapOf("header" to NeteaseCrypto.toJson(headerObj))
        val encrypted = NeteaseCrypto.eApiEncrypt(apiPath, enriched)
        val form = FormBody.Builder()
            .add("params", encrypted["params"].orEmpty())
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", EAPI_UA)
            .header("Referer", "https://music.163.com/")
            .header("Accept-Encoding", "gzip, br")
            .header("Cookie", cookieHeader(cookies))
            .post(form)
            .build()
        h1Client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Netease EAPI HTTP ${resp.code}")
            return decodeBody(resp)
        }
    }

    private fun cookieHeader(cookies: Map<String, String> = NeteaseCookieStore.effectiveCookies()): String =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun decodeBody(resp: Response): String {
        val stream = resp.body.byteStream()
        return when (resp.header("Content-Encoding")?.lowercase(Locale.ROOT)) {
            "br" -> BrotliInputStream(stream).bufferedReader(Charsets.UTF_8).use { it.readText() }
            "gzip" -> GZIPInputStream(stream).bufferedReader(Charsets.UTF_8).use { it.readText() }
            else -> stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }
}
