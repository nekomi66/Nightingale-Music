package com.music.nightingale.data.domestic

import com.music.nightingale.data.model.Song
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.neri.NeteaseCookieStore
import com.music.nightingale.data.sources.KugouConceptSource.Companion.toSong
import com.music.nightingale.data.sources.KuwoSource.Companion.toSong
import com.music.nightingale.data.sources.NeteaseSource.Companion.toSong
import com.music.nightingale.data.sources.SodaMusicSource.Companion.toSong
import com.music.nightingale.data.sources.SourceKind
import com.music.nightingale.data.sources.SourceRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Selectable recommendation stream source for the vertical Explore Music Feed.
 * Persisted via [com.music.nightingale.data.settings.AppSettings.exploreFeedSource].
 */
enum class ExploreFeedSource(
    val key: String,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
) {
    MIXED(
        key = "mixed",
        label = "智能混合推荐",
        shortLabel = "智能混合",
        subtitle = "自动融合网易云、QQ、酷狗、酷我、汽水、咪咕、华为、小米与 Apple Music 推荐流",
    ),
    SODA(
        key = "soda",
        label = "汽水音乐推荐流",
        shortLabel = "汽水音乐",
        subtitle = "使用汽水音乐个性化发现音乐流",
    ),
    NETEASE(
        key = "netease",
        label = "网易云音乐推荐流",
        shortLabel = "网易云",
        subtitle = "使用网易云每日推荐、私人漫游与新歌雷达",
    ),
    KUGOU(
        key = "kugou",
        label = "酷狗概念版推荐流",
        shortLabel = "酷狗概念版",
        subtitle = "使用酷狗概念版每日推荐与飙升热歌流",
    ),
    KUWO(
        key = "kuwo",
        label = "酷我音乐推荐流",
        shortLabel = "酷我音乐",
        subtitle = "使用酷我音乐热歌榜、新歌榜、飙升榜与热门雷达",
    ),
    QQ(
        key = "qq",
        label = "QQ 音乐推荐流",
        shortLabel = "QQ 音乐",
        subtitle = "使用 QQ 音乐热歌榜、新歌榜、流行指数与飙升榜",
    ),
    MIGU(
        key = "migu",
        label = "咪咕音乐推荐流",
        shortLabel = "咪咕音乐",
        subtitle = "使用咪咕音乐热歌、新歌、飙升与原创榜单流",
    ),
    HUAWEI(
        key = "huawei",
        label = "华为音乐推荐流",
        shortLabel = "华为音乐",
        subtitle = "使用华为音乐云端精选与 Hi-Res 热门推荐流",
    ),
    XIAOMI(
        key = "xiaomi",
        label = "小米音乐推荐流",
        shortLabel = "小米音乐",
        subtitle = "使用小米音乐每日精选与热门榜单推荐流",
    ),
    APPLE(
        key = "apple",
        label = "Apple Music 推荐流",
        shortLabel = "Apple Music",
        subtitle = "使用 Apple Music 全球及华语热播榜推荐流",
    ),
    ;

    companion object {
        fun fromKey(key: String?): ExploreFeedSource =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: MIXED
    }
}

/** One swipeable track card inside the vertical Explore Music Feed. */
data class ExploreFeedItem(
    val song: Song,
    val source: ExploreFeedSource,
    val reason: String,
)

/**
 * Aggregates paginated vertical recommendation music streams from:
 * - NetEase Cloud Music (daily recommended, personal FM, personalized new songs, charts)
 * - Kugou Concept Edition (everyday song recommend, curated rank/radar feeds)
 * - Soda Music (`/luna/pc/feed/song-tab`: default / fresh / familiar)
 * - Kuwo Music (hot, new, soaring, and viral chart feeds)
 * - QQ Music, Migu Music, and Huawei Music editorial/chart feeds
 */
object ExploreFeedRepository {

    private fun configIdFor(kind: SourceKind, fallback: String): String =
        SourceRegistry.configs.value.firstOrNull { it.kind == kind && it.enabled }?.id
            ?: SourceRegistry.configs.value.firstOrNull { it.kind == kind }?.id
            ?: fallback

    internal fun dedupKey(title: String, artist: String): String {
        val normTitle = title.lowercase().replace(Regex("[\\s\\p{Punct}（）()【】\\[\\]·—-]+"), "")
        val primaryArtist = artist.split("/", "、", ",", "&", "feat.", "ft.")
            .firstOrNull().orEmpty()
            .lowercase()
            .replace(Regex("[\\s\\p{Punct}]+"), "")
        return "$normTitle|$primaryArtist"
    }

