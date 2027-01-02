package com.music.nightingale.data.neri

import android.content.Context
import com.music.nightingale.data.DomesticMusicDelegate
import com.music.nightingale.data.LocalMediaRepository
import com.music.nightingale.data.YtMusicRepository
import com.music.nightingale.data.booming.BoomingSmartPlaylists
import com.music.nightingale.data.domestic.SodaMusicClient
import com.music.nightingale.data.domestic.SodaMusicStore
import com.music.nightingale.data.innertube.InnertubeParser
import com.music.nightingale.data.model.ArtistPage
import com.music.nightingale.data.model.BrowseItem
import com.music.nightingale.data.model.BrowseType
import com.music.nightingale.data.model.HomeFeed
import com.music.nightingale.data.model.HomeShelf
import com.music.nightingale.data.model.KeyedMix
import com.music.nightingale.data.model.LibraryPage
import com.music.nightingale.data.model.MoodGenre
import com.music.nightingale.data.model.MoodGenreSection
import com.music.nightingale.data.model.SearchFilter
import com.music.nightingale.data.model.SearchResult
import com.music.nightingale.data.model.ShelfItem
import com.music.nightingale.data.model.ShelfLayout
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.model.WatchTarget
import com.music.nightingale.data.model.durationMillis
import com.music.nightingale.data.sources.BiliSource.Companion.toSong
import com.music.nightingale.data.sources.NeteaseSource.Companion.toSong
import com.music.nightingale.data.sources.SourceKind
import com.music.nightingale.data.sources.SourceRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Full mainland China music backend powering Nightingale Music:
 * - Home feed, Quick Picks, Heartbeat Mode (心动推荐), Daily Recommendations
 * - Domestic Radio Stations (私人漫游 / 心动电台 / 分类电台 / 单曲相似电台)
 * - Explore Moods & Genres (华语、流行、民谣、摇滚、ACG、古风、电子、助眠、学习等)
 * - Unified Search & Autocomplete Suggestions (网易云歌曲/歌单/歌手 + B站音频 + 本地曲库)
 * - Artist & Playlist Detail browsing
 */
