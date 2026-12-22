package io.github.nekomi66.nightingale.desktop

import com.music.nightingale.data.lyrics.LyricLine
import com.music.nightingale.data.lyrics.NeriLyricParsers
import com.music.nightingale.data.model.BrowseItem
import com.music.nightingale.data.model.BrowseType
import com.music.nightingale.data.model.HomeShelf
import com.music.nightingale.data.model.MoodGenre
import com.music.nightingale.data.model.MoodGenreSection
import com.music.nightingale.data.model.SearchFilter
import com.music.nightingale.data.model.SearchResult
import com.music.nightingale.data.model.ShelfItem
import com.music.nightingale.data.model.ShelfLayout
import com.music.nightingale.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DesktopResolvedStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val qualityLabel: String = "16-bit PCM · 44.1 kHz",
    val durationMs: Long = 0L,
    val qualityScore: Int = 0,
)

data class DesktopDetailPage(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String?,
    val songs: List<Song>,
)

data class QrSession(
    val key: String,
    val qrUrl: String,
)

enum class QrPollStatus { WAITING, SCANNED, SUCCESS, EXPIRED, ERROR }

data class QrPollResult(
    val status: QrPollStatus,
    val message: String = "",
    val nickname: String = "",
)

/**
 * Pure JVM domestic multi-source music backend for Nightingale Music Desktop (Windows & Linux).
 * Supports Netease Cloud Music, Kugou Music Concept Edition, Bilibili Music, and Local Audio Files.
 */
