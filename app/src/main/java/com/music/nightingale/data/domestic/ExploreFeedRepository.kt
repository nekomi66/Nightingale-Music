package com.music.nightingale.data.domestic

import com.music.nightingale.data.model.Song
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.neri.NeteaseCookieStore
import com.music.nightingale.data.sources.KugouConceptSource.Companion.toSong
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
        subtitle = "自动融合网易云、酷狗概念版与汽水音乐推荐流",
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
                val perSource = (pageSize / 3).coerceAtLeast(8)
                val sodaDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchSoda(safePage, perSource) }.orEmpty()
                }
                val neteaseDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchNetease(safePage, perSource) }.orEmpty()
                }
                val kugouDeferred = async {
                    withTimeoutOrNull(8_000L) { fetchKugou(safePage, perSource) }.orEmpty()
                }
                val soda = sodaDeferred.await()
                val netease = neteaseDeferred.await()
                val kugou = kugouDeferred.await()
                interleave(listOf(soda, netease, kugou), seenKeys = seenKeys, limit = pageSize)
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
        val (tracks, reason) = when ((page - 1) % 4) {
            0 -> {
                val list = runCatching { NeteaseClient.getDailyRecommendedSongs(limit = limit) }
                    .getOrDefault(emptyList())
                list to if (loggedIn) "网易云 · 每日推荐" else "网易云 · 推荐新音乐"
            }
            1 -> {
                val fm = if (loggedIn) {
                    runCatching { NeteaseClient.getPersonalFm(limit = limit) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                if (fm.isNotEmpty()) {
                    fm to "网易云 · 私人漫游 FM"
                } else {
                    val hot = runCatching { NeteaseClient.getPlaylistTracks(3778678L, limit = limit) }
                        .getOrDefault(emptyList())
                    hot to "网易云 · 热歌推荐"
                }
            }
            2 -> {
                val soaring = runCatching { NeteaseClient.getPlaylistTracks(19723756L, limit = limit) }
                    .getOrDefault(emptyList())
                soaring to "网易云 · 飙升发现"
            }
            else -> {
                val fresh = runCatching { NeteaseClient.getPersonalizedNewSongs(limit = limit) }
                    .getOrDefault(emptyList())
                fresh to "网易云 · 新歌雷达"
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
     * to the next page if the current page is mostly already heard.
     * Returns `(items, nextPageAfterFetch)`.
     */
    suspend fun fetchFreshBatch(
        source: ExploreFeedSource,
        startPage: Int,
        seenKeys: Set<String>,
        pageSize: Int = 18,
    ): Pair<List<ExploreFeedItem>, Int> {
        var page = startPage.coerceAtLeast(1)
        val collected = ArrayList<ExploreFeedItem>(pageSize)
        val localSeen = HashSet<String>(seenKeys)
        repeat(2) {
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
            if (collected.size >= 6) return collected.take(pageSize) to page
        }
        if (collected.isNotEmpty()) return collected.take(pageSize) to page
        // If all pages were exhausted against seenKeys, fetch a fresh shuffled batch without old filter.
        val fallback = fetchBatch(
            source = source,
            page = page,
            seenKeys = emptySet(),
            pageSize = pageSize,
        ).shuffled()
        return fallback to (page + 1)
    }
}

/**
 * Process-lifetime session state for the Explore tab so switching tabs and returning
 * resumes at the exact track/index without re-fetching or restarting from song #1,
 * and remembers already-heard tracks across refreshes.
 */
object ExploreFeedSession {
    data class State(
        val source: ExploreFeedSource? = null,
        val items: List<ExploreFeedItem> = emptyList(),
        val activeIndex: Int = 0,
        val nextPage: Int = 1,
        val seenKeys: Set<String> = emptySet(),
    )

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(State())
    val state: kotlinx.coroutines.flow.StateFlow<State> = _state

    fun update(transform: (State) -> State) {
        _state.value = transform(_state.value)
    }

    fun markHeard(song: Song) {
        val key = ExploreFeedRepository.dedupKey(song.title, song.artist)
        val cur = _state.value
        if (key !in cur.seenKeys) {
            _state.value = cur.copy(seenKeys = cur.seenKeys + key)
        }
    }

    fun setActiveIndex(index: Int) {
        val cur = _state.value
        if (cur.items.isEmpty()) return
        val clamped = index.coerceIn(0, cur.items.lastIndex)
        val song = cur.items[clamped].song
        val key = ExploreFeedRepository.dedupKey(song.title, song.artist)
        _state.value = cur.copy(
            activeIndex = clamped,
            seenKeys = cur.seenKeys + key,
        )
    }

    fun resetForTest() {
        _state.value = State()
    }
}