class DomesticMusicBackend(
    private val appContext: Context,
) : DomesticMusicDelegate {

    private fun neteaseConfigId(): String =
        SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.NETEASE && it.enabled }?.id
            ?: SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.NETEASE }?.id
            ?: "netease"

    private fun biliConfigId(): String =
        SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.BILIBILI && it.enabled }?.id
            ?: SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.BILIBILI }?.id
            ?: "bilibili"

    private fun kugouConfigId(): String =
        SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.KUGOU_CONCEPT && it.enabled }?.id
            ?: SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.KUGOU_CONCEPT }?.id
            ?: "kugou_concept"

    private fun sodaConfigId(): String =
        SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.QISHUI && it.enabled }?.id
            ?: SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.QISHUI }?.id
            ?: "qishui"

    private fun kuwoConfigId(): String =
        SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.KUWO && it.enabled }?.id
            ?: SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.KUWO }?.id
            ?: "kuwo"

    override suspend fun home(): HomeFeed {
        val shelves = MultiSourceFeedRepository.buildHomeShelves(appContext)
        return HomeFeed(shelves = shelves, continuation = null)
    }

    override suspend fun homeRecentlyPlayed(): HomeShelf? {
        val recent = BoomingSmartPlaylists.recentlyPlayed(18)
        if (recent.isEmpty()) return null
        return HomeShelf(
            title = "最近播放",
            subtitle = "本地聆听记录",
            layout = ShelfLayout.LIST,
            items = recent.map(::songToShelfItem),
        )
    }

    override suspend fun homeSupplement(browseId: String): List<HomeShelf> = withContext(Dispatchers.IO) {
        val cfgId = neteaseConfigId()
        when (browseId) {
            "FEmusic_new_releases" -> {
                val tracks = withTimeoutOrNull(6_000L) {
                    NeteaseClient.getPlaylistTracks(3779629L, 20).map { it.toSong(cfgId) }
                }.orEmpty()
                if (tracks.isEmpty()) emptyList()
                else listOf(
                    HomeShelf(
                        title = "新歌首发",
                        subtitle = "网易云新歌榜 · 每日上新",
                        layout = ShelfLayout.CARDS,
                        items = tracks.map(::songToShelfItem),
                    ),
                )
            }
            "FEmusic_explore" -> {
                val playlists = withTimeoutOrNull(6_000L) {
                    NeteaseClient.getTopPlaylistsByCategory("华语", limit = 12)
                }.orEmpty()
                if (playlists.isEmpty()) emptyList()
                else listOf(
                    HomeShelf(
                        title = "精选歌单",
                        subtitle = "国内热门歌单推荐",
                        layout = ShelfLayout.CARDS,
                        items = playlists.map(::playlistToShelfItem),
                    ),
                )
            }
            else -> emptyList()
        }
    }

    override suspend fun quickPicks(excludeSongIds: Set<String>): List<Song> = withContext(Dispatchers.IO) {
        val cfgId = neteaseConfigId()
        val seed = BoomingSmartPlaylists.favorites(4).firstOrNull()
            ?: BoomingSmartPlaylists.recentlyPlayed(4).firstOrNull()
        val tracks = withTimeoutOrNull(7_000L) {
            val seedId = seed?.let { NeteaseClient.resolveSongIdFor(it.videoId, it.title, it.artist) } ?: 0L
            if (seedId > 0L) {
                NeteaseClient.getHeartbeatSongs(seedSongId = seedId, limit = 24)
            } else {
                NeteaseClient.getDailyRecommendedSongs(limit = 24)
            }
        }.orEmpty()
        tracks.map { it.toSong(cfgId).copy(radioName = "心动推荐") }
            .filterNot { it.videoId in excludeSongIds }
    }

    override suspend fun moodAndGenres(): List<MoodGenreSection> = listOf(
        MoodGenreSection(
            title = "国内热门电台",
            items = listOf(
                MoodGenre("心动模式电台", "$PREFIX_RADIO:heartbeat", null, stripeColor = 0xFFFA2D48),
                MoodGenre("私人漫游电台", "$PREFIX_RADIO:roam", null, stripeColor = 0xFFFF5E3A),
                MoodGenre("飙升热歌电台", "$PREFIX_RADIO:soaring", null, stripeColor = 0xFFFF9500),
                MoodGenre("B站音乐区热门", "$PREFIX_RADIO:bili", null, stripeColor = 0xFFFB7299),
            ),
        ),
        MoodGenreSection(
            title = "场景与心情",
            items = listOf(
                MoodGenre("深夜助眠", "$PREFIX_MOOD:安静", null, stripeColor = 0xFF3F51B5),
                MoodGenre("学习专注", "$PREFIX_MOOD:学习", null, stripeColor = 0xFF009688),
                MoodGenre("运动健身", "$PREFIX_MOOD:运动", null, stripeColor = 0xFFE53935),
                MoodGenre("驾车兜风", "$PREFIX_MOOD:驾车", null, stripeColor = 0xFFFB8C00),
                MoodGenre("治愈抒情", "$PREFIX_MOOD:治愈", null, stripeColor = 0xFF43A047),
                MoodGenre("夜晚放松", "$PREFIX_MOOD:夜晚", null, stripeColor = 0xFF5E35B1),
                MoodGenre("怀旧经典", "$PREFIX_MOOD:怀旧", null, stripeColor = 0xFF8D6E63),
                MoodGenre("浪漫约会", "$PREFIX_MOOD:浪漫", null, stripeColor = 0xFFD81B60),
            ),
        ),
        MoodGenreSection(
            title = "曲风与语种",
            items = listOf(
                MoodGenre("华语", "$PREFIX_MOOD:华语", null, stripeColor = 0xFFE91E63),
                MoodGenre("流行", "$PREFIX_MOOD:流行", null, stripeColor = 0xFFFF4081),
                MoodGenre("民谣", "$PREFIX_MOOD:民谣", null, stripeColor = 0xFF689F38),
                MoodGenre("摇滚", "$PREFIX_MOOD:摇滚", null, stripeColor = 0xFFC62828),
                MoodGenre("电子", "$PREFIX_MOOD:电子", null, stripeColor = 0xFF00ACC1),
                MoodGenre("说唱", "$PREFIX_MOOD:说唱", null, stripeColor = 0xFF7B1FA2),
                MoodGenre("古风", "$PREFIX_MOOD:古风", null, stripeColor = 0xFF00838F),
                MoodGenre("ACG / 二次元", "$PREFIX_MOOD:ACG", null, stripeColor = 0xFFEC407A),
                MoodGenre("粤语", "$PREFIX_MOOD:粤语", null, stripeColor = 0xFFF57C00),
                MoodGenre("日语", "$PREFIX_MOOD:日语", null, stripeColor = 0xFF5C6BC0),
                MoodGenre("欧美", "$PREFIX_MOOD:欧美", null, stripeColor = 0xFF1976D2),
                MoodGenre("轻音乐", "$PREFIX_MOOD:轻音乐", null, stripeColor = 0xFF26A69A),
            ),
        ),
    )

    override suspend fun moodGenreShelves(browseId: String, params: String?): List<HomeShelf> =
        withContext(Dispatchers.IO) {
            val cfgId = neteaseConfigId()
            if (browseId.startsWith("$PREFIX_RADIO:")) {
                val key = browseId.removePrefix("$PREFIX_RADIO:")
                val songs = loadDomesticRadioSongs(key)
                val title = radioTitleFor(key)
                if (songs.isEmpty()) return@withContext emptyList()
                return@withContext listOf(
                    HomeShelf(
                        title = title,
                        subtitle = "即点即播 · 国内直连电台",
                        layout = ShelfLayout.LIST,
                        items = songs.map(::songToShelfItem),
                    ),
                )
            }

            val cat = browseId.removePrefix("$PREFIX_MOOD:").ifBlank { "华语" }
            val playlists = withTimeoutOrNull(7_000L) {
                NeteaseClient.getTopPlaylistsByCategory(cat, limit = 16)
            }.orEmpty()

            val firstPlaylistSongs = playlists.firstOrNull()?.let { pl ->
                withTimeoutOrNull(6_000L) {
                    NeteaseClient.getPlaylistTracks(pl.id, 20).map { it.toSong(cfgId) }
                }.orEmpty()
            }.orEmpty()

            buildList {
                if (playlists.isNotEmpty()) {
                    add(
                        HomeShelf(
                            title = "$cat · 热门歌单",
                            subtitle = "网易云精选歌单",
                            layout = ShelfLayout.CARDS,
                            items = playlists.map(::playlistToShelfItem),
                        ),
                    )
                }
                if (firstPlaylistSongs.isNotEmpty()) {
                    add(
                        HomeShelf(
                            title = "$cat · 精选单曲",
                            subtitle = "一键开启电台连播",
                            layout = ShelfLayout.LIST,
                            items = firstPlaylistSongs.map(::songToShelfItem),
                        ),
                    )
                }
            }
        }

    override suspend fun searchPage(query: String, filter: SearchFilter): YtMusicRepository.SearchPage =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isBlank()) return@withContext YtMusicRepository.SearchPage(emptyList(), null)
            val rows: List<SearchResult> = when (filter) {
                SearchFilter.ARTISTS -> {
                    val artists = withTimeoutOrNull(6_000L) { NeteaseClient.searchArtists(q, 15) }.orEmpty()
                    artists.map { artist ->
                        SearchResult.Browse(
                            BrowseItem(
                                browseId = "$PREFIX_ARTIST:${artist.id}",
                                title = artist.name,
                                subtitle = "网易云音乐 · 歌手",
                                thumbnailUrl = artist.coverUrl,
                                type = BrowseType.ARTIST,
                            ),
                        )
                    }
                }
                SearchFilter.PLAYLISTS -> {
                    val playlists = withTimeoutOrNull(6_000L) { NeteaseClient.searchPlaylists(q, 18) }.orEmpty()
                    playlists.map { pl ->
                        SearchResult.Browse(
                            BrowseItem(
                                browseId = "$PREFIX_PLAYLIST:${pl.id}",
                                title = pl.name,
                                subtitle = if (pl.creatorName.isNotBlank()) "歌单 · ${pl.creatorName}" else "网易云歌单",
                                thumbnailUrl = pl.coverUrl,
                                type = BrowseType.PLAYLIST,
                            ),
                        )
                    }
                }
                SearchFilter.VIDEOS -> {
                    // 国内模式没有 YouTube 的 MV 可查：「转换为视频」改去 B 站
                    // 音乐区找同名的视频，回来当视频版本用。
                    // 没有配 B 站音源时不要返回：那种 id 没有对应的音源能解析，
                    // 点下去只会是一条播不出来的队列。
                    val bili = SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.BILIBILI && it.enabled }
                        ?: SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.BILIBILI }
                    if (bili == null) emptyList()
                    else
                        withTimeoutOrNull(6_000L) { BiliClient.searchMusic(q, 18) }
                            .orEmpty()
                            .map { SearchResult.Track(it.toSong(bili.id).copy(isVideo = true)) }
                }
                else -> coroutineScope {
                    val songsJob = async { MultiSourceFeedRepository.searchUnified(appContext, q) }
                    val playlistsJob = async {
                        if (filter == SearchFilter.SONGS) emptyList()
                        else withTimeoutOrNull(5_000L) { NeteaseClient.searchPlaylists(q, 6) }.orEmpty()
                    }
                    val artistsJob = async {
                        if (filter == SearchFilter.SONGS) emptyList()
                        else withTimeoutOrNull(5_000L) { NeteaseClient.searchArtists(q, 3) }.orEmpty()
                    }
                    buildList {
                        addAll(songsJob.await())
                        artistsJob.await().forEach { artist ->
                            add(
                                SearchResult.Browse(
                                    BrowseItem(
                                        browseId = "$PREFIX_ARTIST:${artist.id}",
                                        title = artist.name,
                                        subtitle = "歌手 · 网易云音乐",
                                        thumbnailUrl = artist.coverUrl,
                                        type = BrowseType.ARTIST,
                                    ),
                                ),
                            )
                        }
                        playlistsJob.await().forEach { pl ->
                            add(
                                SearchResult.Browse(
                                    BrowseItem(
                                        browseId = "$PREFIX_PLAYLIST:${pl.id}",
                                        title = pl.name,
                                        subtitle = if (pl.creatorName.isNotBlank()) "歌单 · ${pl.creatorName}" else "网易云歌单",
                                        thumbnailUrl = pl.coverUrl,
                                        type = BrowseType.PLAYLIST,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
            YtMusicRepository.SearchPage(rows = rows, continuation = null)
        }

    override suspend fun searchSuggestions(input: String): List<String> = withContext(Dispatchers.IO) {
        withTimeoutOrNull(4_000L) { NeteaseClient.searchSuggestions(input) }.orEmpty()
    }

    override suspend fun searchTypeahead(input: String): YtMusicRepository.SearchPage =
        withContext(Dispatchers.IO) {
            val q = input.trim()
            if (q.isBlank()) return@withContext YtMusicRepository.SearchPage(emptyList(), null)
            val cfgId = neteaseConfigId()
            val songs = withTimeoutOrNull(4_000L) {
                NeteaseClient.searchSongs(q, limit = 6).map { it.toSong(cfgId) }
            }.orEmpty()
            YtMusicRepository.SearchPage(
                rows = songs.map { SearchResult.Track(it) },
                continuation = null,
            )
        }

    override suspend fun radio(videoId: String): List<Song> = withContext(Dispatchers.IO) {
        val cfgId = neteaseConfigId()
        val parsed = SourceRegistry.parseTrackKey(videoId)
        val seedId: Long = when {
            parsed != null && SourceRegistry.config(parsed.first)?.kind == SourceKind.NETEASE ->
                parsed.second.toLongOrNull() ?: 0L
            videoId.all { it.isDigit() } -> videoId.toLongOrNull() ?: 0L
            else -> {
                // Local or Bilibili track: look up title from smart playlists or local library
                val known = BoomingSmartPlaylists.recentlyPlayed(40).firstOrNull { it.videoId == videoId }
                    ?: BoomingSmartPlaylists.favorites(40).firstOrNull { it.videoId == videoId }
                known?.let { NeteaseClient.resolveSongIdFor(it.videoId, it.title, it.artist) } ?: 0L
            }
        }

        val tracks = withTimeoutOrNull(8_000L) {
            if (seedId > 0L) {
                NeteaseClient.getHeartbeatSongs(seedSongId = seedId, limit = 25)
            } else {
                NeteaseClient.getDailyRecommendedSongs(limit = 25)
            }
        }.orEmpty()

        val songs = tracks.map {
            it.toSong(cfgId).copy(
                radioName = "心动电台",
                playbackSource = "网易云相似电台",
            )
        }
        if (songs.isNotEmpty()) return@withContext songs

        // Bilibili fallback
        val bCfg = biliConfigId()
        withTimeoutOrNull(5_000L) {
            BiliClient.getMusicChart(20).map { it.toSong(bCfg).copy(radioName = "B站音乐电台") }
        }.orEmpty()
    }

    override suspend fun findArtistPageId(name: String): String? = withContext(Dispatchers.IO) {
        val artist = withTimeoutOrNull(5_000L) {
            NeteaseClient.searchArtists(name.trim(), limit = 5)
        }.orEmpty().firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
            ?: withTimeoutOrNull(5_000L) { NeteaseClient.searchArtists(name.trim(), limit = 1) }?.firstOrNull()
        artist?.let { "$PREFIX_ARTIST:${it.id}" }
    }

    override suspend fun trackLinks(videoId: String): Song? = withContext(Dispatchers.IO) {
        val parsed = SourceRegistry.parseTrackKey(videoId)
        if (parsed != null && SourceRegistry.config(parsed.first)?.kind == SourceKind.NETEASE) {
            val id = parsed.second.toLongOrNull() ?: return@withContext null
            val detail = withTimeoutOrNull(4_000L) { NeteaseClient.getSongDetail(id) } ?: return@withContext null
            val baseSong = detail.toSong(parsed.first)
            val resolvedArtistId = baseSong.artistId ?: detail.artist
                .split('/', '、', ',', '&')
                .firstOrNull { it.isNotBlank() }
                ?.let { findArtistPageId(it.trim()) }
            return@withContext baseSong.copy(artistId = resolvedArtistId)
        }
        null
    }

    override suspend fun browseSongs(browseId: String): YtMusicRepository.SongPage =
        withContext(Dispatchers.IO) {
            val cfgId = neteaseConfigId()
            when {
                browseId.startsWith("$PREFIX_PLAYLIST:") -> {
                    val plId = browseId.removePrefix("$PREFIX_PLAYLIST:").toLongOrNull() ?: 3778678L
                    val songs = withTimeoutOrNull(30_000L) {
                        NeteaseClient.getPlaylistTracks(plId, limit = 2000).map { it.toSong(cfgId) }
                    }.orEmpty()
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "网易云歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = songs.firstOrNull()?.thumbnailUrl,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_RADIO:") -> {
                    val key = browseId.removePrefix("$PREFIX_RADIO:")
                    val songs = loadDomesticRadioSongs(key)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = radioTitleFor(key),
                            subtitle = "国内直连电台 · ${songs.size} 首",
                            thumbnailUrl = songs.firstOrNull()?.thumbnailUrl,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_MOOD:") -> {
                    val cat = browseId.removePrefix("$PREFIX_MOOD:")
                    val pl = withTimeoutOrNull(6_000L) {
                        NeteaseClient.getTopPlaylistsByCategory(cat, limit = 3)
                    }.orEmpty().firstOrNull()
                    val songs = pl?.let {
                        withTimeoutOrNull(7_000L) {
                            NeteaseClient.getPlaylistTracks(it.id, 50).map { t -> t.toSong(cfgId) }
                        }.orEmpty()
                    }.orEmpty()
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = pl?.name ?: "$cat 精选电台",
                            subtitle = "分类精选 · ${songs.size} 首",
                            thumbnailUrl = pl?.coverUrl ?: songs.firstOrNull()?.thumbnailUrl,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_ARTIST:") || browseId.startsWith("$PREFIX_ARTIST_NAME:") -> {
                    val page = artistPage(browseId)
                    YtMusicRepository.SongPage(
                        songs = page.songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = page.name ?: "歌手热门",
                            subtitle = "全部歌曲 · ${page.songs.size} 首",
                            thumbnailUrl = page.thumbnailUrl ?: page.songs.firstOrNull()?.thumbnailUrl,
                        ),
                        description = page.description,
                    )
                }
                browseId.startsWith("$PREFIX_KUGOU_PLAYLIST:") -> {
                    val gcid = browseId.removePrefix("$PREFIX_KUGOU_PLAYLIST:")
                    val kCfg = kugouConfigId()
                    val songs = withTimeoutOrNull(30_000L) {
                        com.music.nightingale.data.domestic.KugouConceptClient.getUserPlaylistTracks(gcid, 2000)
                            .map { with(com.music.nightingale.data.sources.KugouConceptSource.Companion) { it.toSong(kCfg) } }
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "酷狗歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_SODA_PLAYLIST:") -> {
                    val playlistId = browseId.removePrefix("$PREFIX_SODA_PLAYLIST:")
                    val sodaCfg = sodaConfigId()
                    val result = withTimeoutOrNull(30_000L) {
                        SodaMusicClient.getAllPlaylistTracks(playlistId, maxTracks = 2000)
                    }
                    val songs = result?.tracks.orEmpty()
                        .map { with(com.music.nightingale.data.sources.SodaMusicSource.Companion) { it.toSong(sodaCfg) } }
                    val error = result?.error?.takeIf { it.isNotBlank() && songs.isEmpty() }
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = result?.title?.takeIf { it.isNotBlank() } ?: "汽水歌单",
                            subtitle = error ?: "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                        description = error,
                    )
                }
                browseId.startsWith("$PREFIX_BILI_FAV:") -> {
                    val mediaId = browseId.removePrefix("$PREFIX_BILI_FAV:").toLongOrNull() ?: 0L
                    val bCfg = biliConfigId()
                    val songs = withTimeoutOrNull(30_000L) {
                        BiliClient.getFavFolderTracks(mediaId, 1000).map { it.toSong(bCfg) }
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "B站收藏夹",
                            subtitle = "共 ${songs.size} 个",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_QQ_PLAYLIST:") -> {
                    val dissid = browseId.removePrefix("$PREFIX_QQ_PLAYLIST:")
                    val songs = withTimeoutOrNull(30_000L) {
                        com.music.nightingale.data.domestic.QqMusicClient.getPlaylistTracks(dissid, limit = 200)
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "QQ 音乐歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_KUWO_PLAYLIST:") -> {
                    val pid = browseId.removePrefix("$PREFIX_KUWO_PLAYLIST:")
                    val kwCfg = kuwoConfigId()
                    val songs = withTimeoutOrNull(30_000L) {
                        com.music.nightingale.data.domestic.KuwoMusicClient.getPlaylistTracks(pid, limit = 200)
                            .map { with(com.music.nightingale.data.sources.KuwoSource.Companion) { it.toSong(kwCfg) } }
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "酷我歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_MIGU_PLAYLIST:") -> {
                    val pid = browseId.removePrefix("$PREFIX_MIGU_PLAYLIST:")
                    val songs = withTimeoutOrNull(30_000L) {
                        com.music.nightingale.data.domestic.MiguMusicClient.getPlaylistTracks(pid, limit = 200)
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "咪咕音乐歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_HUAWEI_PLAYLIST:") -> {
                    val pid = browseId.removePrefix("$PREFIX_HUAWEI_PLAYLIST:")
                    val songs = withTimeoutOrNull(30_000L) {
                        com.music.nightingale.data.domestic.HuaweiMusicClient.getPlaylistTracks(pid, limit = 200)
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "华为音乐歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_XIAOMI_PLAYLIST:") -> {
                    val pid = browseId.removePrefix("$PREFIX_XIAOMI_PLAYLIST:")
                    val songs = withTimeoutOrNull(30_000L) {
                        com.music.nightingale.data.domestic.XiaomiMusicClient.getPlaylistTracks(pid, limit = 200)
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "小米音乐歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId.startsWith("$PREFIX_APPLE_PLAYLIST:") -> {
                    val pid = browseId.removePrefix("$PREFIX_APPLE_PLAYLIST:")
                    val songs = withTimeoutOrNull(30_000L) {
                        com.music.nightingale.data.domestic.AppleMusicClient.getPlaylistTracks(pid, limit = 100)
                    }.orEmpty()
                    val firstCover = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    if (firstCover != null) rememberPlaylistCover(browseId, firstCover)
                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "Apple Music 歌单",
                            subtitle = "共 ${songs.size} 首",
                            thumbnailUrl = firstCover,
                        ),
                    )
                }
                browseId == YtMusicRepository.LIKED_MUSIC -> {
                    val combined = loadAllLikedSongs()
                    YtMusicRepository.SongPage(
                        songs = combined,
                        continuation = null,
                        header = InnertubeParser.BrowseHeader(
                            title = "我喜欢的音乐",
                            subtitle = "共 ${combined.size} 首",
                            thumbnailUrl = combined.firstOrNull()?.thumbnailUrl,
                        ),
                    )
                }
                else -> {
                    // Fallback: treat numeric id as Netease playlist, else load Heartbeat radio
                    val numericId = browseId.toLongOrNull()
                    val songs = if (numericId != null) {
                        withTimeoutOrNull(25_000L) {
                            NeteaseClient.getPlaylistTracks(numericId, 2000).map { it.toSong(cfgId) }
                        }.orEmpty()
                    } else {
                        loadDomesticRadioSongs("heartbeat")
                    }
                    YtMusicRepository.SongPage(songs = songs, continuation = null)
                }
            }
        }

    override suspend fun artistPage(browseId: String): ArtistPage = withContext(Dispatchers.IO) {
        val cfgId = neteaseConfigId()
        var artistId: Long? = when {
            browseId.startsWith("$PREFIX_ARTIST:") -> browseId.removePrefix("$PREFIX_ARTIST:").toLongOrNull()
            browseId.all(Char::isDigit) -> browseId.toLongOrNull()
            else -> null
        }
        val queryName = when {
            browseId.startsWith("$PREFIX_ARTIST_NAME:") -> browseId.removePrefix("$PREFIX_ARTIST_NAME:").trim()
            artistId == null -> browseId.trim()
            else -> ""
        }
        if (artistId == null && queryName.isNotBlank()) {
            val foundId = findArtistPageId(queryName)
            artistId = foundId?.removePrefix("$PREFIX_ARTIST:")?.toLongOrNull()
        }
        val info = if (artistId != null) {
            withTimeoutOrNull(7_000L) { NeteaseClient.getArtistDetail(artistId) }
        } else {
            null
        }
        val resolvedName = info?.name?.takeIf { it.isNotBlank() } ?: queryName.takeIf { it.isNotBlank() }
        var songs = info?.topSongs?.map { it.toSong(cfgId) }.orEmpty()

        // Fallback: if NetEase artist detail returned empty or artist is from KuGou/Soda/Bilibili,
        // search across NetEase & unified domestic sources filtered to this artist's songs.
        if (songs.isEmpty() && !resolvedName.isNullOrBlank()) {
            val neHits = withTimeoutOrNull(6_000L) {
                NeteaseClient.searchSongs(resolvedName, limit = 40)
            }.orEmpty().map { it.toSong(cfgId) }
            val filteredNe = neHits.filter { it.artist.contains(resolvedName, ignoreCase = true) }
            songs = filteredNe.ifEmpty {
                val unified = withTimeoutOrNull(7_000L) {
                    MultiSourceFeedRepository.searchUnified(appContext, resolvedName)
                }.orEmpty().filterIsInstance<SearchResult.Track>().map { it.song }
                unified.filter { it.artist.contains(resolvedName, ignoreCase = true) }
                    .ifEmpty { unified.take(30) }
            }
        }

        val resolvedCover = info?.coverUrl?.takeIf { it.isNotBlank() }
            ?: songs.firstOrNull()?.thumbnailUrl

        ArtistPage(
            songs = songs,
            moreSongsBrowseId = null,
            sections = emptyList(),
            thumbnailUrl = resolvedCover,
            name = resolvedName,
            description = info?.description?.takeIf { it.isNotBlank() },
            radio = songs.firstOrNull()?.let { first ->
                WatchTarget(playlistId = "$PREFIX_RADIO:heartbeat", videoId = first.videoId)
            },
            shuffle = songs.firstOrNull()?.let { first ->
                WatchTarget(playlistId = browseId, videoId = first.videoId)
            },
        )
    }

    /**
     * Loads rich domestic metadata for [SongInfoDialog] (album, release date, company/label,
     * source platform, duration, Bilibili views/likes/comments, and track credits).
     */
    suspend fun loadSongInfo(song: Song): com.music.nightingale.data.SongInfo = withContext(Dispatchers.IO) {
        val parsed = SourceRegistry.parseTrackKey(song.videoId)
        val kind = parsed?.let { SourceRegistry.config(it.first)?.kind }
        val sourceLabel = when {
            song.localUri != null || song.localPath != null -> "本地音乐"
            kind == SourceKind.NETEASE -> "网易云音乐"
            kind == SourceKind.KUGOU_CONCEPT -> "酷狗音乐概念版"
            kind == SourceKind.KUWO -> "酷我音乐"
            kind == SourceKind.QISHUI -> "汽水音乐"
            kind == SourceKind.BILIBILI -> "Bilibili 音乐"
            kind == SourceKind.SUBSONIC -> "Navidrome / OpenSubsonic"
            else -> "多源曲库"
        }

        val credits = mutableListOf<com.music.nightingale.data.SongCredit>()
        credits += com.music.nightingale.data.SongCredit("音源平台", listOf(sourceLabel))
        if (song.artist.isNotBlank()) {
            credits += com.music.nightingale.data.SongCredit("艺人", listOf(song.artist))
        }
        val durMs = song.durationMillis()
        if (durMs > 0L) {
            val totalSec = durMs / 1000L
            credits += com.music.nightingale.data.SongCredit(
                "时长",
                listOf("%d:%02d".format(totalSec / 60L, totalSec % 60L)),
            )
        }

        var album = song.albumName?.takeIf { it.isNotBlank() }
        var releaseDate: String? = null
        var views: String? = null
        var likes: String? = null
        var comments: String? = null

        if (kind == SourceKind.BILIBILI && parsed != null) {
            val bvid = parsed.second.substringBefore('#')
            if (bvid.isNotBlank()) {
                runCatching {
                    val req = okhttp3.Request.Builder()
                        .url("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
                        .header("Referer", "https://www.bilibili.com/")
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                        .build()
                    com.music.nightingale.data.Http.apiClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val data = org.json.JSONObject(resp.body.string()).optJSONObject("data")
                            if (data != null) {
                                val pubSec = data.optLong("pubdate", 0L)
                                if (pubSec > 0L) {
                                    releaseDate = java.time.Instant.ofEpochSecond(pubSec)
                                        .atZone(java.time.ZoneId.of("Asia/Shanghai"))
                                        .toLocalDate().toString()
                                }
                                val stat = data.optJSONObject("stat")
                                stat?.optLong("view", -1L)?.takeIf { it >= 0L }?.let { views = it.toString() }
                                stat?.optLong("like", -1L)?.takeIf { it >= 0L }?.let {
                                    likes = com.music.nightingale.data.compactCount(it.toString())
                                }
                                stat?.optLong("reply", -1L)?.takeIf { it >= 0L }?.let {
                                    comments = com.music.nightingale.data.compactCount(it.toString())
                                }
                                val tname = data.optString("tname").trim()
                                if (tname.isNotBlank()) {
                                    credits += com.music.nightingale.data.SongCredit("视频分区", listOf(tname))
                                }
                                credits += com.music.nightingale.data.SongCredit("BV 号", listOf(bvid))
                            }
                        }
                    }
                }
            }
        } else {
            val neId = if (kind == SourceKind.NETEASE) {
                parsed?.second?.toLongOrNull()
            } else {
                withTimeoutOrNull(3_000L) {
                    NeteaseClient.searchSongs("${song.title} ${song.artist}".trim(), limit = 3)
                }.orEmpty().firstOrNull {
                    it.title.equals(song.title, ignoreCase = true) ||
                        it.title.contains(song.title, ignoreCase = true)
                }?.id
            }
            if (neId != null) {
                runCatching {
                    val req = okhttp3.Request.Builder()
                        .url("https://music.163.com/api/song/detail/?ids=[$neId]")
                        .header("Referer", "https://music.163.com/")
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                        .build()
                    com.music.nightingale.data.Http.apiClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val songObj = org.json.JSONObject(resp.body.string())
                                .optJSONArray("songs")?.optJSONObject(0)
                            val albumObj = songObj?.optJSONObject("album")
                            if (albumObj != null) {
                                if (album.isNullOrBlank()) {
                                    album = albumObj.optString("name").takeIf { it.isNotBlank() }
                                }
                                val pubMs = albumObj.optLong("publishTime", 0L)
                                if (pubMs > 0L) {
                                    releaseDate = java.time.Instant.ofEpochMilli(pubMs)
                                        .atZone(java.time.ZoneId.of("Asia/Shanghai"))
                                        .toLocalDate().toString()
                                }
                                val company = albumObj.optString("company").trim()
                                if (company.isNotBlank()) {
                                    credits += com.music.nightingale.data.SongCredit("发行公司", listOf(company))
                                }
                            }
                            val trackNo = songObj?.optInt("no", 0) ?: 0
                            if (trackNo > 0) {
                                credits += com.music.nightingale.data.SongCredit("专辑曲目号", listOf("#$trackNo"))
                            }
                        }
                    }
                }
            }
        }

        if (song.videoId.isNotBlank()) {
            credits += com.music.nightingale.data.SongCredit("曲目 ID", listOf(song.videoId))
        }

        com.music.nightingale.data.SongInfo(
            album = album,
            releaseDate = releaseDate,
            views = views,
            likes = likes,
            comments = comments,
            credits = credits,
        )
    }

    override suspend fun watchQueue(target: WatchTarget): List<Song> = withContext(Dispatchers.IO) {
        val pid = target.playlistId
        if (pid.startsWith("$PREFIX_ARTIST:") ||
            pid.startsWith("$PREFIX_ARTIST_NAME:") ||
            pid.startsWith("$PREFIX_PLAYLIST:") ||
            pid.startsWith("$PREFIX_KUGOU_PLAYLIST:") ||
            pid.startsWith("$PREFIX_SODA_PLAYLIST:") ||
            pid.startsWith("$PREFIX_BILI_FAV:")
        ) {
            val songs = browseSongs(pid).songs
            if (songs.isNotEmpty()) return@withContext songs.shuffled()
        }
        if (!target.videoId.isNullOrBlank()) {
            val fromSeed = radio(target.videoId!!)
            if (fromSeed.isNotEmpty()) return@withContext fromSeed
        }
        browseSongs(pid).songs
    }

    override suspend fun mixedForYou(): List<ShelfItem> = withContext(Dispatchers.IO) {
        val playlists = withTimeoutOrNull(5_000L) {
            NeteaseClient.getTopPlaylistsByCategory("全部", limit = 6)
        }.orEmpty()
        val covers = playlists.mapNotNull { it.coverUrl }

        val stations = listOf(
            Triple("心动模式电台", "网易云心动推荐 · 智能相似连播", "$PREFIX_RADIO:heartbeat"),
            Triple("私人漫游电台", "每日新鲜好歌 · 无限漫游", "$PREFIX_RADIO:roam"),
            Triple("华语流行电台", "热播华语金曲与新作", "$PREFIX_RADIO:华语"),
            Triple("深夜助眠电台", "安静舒缓 · 夜晚伴眠", "$PREFIX_RADIO:安静"),
            Triple("学习专注电台", "轻音乐与纯音乐氛围", "$PREFIX_RADIO:轻音乐"),
            Triple("ACG 二次元电台", "动漫原声与 B站热门", "$PREFIX_RADIO:ACG"),
            Triple("飙升新歌电台", "全网热度飙升榜单", "$PREFIX_RADIO:soaring"),
            Triple("B站音乐区电台", "Bilibili 热门音乐翻唱与原创", "$PREFIX_RADIO:bili"),
        )

        stations.mapIndexed { idx, (title, subtitle, browseId) ->
            ShelfItem(
                title = title,
                subtitle = subtitle,
                thumbnailUrl = covers.getOrNull(idx % covers.size.coerceAtLeast(1)),
                videoId = null,
                browseId = browseId,
            )
        }
    }

    override suspend fun mixedForYouKeyed(): List<KeyedMix> {
        val englishNames = listOf(
            "My Supermix",
            "Discover Mix",
            "Replay Mix",
            "Chill Mix",
            "Focus Mix",
            "Energy Mix",
            "New Release Mix",
            "Workout Mix",
        )
        return mixedForYou().mapIndexed { idx, item ->
            KeyedMix(item = item, englishTitle = englishNames.getOrElse(idx) { item.title })
        }
    }

    private suspend fun loadAllLikedSongs(): List<Song> = coroutineScope {
        val nCfg = neteaseConfigId()
        val kCfg = kugouConfigId()
        val sCfg = sodaConfigId()
        val neteaseLikesDef = async {
            if (!NeteaseCookieStore.isLoggedIn) return@async emptyList()
            withTimeoutOrNull(20_000L) {
                val uid = NeteaseClient.getAccountUid() ?: return@withTimeoutOrNull emptyList()
                val likePl = NeteaseClient.getUserPlaylists(uid, limit = 5).firstOrNull()
                    ?: return@withTimeoutOrNull emptyList()
                NeteaseClient.getPlaylistTracks(likePl.id, limit = 500).map { it.toSong(nCfg) }
            }.orEmpty()
        }
        val kugouLikesDef = async {
            if (!com.music.nightingale.data.domestic.KugouConceptStore.isLoggedIn) return@async emptyList()
            withTimeoutOrNull(20_000L) {
                val likePl = com.music.nightingale.data.domestic.KugouConceptClient.getUserPlaylists()
                    .firstOrNull { it.isLikeList } ?: return@withTimeoutOrNull emptyList()
                com.music.nightingale.data.domestic.KugouConceptClient.getUserPlaylistTracks(
                    likePl.id.takeIf { it.isNotBlank() } ?: likePl.globalCollectionId,
                    500,
                )
                    .map { with(com.music.nightingale.data.sources.KugouConceptSource.Companion) { it.toSong(kCfg) } }
            }.orEmpty()
        }
        val sodaLikesDef = async {
            if (!SodaMusicStore.isLoggedIn) return@async emptyList()
            withTimeoutOrNull(20_000L) {
                val likePl = SodaMusicClient.getUserPlaylists().playlists.firstOrNull()
                    ?: return@withTimeoutOrNull emptyList()
                SodaMusicClient.getAllPlaylistTracks(likePl.id, maxTracks = 500).tracks
                    .map { with(com.music.nightingale.data.sources.SodaMusicSource.Companion) { it.toSong(sCfg) } }
            }.orEmpty()
        }
        val localFavs = BoomingSmartPlaylists.favorites(100)
        val merged = LinkedHashMap<String, Song>()
        (neteaseLikesDef.await() + kugouLikesDef.await() + sodaLikesDef.await() + localFavs).forEach { s ->
            merged.putIfAbsent(s.videoId, s)
        }
        merged.values.toList()
    }

    override suspend fun library(): LibraryPage = withContext(Dispatchers.IO) {
        val nCfg = neteaseConfigId()
        val recent = BoomingSmartPlaylists.recentlyPlayed(50)
        val local = if (LocalMediaRepository.hasStoragePermission(appContext)) {
            runCatching { LocalMediaRepository.getLocalMusic(appContext) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val extraBundles = coroutineScope {
            val qqDef = async {
                if (!com.music.nightingale.data.domestic.QqMusicStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    com.music.nightingale.data.domestic.QqMusicClient.getUserPlaylists()
                }.orEmpty()
            }
            val kwDef = async {
                if (!com.music.nightingale.data.domestic.KuwoMusicStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    com.music.nightingale.data.domestic.KuwoMusicClient.getUserPlaylists()
                }.orEmpty()
            }
            val mgDef = async {
                if (!com.music.nightingale.data.domestic.MiguMusicStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    com.music.nightingale.data.domestic.MiguMusicClient.getUserPlaylists()
                }.orEmpty()
            }
            val hwDef = async {
                if (!com.music.nightingale.data.domestic.HuaweiMusicStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    com.music.nightingale.data.domestic.HuaweiMusicClient.getUserPlaylists()
                }.orEmpty()
            }
            val xmDef = async {
                if (!com.music.nightingale.data.domestic.XiaomiMusicStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    com.music.nightingale.data.domestic.XiaomiMusicClient.getUserPlaylists()
                }.orEmpty()
            }
            val apDef = async {
                if (!com.music.nightingale.data.domestic.AppleMusicStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    com.music.nightingale.data.domestic.AppleMusicClient.getUserPlaylists()
                }.orEmpty()
            }
            Pair(
                Triple(qqDef.await(), kwDef.await(), mgDef.await()),
                Triple(hwDef.await(), xmDef.await(), apDef.await()),
            )
        }
        val (qqPlaylists, kuwoPlaylists, miguPlaylists) = extraBundles.first
        val (huaweiPlaylists, xiaomiPlaylists, applePlaylists) = extraBundles.second

        val playlistBundles = coroutineScope {
            val nDef = async {
                if (!NeteaseCookieStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    val uid = NeteaseClient.getAccountUid() ?: return@withTimeoutOrNull emptyList()
                    NeteaseClient.getUserPlaylists(uid, limit = 100)
                }.orEmpty()
            }
            val kDef = async {
                if (!com.music.nightingale.data.domestic.KugouConceptStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    com.music.nightingale.data.domestic.KugouConceptClient.getUserPlaylists()
                }.orEmpty()
            }
            val sDef = async {
                if (!SodaMusicStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    SodaMusicClient.getUserPlaylists().playlists
                }.orEmpty()
            }
            val bDef = async {
                if (!BiliCookieStore.isLoggedIn) return@async emptyList()
                withTimeoutOrNull(10_000L) {
                    BiliClient.getUserFavFolders()
                }.orEmpty()
            }
            Pair(
                Triple(nDef.await(), kDef.await(), sDef.await()),
                bDef.await(),
            )
        }
        val (neteasePlaylists, kugouPlaylists, sodaPlaylists) = playlistBundles.first
        val biliFolders = playlistBundles.second

        // Load liked songs from logged-in Netease "我喜欢的音乐" + local favorites
        val neteaseLikedSongs = neteasePlaylists.firstOrNull()?.let { likePl ->
            withTimeoutOrNull(12_000L) {
                NeteaseClient.getPlaylistTracks(likePl.id, limit = 200).map { it.toSong(nCfg) }
            }.orEmpty()
        }.orEmpty()
        val localFavs = BoomingSmartPlaylists.favorites(100)
        val allLiked = LinkedHashMap<String, Song>().apply {
            (neteaseLikedSongs + localFavs).forEach { putIfAbsent(it.videoId, it) }
        }.values.toList()

        val allPlaylistCards = buildList {
            // Always show a combined "我喜欢的音乐" entry when any likes exist and Netease didn't already put one first
            if (neteasePlaylists.isEmpty() && allLiked.isNotEmpty()) {
                add(
                    ShelfItem(
                        title = "我喜欢的音乐",
                        subtitle = "共 ${allLiked.size} 首",
                        thumbnailUrl = allLiked.firstOrNull()?.thumbnailUrl,
                        videoId = null,
                        browseId = YtMusicRepository.LIKED_MUSIC,
                    ),
                )
            }
            neteasePlaylists.forEach { pl ->
                val bid = "$PREFIX_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "网易云 · ${pl.trackCount} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            // Backfill missing covers for up to 6 Kugou/Soda playlists in parallel using their first track.
            val backfilledCovers = coroutineScope {
                val jobs = mutableListOf<kotlinx.coroutines.Deferred<Pair<String, String?>>>()
                kugouPlaylists.filter { pl ->
                    val id = pl.id.takeIf { it.isNotBlank() } ?: pl.globalCollectionId
                    val bid = "$PREFIX_KUGOU_PLAYLIST:$id"
                    pl.coverUrl.isNullOrBlank() && cachedPlaylistCover(bid).isNullOrBlank()
                }.take(4).forEach { pl ->
                    val id = pl.id.takeIf { it.isNotBlank() } ?: pl.globalCollectionId
                    val bid = "$PREFIX_KUGOU_PLAYLIST:$id"
                    jobs += async {
                        val cover = withTimeoutOrNull(3_500L) {
                            com.music.nightingale.data.domestic.KugouConceptClient.getUserPlaylistTracks(id, 3)
                                .firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
                        }
                        if (!cover.isNullOrBlank()) rememberPlaylistCover(bid, cover)
                        bid to cover
                    }
                }
                sodaPlaylists.filter { pl ->
                    val bid = "$PREFIX_SODA_PLAYLIST:${pl.id}"
                    pl.coverUrl.isNullOrBlank() && cachedPlaylistCover(bid).isNullOrBlank()
                }.take(4).forEach { pl ->
                    val bid = "$PREFIX_SODA_PLAYLIST:${pl.id}"
                    jobs += async {
                        val cover = withTimeoutOrNull(3_500L) {
                            SodaMusicClient.getAllPlaylistTracks(pl.id, maxTracks = 3).tracks
                                .firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
                        }
                        if (!cover.isNullOrBlank()) rememberPlaylistCover(bid, cover)
                        bid to cover
                    }
                }
                jobs.map { it.await() }.toMap()
            }
            kugouPlaylists.forEach { pl ->
                val id = pl.id.takeIf { it.isNotBlank() } ?: pl.globalCollectionId
                val bid = "$PREFIX_KUGOU_PLAYLIST:$id"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() }
                    ?: cachedPlaylistCover(bid)
                    ?: backfilledCovers[bid]
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "酷狗概念版 · ${pl.count} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            sodaPlaylists.forEach { pl ->
                val bid = "$PREFIX_SODA_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() }
                    ?: cachedPlaylistCover(bid)
                    ?: backfilledCovers[bid]
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "汽水音乐 · ${pl.trackCount} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            biliFolders.forEach { folder ->
                val bid = "$PREFIX_BILI_FAV:${folder.id}"
                val cover = folder.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = folder.title,
                        subtitle = "B站收藏夹 · ${folder.mediaCount} 个",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            qqPlaylists.forEach { pl ->
                val bid = "$PREFIX_QQ_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "QQ 音乐 · ${pl.trackCount} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            kuwoPlaylists.forEach { pl ->
                val bid = "$PREFIX_KUWO_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "酷我音乐 · ${pl.trackCount} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            miguPlaylists.forEach { pl ->
                val bid = "$PREFIX_MIGU_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "咪咕音乐 · ${pl.trackCount} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            huaweiPlaylists.forEach { pl ->
                val bid = "$PREFIX_HUAWEI_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "华为音乐 · ${pl.trackCount} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            xiaomiPlaylists.forEach { pl ->
                val bid = "$PREFIX_XIAOMI_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = "小米音乐 · ${pl.trackCount} 首",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
            applePlaylists.forEach { pl ->
                val bid = "$PREFIX_APPLE_PLAYLIST:${pl.id}"
                val cover = pl.coverUrl?.takeIf { it.isNotBlank() } ?: cachedPlaylistCover(bid)
                add(
                    ShelfItem(
                        title = pl.name,
                        subtitle = if (pl.trackCount > 0) "Apple Music · ${pl.trackCount} 首" else "Apple Music 歌单",
                        thumbnailUrl = cover,
                        videoId = null,
                        browseId = bid,
                    ),
                )
            }
        }

        val shelves = buildList {
            if (allPlaylistCards.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = YtMusicRepository.PLAYLISTS_SHELF,
                        items = allPlaylistCards,
                        subtitle = "已登录平台自建歌单与我喜欢",
                        layout = ShelfLayout.CARDS,
                    ),
                )
            }
            if (allLiked.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "我喜欢的音乐",
                        items = allLiked.take(20).map(::songToShelfItem),
                        subtitle = "同步自已登录平台与本地红心",
                        layout = ShelfLayout.LIST,
                    ),
                )
            }
            if (recent.isNotEmpty()) {
                add(HomeShelf("最近播放", recent.map(::songToShelfItem), "智能聆听记录", layout = ShelfLayout.LIST))
            }
        }
        LibraryPage(
            likedSongs = allLiked,
            librarySongs = local.take(100),
            shelves = shelves,
            likedContinuation = null,
        )
    }

    override suspend fun recentHistory(): List<Song> = BoomingSmartPlaylists.recentlyPlayed(50)

    private suspend fun loadDomesticRadioSongs(key: String): List<Song> {
        val cfgId = neteaseConfigId()
        return when (key) {
            "heartbeat" -> {
                val seed = BoomingSmartPlaylists.favorites(5).firstOrNull()
                    ?: BoomingSmartPlaylists.recentlyPlayed(5).firstOrNull()
                val seedId = seed?.let { NeteaseClient.resolveSongIdFor(it.videoId, it.title, it.artist) } ?: 0L
                val tracks = withTimeoutOrNull(8_000L) {
                    if (seedId > 0L) NeteaseClient.getHeartbeatSongs(seedId, limit = 30)
                    else NeteaseClient.getDailyRecommendedSongs(limit = 30)
                }.orEmpty()
                tracks.map { it.toSong(cfgId).copy(radioName = "心动模式电台") }
            }
            "roam" -> {
                val tracks = withTimeoutOrNull(7_000L) {
                    NeteaseClient.getPersonalizedNewSongs(limit = 30)
                }.orEmpty()
                tracks.map { it.toSong(cfgId).copy(radioName = "私人漫游电台") }
            }
            "soaring" -> {
                // Netease Soaring Chart (飙升榜 19723756)
                val tracks = withTimeoutOrNull(7_000L) {
                    NeteaseClient.getPlaylistTracks(19723756L, 35)
                }.orEmpty()
                tracks.map { it.toSong(cfgId).copy(radioName = "飙升热歌电台") }
            }
            "bili" -> {
                val bCfg = biliConfigId()
                withTimeoutOrNull(7_000L) {
                    BiliClient.getMusicChart(25).map { it.toSong(bCfg).copy(radioName = "B站音乐区电台") }
                }.orEmpty()
            }
            else -> {
                // Category-based radio (华语 / 安静 / 轻音乐 / ACG / etc.)
                val pl = withTimeoutOrNull(6_000L) {
                    NeteaseClient.getTopPlaylistsByCategory(key, limit = 3)
                }.orEmpty().firstOrNull()
                val tracks = pl?.let {
                    withTimeoutOrNull(7_000L) { NeteaseClient.getPlaylistTracks(it.id, 35) }.orEmpty()
                }.orEmpty()
                tracks.map { it.toSong(cfgId).copy(radioName = "${key}电台") }
            }
        }
    }

    private fun radioTitleFor(key: String): String = when (key) {
        "heartbeat" -> "心动模式电台"
        "roam" -> "私人漫游电台"
        "soaring" -> "飙升热歌电台"
        "bili" -> "B站音乐区电台"
        else -> "${key}电台"
    }

    private fun songToShelfItem(song: Song): ShelfItem = ShelfItem(
        title = song.title,
        subtitle = song.artist,
        thumbnailUrl = song.thumbnailUrl,
        videoId = song.videoId,
        browseId = null,
        isVideo = false,
    )

    private fun playlistToShelfItem(pl: NeteaseClient.NeteasePlaylistSummary): ShelfItem = ShelfItem(
        title = pl.name,
        subtitle = if (pl.creatorName.isNotBlank()) pl.creatorName else "${pl.trackCount} 首歌曲",
        thumbnailUrl = pl.coverUrl,
        videoId = null,
        browseId = "$PREFIX_PLAYLIST:${pl.id}",
        isVideo = false,
    )

    private val coverPrefs by lazy {
        appContext.getSharedPreferences("domestic_playlist_covers", Context.MODE_PRIVATE)
    }

    private fun cachedPlaylistCover(browseId: String): String? =
        playlistCoverCache[browseId]
            ?: coverPrefs.getString(browseId, null)?.takeIf { it.isNotBlank() }?.also {
                playlistCoverCache[browseId] = it
            }

    private fun rememberPlaylistCover(browseId: String, coverUrl: String) {
        val clean = coverUrl.trim()
        if (clean.isBlank()) return
        playlistCoverCache[browseId] = clean
        coverPrefs.edit().putString(browseId, clean).apply()
    }

    companion object {
        private val playlistCoverCache = java.util.concurrent.ConcurrentHashMap<String, String>()

        const val PREFIX_PLAYLIST = "cn_pl"
        const val PREFIX_KUGOU_PLAYLIST = "kugou_pl"
        const val PREFIX_SODA_PLAYLIST = "soda_pl"
        const val PREFIX_BILI_FAV = "bili_fav"
        const val PREFIX_QQ_PLAYLIST = "qq_pl"
        const val PREFIX_KUWO_PLAYLIST = "kuwo_pl"
        const val PREFIX_MIGU_PLAYLIST = "migu_pl"
        const val PREFIX_HUAWEI_PLAYLIST = "huawei_pl"
        const val PREFIX_XIAOMI_PLAYLIST = "xiaomi_pl"
        const val PREFIX_APPLE_PLAYLIST = "apple_pl"
        const val PREFIX_RADIO = "cn_radio"
        const val PREFIX_MOOD = "cn_mood"
        const val PREFIX_ARTIST = "cn_artist"
        const val PREFIX_ARTIST_NAME = "cn_artist_name"

        /**
         * Uploads a favorite (heart/like) toggle to connected third-party music services.
         * Currently syncs directly to the logged-in NetEase Cloud Music account (resolving
         * by direct NetEase track ID or title+artist match for cross-platform songs).
         */
        suspend fun syncLikeToConnectedServices(song: Song, like: Boolean): Boolean {
            if (!NeteaseCookieStore.isLoggedIn) return false
            val parsed = SourceRegistry.parseTrackKey(song.videoId)
            val directId = when {
                parsed != null && SourceRegistry.config(parsed.first)?.kind == SourceKind.NETEASE ->
                    parsed.second.toLongOrNull()?.takeIf { it > 0L }
                song.videoId.all(Char::isDigit) ->
                    song.videoId.toLongOrNull()?.takeIf { it > 0L }
                else -> null
            }
            val neteaseId = directId ?: runCatching {
                val query = "${song.title} ${song.artist}".trim()
                if (query.isBlank()) null
                else NeteaseClient.searchSongs(query, limit = 1).firstOrNull()?.id
            }.getOrNull() ?: return false
            return NeteaseClient.likeSong(neteaseId, like)
        }
    }
}
