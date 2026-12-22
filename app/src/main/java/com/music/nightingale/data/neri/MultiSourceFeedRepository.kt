package com.music.nightingale.data.neri

import android.content.Context
import com.music.nightingale.data.LocalMediaRepository
import com.music.nightingale.data.booming.BoomingSmartPlaylists
import com.music.nightingale.data.model.HomeShelf
import com.music.nightingale.data.model.SearchResult
import com.music.nightingale.data.model.ShelfItem
import com.music.nightingale.data.model.ShelfLayout
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.sources.BiliSource.Companion.toSong
import com.music.nightingale.data.sources.NeteaseSource.Companion.toSong
import com.music.nightingale.data.sources.SourceKind
import com.music.nightingale.data.sources.SourceRegistry
import com.music.nightingale.data.sources.SubsonicSource.Companion.toSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Unified domestic multi-source Home feed & Search aggregator (ZERO YouTube Music):
 * - Netease Cloud Music Heartbeat Mode (心动推荐) + Similar Songs (相似发现) + Daily Recommendations (每日推荐)
 * - Netease Hot Chart & New Songs Chart
 * - Bilibili Music Zone Ranking
 * - Navidrome / OpenSubsonic Self-Hosted Catalog
 * - BoomingMusic Smart Playlists (Recently Played, Most Played, Favorites) & Local Device Library
 */
object MultiSourceFeedRepository {

    private const val NETEASE_HOT_PLAYLIST_ID = 3778678L
    private const val NETEASE_NEW_PLAYLIST_ID = 3779629L

    suspend fun buildHomeShelves(context: Context): List<HomeShelf> = withContext(Dispatchers.IO) {
        coroutineScope {
            val shelves = mutableListOf<HomeShelf>()

            val recent = BoomingSmartPlaylists.recentlyPlayed(16)
            val topPlayed = BoomingSmartPlaylists.mostPlayed(16)
            val favs = BoomingSmartPlaylists.favorites(16)

            val neteaseConfigId = SourceRegistry.configs.value
                .firstOrNull { it.kind == SourceKind.NETEASE && it.enabled }?.id
            val biliConfigId = SourceRegistry.configs.value
                .firstOrNull { it.kind == SourceKind.BILIBILI && it.enabled }?.id
            val subsonicConfigs = SourceRegistry.configs.value
                .filter { it.kind == SourceKind.SUBSONIC && it.enabled }

            // Seed for Heartbeat Mode (心动推荐) & Similar Tracks (相似发现)
            val seedSong = favs.firstOrNull() ?: recent.firstOrNull() ?: topPlayed.firstOrNull()

            val heartbeatDeferred = async {
                if (neteaseConfigId == null) return@async emptyList()
                withTimeoutOrNull(7_000L) {
                    val seedId = seedSong?.let {
                        NeteaseClient.resolveSongIdFor(it.videoId, it.title, it.artist)
                    } ?: 0L
                    val tracks = if (seedId > 0L) {
                        NeteaseClient.getHeartbeatSongs(seedSongId = seedId, limit = 20)
                    } else {
                        NeteaseClient.getDailyRecommendedSongs(limit = 20)
                    }
                    tracks.map {
                        it.toSong(neteaseConfigId).copy(
                            radioName = "心动推荐",
                            playbackSource = "网易云心动推荐",
                        )
                    }
                }.orEmpty()
            }

            val dailyDeferred = async {
                if (neteaseConfigId == null) return@async emptyList()
                withTimeoutOrNull(6_000L) {
                    NeteaseClient.getDailyRecommendedSongs(limit = 20)
                        .map { it.toSong(neteaseConfigId).copy(playbackSource = "每日推荐") }
                }.orEmpty()
            }

            val neteaseHotDeferred = async {
                if (neteaseConfigId == null) return@async emptyList()
                withTimeoutOrNull(6_000L) {
                    NeteaseClient.getPlaylistTracks(NETEASE_HOT_PLAYLIST_ID, 20)
                        .map { it.toSong(neteaseConfigId) }
                }.orEmpty()
            }

            val neteaseNewDeferred = async {
                if (neteaseConfigId == null) return@async emptyList()
                withTimeoutOrNull(6_000L) {
                    NeteaseClient.getPlaylistTracks(NETEASE_NEW_PLAYLIST_ID, 20)
                        .map { it.toSong(neteaseConfigId) }
                }.orEmpty()
            }

            val biliChartDeferred = async {
                if (biliConfigId == null) return@async emptyList()
                withTimeoutOrNull(6_000L) {
                    BiliClient.getMusicChart(16).map { it.toSong(biliConfigId) }
                }.orEmpty()
            }

            val subsonicDeferred = async {
                val cfg = subsonicConfigs.firstOrNull() ?: return@async emptyList()
                val creds = SubsonicProfileStore.get(cfg.id) ?: return@async emptyList()
                withTimeoutOrNull(5_000L) {
                    SubsonicClient.getRandomSongs(creds, 16).map { it.toSong(cfg.id, creds) }
                }.orEmpty()
            }

            val localDeferred = async {
                if (!LocalMediaRepository.hasStoragePermission(context)) return@async emptyList()
                runCatching { LocalMediaRepository.getLocalMusic(context).take(20) }.getOrDefault(emptyList())
            }

            // 1. 心动推荐（网易云心动模式 + 相似歌曲）置顶展示
            val heartbeatSongs = heartbeatDeferred.await()
            if (heartbeatSongs.isNotEmpty()) {
                val sub = seedSong?.let { "根据「${it.title}」为你定制 · 网易云心动模式" }
                    ?: "网易云心动推荐 · 智能发现"
                shelves += songsToShelf("心动推荐", sub, heartbeatSongs, ShelfLayout.LIST)
            }

            // 2. 每日推荐 / 私人雷达
            val dailySongs = dailyDeferred.await()
            if (dailySongs.isNotEmpty()) {
                val label = if (NeteaseCookieStore.isLoggedIn) "根据你的网易云口味每日更新" else "网易云个性新歌雷达"
                shelves += songsToShelf("每日推荐", label, dailySongs, ShelfLayout.CARDS)
            }

            // 3. BoomingMusic 智能歌单
            if (recent.isNotEmpty()) {
                shelves += songsToShelf("最近播放", "智能聆听记录", recent, ShelfLayout.LIST)
            }
            if (topPlayed.isNotEmpty()) {
                shelves += songsToShelf("最多播放", "常听热曲", topPlayed, ShelfLayout.CARDS)
            }
            if (favs.isNotEmpty()) {
                shelves += songsToShelf("我的收藏", "红心曲库", favs, ShelfLayout.CARDS)
            }

            // 4. 网易云热歌榜 / 新歌榜 / Bilibili 音乐榜 / Navidrome / 本地音乐
            val neteaseHot = neteaseHotDeferred.await()
            if (neteaseHot.isNotEmpty()) {
                shelves += songsToShelf("网易云热歌榜", "全网热门单曲", neteaseHot, ShelfLayout.LIST)
            }
            val neteaseNew = neteaseNewDeferred.await()
            if (neteaseNew.isNotEmpty()) {
                shelves += songsToShelf("网易云新歌榜", "每日新鲜好歌", neteaseNew, ShelfLayout.CARDS)
            }
            val sodaConfigId = SourceRegistry.configs.value
                .firstOrNull { it.kind == SourceKind.QISHUI && it.enabled }?.id
            val sodaDeferred = async {
                if (sodaConfigId == null) {
                    return@async emptyList()
                }
                withTimeoutOrNull(5_000L) {
                    com.music.nightingale.data.domestic.SodaMusicClient.getRecommendationFeed("default", 16)
                        .map { with(com.music.nightingale.data.sources.SodaMusicSource.Companion) { it.toSong(sodaConfigId) } }
                }.orEmpty()
            }

            val biliChart = biliChartDeferred.await()
            if (biliChart.isNotEmpty()) {
                shelves += songsToShelf("Bilibili 音乐榜", "B站音乐区热门", biliChart, ShelfLayout.CARDS)
            }
            val sodaSongs = sodaDeferred.await()
            if (sodaSongs.isNotEmpty()) {
                shelves += songsToShelf("汽水音乐推荐", "汽水发现 · 猜你喜欢", sodaSongs, ShelfLayout.CARDS)
            }
            val subsonicSongs = subsonicDeferred.await()
            if (subsonicSongs.isNotEmpty()) {
                shelves += songsToShelf("Navidrome 自建曲库", "OpenSubsonic 随机漫游", subsonicSongs, ShelfLayout.CARDS)
            }
            val localSongs = localDeferred.await()
            if (localSongs.isNotEmpty()) {
                shelves += songsToShelf("本地音乐", "设备曲库", localSongs, ShelfLayout.LIST)
            }

            shelves
        }
    }