class DesktopMusicBackend {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val uaDesktop =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val audioExtensions = setOf("mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "wma", "ape")

    // ---- Account state helpers ----

    fun neteaseCookie(): String = DesktopStore.getPref("cookie_netease")
    fun neteaseUserName(): String = DesktopStore.getPref("user_netease")
    fun neteaseUid(): Long = DesktopStore.getPref("uid_netease").toLongOrNull() ?: 0L
    fun isNeteaseLoggedIn(): Boolean = neteaseCookie().contains("MUSIC_U=")

    fun biliCookie(): String = DesktopStore.getPref("cookie_bili")
    fun biliUserName(): String = DesktopStore.getPref("user_bili")
    fun biliMid(): Long = DesktopStore.getPref("uid_bili").toLongOrNull() ?: 0L
    fun isBiliLoggedIn(): Boolean = biliCookie().contains("SESSDATA=")

    fun kugouToken(): String = DesktopStore.getPref("cookie_kugou")
    fun kugouUserName(): String = DesktopStore.getPref("user_kugou")
    fun isKugouLoggedIn(): Boolean = kugouToken().isNotBlank()

    fun logoutNetease() {
        DesktopStore.setPref("cookie_netease", "")
        DesktopStore.setPref("user_netease", "")
        DesktopStore.setPref("uid_netease", "")
    }

    fun logoutBili() {
        DesktopStore.setPref("cookie_bili", "")
        DesktopStore.setPref("user_bili", "")
        DesktopStore.setPref("uid_bili", "")
    }

    fun logoutKugou() {
        DesktopStore.setPref("cookie_kugou", "")
        DesktopStore.setPref("user_kugou", "")
        DesktopStore.setPref("uid_kugou", "")
    }

    suspend fun saveNeteaseCookie(rawCookie: String): String? = withContext(Dispatchers.IO) {
        val clean = rawCookie.trim()
        if (clean.isBlank()) return@withContext null
        DesktopStore.setPref("cookie_netease", clean)
        val profile = fetchNeteaseAccount()
        if (profile != null) {
            DesktopStore.setPref("uid_netease", profile.first.toString())
            DesktopStore.setPref("user_netease", profile.second)
            profile.second
        } else {
            DesktopStore.setPref("user_netease", "网易云用户")
            "网易云用户"
        }
    }

    suspend fun saveBiliCookie(rawCookie: String): String? = withContext(Dispatchers.IO) {
        val clean = rawCookie.trim()
        if (clean.isBlank()) return@withContext null
        DesktopStore.setPref("cookie_bili", clean)
        val profile = fetchBiliAccount()
        if (profile != null) {
            DesktopStore.setPref("uid_bili", profile.first.toString())
            DesktopStore.setPref("user_bili", profile.second)
            profile.second
        } else {
            DesktopStore.setPref("user_bili", "B站用户")
            "B站用户"
        }
    }

    // ---- Netease QR Login ----

    suspend fun createNeteaseQr(): QrSession? = withContext(Dispatchers.IO) {
        val resp = weApiPost("https://music.163.com/weapi/login/qrcode/unikey", mapOf("type" to 1))
            ?: return@withContext null
        val key = resp.optString("unikey").takeIf { it.isNotBlank() } ?: return@withContext null
        QrSession(key = key, qrUrl = "https://music.163.com/login?codekey=$key")
    }

    suspend fun pollNeteaseQr(key: String): QrPollResult = withContext(Dispatchers.IO) {
        val payload = mapOf("type" to 1, "key" to key)
        val enc = DesktopNeteaseCrypto.weApiEncrypt(payload)
        val form = FormBody.Builder()
            .add("params", enc["params"]!!)
            .add("encSecKey", enc["encSecKey"]!!)
            .build()
        val req = Request.Builder()
            .url("https://music.163.com/weapi/login/qrcode/client/login")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://music.163.com/")
            .post(form)
            .build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val code = json.optInt("code", -1)
                when (code) {
                    800 -> QrPollResult(QrPollStatus.EXPIRED, "二维码已过期，请刷新")
                    801 -> QrPollResult(QrPollStatus.WAITING, "请使用网易云音乐 App 扫码")
                    802 -> QrPollResult(QrPollStatus.SCANNED, "已扫码，请在手机端确认登录")
                    803 -> {
                        val cookies = resp.headers("Set-Cookie")
                            .map { it.substringBefore(';') }
                            .filter { it.contains('=') }
                            .joinToString("; ")
                        val name = saveNeteaseCookie(cookies) ?: "网易云用户"
                        QrPollResult(QrPollStatus.SUCCESS, "登录成功", name)
                    }
                    else -> QrPollResult(QrPollStatus.ERROR, json.optString("message", "状态码 $code"))
                }
            }
        }.getOrElse { QrPollResult(QrPollStatus.ERROR, it.message ?: "网络异常") }
    }

    // ---- Bilibili QR Login ----

    suspend fun createBiliQr(): QrSession? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://passport.bilibili.com/x/passport-login/web/qrcode/generate")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
            .build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: return@use null
                val url = data.optString("url").takeIf { it.isNotBlank() } ?: return@use null
                val key = data.optString("qrcode_key").takeIf { it.isNotBlank() } ?: return@use null
                QrSession(key = key, qrUrl = url)
            }
        }.getOrNull()
    }

    suspend fun pollBiliQr(key: String): QrPollResult = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=${urlEnc(key)}")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
            .build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")
                    ?: return@use QrPollResult(QrPollStatus.ERROR, "返回数据为空")
                when (data.optInt("code", -1)) {
                    86101 -> QrPollResult(QrPollStatus.WAITING, "请使用哔哩哔哩 App 扫码")
                    86090 -> QrPollResult(QrPollStatus.SCANNED, "已扫码，请在手机端确认")
                    86038 -> QrPollResult(QrPollStatus.EXPIRED, "二维码已过期，请刷新")
                    0 -> {
                        val cookies = resp.headers("Set-Cookie")
                            .map { it.substringBefore(';') }
                            .filter { it.contains('=') }
                            .joinToString("; ")
                        val name = saveBiliCookie(cookies) ?: "B站用户"
                        QrPollResult(QrPollStatus.SUCCESS, "登录成功", name)
                    }
                    else -> QrPollResult(QrPollStatus.ERROR, data.optString("message", "登录失败"))
                }
            }
        }.getOrElse { QrPollResult(QrPollStatus.ERROR, it.message ?: "网络异常") }
    }

    // ---- Home Feed ----

    suspend fun loadHomeShelves(): List<HomeShelf> = withContext(Dispatchers.IO) {
        coroutineScope {
            val soaringDef = async { withTimeoutOrNull(8_000L) { getNeteasePlaylistTracks(19723756L, 20) }.orEmpty() }
            val newSongsDef = async { withTimeoutOrNull(8_000L) { getNeteasePlaylistTracks(3779629L, 20) }.orEmpty() }
            val hotSongsDef = async { withTimeoutOrNull(8_000L) { getNeteasePlaylistTracks(3778678L, 20) }.orEmpty() }
            val playlistsDef = async { withTimeoutOrNull(8_000L) { getNeteaseTopPlaylists("全部", 12) }.orEmpty() }
            val biliDef = async { withTimeoutOrNull(8_000L) { getBiliMusicChart(16) }.orEmpty() }

            val shelves = ArrayList<HomeShelf>()
            val recent = DesktopStore.recentSongs.value.take(12)
            if (recent.isNotEmpty()) {
                shelves += HomeShelf(
                    title = "最近播放",
                    subtitle = "本地播放记录",
                    layout = ShelfLayout.LIST,
                    items = recent.map(::songToShelfItem),
                )
            }
            val soaring = soaringDef.await()
            if (soaring.isNotEmpty()) {
                shelves += HomeShelf(
                    title = "快速选歌 · 飙升热曲",
                    subtitle = "网易云飙升榜",
                    layout = ShelfLayout.LIST,
                    items = soaring.map(::songToShelfItem),
                )
            }
            val playlists = playlistsDef.await()
            if (playlists.isNotEmpty()) {
                shelves += HomeShelf(
                    title = "精选推荐歌单",
                    subtitle = "全网热门歌单直连",
                    layout = ShelfLayout.CARDS,
                    items = playlists,
                )
            }
            val newSongs = newSongsDef.await()
            if (newSongs.isNotEmpty()) {
                shelves += HomeShelf(
                    title = "最新发行",
                    subtitle = "网易云新歌榜",
                    layout = ShelfLayout.CARDS,
                    items = newSongs.map(::songToShelfItem),
                )
            }
            val hotSongs = hotSongsDef.await()
            if (hotSongs.isNotEmpty()) {
                shelves += HomeShelf(
                    title = "热门金曲",
                    subtitle = "网易云热歌榜",
                    layout = ShelfLayout.LIST,
                    items = hotSongs.map(::songToShelfItem),
                )
            }
            val bili = biliDef.await()
            if (bili.isNotEmpty()) {
                shelves += HomeShelf(
                    title = "B站音乐区精选",
                    subtitle = "原创 · 翻唱 · ACG 热门",
                    layout = ShelfLayout.CARDS,
                    items = bili.map(::songToShelfItem),
                )
            }
            shelves
        }
    }

    // ---- Explore Moods & Genres ----

    fun loadExploreSections(): List<MoodGenreSection> = listOf(
        MoodGenreSection(
            title = "心情与场景",
            items = listOf(
                MoodGenre("华语流行", "cn_cat:华语", "", stripeColor = 0xFFE91E63L),
                MoodGenre("安静助眠", "cn_cat:安静", "", stripeColor = 0xFF3F51B5L),
                MoodGenre("学习专注", "cn_cat:学习", "", stripeColor = 0xFF009688L),
                MoodGenre("运动健身", "cn_cat:运动", "", stripeColor = 0xFFFF5722L),
                MoodGenre("深夜治愈", "cn_cat:治愈", "", stripeColor = 0xFF673AB7L),
                MoodGenre("驾车漫游", "cn_cat:驾车", "", stripeColor = 0xFF2196F3L),
            ),
        ),
        MoodGenreSection(
            title = "曲风流派",
            items = listOf(
                MoodGenre("流行", "cn_cat:流行", "", stripeColor = 0xFFFA2D48L),
                MoodGenre("摇滚", "cn_cat:摇滚", "", stripeColor = 0xFFD32F2FL),
                MoodGenre("民谣", "cn_cat:民谣", "", stripeColor = 0xFF4CAF50L),
                MoodGenre("电子", "cn_cat:电子", "", stripeColor = 0xFF00BCD4L),
                MoodGenre("古风", "cn_cat:古风", "", stripeColor = 0xFF795548L),
                MoodGenre("ACG 二次元", "cn_cat:ACG", "", stripeColor = 0xFF9C27B0L),
                MoodGenre("说唱", "cn_cat:说唱", "", stripeColor = 0xFFFF9800L),
                MoodGenre("轻音乐", "cn_cat:轻音乐", "", stripeColor = 0xFF607D8BL),
            ),
        ),
        MoodGenreSection(
            title = "热门排行榜",
            items = listOf(
                MoodGenre("飙升榜", "cn_pl:19723756", "", stripeColor = 0xFFFF3B30L),
                MoodGenre("新歌榜", "cn_pl:3779629", "", stripeColor = 0xFF34C759L),
                MoodGenre("热歌榜", "cn_pl:3778678", "", stripeColor = 0xFFFF9500L),
                MoodGenre("原创榜", "cn_pl:2884035", "", stripeColor = 0xFF5856D6L),
            ),
        ),
    )

    // ---- Unified Multi-Source Search ----

    suspend fun search(query: String, filter: SearchFilter): List<SearchResult> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        coroutineScope {
            when (filter) {
                SearchFilter.PLAYLISTS -> {
                    val pls = withTimeoutOrNull(8_000L) { searchNeteasePlaylists(q, 20) }.orEmpty()
                    pls.map { SearchResult.Browse(it) }
                }
                SearchFilter.ARTISTS -> {
                    val artists = withTimeoutOrNull(8_000L) { searchNeteaseArtists(q, 20) }.orEmpty()
                    artists.map { SearchResult.Browse(it) }
                }
                SearchFilter.ALBUMS -> {
                    val pls = withTimeoutOrNull(8_000L) { searchNeteasePlaylists(q, 15) }.orEmpty()
                    pls.map { SearchResult.Browse(it) }
                }
                else -> {
                    val neDef = async { withTimeoutOrNull(8_000L) { searchNeteaseSongs(q, 25) }.orEmpty() }
                    val kgDef = async { withTimeoutOrNull(7_000L) { searchKugouSongs(q, 12) }.orEmpty() }
                    val biliDef = async { withTimeoutOrNull(7_000L) { searchBiliSongs(q, 8) }.orEmpty() }
                    val plDef = async {
                        if (filter == SearchFilter.ALL) withTimeoutOrNull(6_000L) { searchNeteasePlaylists(q, 6) }.orEmpty()
                        else emptyList()
                    }
                    val out = ArrayList<SearchResult>()
                    neDef.await().forEach { out += SearchResult.Track(it) }
                    kgDef.await().forEach { out += SearchResult.Track(it) }
                    biliDef.await().forEach { out += SearchResult.Track(it) }
                    plDef.await().forEach { out += SearchResult.Browse(it) }
                    out
                }
            }
        }
    }

    // ---- Logged-in User Cloud Playlists (Netease + Bilibili) ----

    suspend fun loadCloudPlaylists(): List<ShelfItem> = withContext(Dispatchers.IO) {
        val out = ArrayList<ShelfItem>()
        if (isNeteaseLoggedIn()) {
            val uid = neteaseUid().takeIf { it > 0L } ?: fetchNeteaseAccount()?.first ?: 0L
            if (uid > 0L) {
                val pls = withTimeoutOrNull(8_000L) { getNeteaseUserPlaylists(uid) }.orEmpty()
                out += pls
            }
        }
        if (isBiliLoggedIn()) {
            val mid = biliMid().takeIf { it > 0L } ?: fetchBiliAccount()?.first ?: 0L
            if (mid > 0L) {
                val favs = withTimeoutOrNull(8_000L) { getBiliUserFavorites(mid) }.orEmpty()
                out += favs
            }
        }
        out
    }

    // ---- Detail Page Loader ----

    suspend fun loadDetail(browseId: String, titleHint: String, coverHint: String?): DesktopDetailPage =
        withContext(Dispatchers.IO) {
            when {
                browseId == DesktopStore.LIKED_BROWSE_ID -> DesktopDetailPage(
                    browseId = browseId,
                    title = "我喜欢的音乐",
                    subtitle = "本地收藏 · ${DesktopStore.likedSongs.value.size} 首",
                    coverUrl = DesktopStore.likedSongs.value.firstNotNullOfOrNull { it.thumbnailUrl },
                    songs = DesktopStore.likedSongs.value,
                )
                browseId.startsWith(DesktopStore.PLAYLIST_PREFIX) -> {
                    val id = browseId.removePrefix(DesktopStore.PLAYLIST_PREFIX)
                    val pl = DesktopStore.playlists.value.firstOrNull { it.id == id }
                    val songs = pl?.songs?.map { it.toSong() }.orEmpty()
                    DesktopDetailPage(
                        browseId = browseId,
                        title = pl?.title ?: titleHint,
                        subtitle = "本地自建歌单 · ${songs.size} 首",
                        coverUrl = songs.firstNotNullOfOrNull { it.thumbnailUrl } ?: coverHint,
                        songs = songs,
                    )
                }
                browseId.startsWith("cn_pl:") -> {
                    val plId = browseId.removePrefix("cn_pl:").toLongOrNull() ?: 3778678L
                    val songs = getNeteasePlaylistTracks(plId, 100)
                    DesktopDetailPage(
                        browseId = browseId,
                        title = titleHint.ifBlank { "网易云歌单" },
                        subtitle = "网易云音乐 · ${songs.size} 首",
                        coverUrl = coverHint ?: songs.firstNotNullOfOrNull { it.thumbnailUrl },
                        songs = songs,
                    )
                }
                browseId.startsWith("cn_cat:") -> {
                    val cat = browseId.removePrefix("cn_cat:")
                    val pls = getNeteaseTopPlaylists(cat, 3)
                    val firstId = pls.firstOrNull()?.browseId?.removePrefix("cn_pl:")?.toLongOrNull() ?: 3778678L
                    val songs = getNeteasePlaylistTracks(firstId, 60)
                    DesktopDetailPage(
                        browseId = browseId,
                        title = titleHint.ifBlank { "$cat 精选" },
                        subtitle = "$cat 热门精选 · ${songs.size} 首",
                        coverUrl = coverHint ?: songs.firstNotNullOfOrNull { it.thumbnailUrl },
                        songs = songs,
                    )
                }
                browseId.startsWith("cn_artist:") -> {
                    val artistId = browseId.removePrefix("cn_artist:").toLongOrNull() ?: 0L
                    val songs = if (artistId > 0L) getNeteaseArtistTopSongs(artistId) else emptyList()
                    DesktopDetailPage(
                        browseId = browseId,
                        title = titleHint.ifBlank { "歌手热门" },
                        subtitle = "歌手热门歌曲 · ${songs.size} 首",
                        coverUrl = coverHint ?: songs.firstNotNullOfOrNull { it.thumbnailUrl },
                        songs = songs,
                    )
                }
                browseId.startsWith("bili_fav:") -> {
                    val mediaId = browseId.removePrefix("bili_fav:").toLongOrNull() ?: 0L
                    val songs = if (mediaId > 0L) getBiliFavTracks(mediaId) else emptyList()
                    DesktopDetailPage(
                        browseId = browseId,
                        title = titleHint.ifBlank { "B站收藏夹" },
                        subtitle = "B站收藏夹 · ${songs.size} 首",
                        coverUrl = coverHint ?: songs.firstNotNullOfOrNull { it.thumbnailUrl },
                        songs = songs,
                    )
                }
                else -> DesktopDetailPage(browseId, titleHint, "", coverHint, emptyList())
            }
        }

    // ---- Local Music Scanner ----

    suspend fun scanLocalSongs(): List<Song> = withContext(Dispatchers.IO) {
        val out = ArrayList<Song>()
        val seen = HashSet<String>()
        for (folderPath in DesktopStore.localFolders.value) {
            val root = File(folderPath)
            if (!root.isDirectory) continue
            root.walkTopDown().maxDepth(5).forEach { file ->
                if (!file.isFile) return@forEach
                val ext = file.extension.lowercase(Locale.ROOT)
                if (ext !in audioExtensions) return@forEach
                val abs = file.absolutePath
                if (!seen.add(abs)) return@forEach
                val baseName = file.nameWithoutExtension
                val (artist, title) = if (" - " in baseName) {
                    val parts = baseName.split(" - ", limit = 2)
                    parts[0].trim() to parts[1].trim()
                } else {
                    (file.parentFile?.name ?: "本地音乐") to baseName
                }
                out += Song(
                    videoId = "local:${abs.hashCode()}",
                    title = title,
                    artist = artist,
                    thumbnailUrl = null,
                    albumName = file.parentFile?.name,
                    localUri = file.toURI().toString(),
                    localPath = abs,
                )
            }
        }
        out.sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    // ---- Stream Resolution (Local -> Primary Source -> Cross-Source Fallback) ----

    suspend fun resolveStream(song: Song): DesktopResolvedStream? = withContext(Dispatchers.IO) {
        // 1. Local file on disk
        val localPath = song.localPath?.takeIf { File(it).isFile }
        if (localPath != null) {
            val ext = File(localPath).extension.uppercase(Locale.ROOT)
            return@withContext DesktopResolvedStream(
                url = localPath,
                qualityLabel = "本地 $ext · 44.1 kHz",
            )
        }

        val expectedMs = parseDurationTextMs(song.durationText)
        val id = song.videoId
        val searchQuery = "${song.title} ${song.artist}".trim()

        // 2. Race all domestic platforms in parallel, reject every 30s/33s/60s VIP trial,
        // and automatically pick the full-length stream with the highest audio quality.
        val candidates = coroutineScope {
            val neteaseJob = async {
                withTimeoutOrNull(5_500L) {
                    val songId = if (id.startsWith("netease:")) {
                        id.removePrefix("netease:").toLongOrNull()
                    } else if (searchQuery.isNotBlank()) {
                        searchNeteaseSongs(searchQuery, 3)
                            .firstOrNull { isDurationCompatible(parseDurationTextMs(it.durationText), expectedMs) }
                            ?.videoId?.removePrefix("netease:")?.toLongOrNull()
                    } else {
                        null
                    }
                    songId?.let { resolveNeteaseAudioUrl(it, expectedMs) }
                }
            }
            val kugouJob = async {
                withTimeoutOrNull(5_500L) {
                    if (searchQuery.isNotBlank()) {
                        resolveKugouAudioUrl(searchQuery, expectedMs)
                    } else {
                        null
                    }
                }
            }
            val biliJob = async {
                withTimeoutOrNull(5_500L) {
                    if (id.startsWith("bili:")) {
                        val parts = id.removePrefix("bili:").split('#')
                        resolveBiliAudioUrl(
                            bvid = parts.getOrNull(0).orEmpty(),
                            cidHint = parts.getOrNull(1)?.toLongOrNull() ?: 0L,
                            expectedDurationMs = expectedMs,
                        )
                    } else if (searchQuery.isNotBlank()) {
                        val match = searchBiliSongs(searchQuery, 6)
                            .firstOrNull {
                                !isLikelyCoverOrNoise(it.title, song.title) &&
                                    isDurationCompatible(parseDurationTextMs(it.durationText), expectedMs)
                            }
                        if (match != null) {
                            val parts = match.videoId.removePrefix("bili:").split('#')
                            resolveBiliAudioUrl(
                                bvid = parts.getOrNull(0).orEmpty(),
                                cidHint = parts.getOrNull(1)?.toLongOrNull() ?: 0L,
                                expectedDurationMs = expectedMs,
                            )
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
            }
            listOfNotNull(neteaseJob.await(), kugouJob.await(), biliJob.await())
        }

        candidates.maxByOrNull { it.qualityScore }
    }

    suspend fun fetchNeteaseLyrics(song: Song): List<LyricLine>? = withContext(Dispatchers.IO) {
        val songId = if (song.videoId.startsWith("netease:")) {
            song.videoId.removePrefix("netease:").toLongOrNull()
        } else {
            searchNeteaseSongs("${song.title} ${song.artist}", 1)
                .firstOrNull()?.videoId?.removePrefix("netease:")?.toLongOrNull()
        } ?: return@withContext null

        val resp = weApiPost(
            "https://music.163.com/weapi/song/lyric",
            mapOf("id" to songId, "lv" to -1, "tv" to -1, "yv" to -1),
        ) ?: return@withContext null
        val yrc = resp.optJSONObject("yrc")?.optString("lyric").orEmpty()
        val lrc = resp.optJSONObject("lrc")?.optString("lyric").orEmpty()
        val parsed: List<LyricLine> = when {
            yrc.isNotBlank() -> NeriLyricParsers.parseYrc(yrc)
            lrc.isNotBlank() -> NeriLyricParsers.parseLrcOrEnhanced(lrc)
            else -> emptyList()
        }
        parsed.takeIf { it.isNotEmpty() }
    }

    // ---- Internal Netease API helpers ----

    private fun weApiPost(url: String, payload: Map<String, Any>): JSONObject? {
        val enc = DesktopNeteaseCrypto.weApiEncrypt(payload)
        val form = FormBody.Builder()
            .add("params", enc["params"]!!)
            .add("encSecKey", enc["encSecKey"]!!)
            .build()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://music.163.com/")
            .post(form)
        val cookie = neteaseCookie()
        if (cookie.isNotBlank()) reqBuilder.header("Cookie", cookie)
        return runCatching {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                JSONObject(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    private fun fetchNeteaseAccount(): Pair<Long, String>? {
        val json = weApiPost("https://music.163.com/weapi/nuser/account/get", emptyMap()) ?: return null
        val profile = json.optJSONObject("profile") ?: return null
        val uid = profile.optLong("userId", 0L)
        val name = profile.optString("nickname").ifBlank { "网易云用户" }
        return if (uid > 0L) uid to name else null
    }

    private fun getNeteasePlaylistTracks(playlistId: Long, limit: Int): List<Song> {
        val json = weApiPost(
            "https://music.163.com/weapi/v6/playlist/detail",
            mapOf("id" to playlistId, "n" to limit, "s" to 0),
        ) ?: return emptyList()
        val tracks = json.optJSONObject("playlist")?.optJSONArray("tracks") ?: return emptyList()
        return parseNeteaseTrackArray(tracks, limit)
    }

    private fun getNeteaseTopPlaylists(category: String, limit: Int): List<ShelfItem> {
        val json = weApiPost(
            "https://music.163.com/weapi/playlist/list",
            mapOf("cat" to category, "order" to "hot", "limit" to limit, "offset" to 0, "total" to true),
        ) ?: return emptyList()
        val arr = json.optJSONArray("playlists") ?: return emptyList()
        val out = ArrayList<ShelfItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            out += ShelfItem(
                title = o.optString("name"),
                subtitle = o.optJSONObject("creator")?.optString("nickname").orEmpty()
                    .ifBlank { "${o.optInt("trackCount")} 首" },
                thumbnailUrl = httpsUrl(o.optString("coverImgUrl")),
                videoId = null,
                browseId = "cn_pl:$id",
            )
        }
        return out
    }

    private fun getNeteaseUserPlaylists(uid: Long): List<ShelfItem> {
        val json = weApiPost(
            "https://music.163.com/weapi/user/playlist",
            mapOf("uid" to uid, "limit" to 50, "offset" to 0),
        ) ?: return emptyList()
        val arr = json.optJSONArray("playlist") ?: return emptyList()
        val out = ArrayList<ShelfItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            out += ShelfItem(
                title = o.optString("name"),
                subtitle = "网易云歌单 · ${o.optInt("trackCount")} 首",
                thumbnailUrl = httpsUrl(o.optString("coverImgUrl")),
                videoId = null,
                browseId = "cn_pl:$id",
            )
        }
        return out
    }

    private fun searchNeteaseSongs(query: String, limit: Int): List<Song> {
        val json = weApiPost(
            "https://music.163.com/weapi/cloudsearch/get/web",
            mapOf("s" to query, "type" to 1, "limit" to limit, "offset" to 0),
        ) ?: return emptyList()
        val songs = json.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        return parseNeteaseTrackArray(songs, limit)
    }

    private fun searchNeteasePlaylists(query: String, limit: Int): List<BrowseItem> {
        val json = weApiPost(
            "https://music.163.com/weapi/cloudsearch/get/web",
            mapOf("s" to query, "type" to 1000, "limit" to limit, "offset" to 0),
        ) ?: return emptyList()
        val arr = json.optJSONObject("result")?.optJSONArray("playlists") ?: return emptyList()
        val out = ArrayList<BrowseItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            out += BrowseItem(
                browseId = "cn_pl:$id",
                title = o.optString("name"),
                subtitle = "歌单 · ${o.optInt("trackCount")} 首",
                thumbnailUrl = httpsUrl(o.optString("coverImgUrl")),
                type = BrowseType.PLAYLIST,
            )
        }
        return out
    }

    private fun searchNeteaseArtists(query: String, limit: Int): List<BrowseItem> {
        val json = weApiPost(
            "https://music.163.com/weapi/cloudsearch/get/web",
            mapOf("s" to query, "type" to 100, "limit" to limit, "offset" to 0),
        ) ?: return emptyList()
        val arr = json.optJSONObject("result")?.optJSONArray("artists") ?: return emptyList()
        val out = ArrayList<BrowseItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            out += BrowseItem(
                browseId = "cn_artist:$id",
                title = o.optString("name"),
                subtitle = "歌手",
                thumbnailUrl = httpsUrl(o.optString("img1v1Url").ifBlank { o.optString("picUrl") }),
                type = BrowseType.ARTIST,
            )
        }
        return out
    }

    private fun getNeteaseArtistTopSongs(artistId: Long): List<Song> {
        val json = weApiPost(
            "https://music.163.com/weapi/artist/top/song",
            mapOf("id" to artistId),
        ) ?: return emptyList()
        val arr = json.optJSONArray("songs") ?: return emptyList()
        return parseNeteaseTrackArray(arr, 50)
    }

    private fun resolveNeteaseAudioUrl(songId: Long, expectedDurationMs: Long = 0L): DesktopResolvedStream? {
        val levels = listOf("jymaster", "hires", "lossless", "exhigh", "higher", "standard")
        for (level in levels) {
            val json = weApiPost(
                "https://music.163.com/weapi/song/enhance/player/url/v1",
                mapOf("ids" to listOf(songId), "level" to level, "encodeType" to "flac"),
            ) ?: continue
            val item = json.optJSONArray("data")?.optJSONObject(0) ?: continue
            val url = httpsUrl(item.optString("url")) ?: continue
            val freeTrial = item.optJSONObject("freeTrialInfo")
            val isTrial = freeTrial != null && (
                freeTrial.optInt("end", 0) > 0 || freeTrial.optInt("start", 0) >= 0
                )
            val br = item.optInt("br", 0) / 1000
            val timeMs = item.optLong("time", 0L)
            val sizeBytes = item.optLong("size", 0L)
            val fee = item.optInt("fee", 0)
            if (isTrial || isDesktopShortTrial(timeMs, expectedDurationMs, sizeBytes, br)) {
                if (fee == 1 || fee == 4) return null
                continue
            }
            val type = item.optString("type").uppercase(Locale.ROOT).ifBlank { "MP3" }
            val resolvedLevel = item.optString("level", level)
            val sr = item.optInt("sr", 0)
            val isLossless = type == "FLAC" || resolvedLevel in setOf("jymaster", "hires", "lossless")
            val score = when {
                isLossless && (resolvedLevel in setOf("jymaster", "hires") || sr >= 88_200) -> 8500
                isLossless -> 6500
                else -> 1000 + br.coerceAtLeast(128) * 2
            }
            val label = when {
                isLossless && (resolvedLevel in setOf("jymaster", "hires") || sr >= 88_200) ->
                    "网易云 Hi-Res FLAC · ${if (sr > 0) "${sr / 1000}kHz" else "${br}kbps"}"
                isLossless -> "网易云无损 FLAC · ${br}kbps"
                br > 0 -> "网易云 $type · ${br}kbps"
                else -> "网易云 $type"
            }
            return DesktopResolvedStream(
                url = url,
                headers = mapOf("User-Agent" to uaDesktop, "Referer" to "https://music.163.com/"),
                qualityLabel = label,
                durationMs = timeMs,
                qualityScore = score,
            )
        }
        return null
    }

    private fun parseNeteaseTrackArray(arr: JSONArray, limit: Int): List<Song> {
        val out = ArrayList<Song>()
        val count = minOf(arr.length(), limit)
        for (i in 0 until count) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            val arArr = o.optJSONArray("ar") ?: o.optJSONArray("artists")
            val artists = ArrayList<String>()
            var firstArtistId: String? = null
            if (arArr != null) {
                for (j in 0 until arArr.length()) {
                    val a = arArr.optJSONObject(j) ?: continue
                    val n = a.optString("name")
                    if (n.isNotBlank()) artists += n
                    if (firstArtistId == null) {
                        val aid = a.optLong("id", 0L)
                        if (aid > 0L) firstArtistId = "cn_artist:$aid"
                    }
                }
            }
            val al = o.optJSONObject("al") ?: o.optJSONObject("album")
            val durMs = o.optLong("dt", o.optLong("duration", 0L))
            out += Song(
                videoId = "netease:$id",
                title = o.optString("name"),
                artist = artists.joinToString(" / ").ifBlank { "未知歌手" },
                thumbnailUrl = httpsUrl(al?.optString("picUrl")),
                durationText = formatDurationMs(durMs),
                artistId = firstArtistId,
                albumName = al?.optString("name")?.takeIf { it.isNotBlank() },
            )
        }
        return out
    }

    // ---- Kugou Search (High-res covers via imgessl.kugou.com) ----

    private fun searchKugouSongs(query: String, limit: Int): List<Song> {
        val url = "http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=${urlEnc(query)}&page=1&pagesize=$limit&showtype=1"
        val req = Request.Builder().url(url).header("User-Agent", uaDesktop).build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                val arr = JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("data")?.optJSONArray("info") ?: return@use emptyList()
                val out = ArrayList<Song>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val hash = o.optString("hash").takeIf { it.isNotBlank() } ?: continue
                    val rawCover = o.optJSONObject("trans_param")?.optString("union_cover").orEmpty()
                        .ifBlank { o.optString("Image") }
                        .replace("{size}", "400")
                        .replace("http://", "https://")
                    val cover = rawCover.takeIf { it.startsWith("https://") }
                    val durSec = o.optLong("duration", 0L)
                    out += Song(
                        videoId = "kugou:$hash",
                        title = o.optString("songname").ifBlank { o.optString("filename") },
                        artist = o.optString("singername").ifBlank { "酷狗音乐" },
                        thumbnailUrl = cover,
                        durationText = formatDurationMs(durSec * 1000L),
                        albumName = o.optString("album_name").takeIf { it.isNotBlank() },
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    // ---- Bilibili Music API helpers ----

    private fun fetchBiliAccount(): Pair<Long, String>? {
        val cookie = biliCookie().takeIf { it.isNotBlank() } ?: return null
        val req = Request.Builder()
            .url("https://api.bilibili.com/x/web-interface/nav")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
            .header("Cookie", cookie)
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: return@use null
                if (!data.optBoolean("isLogin", false)) return@use null
                val mid = data.optLong("mid", 0L)
                val name = data.optString("uname").ifBlank { "B站用户" }
                if (mid > 0L) mid to name else null
            }
        }.getOrNull()
    }

    private fun getBiliMusicChart(limit: Int): List<Song> {
        val req = Request.Builder()
            .url("https://api.bilibili.com/x/web-interface/ranking/v2?rid=3&type=all")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                val list = JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
                val out = ArrayList<Song>()
                for (i in 0 until minOf(list.length(), limit)) {
                    val o = list.optJSONObject(i) ?: continue
                    val bvid = o.optString("bvid").takeIf { it.isNotBlank() } ?: continue
                    val cid = o.optLong("cid", 0L)
                    out += Song(
                        videoId = "bili:$bvid#$cid",
                        title = o.optString("title"),
                        artist = o.optJSONObject("owner")?.optString("name").orEmpty().ifBlank { "B站音乐" },
                        thumbnailUrl = httpsUrl(o.optString("pic")),
                        durationText = formatDurationMs(o.optLong("duration", 0L) * 1000L),
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    private fun searchBiliSongs(query: String, limit: Int): List<Song> {
        val reqBuilder = Request.Builder()
            .url("https://api.bilibili.com/x/web-interface/search/type?search_type=video&tids=3&page=1&page_size=$limit&keyword=${urlEnc(query)}")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
            .header("Cookie", biliCookie().ifBlank { "buvid3=${DesktopNeteaseCrypto.randomHex(16)}infoc" })
        return runCatching {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                val arr = JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("data")?.optJSONArray("result") ?: return@use emptyList()
                val out = ArrayList<Song>()
                for (i in 0 until minOf(arr.length(), limit)) {
                    val o = arr.optJSONObject(i) ?: continue
                    val bvid = o.optString("bvid").takeIf { it.isNotBlank() } ?: continue
                    val rawTitle = o.optString("title").replace(Regex("<[^>]+>"), "")
                    val pic = o.optString("pic").let { if (it.startsWith("//")) "https:$it" else httpsUrl(it) }
                    out += Song(
                        videoId = "bili:$bvid#0",
                        title = rawTitle,
                        artist = o.optString("author").ifBlank { "B站UP主" },
                        thumbnailUrl = pic,
                        durationText = o.optString("duration").takeIf { it.isNotBlank() },
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    private fun getBiliUserFavorites(mid: Long): List<ShelfItem> {
        val req = Request.Builder()
            .url("https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=$mid")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
            .header("Cookie", biliCookie())
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                val list = JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("data")?.optJSONArray("list") ?: return@use emptyList()
                val out = ArrayList<ShelfItem>()
                for (i in 0 until list.length()) {
                    val o = list.optJSONObject(i) ?: continue
                    val id = o.optLong("id", 0L)
                    if (id <= 0L) continue
                    out += ShelfItem(
                        title = o.optString("title"),
                        subtitle = "B站收藏夹 · ${o.optInt("media_count")} 个内容",
                        thumbnailUrl = null,
                        videoId = null,
                        browseId = "bili_fav:$id",
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    private fun getBiliFavTracks(mediaId: Long): List<Song> {
        val req = Request.Builder()
            .url("https://api.bilibili.com/x/v3/fav/resource/list?media_id=$mediaId&pn=1&ps=40")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
            .header("Cookie", biliCookie())
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                val arr = JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("data")?.optJSONArray("medias") ?: return@use emptyList()
                val out = ArrayList<Song>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val bvid = o.optString("bvid").takeIf { it.isNotBlank() } ?: continue
                    out += Song(
                        videoId = "bili:$bvid#0",
                        title = o.optString("title"),
                        artist = o.optJSONObject("upper")?.optString("name").orEmpty().ifBlank { "B站UP主" },
                        thumbnailUrl = httpsUrl(o.optString("cover")),
                        durationText = formatDurationMs(o.optLong("duration", 0L) * 1000L),
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    private fun resolveKugouAudioUrl(query: String, expectedDurationMs: Long): DesktopResolvedStream? {
        return runCatching {
            val searchReq = Request.Builder()
                .url("http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=${urlEnc(query)}&page=1&pagesize=5&showtype=1")
                .header("User-Agent", uaDesktop)
                .header("Referer", "https://www.kugou.com/")
                .build()
            val items = http.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("info")
            } ?: return@runCatching null

            for (i in 0 until minOf(items.length(), 3)) {
                val obj = items.optJSONObject(i) ?: continue
                val durMs = obj.optLong("duration", 0L) * 1000L
                if (!isDurationCompatible(durMs, expectedDurationMs)) continue
                val hashes = listOfNotNull(
                    obj.optString("sqhash").takeIf { it.isNotBlank() },
                    obj.optString("320hash").takeIf { it.isNotBlank() },
                    obj.optString("hash").takeIf { it.isNotBlank() },
                ).distinct()
                for (h in hashes) {
                    val infoReq = Request.Builder()
                        .url("https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=$h")
                        .header("User-Agent", uaDesktop)
                        .header("Referer", "https://m.kugou.com/")
                        .build()
                    val info = http.newCall(infoReq).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        JSONObject(resp.body?.string().orEmpty())
                    } ?: continue
                    val privilege = info.optInt("privilege", 0)
                    val failProcess = info.optInt("fail_process", 0)
                    val isFreePart = info.optInt("is_free_part", 0)
                    if (privilege >= 8 || failProcess == 4 || failProcess == 12 || isFreePart == 1) continue
                    val playUrl = httpsUrl(info.optString("url")) ?: continue
                    val timeSec = info.optInt("timeLength", info.optInt("duration", 0))
                    val fileSize = info.optLong("fileSize", info.optLong("filesize", 0L))
                    val rawBr = info.optInt("bitRate", 128_000)
                    val kbps = if (rawBr > 10_000) rawBr / 1000 else rawBr
                    if (isDesktopShortTrial(timeSec * 1000L, expectedDurationMs, fileSize, kbps)) continue
                    val ext = info.optString("extName", "mp3").uppercase(Locale.ROOT)
                    val isLossless = ext == "FLAC" || kbps >= 700
                    val score = if (isLossless) 6400 else 1000 + kbps.coerceAtLeast(128) * 2
                    return@runCatching DesktopResolvedStream(
                        url = playUrl,
                        headers = mapOf("User-Agent" to uaDesktop, "Referer" to "https://m.kugou.com/"),
                        qualityLabel = if (isLossless) "酷狗无损 FLAC · ${kbps}kbps" else "酷狗 $ext · ${kbps}kbps",
                        durationMs = if (timeSec > 0) timeSec * 1000L else durMs,
                        qualityScore = score,
                    )
                }
            }
            null
        }.getOrNull()
    }

    private fun resolveBiliAudioUrl(
        bvid: String,
        cidHint: Long,
        expectedDurationMs: Long = 0L,
    ): DesktopResolvedStream? {
        if (bvid.isBlank()) return null
        var cid = cidHint
        var durMs = 0L
        if (cid <= 0L) {
            val viewReq = Request.Builder()
                .url("https://api.bilibili.com/x/web-interface/view?bvid=${urlEnc(bvid)}")
                .header("User-Agent", uaDesktop)
                .header("Referer", "https://www.bilibili.com/")
                .build()
            runCatching {
                http.newCall(viewReq).execute().use { resp ->
                    val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")
                    cid = data?.optLong("cid", 0L) ?: 0L
                    durMs = (data?.optLong("duration", 0L) ?: 0L) * 1000L
                }
            }
        }
        if (cid <= 0L) return null
        if (isDesktopShortTrial(durMs, expectedDurationMs)) return null
        val playReqBuilder = Request.Builder()
            .url("https://api.bilibili.com/x/player/playurl?bvid=${urlEnc(bvid)}&cid=$cid&qn=80&fnval=4048&fourk=1")
            .header("User-Agent", uaDesktop)
            .header("Referer", "https://www.bilibili.com/")
        if (biliCookie().isNotBlank()) playReqBuilder.header("Cookie", biliCookie())
        return runCatching {
            http.newCall(playReqBuilder.build()).execute().use { resp ->
                val data = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data") ?: return@use null
                if (data.optBoolean("is_preview", false) || data.optInt("is_preview", 0) == 1) {
                    return@use null
                }
                val dash = data.optJSONObject("dash")
                val effectiveDurMs = (dash?.optLong("duration", 0L)?.takeIf { it > 0L }?.times(1000L))
                    ?: data.optLong("timelength", 0L).takeIf { it > 0L }
                    ?: durMs
                if (isDesktopShortTrial(effectiveDurMs, expectedDurationMs)) return@use null

                // Prefer Bilibili Hi-Res FLAC when available
                val flacObj = dash?.optJSONObject("flac")?.optJSONObject("audio")
                val flacUrl = flacObj?.optString("baseUrl")?.takeIf { it.startsWith("http") }
                    ?: flacObj?.optString("base_url")?.takeIf { it.startsWith("http") }
                if (!flacUrl.isNullOrBlank()) {
                    val bwKbps = ((flacObj?.optInt("bandwidth", 960_000) ?: 960_000) / 1000).coerceAtLeast(800)
                    return@use DesktopResolvedStream(
                        url = flacUrl,
                        headers = mapOf("User-Agent" to uaDesktop, "Referer" to "https://www.bilibili.com/"),
                        qualityLabel = "B站 Hi-Res FLAC · ${bwKbps}kbps",
                        durationMs = effectiveDurMs,
                        qualityScore = 7600,
                    )
                }

                val dashAudio = dash?.optJSONArray("audio")
                var bestUrl: String? = null
                var bestBw = -1
                if (dashAudio != null) {
                    for (i in 0 until dashAudio.length()) {
                        val a = dashAudio.optJSONObject(i) ?: continue
                        val u = a.optString("baseUrl").ifBlank { a.optString("base_url") }
                        val bw = a.optInt("bandwidth", 0)
                        if (u.isNotBlank() && bw > bestBw) {
                            bestBw = bw
                            bestUrl = u
                        }
                    }
                }
                val finalUrl = bestUrl ?: data.optJSONArray("durl")?.optJSONObject(0)?.optString("url")
                if (finalUrl.isNullOrBlank()) return@use null
                val kbps = if (bestBw > 0) bestBw / 1000 else 192
                DesktopResolvedStream(
                    url = finalUrl,
                    headers = mapOf("User-Agent" to uaDesktop, "Referer" to "https://www.bilibili.com/"),
                    qualityLabel = "B站 DASH AAC · ${kbps}kbps",
                    durationMs = effectiveDurMs,
                    qualityScore = 1020 + kbps * 2,
                )
            }
        }.getOrNull()
    }

    private fun isDesktopShortTrial(
        actualMs: Long,
        expectedMs: Long,
        fileSizeBytes: Long = 0L,
        kbps: Int = 128,
    ): Boolean {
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

    private fun parseDurationTextMs(durationText: String?): Long {
        val raw = durationText?.trim().orEmpty()
        if (raw.isBlank()) return 0L
        val parts = raw.split(':').mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }
    }

    private fun isDurationCompatible(candidateMs: Long, expectedMs: Long): Boolean {
        if (expectedMs <= 0L || candidateMs <= 0L) return true
        return kotlin.math.abs(candidateMs - expectedMs) <= maxOf(12_000L, expectedMs / 6L)
    }

    private fun isLikelyCoverOrNoise(candidateTitle: String, targetTitle: String): Boolean {
        val c = candidateTitle.lowercase(Locale.ROOT)
        val t = targetTitle.lowercase(Locale.ROOT)
        val noise = listOf("翻唱", "伴奏", "消音", "鬼畜", "教学", "试听", "片段", "cover", "karaoke", "instrumental", "reaction")
        return noise.any { kw -> c.contains(kw) && !t.contains(kw) }
    }

    private fun songToShelfItem(song: Song): ShelfItem = ShelfItem(
        title = song.title,
        subtitle = song.artist,
        thumbnailUrl = song.thumbnailUrl,
        videoId = song.videoId,
        browseId = null,
    )

    private fun httpsUrl(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotBlank() }?.replaceFirst("http://", "https://")

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun formatDurationMs(ms: Long): String? {
        if (ms <= 0L) return null
        val totalSec = ms / 1000L
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }
}