    internal fun interleave(
        buckets: List<List<ExploreFeedItem>>,
        seenKeys: Set<String> = emptySet(),
        limit: Int = 24,
    ): List<ExploreFeedItem> {
        val out = ArrayList<ExploreFeedItem>(limit)
        val seen = HashSet<String>(seenKeys)
        val seenIds = HashSet<String>()
        val cursors = IntArray(buckets.size)
        var progressed = true
        while (out.size < limit && progressed) {
            progressed = false
            for (b in buckets.indices) {
                val bucket = buckets[b]
                while (cursors[b] < bucket.size) {
                    val candidate = bucket[cursors[b]++]
                    val key = dedupKey(candidate.song.title, candidate.song.artist)
                    if (candidate.song.videoId in seenIds || key in seen) continue
                    seen += key
                    seenIds += candidate.song.videoId
                    out += candidate
                    progressed = true
                    break
                }
                if (out.size >= limit) break
            }
        }
        return out
    }

    suspend fun fetchBatch(
        source: ExploreFeedSource,
        page: Int,
        seenKeys: Set<String> = emptySet(),
        pageSize: Int = 18,
    ): List<ExploreFeedItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        when (source) {
            ExploreFeedSource.MIXED -> coroutineScope {
                val perSource = ((pageSize + 5) / 6).coerceAtLeast(6)
                val sodaDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchSoda(safePage, perSource) }.orEmpty()
                }
                val neteaseDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchNetease(safePage, perSource) }.orEmpty()
                }
                val kugouDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchKugou(safePage, perSource) }.orEmpty()
                }
                val kuwoDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchKuwo(safePage, perSource) }.orEmpty()
                }
                val qqDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchQq(safePage, perSource) }.orEmpty()
                }
                val miguDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchMigu(safePage, perSource) }.orEmpty()
                }
                val huaweiDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchHuawei(safePage, perSource) }.orEmpty()
                }
                val xiaomiDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchXiaomi(safePage, perSource) }.orEmpty()
                }
                val appleDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchApple(safePage, perSource) }.orEmpty()
                }
                interleave(
                    listOf(
                        sodaDeferred.await(),
                        neteaseDeferred.await(),
                        kugouDeferred.await(),
                        kuwoDeferred.await(),
                        qqDeferred.await(),
                        miguDeferred.await(),
                        huaweiDeferred.await(),
                        xiaomiDeferred.await(),
                        appleDeferred.await(),
                    ),
                    seenKeys = seenKeys,
                    limit = pageSize,
                )
            }
            ExploreFeedSource.SODA -> {
                val soda = withTimeoutOrNull(9_000L) { fetchSoda(safePage, pageSize) }.orEmpty()
                interleave(listOf(soda), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.NETEASE -> {
                val netease = withTimeoutOrNull(9_000L) { fetchNetease(safePage, pageSize) }.orEmpty()
                interleave(listOf(netease), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.KUGOU -> {
                val kugou = withTimeoutOrNull(9_000L) { fetchKugou(safePage, pageSize) }.orEmpty()
                interleave(listOf(kugou), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.KUWO -> {
                val kuwo = withTimeoutOrNull(9_000L) { fetchKuwo(safePage, pageSize) }.orEmpty()
                interleave(listOf(kuwo), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.QQ -> {
                val qq = withTimeoutOrNull(9_000L) { fetchQq(safePage, pageSize) }.orEmpty()
                interleave(listOf(qq), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.MIGU -> {
                val migu = withTimeoutOrNull(9_000L) { fetchMigu(safePage, pageSize) }.orEmpty()
                interleave(listOf(migu), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.HUAWEI -> {
                val huawei = withTimeoutOrNull(9_000L) { fetchHuawei(safePage, pageSize) }.orEmpty()
                interleave(listOf(huawei), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.XIAOMI -> {
                val xiaomi = withTimeoutOrNull(9_000L) { fetchXiaomi(safePage, pageSize) }.orEmpty()
                interleave(listOf(xiaomi), seenKeys = seenKeys, limit = pageSize)
            }
            ExploreFeedSource.APPLE -> {
                val apple = withTimeoutOrNull(9_000L) { fetchApple(safePage, pageSize) }.orEmpty()
                interleave(listOf(apple), seenKeys = seenKeys, limit = pageSize)
            }
        }
    }

    private suspend fun fetchKuwo(page: Int, limit: Int): List<ExploreFeedItem> {
        val cfgId = configIdFor(SourceKind.KUWO, "kuwo")
        val reason = when ((page - 1) % 4) {
            0 -> "酷我音乐 · 飙升热歌"
            1 -> "酷我音乐 · 新歌推荐"
            2 -> "酷我音乐 · 热门金曲"
            else -> "酷我音乐 · 抖音热歌"
        }
        val tracks = runCatching {
            KuwoMusicClient.getRankSongs(page = page, limit = limit.coerceAtLeast(12))
        }.getOrDefault(emptyList())
        return tracks.map { track ->
            ExploreFeedItem(
                song = track.toSong(cfgId).copy(radioName = reason),
                source = ExploreFeedSource.KUWO,
                reason = reason,
            )
        }
    }

    private suspend fun fetchQq(page: Int, limit: Int): List<ExploreFeedItem> {
        val reason = when ((page - 1) % 5) {
            0 -> "QQ 音乐 · 热歌榜"
            1 -> "QQ 音乐 · 新歌榜"
            2 -> "QQ 音乐 · 流行指数"
            3 -> "QQ 音乐 · 飙升榜"
            else -> "QQ 音乐 · 热门雷达"
        }
        val songs = runCatching {
            QqMusicClient.getRecommendationFeed(page = page, limit = limit.coerceAtLeast(12))
        }.getOrDefault(emptyList())
        return songs.map { song ->
            ExploreFeedItem(song = song.copy(radioName = reason), source = ExploreFeedSource.QQ, reason = reason)
        }
    }

    private suspend fun fetchMigu(page: Int, limit: Int): List<ExploreFeedItem> {
        val reason = when ((page - 1) % 4) {
            0 -> "咪咕音乐 · 热歌榜"
            1 -> "咪咕音乐 · 新歌榜"
            2 -> "咪咕音乐 · 飙升榜"
            else -> "咪咕音乐 · 原创榜"
        }
        val songs = runCatching {
            MiguMusicClient.getRecommendationFeed(page = page, limit = limit.coerceAtLeast(12))
        }.getOrDefault(emptyList())
        return songs.map { song ->
            ExploreFeedItem(song = song.copy(radioName = reason), source = ExploreFeedSource.MIGU, reason = reason)
        }
    }

    private suspend fun fetchHuawei(page: Int, limit: Int): List<ExploreFeedItem> {
        val reason = when ((page - 1) % 3) {
            0 -> "华为音乐 · 精选推荐"
            1 -> "华为音乐 · Hi-Res 雷达"
            else -> "华为音乐 · 热门趋势"
        }
        val songs = runCatching {
            HuaweiMusicClient.getRecommendationFeed(page = page, limit = limit.coerceAtLeast(12))
        }.getOrDefault(emptyList())
        return songs.map { song ->
            ExploreFeedItem(song = song.copy(radioName = reason), source = ExploreFeedSource.HUAWEI, reason = reason)
        }
    }

    private suspend fun fetchXiaomi(page: Int, limit: Int): List<ExploreFeedItem> {
        val reason = when ((page - 1) % 3) {
            0 -> "小米音乐 · 每日精选"
            1 -> "小米音乐 · 热门榜单"
            else -> "小米音乐 · 新歌雷达"
        }
        val songs = runCatching {
            XiaomiMusicClient.getRecommendationFeed(page = page, limit = limit.coerceAtLeast(12))
        }.getOrDefault(emptyList())
        return songs.map { song ->
            ExploreFeedItem(song = song.copy(radioName = reason), source = ExploreFeedSource.XIAOMI, reason = reason)
        }
    }

    private suspend fun fetchApple(page: Int, limit: Int): List<ExploreFeedItem> {
        val reason = when ((page - 1) % 5) {
            0 -> "Apple Music · 中国热播"
            1 -> "Apple Music · 香港热播"
            2 -> "Apple Music · 台湾热播"
            3 -> "Apple Music · 日本热播"
            else -> "Apple Music · 全球热播"
        }
        val songs = runCatching {
            AppleMusicClient.getRecommendationFeed(page = page, limit = limit.coerceAtLeast(12))
        }.getOrDefault(emptyList())
        return songs.map { song ->
            ExploreFeedItem(song = song.copy(radioName = reason), source = ExploreFeedSource.APPLE, reason = reason)
        }
    }

    private suspend fun fetchSoda(page: Int, limit: Int): List<ExploreFeedItem> {
        val cfgId = configIdFor(SourceKind.QISHUI, "qishui")
        val modes = arrayOf("default", "fresh", "familiar")
        val mode = modes[(page - 1) % modes.size]
        val reason = when (mode) {
            "fresh" -> "汽水音乐 · 发现新歌"
            "familiar" -> "汽水音乐 · 熟悉旋律"
            else -> "汽水音乐 · 个性推荐"
        }
        val tracks = runCatching {
            SodaMusicClient.getRecommendationFeed(mode = mode, limit = limit)
        }.getOrDefault(emptyList())
        return tracks.map { track ->
            ExploreFeedItem(
                song = track.toSong(cfgId).copy(radioName = reason),
                source = ExploreFeedSource.SODA,
                reason = reason,
            )
        }
    }

    private suspend fun fetchNetease(page: Int, limit: Int): List<ExploreFeedItem> {
        val cfgId = configIdFor(SourceKind.NETEASE, "netease")
        val loggedIn = NeteaseCookieStore.isLoggedIn
        val cycle = ((page - 1) / 6).coerceAtLeast(0)
        val fetchWindow = (limit * (cycle + 1)).coerceAtMost(200)
        fun slicePage(list: List<com.music.nightingale.data.neri.NeteaseTrack>): List<com.music.nightingale.data.neri.NeteaseTrack> {
            if (list.isEmpty() || cycle == 0) return list.take(limit)
            val offset = (cycle * limit) % list.size
            val tail = list.drop(offset)
            return if (tail.size >= limit) tail.take(limit) else (tail + list.take(limit - tail.size))
        }
        val (tracks, reason) = when ((page - 1) % 6) {
            0 -> {
                val list = runCatching { NeteaseClient.getDailyRecommendedSongs(limit = fetchWindow) }
                    .getOrDefault(emptyList())
                slicePage(list) to if (loggedIn) "网易云 · 每日推荐" else "网易云 · 推荐新音乐"
            }
            1 -> {
                val fm = if (loggedIn) {
                    runCatching { NeteaseClient.getPersonalFm(limit = limit) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                if (fm.size >= (limit / 2).coerceAtLeast(6)) {
                    fm to "网易云 · 私人漫游 FM"
                } else {
                    val hot = runCatching { NeteaseClient.getPlaylistTracks(3778678L, limit = fetchWindow) }
                        .getOrDefault(emptyList())
                    val merged = (fm + slicePage(hot)).distinctBy { it.id }.take(limit)
                    merged to if (fm.isNotEmpty()) "网易云 · 私人漫游 & 热歌" else "网易云 · 热歌推荐"
                }
            }
            2 -> {
                val soaring = runCatching { NeteaseClient.getPlaylistTracks(19723756L, limit = fetchWindow) }
                    .getOrDefault(emptyList())
                slicePage(soaring) to "网易云 · 飙升发现"
            }
            3 -> {
                val newSongs = runCatching { NeteaseClient.getPlaylistTracks(3779629L, limit = fetchWindow) }
                    .getOrDefault(emptyList())
                slicePage(newSongs) to "网易云 · 新歌榜"
            }
            4 -> {
                val original = runCatching { NeteaseClient.getPlaylistTracks(2884035L, limit = fetchWindow) }
                    .getOrDefault(emptyList())
                slicePage(original) to "网易云 · 原创发现"
            }
            else -> {
                val fresh = runCatching { NeteaseClient.getPersonalizedNewSongs(limit = fetchWindow) }
                    .getOrDefault(emptyList())
                slicePage(fresh) to "网易云 · 新歌雷达"
            }
        }
        return tracks.map { track ->
            ExploreFeedItem(
                song = track.toSong(cfgId).copy(radioName = reason),
                source = ExploreFeedSource.NETEASE,
                reason = reason,
            )
        }
    }

    private suspend fun fetchKugou(page: Int, limit: Int): List<ExploreFeedItem> {
        val cfgId = configIdFor(SourceKind.KUGOU_CONCEPT, "kugou-concept")
        val loggedIn = KugouConceptStore.state.value.isLoggedIn
        val reason = when {
            page == 1 && loggedIn -> "酷狗概念版 · 每日推荐"
            (page - 1) % 4 == 0 -> "酷狗概念版 · 飙升热歌"
            (page - 1) % 4 == 1 -> "酷狗概念版 · TOP 推荐"
            (page - 1) % 4 == 2 -> "酷狗概念版 · 华语新歌"
            else -> "酷狗概念版 · 雷达发现"
        }
        val tracks = runCatching {
            KugouConceptClient.getRecommendationFeed(limit = limit, page = page)
        }.getOrDefault(emptyList())
        return tracks.map { track ->
            ExploreFeedItem(
                song = track.toSong(cfgId).copy(radioName = reason),
                source = ExploreFeedSource.KUGOU,
                reason = reason,
            )
        }
    }

    /**
     * Fetches a fresh batch that actively avoids [seenKeys], automatically advancing
     * to the next page if the current page is mostly already heard, resetting cleanly
     * to page 1 (or falling back to [ExploreFeedSource.MIXED]) instead of dead-ending.
     * Returns `(items, nextPageAfterFetch)`.
     */
    suspend fun fetchFreshBatch(
        source: ExploreFeedSource,
        startPage: Int,
        seenKeys: Set<String>,
        pageSize: Int = 25,
    ): Pair<List<ExploreFeedItem>, Int> {
        var page = startPage.coerceAtLeast(1)
        val collected = ArrayList<ExploreFeedItem>(pageSize)
        val localSeen = HashSet<String>(seenKeys)
        val minTarget = (pageSize / 2).coerceIn(8, 12)
        repeat(2) { attempt ->
            val batch = fetchBatch(
                source = source,
                page = page,
                seenKeys = localSeen,
                pageSize = pageSize,
            )
            page++
            batch.forEach { item ->
                localSeen += dedupKey(item.song.title, item.song.artist)
                collected += item
            }
            if (collected.size >= minTarget) return collected.take(pageSize) to page
            if (attempt >= 1 && collected.isEmpty() && localSeen.isEmpty()) {
                return emptyList<ExploreFeedItem>() to 1
            }
        }
        if (collected.isNotEmpty()) return collected.take(pageSize) to page
        // Reset back to page 1 without seenKeys so a saturated single source wraps cleanly.
        val resetBatch = fetchBatch(
            source = source,
            page = 1,
            seenKeys = emptySet(),
            pageSize = pageSize,
        ).shuffled()
        if (resetBatch.isNotEmpty()) return resetBatch to 2
        // If a single source is currently rate-limited/down, fall back to MIXED so the stream keeps flowing.
        if (source != ExploreFeedSource.MIXED) {
            val mixedFallback = fetchBatch(
                source = ExploreFeedSource.MIXED,
                page = 1,
                seenKeys = emptySet(),
                pageSize = pageSize,
            ).shuffled()
            if (mixedFallback.isNotEmpty()) return mixedFallback to 2
        }
        return emptyList<ExploreFeedItem>() to 1
    }
}

/**
 * Process-lifetime session state for the Explore tab so switching tabs and returning
 * resumes at the exact track/index without re-fetching or restarting from song #1,
 * and remembers already-heard tracks across refreshes.
 */
object ExploreFeedSession {
    private const val MAX_SEEN_KEYS = 500
    const val AUTO_REFRESH_AT_TRACK = 25

    data class State(
        val source: ExploreFeedSource? = null,
        val items: List<ExploreFeedItem> = emptyList(),
        val activeIndex: Int = 0,
        val nextPage: Int = 1,
        val seenKeys: Set<String> = emptySet(),
        val batchId: Int = 0,
    )

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(State())
    val state: kotlinx.coroutines.flow.StateFlow<State> = _state

    private fun trimSeen(keys: Set<String>): Set<String> {
        if (keys.size <= MAX_SEEN_KEYS) return keys
        return keys.drop(keys.size - MAX_SEEN_KEYS).toCollection(LinkedHashSet())
    }

    fun update(transform: (State) -> State) {
        while (true) {
            val prev = _state.value
            val next = transform(prev)
            val trimmed = if (next.seenKeys.size > MAX_SEEN_KEYS) {
                next.copy(seenKeys = trimSeen(next.seenKeys))
            } else {
                next
            }
            if (_state.compareAndSet(prev, trimmed)) return
        }
    }

    fun markHeard(song: Song) {
        val key = ExploreFeedRepository.dedupKey(song.title, song.artist)
        update { cur ->
            if (key in cur.seenKeys) cur
            else cur.copy(seenKeys = cur.seenKeys + key)
        }
    }

    fun setActiveIndex(index: Int) {
        update { cur ->
            if (cur.items.isEmpty()) return@update cur
            val clamped = index.coerceIn(0, cur.items.lastIndex)
            val song = cur.items[clamped].song
            val key = ExploreFeedRepository.dedupKey(song.title, song.artist)
            cur.copy(
                activeIndex = clamped,
                seenKeys = cur.seenKeys + key,
            )
        }
    }

    fun resetForTest() {
        _state.value = State()
    }
}