    suspend fun searchUnified(context: Context, query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        coroutineScope {
            val activeSources = SourceRegistry.active().filterNot { it.kind == SourceKind.YOUTUBE }
            val remoteJobs = activeSources.map { source ->
                async {
                    withTimeoutOrNull(7_000L) {
                        runCatching { source.search(trimmed, limit = 15, waitForAll = false) }
                            .getOrDefault(emptyList())
                    }.orEmpty()
                }
            }
            val localJob = async {
                if (!LocalMediaRepository.hasStoragePermission(context)) return@async emptyList()
                runCatching {
                    LocalMediaRepository.getLocalMusic(context).filter { s ->
                        s.title.contains(trimmed, ignoreCase = true) ||
                            s.artist.contains(trimmed, ignoreCase = true) ||
                            (s.albumName?.contains(trimmed, ignoreCase = true) == true)
                    }.take(15)
                }.getOrDefault(emptyList())
            }

            val allSongs = buildList {
                addAll(localJob.await())
                remoteJobs.forEach { addAll(it.await()) }
            }.distinctBy { it.videoId }

            if (allSongs.isEmpty()) return@coroutineScope emptyList()
            buildList {
                add(SearchResult.TopTrack(allSongs.first()))
                allSongs.drop(1).forEach { add(SearchResult.Track(it)) }
            }
        }
    }

    private fun songsToShelf(
        title: String,
        subtitle: String,
        songs: List<Song>,
        layout: ShelfLayout,
    ): HomeShelf = HomeShelf(
        title = title,
        subtitle = subtitle,
        layout = layout,
        items = songs.map { song ->
            ShelfItem(
                title = song.title,
                subtitle = song.artist,
                thumbnailUrl = song.thumbnailUrl,
                videoId = song.videoId,
                browseId = null,
                isVideo = false,
            )
        },
    )
}
