package com.music.nightingale.data.domestic

import com.music.nightingale.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class KuwoTrack(
    val rid: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationSec: Int = 0,
    val coverUrl: String? = null,
    val hasLossless: Boolean = false,
)

data class KuwoStreamResult(
    val url: String,
    val bitrateKbps: Int,
    val format: String,
    val durationSec: Int = 0,
    val isPreview: Boolean = false,
    val fallbackUrls: List<String> = emptyList(),
)

/**
 * Pure OkHttp client for Kuwo Music (酷我音乐).
 *
 * Supports catalog search, chart recommendations, multi-tier stream URL
 * resolution (FLAC / 320k / 192k / 128k MP3), and synced LRC lyrics without
 * requiring account login.
 */
object KuwoMusicClient {

    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    private const val ANDROID_UA =
        "okhttp/3.10.0"

    fun streamHeaders(): Map<String, String> = buildMap {
        put("User-Agent", WEB_UA)
        put("Referer", "https://www.kuwo.cn/")
        val cookie = KuwoMusicStore.state.value.cookie
        if (cookie.isNotBlank()) put("Cookie", cookie)
    }

    private fun normalizeCoverUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("https://")) return trimmed
        if (trimmed.startsWith("http://")) return trimmed.replaceFirst("http://", "https://")
        if (trimmed.startsWith("//")) return "https:$trimmed"
        val clean = trimmed.trimStart('/')
        return if (clean.startsWith("star/")) {
            "https://img4.kuwo.cn/$clean"
        } else {
            "https://img4.kuwo.cn/star/albumcover/$clean"
        }
    }

    private fun decodeHtmlEntities(raw: String): String = raw
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .trim()

    private fun parseRid(raw: String): String = raw
        .trim()
        .removePrefix("MUSIC_")
        .removePrefix("music_")
        .trim()

    suspend fun searchSongs(query: String, limit: Int = 20): List<KuwoTrack> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val rn = limit.coerceIn(1, 30)
        val url = "http://search.kuwo.cn/r.s?all=$encoded&ft=music&rformat=json&encoding=utf8&pcjson=1&vipver=1&pn=0&rn=$rn"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://www.kuwo.cn/")
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull() ?: return@withContext emptyList()
        parseAbsList(body, rn)
    }

    suspend fun getRankSongs(page: Int = 1, limit: Int = 25): List<KuwoTrack> = withContext(Dispatchers.IO) {
        // Hot (93), New (17), Soaring (16), TikTok/Viral (158)
        val bangIds = intArrayOf(93, 17, 16, 158)
        val safePage = page.coerceAtLeast(1)
        val bangId = bangIds[(safePage - 1) % bangIds.size]
        val pn = (((safePage - 1) / bangIds.size) % 4) + 1
        val rn = limit.coerceIn(10, 30)
        fun fetch(p: Int): List<KuwoTrack> {
            val url = "http://bang.kuwo.cn/bang/getmusiclist?bangId=$bangId&pn=$p&rn=$rn"
            val body = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", WEB_UA)
                    .header("Referer", "https://www.kuwo.cn/")
                    .get()
                    .build()
                Http.apiClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body.string() else null
                }
            }.getOrNull() ?: return emptyList()
            val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("musiclist") ?: return emptyList()
            val out = ArrayList<KuwoTrack>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val rid = parseRid(item.optString("id").ifBlank { item.optString("rid") })
                val title = decodeHtmlEntities(item.optString("name"))
                if (rid.isBlank() || title.isBlank()) continue
                val artist = decodeHtmlEntities(item.optString("artist")).ifBlank { "未知歌手" }
                val album = decodeHtmlEntities(item.optString("album")).takeIf { it.isNotBlank() }
                val duration = item.optInt("duration", 0)
                val cover = normalizeCoverUrl(item.optString("pic").ifBlank { item.optString("albumpic") })
                val hasLossless = item.optString("formats").contains("FLAC", ignoreCase = true)
                out += KuwoTrack(
                    rid = rid,
                    title = title,
                    artist = artist,
                    album = album,
                    durationSec = duration,
                    coverUrl = cover,
                    hasLossless = hasLossless,
                )
            }
            return out
        }
        val first = fetch(pn)
        if (first.isEmpty() && pn > 1) fetch(1) else first
    }

    private fun parseAbsList(raw: String, limit: Int): List<KuwoTrack> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("abslist") ?: return emptyList()
        val out = LinkedHashMap<String, KuwoTrack>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val rid = parseRid(
                item.optString("DC_TARGETID")
                    .ifBlank { item.optString("MUSICRID") },
            )
            val title = decodeHtmlEntities(item.optString("SONGNAME").ifBlank { item.optString("NAME") })
            if (rid.isBlank() || title.isBlank()) continue
            val artist = decodeHtmlEntities(item.optString("ARTIST")).ifBlank { "未知歌手" }
            val album = decodeHtmlEntities(item.optString("ALBUM")).takeIf { it.isNotBlank() }
            val duration = item.optString("DURATION").trim().toIntOrNull()
                ?: item.optInt("DURATION", 0)
            val cover = normalizeCoverUrl(
                item.optString("hts_MVPIC")
                    .ifBlank { item.optString("web_albumpic_short") },
            )
            val minfo = item.optString("MINFO")
            val hasLossless = minfo.contains("format:flac", ignoreCase = true) ||
                item.optString("FORMATS").contains("ALFLAC", ignoreCase = true)
            out.putIfAbsent(
                rid,
                KuwoTrack(
                    rid = rid,
                    title = title,
                    artist = artist,
                    album = album,
                    durationSec = duration,
                    coverUrl = cover,
                    hasLossless = hasLossless,
                ),
            )
            if (out.size >= limit) break
        }
        return out.values.toList()
    }

    /**
     * Resolves a playable audio URL for [rid] across Kuwo's quality tiers,
     * preferring lossless FLAC when [preferLossless] is true and respecting
     * [maxKbps].
     */
    suspend fun resolveStreamUrl(
        rid: String,
        preferLossless: Boolean = true,
        maxKbps: Int = Int.MAX_VALUE,
    ): KuwoStreamResult? = withContext(Dispatchers.IO) {
        val cleanRid = parseRid(rid)
        if (cleanRid.isBlank()) return@withContext null

        val tiers = buildList {
            if (preferLossless && maxKbps >= 900) {
                add(Triple("2000kflac", "flac", 1000))
            }
            if (maxKbps >= 320) add(Triple("320kmp3", "mp3", 320))
            if (maxKbps >= 192) add(Triple("192kmp3", "mp3", 192))
            add(Triple("128kmp3", "mp3", 128))
        }

        val resolvedUrls = mutableListOf<KuwoStreamResult>()
        for ((br, fmt, kbps) in tiers) {
            fetchMobiStream(cleanRid, br, fmt, kbps)?.let { result ->
                resolvedUrls += result
                // Stop on first high-quality match so playback starts immediately.
                if (resolvedUrls.size >= 1) {
                    val primary = resolvedUrls.first()
                    return@withContext primary
                }
            }
        }

        // Fallback to classic antiserver.kuwo.cn/anti.s text URL endpoint.
        val antiFormats = if (preferLossless && maxKbps >= 900) {
            listOf("flac" to 1000, "mp3" to 320, "aac" to 128)
        } else {
            listOf("mp3" to 320, "aac" to 128)
        }
        for ((fmt, kbps) in antiFormats) {
            fetchAntiServerStream(cleanRid, fmt, kbps)?.let { return@withContext it }
        }
        null
    }

    private fun fetchMobiStream(
        rid: String,
        br: String,
        defaultFormat: String,
        defaultKbps: Int,
    ): KuwoStreamResult? {
        val url = "http://nmobi.kuwo.cn/mobi.s?f=web&source=kwplayer_ar_5.1.0.0_B_jiakong_vh.apk&type=convert_url_with_sign&rid=$rid&br=$br"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", ANDROID_UA)
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull() ?: return null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (root.optInt("code", -1) != 200) return null
        val data = root.optJSONObject("data") ?: return null
        val streamUrl = data.optString("url").trim()
        if (!streamUrl.startsWith("http://") && !streamUrl.startsWith("https://")) return null
        val format = data.optString("format").trim().lowercase(Locale.ROOT).ifBlank { defaultFormat }
        val bitrate = data.optInt("bitrate", defaultKbps).takeIf { it > 0 } ?: defaultKbps
        val duration = data.optInt("duration", 0).coerceAtLeast(0)
        // Kuwo sometimes serves 30s/60s trial clips with bitrate/duration markers.
        val isPreview = duration in 1..65 && streamUrl.contains("trial", ignoreCase = true)
        if (isPreview) return null
        return KuwoStreamResult(
            url = streamUrl,
            bitrateKbps = bitrate,
            format = format,
            durationSec = duration,
            isPreview = false,
        )
    }

    private fun fetchAntiServerStream(
        rid: String,
        format: String,
        kbps: Int,
    ): KuwoStreamResult? {
        val url = "http://antiserver.kuwo.cn/anti.s?type=convert_url&rid=MUSIC_$rid&format=$format&response=url"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://www.kuwo.cn/")
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string().trim() else null
            }
        }.getOrNull().orEmpty()
        if (!body.startsWith("http://") && !body.startsWith("https://")) return null
        return KuwoStreamResult(
            url = body,
            bitrateKbps = kbps,
            format = format,
            durationSec = 0,
            isPreview = false,
        )
    }

    /** Fetches synced LRC lyrics from Kuwo's mobile H5 endpoint. */
    suspend fun getLyrics(rid: String): String? = withContext(Dispatchers.IO) {
        val cleanRid = parseRid(rid)
        if (cleanRid.isBlank()) return@withContext null
        val url = "https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=$cleanRid&httpsStatus=1"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://m.kuwo.cn/")
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull() ?: return@withContext null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
        val lrcList = root.optJSONObject("data")?.optJSONArray("lrclist") ?: return@withContext null
        if (lrcList.length() == 0) return@withContext null
        val sb = StringBuilder()
        for (i in 0 until lrcList.length()) {
            val line = lrcList.optJSONObject(i) ?: continue
            val sec = line.optString("time").toDoubleOrNull() ?: continue
            val text = line.optString("lineLyric").trim()
            if (text.isEmpty()) continue
            val totalMs = (sec * 1000.0).toLong().coerceAtLeast(0L)
            val mins = totalMs / 60_000L
            val secs = (totalMs % 60_000L) / 1000L
            val hundredths = (totalMs % 1000L) / 10L
            sb.append(String.format(Locale.ROOT, "[%02d:%02d.%02d]%s\n", mins, secs, hundredths, text))
        }
        sb.toString().takeIf { it.isNotBlank() }
    }

    data class KuwoUserPlaylist(
        val id: String,
        val name: String,
        val coverUrl: String? = null,
        val trackCount: Int = 0,
    )

    suspend fun getUserPlaylists(): List<KuwoUserPlaylist> = withContext(Dispatchers.IO) {
        val creds = KuwoMusicStore.state.value
        if (!creds.isLoggedIn) return@withContext emptyList()
        val out = LinkedHashMap<String, KuwoUserPlaylist>()
        val urls = listOf(
            "https://www.kuwo.cn/api/www/playlist/myPlayList?uid=${creds.userid}&pn=1&rn=50",
            "https://www.kuwo.cn/api/www/playlist/collectPlayList?uid=${creds.userid}&pn=1&rn=50",
        )
        for (url in urls) {
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", WEB_UA)
                    .header("Referer", "https://www.kuwo.cn/")
                    .header("Cookie", creds.cookie)
                    .get()
                    .build()
                val body = Http.apiClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body.string() else null
                } ?: return@runCatching
                val root = JSONObject(body)
                val arr = root.optJSONObject("data")?.optJSONArray("data")
                    ?: root.optJSONObject("data")?.optJSONArray("list")
                    ?: root.optJSONArray("data")
                    ?: return@runCatching
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").ifBlank { item.optString("pid") }
                    if (id.isBlank() || id in out) continue
                    val name = decodeHtmlEntities(item.optString("name").ifBlank { "酷我歌单" })
                    val cover = normalizeCoverUrl(item.optString("img").ifBlank { item.optString("pic") })
                    val count = item.optInt("total", item.optInt("musicNum", 0))
                    out[id] = KuwoUserPlaylist(id = id, name = name, coverUrl = cover, trackCount = count)
                }
            }
        }
        out.values.toList()
    }

    suspend fun getPlaylistTracks(pid: String, limit: Int = 200): List<KuwoTrack> = withContext(Dispatchers.IO) {
        val creds = KuwoMusicStore.state.value
        val rn = limit.coerceIn(10, 300)
        val url = "http://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid=$pid&pn=0&rn=$rn&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&vipver=MUSIC_9.0.5.0_W1"
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://www.kuwo.cn/")
                .apply {
                    if (creds.cookie.isNotBlank()) header("Cookie", creds.cookie)
                }
                .get()
                .build()
            Http.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull() ?: return@withContext emptyList()
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext emptyList()
        val arr = root.optJSONArray("musiclist") ?: return@withContext emptyList()
        val out = ArrayList<KuwoTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rid = parseRid(obj.optString("id").ifBlank { obj.optString("rid") })
            val title = decodeHtmlEntities(obj.optString("name"))
            if (rid.isBlank() || title.isBlank()) continue
            val artist = decodeHtmlEntities(obj.optString("artist")).ifBlank { "酷我音乐" }
            val album = decodeHtmlEntities(obj.optString("album")).takeIf { it.isNotBlank() }
            val duration = obj.optInt("duration", 0)
            val cover = normalizeCoverUrl(obj.optString("pic").ifBlank { obj.optString("albumpic") })
            out += KuwoTrack(
                rid = rid,
                title = title,
                artist = artist,
                album = album,
                durationSec = duration,
                coverUrl = cover,
                hasLossless = obj.optString("formats").contains("FLAC", ignoreCase = true),
            )
        }
        out
    }
}
