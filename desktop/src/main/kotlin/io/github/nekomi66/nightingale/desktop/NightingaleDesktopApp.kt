package io.github.nekomi66.nightingale.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.nightingale.data.model.BrowseItem
import com.music.nightingale.data.model.BrowseType
import com.music.nightingale.data.model.HomeShelf
import com.music.nightingale.data.model.LibraryPage
import com.music.nightingale.data.model.LikeStatus
import com.music.nightingale.data.model.MoodGenreSection
import com.music.nightingale.data.model.SearchFilter
import com.music.nightingale.data.model.SearchResult
import com.music.nightingale.data.model.ShelfItem
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.model.UiState
import com.music.nightingale.playback.PlaybackPosition
import com.music.nightingale.ui.LocalPullToRefreshEnabled
import com.music.nightingale.ui.player.NowPlayingScreen
import com.music.nightingale.ui.screens.ExploreScreen
import com.music.nightingale.ui.screens.HomeScreen
import com.music.nightingale.ui.screens.LibraryLink
import com.music.nightingale.ui.screens.LibraryScreen
import com.music.nightingale.ui.screens.SearchScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import javax.swing.JFileChooser

enum class DesktopTab(val title: String, val icon: ImageVector) {
    HOME("首页", Icons.Rounded.Home),
    EXPLORE("发现", Icons.Rounded.Explore),
    SEARCH("搜索", Icons.Rounded.Search),
    LIBRARY("资料库", Icons.Rounded.LibraryMusic),
    LOCAL("本地音乐", Icons.Rounded.Folder),
    ACCOUNTS("账号登录", Icons.Rounded.AccountCircle),
    ABOUT("关于", Icons.Rounded.Info),
}

private val AppleRed = Color(0xFFFA2D48)

private val NightingaleDarkScheme = darkColorScheme(
    primary = AppleRed,
    onPrimary = Color.White,
    background = Color(0xFF0E0E10),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF161619),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF222227),
    onSurfaceVariant = Color(0xFFA1A1AA),
    outlineVariant = Color(0xFF2C2C32),
)

private val NightingaleLightScheme = lightColorScheme(
    primary = AppleRed,
    onPrimary = Color.White,
    background = Color(0xFFF9F9FB),
    onBackground = Color(0xFF141416),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141416),
    surfaceVariant = Color(0xFFEEEEF2),
    onSurfaceVariant = Color(0xFF5A5A64),
    outlineVariant = Color(0xFFE0E0E6),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NightingaleDesktopApp(
    backend: DesktopMusicBackend,
    engine: DesktopAudioEngine,
    searchFocusSignal: Int,
    playerExpanded: Boolean,
    onPlayerExpandedChange: (Boolean) -> Unit,
    onNotice: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val darkTheme by DesktopStore.darkTheme.collectAsState()
    val likedIds by DesktopStore.likedIds.collectAsState()
    val likedSongs by DesktopStore.likedSongs.collectAsState()
    val userPlaylists by DesktopStore.playlists.collectAsState()
    val localFolders by DesktopStore.localFolders.collectAsState()
    val accountVersion by DesktopStore.accountVersion.collectAsState()

    val currentSong by engine.currentSong.collectAsState()
    val queue by engine.queue.collectAsState()
    val queueIndex by engine.currentIndex.collectAsState()
    val isPlaying by engine.isPlaying.collectAsState()
    val isBuffering by engine.isBuffering.collectAsState()
    val positionMs by engine.positionMs.collectAsState()
    val durationMs by engine.durationMs.collectAsState()
    val repeatMode by engine.repeatMode.collectAsState()
    val shuffleEnabled by engine.shuffleEnabled.collectAsState()
    val volume by engine.volume.collectAsState()
    val statusMsg by engine.statusMessage.collectAsState()
    val lyrics by engine.lyrics.collectAsState()
    val lyricsSource by engine.lyricsSource.collectAsState()
    val lyricsChecked by engine.lyricsChecked.collectAsState()
    val lyricsProviders by engine.lyricsProviders.collectAsState()

    // Bridge engine position to PlaybackPosition for NowPlayingScreen syllable lyrics
    val playbackPosition = remember { PlaybackPosition() }
    LaunchedEffect(positionMs, isPlaying, isBuffering) {
        playbackPosition.advancing = isPlaying && !isBuffering
        playbackPosition.report(positionMs, System.nanoTime(), isPlaying)
    }

    LaunchedEffect(statusMsg) {
        val m = statusMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(m)
        engine.clearStatusMessage()
    }

    // Navigation & feed state
    var activeTab by remember { mutableStateOf(DesktopTab.HOME) }
    var activeDetail by remember { mutableStateOf<DesktopDetailPage?>(null) }
    var detailLoading by remember { mutableStateOf(false) }

    var homeState by remember { mutableStateOf<UiState<List<HomeShelf>>>(UiState.Loading) }
    val exploreSections = remember { backend.loadExploreSections() }
    var cloudPlaylists by remember { mutableStateOf<List<ShelfItem>>(emptyList()) }
    var localSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var localScanning by remember { mutableStateOf(false) }

    var searchQuery by remember { mutableStateOf("") }
    var searchFilter by remember { mutableStateOf(SearchFilter.ALL) }
    var searchResults by remember { mutableStateOf<UiState<List<SearchResult>>?>(null) }
    var searchFocusReq by remember { mutableStateOf(false) }

    var loginDialogPlatform by remember { mutableStateOf<DesktopPlatformAccount?>(null) }
    var addToPlaylistSong by remember { mutableStateOf<Song?>(null) }
    var createPlaylistDialog by remember { mutableStateOf(false) }
    var lyricsOffsetOpen by remember { mutableStateOf(false) }

    LaunchedEffect(searchFocusSignal) {
        if (searchFocusSignal > 0) {
            activeDetail = null
            activeTab = DesktopTab.SEARCH
            searchFocusReq = true
        }
    }

    fun reloadHome() {
        scope.launch {
            homeState = UiState.Loading
            val shelves = runCatching { backend.loadHomeShelves() }.getOrDefault(emptyList())
            homeState = if (shelves.isEmpty()) UiState.Error("暂时无法加载推荐内容，请检查网络连接")
            else UiState.Success(shelves)
        }
    }

    fun reloadCloudPlaylists() {
        scope.launch {
            cloudPlaylists = runCatching { backend.loadCloudPlaylists() }.getOrDefault(emptyList())
        }
    }

    fun reloadLocalSongs() {
        scope.launch {
            localScanning = true
            localSongs = runCatching { backend.scanLocalSongs() }.getOrDefault(emptyList())
            localScanning = false
        }
    }

    fun openDetail(browseId: String, title: String, cover: String? = null) {
        scope.launch {
            detailLoading = true
            activeDetail = DesktopDetailPage(browseId, title, "加载中…", cover, emptyList())
            activeDetail = runCatching { backend.loadDetail(browseId, title, cover) }
                .getOrElse { DesktopDetailPage(browseId, title, "加载失败", cover, emptyList()) }
            detailLoading = false
        }
    }

    LaunchedEffect(Unit) {
        reloadHome()
        reloadCloudPlaylists()
        reloadLocalSongs()
    }

    LaunchedEffect(accountVersion) {
        reloadCloudPlaylists()
    }

    LaunchedEffect(localFolders) {
        reloadLocalSongs()
    }

    // Live search with debounce
    LaunchedEffect(searchQuery, searchFilter) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            searchResults = null
            return@LaunchedEffect
        }
        delay(350L)
        searchResults = UiState.Loading
        val res = runCatching { backend.search(q, searchFilter) }.getOrDefault(emptyList())
        searchResults = if (res.isEmpty()) UiState.Error("未找到相关歌曲、歌单或歌手")
        else UiState.Success(res)
    }

    val homeListState = rememberLazyListState()
    val exploreListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val libraryListState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()

    val showToast: (String) -> Unit = { msg ->
        onNotice(msg)
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    MaterialTheme(colorScheme = if (darkTheme) NightingaleDarkScheme else NightingaleLightScheme) {
        CompositionLocalProvider(LocalPullToRefreshEnabled provides false) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val winW = maxWidth
                    val winH = maxHeight

                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            // ---- Left Apple Music Style Sidebar ----
                            DesktopSidebar(
                                activeTab = activeTab,
                                activeDetailId = activeDetail?.browseId,
                                darkTheme = darkTheme,
                                likedCount = likedSongs.size,
                                userPlaylists = userPlaylists,
                                cloudPlaylists = cloudPlaylists,
                                onSelectTab = { tab ->
                                    activeDetail = null
                                    activeTab = tab
                                },
                                onOpenDetail = { id, title, cover -> openDetail(id, title, cover) },
                                onNewPlaylist = { createPlaylistDialog = true },
                                onToggleTheme = { DesktopStore.setDarkTheme(!darkTheme) },
                            )

                            // ---- Main Content Area with Apple Music Flowing Aurora Backdrop ----
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            ) {
                                com.music.nightingale.ui.components.AmbientAuroraBackdrop(
                                    artworkUrl = currentSong?.thumbnailUrl,
                                    animate = !playerExpanded,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                val detail = activeDetail
                                if (detail != null) {
                                    DesktopDetailScreen(
                                        detail = detail,
                                        loading = detailLoading,
                                        currentSong = currentSong,
                                        likedIds = likedIds,
                                        onBack = { activeDetail = null },
                                        onPlayAll = { songs, startIdx -> engine.playQueue(songs, startIdx) },
                                        onShuffleAll = { songs ->
                                            if (songs.isNotEmpty()) engine.playQueue(songs.shuffled(), 0)
                                        },
                                        onToggleLike = { song ->
                                            val liked = DesktopStore.toggleLike(song)
                                            showToast(if (liked) "已加入我喜欢的音乐" else "已取消喜欢")
                                            if (detail.browseId == DesktopStore.LIKED_BROWSE_ID) {
                                                openDetail(detail.browseId, detail.title, detail.coverUrl)
                                            }
                                        },
                                        onAddToPlaylist = { addToPlaylistSong = it },
                                        onPlayNext = { engine.playNext(it) },
                                        onRemoveFromPlaylist = if (detail.browseId.startsWith(DesktopStore.PLAYLIST_PREFIX)) {
                                            { song ->
                                                DesktopStore.removeSongFromPlaylist(
                                                    detail.browseId.removePrefix(DesktopStore.PLAYLIST_PREFIX),
                                                    song,
                                                )
                                                openDetail(detail.browseId, detail.title, detail.coverUrl)
                                            }
                                        } else {
                                            null
                                        },
                                    )
                                } else {
                                    when (activeTab) {
                                        DesktopTab.HOME -> HomeScreen(
                                            state = homeState,
                                            listState = homeListState,
                                            onItemClick = { item, _ ->
                                                if (!item.browseId.isNullOrBlank()) {
                                                    openDetail(item.browseId!!, item.title, item.thumbnailUrl)
                                                } else if (!item.videoId.isNullOrBlank()) {
                                                    val shelfSongs = (homeState as? UiState.Success)?.data
                                                        ?.firstOrNull { shelf -> shelf.items.any { it.videoId == item.videoId } }
                                                        ?.items
                                                        ?.mapNotNull { si ->
                                                            si.videoId?.let { vid ->
                                                                Song(vid, si.title, si.subtitle, si.thumbnailUrl)
                                                            }
                                                        }.orEmpty()
                                                    val idx = shelfSongs.indexOfFirst { it.videoId == item.videoId }.coerceAtLeast(0)
                                                    if (shelfSongs.isNotEmpty()) {
                                                        engine.playQueue(shelfSongs, idx)
                                                    } else {
                                                        engine.playQueue(listOf(Song(item.videoId!!, item.title, item.subtitle, item.thumbnailUrl)), 0)
                                                    }
                                                }
                                            },
                                            onRetry = { reloadHome() },
                                            refreshing = false,
                                            onRefresh = { reloadHome() },
                                            pullState = pullState,
                                            contentPadding = PaddingValues(top = 18.dp, bottom = 24.dp),
                                            title = "首页",
                                            currentSong = currentSong,
                                            isPlaying = isPlaying,
                                        )

                                        DesktopTab.EXPLORE -> ExploreScreen(
                                            state = UiState.Success(exploreSections),
                                            listState = exploreListState,
                                            onCategoryClick = { mood ->
                                                openDetail(mood.browseId, mood.title)
                                            },
                                            onRetry = {},
                                            refreshing = false,
                                            onRefresh = {},
                                            pullState = pullState,
                                            contentPadding = PaddingValues(top = 18.dp, bottom = 24.dp),
                                            showTitle = true,
                                        )

                                        DesktopTab.SEARCH -> SearchScreen(
                                            query = searchQuery,
                                            onQueryChange = { searchQuery = it },
                                            filter = searchFilter,
                                            currentSong = currentSong,
                                            isPlaying = isPlaying,
                                            onFilterChange = { searchFilter = it },
                                            results = searchResults,
                                            loadingMore = false,
                                            onLoadMore = {},
                                            listState = searchListState,
                                            scrollResetTrigger = 0,
                                            focusRequested = searchFocusReq,
                                            onFocusHandled = { searchFocusReq = false },
                                            onSongClick = { songs, idx -> engine.playQueue(songs, idx) },
                                            onSongLongPress = { song -> addToPlaylistSong = song },
                                            onSongSwipe = { song -> engine.playNext(song) },
                                            onTopResultPlay = { song -> engine.playQueue(listOf(song), 0) },
                                            onTopResultPlaylist = { song -> addToPlaylistSong = song },
                                            onBrowseClick = { item ->
                                                openDetail(item.browseId, item.title, item.thumbnailUrl)
                                            },
                                            history = emptyList(),
                                            suggestions = emptyList(),
                                            typeaheadResults = emptyList(),
                                            onSubmit = {},
                                            onSuggestionClick = { searchQuery = it },
                                            onHistoryClick = { entity -> searchQuery = entity.title },
                                            onHistoryRemove = {},
                                            onHistoryClear = {},
                                            contentPadding = PaddingValues(top = 18.dp, bottom = 24.dp),
                                            topPadding = 12.dp,
                                        )

                                        DesktopTab.LIBRARY -> {
                                            val localDeviceItems = buildList {
                                                add(
                                                    ShelfItem(
                                                        title = "我喜欢的音乐",
                                                        subtitle = "${likedSongs.size} 首歌曲",
                                                        thumbnailUrl = likedSongs.firstNotNullOfOrNull { it.thumbnailUrl },
                                                        videoId = null,
                                                        browseId = DesktopStore.LIKED_BROWSE_ID,
                                                    ),
                                                )
                                                userPlaylists.forEach { pl ->
                                                    add(
                                                        ShelfItem(
                                                            title = pl.title,
                                                            subtitle = "自建歌单 · ${pl.songs.size} 首",
                                                            thumbnailUrl = pl.songs.firstNotNullOfOrNull { it.thumbnailUrl },
                                                            videoId = null,
                                                            browseId = DesktopStore.PLAYLIST_PREFIX + pl.id,
                                                        ),
                                                    )
                                                }
                                            }
                                            val cloudShelves = if (cloudPlaylists.isNotEmpty()) {
                                                listOf(HomeShelf("已登录平台歌单", cloudPlaylists))
                                            } else {
                                                emptyList()
                                            }
                                            LibraryScreen(
                                                signedIn = cloudShelves.isNotEmpty(),
                                                state = UiState.Success(
                                                    LibraryPage(
                                                        likedSongs = likedSongs,
                                                        librarySongs = emptyList(),
                                                        shelves = cloudShelves,
                                                    ),
                                                ),
                                                listState = libraryListState,
                                                onShelfItemClick = { item ->
                                                    if (item.browseId == "desktop:local") {
                                                        activeTab = DesktopTab.LOCAL
                                                    } else {
                                                        item.browseId?.let { openDetail(it, item.title, item.thumbnailUrl) }
                                                    }
                                                },
                                                onShelfItemLongPress = {},
                                                onNewPlaylist = { createPlaylistDialog = true },
                                                onShowAll = {},
                                                replay = {},
                                                onSignIn = { activeTab = DesktopTab.ACCOUNTS },
                                                onRetry = { reloadCloudPlaylists() },
                                                refreshing = false,
                                                onRefresh = { reloadCloudPlaylists() },
                                                pullState = pullState,
                                                contentPadding = PaddingValues(top = 18.dp, bottom = 24.dp),
                                                links = listOf(
                                                    LibraryLink(
                                                        item = ShelfItem(
                                                            title = "本地音乐文件夹",
                                                            subtitle = "${localSongs.size} 首本地歌曲",
                                                            thumbnailUrl = null,
                                                            videoId = null,
                                                            browseId = "desktop:local",
                                                        ),
                                                        icon = Icons.Rounded.Folder,
                                                    ),
                                                ),
                                                deviceItems = localDeviceItems,
                                                showTitle = true,
                                            )
                                        }

                                        DesktopTab.LOCAL -> DesktopLocalMusicScreen(
                                            folders = localFolders,
                                            songs = localSongs,
                                            scanning = localScanning,
                                            currentSong = currentSong,
                                            likedIds = likedIds,
                                            onAddFolder = {
                                                val chooser = JFileChooser().apply {
                                                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                                                    dialogTitle = "选择本地音乐文件夹"
                                                }
                                                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                                    chooser.selectedFile?.absolutePath?.let(DesktopStore::addLocalFolder)
                                                }
                                            },
                                            onRemoveFolder = { DesktopStore.removeLocalFolder(it) },
                                            onRescan = { reloadLocalSongs() },
                                            onPlaySong = { idx -> engine.playQueue(localSongs, idx) },
                                            onToggleLike = { DesktopStore.toggleLike(it) },
                                        )

                                        DesktopTab.ACCOUNTS -> DesktopAccountsScreen(
                                            backend = backend,
                                            accountVersion = accountVersion,
                                            onOpenLogin = { loginDialogPlatform = it },
                                            onRefresh = { reloadCloudPlaylists(); showToast("已刷新云端歌单") },
                                        )

                                        DesktopTab.ABOUT -> DesktopAboutScreen()
                                    }
                                }
                            }
                        }

                        // ---- Persistent Bottom Glass Now-Playing Bar ----
                        DesktopBottomPlayerBar(
                            song = currentSong,
                            isPlaying = isPlaying,
                            isBuffering = isBuffering,
                            positionMs = positionMs,
                            durationMs = durationMs,
                            volume = volume,
                            liked = currentSong?.let { DesktopStore.keyOf(it) in likedIds } == true,
                            onPlayPause = { engine.togglePlayPause() },
                            onNext = { engine.next() },
                            onPrevious = { engine.previous() },
                            onSeek = { target ->
                                playbackPosition.seeks++
                                engine.seekTo(target)
                            },
                            onVolumeChange = { engine.setVolume(it) },
                            onToggleLike = {
                                currentSong?.let { song ->
                                    val nowLiked = DesktopStore.toggleLike(song)
                                    showToast(if (nowLiked) "已加入我喜欢的音乐" else "已取消喜欢")
                                }
                            },
                            onExpand = { if (currentSong != null) onPlayerExpandedChange(true) },
                        )
                    }

                    // ---- Full-Window Apple Music NowPlayingScreen Overlay ----
                    AnimatedVisibility(
                        visible = playerExpanded && currentSong != null,
                        enter = slideInVertically { it / 4 } + fadeIn(),
                        exit = slideOutVertically { it / 4 } + fadeOut(),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val playing = currentSong
                        if (playing != null) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                NowPlayingScreen(
                                    song = playing,
                                    isPlaying = isPlaying,
                                    isLoading = isBuffering,
                                    position = playbackPosition,
                                    durationMs = durationMs,
                                    audioVersionSwitching = false,
                                    qualityUpgraded = false,
                                    queue = queue,
                                    queueIndex = queueIndex,
                                    hasPrevious = queue.isNotEmpty(),
                                    hasNext = queueIndex + 1 < queue.size || repeatMode != 0,
                                    repeatMode = repeatMode,
                                    shuffleEnabled = shuffleEnabled,
                                    autoplayEnabled = false,
                                    signedIn = true,
                                    accountName = backend.neteaseUserName().ifBlank { "夜莺用户" },
                                    likeStatus = if (DesktopStore.keyOf(playing) in likedIds) {
                                        LikeStatus.LIKE
                                    } else {
                                        LikeStatus.INDIFFERENT
                                    },
                                    onToggleLike = { DesktopStore.toggleLike(playing) },
                                    onPlayPause = { engine.togglePlayPause() },
                                    onNext = { engine.next() },
                                    onPrevious = { engine.previous() },
                                    previousRestarts = { positionMs > 3_500L },
                                    currentPlaybackSong = { engine.currentSong.value },
                                    onBlockedControl = {},
                                    onSeek = { ms ->
                                        playbackPosition.seeks++
                                        engine.seekTo(ms)
                                    },
                                    onSeekFraction = { frac ->
                                        val dur = engine.durationMs.value
                                        if (dur > 0L) {
                                            playbackPosition.seeks++
                                            engine.seekTo((dur * frac).toLong())
                                        }
                                    },
                                    onToggleShuffle = { engine.toggleShuffle() },
                                    onCycleRepeat = { engine.cycleRepeatMode() },
                                    onToggleAutoplay = {},
                                    onJumpTo = { idx -> engine.skipToQueueIndex(idx) },
                                    onRemoveFromQueue = { idx -> engine.removeFromQueue(idx) },
                                    onMoveInQueue = { from, to -> engine.moveQueueItem(from, to) },
                                    onClearQueue = {
                                        val cur = engine.currentSong.value
                                        if (cur != null) engine.playQueue(listOf(cur), 0)
                                    },
                                    onOpenMenu = { addToPlaylistSong = playing },
                                    onOpenAlbum = {},
                                    onOpenArtist = { browseId, name ->
                                        onPlayerExpandedChange(false)
                                        if (!browseId.isNullOrBlank()) {
                                            openDetail(browseId, name)
                                        } else {
                                            activeDetail = null
                                            activeTab = DesktopTab.SEARCH
                                            searchQuery = name
                                        }
                                    },
                                    onOpenPlaybackSource = { onPlayerExpandedChange(false) },
                                    onListenTogether = {},
                                    lyrics = lyrics,
                                    lyricsSource = lyricsSource,
                                    lyricsProviderStates = lyricsProviders,
                                    onSelectLyricsProvider = { engine.selectLyricsProvider(it) },
                                    lyricsUnavailable = lyricsChecked && lyrics.isNullOrEmpty(),
                                    lyricsOffsetOpen = lyricsOffsetOpen,
                                    onDismissLyricsOffset = { lyricsOffsetOpen = false },
                                    windowWidth = winW,
                                    windowHeight = winH,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                // Top-left collapse button for mouse users
                                IconButton(
                                    onClick = { onPlayerExpandedChange(false) },
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(16.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.35f)),
                                ) {
                                    Icon(
                                        Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = "收起播放器",
                                        tint = Color.White,
                                    )
                                }
                            }
                        }
                    }

                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 92.dp),
                    )
                }

                // ---- Dialogs ----
                loginDialogPlatform?.let { platform ->
                    DesktopQrLoginDialog(
                        platform = platform,
                        backend = backend,
                        onDismiss = { loginDialogPlatform = null },
                        onLoggedIn = { name ->
                            loginDialogPlatform = null
                            showToast("${platform.label}登录成功：$name")
                            reloadCloudPlaylists()
                        },
                    )
                }

                addToPlaylistSong?.let { song ->
                    DesktopAddToPlaylistDialog(
                        song = song,
                        playlists = userPlaylists,
                        onDismiss = { addToPlaylistSong = null },
                        onAdd = { plId ->
                            val ok = DesktopStore.addSongToPlaylist(plId, song)
                            addToPlaylistSong = null
                            showToast(if (ok) "已添加到歌单" else "歌曲已在歌单中")
                        },
                        onCreateAndAdd = { title ->
                            DesktopStore.createPlaylist(title, listOf(song))
                            addToPlaylistSong = null
                            showToast("已创建歌单「$title」并添加歌曲")
                        },
                    )
                }

                if (createPlaylistDialog) {
                    var newTitle by remember { mutableStateOf("") }
                    AlertDialog(
                        onDismissRequest = { createPlaylistDialog = false },
                        title = { Text("新建本地歌单") },
                        text = {
                            OutlinedTextField(
                                value = newTitle,
                                onValueChange = { newTitle = it },
                                singleLine = true,
                                placeholder = { Text("输入歌单名称") },
                            )
                        },
                        confirmButton = {
                            Button(
                                enabled = newTitle.isNotBlank(),
                                onClick = {
                                    DesktopStore.createPlaylist(newTitle)
                                    createPlaylistDialog = false
                                    showToast("已创建歌单「${newTitle.trim()}」")
                                },
                            ) { Text("创建") }
                        },
                        dismissButton = {
                            TextButton(onClick = { createPlaylistDialog = false }) { Text("取消") }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopSidebar(
    activeTab: DesktopTab,
    activeDetailId: String?,
    darkTheme: Boolean,
    likedCount: Int,
    userPlaylists: List<DesktopPlaylist>,
    cloudPlaylists: List<ShelfItem>,
    onSelectTab: (DesktopTab) -> Unit,
    onOpenDetail: (String, String, String?) -> Unit,
    onNewPlaylist: () -> Unit,
    onToggleTheme: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(236.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 14.dp),
    ) {
        // Brand Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(AppleRed),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("夜莺音乐", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Nightingale Desktop", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onToggleTheme, modifier = Modifier.size(32.dp)) {
                Icon(
                    if (darkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = "切换主题",
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        DesktopTab.entries.forEach { tab ->
            val selected = activeDetailId == null && activeTab == tab
            SidebarNavRow(
                icon = tab.icon,
                label = tab.title,
                selected = selected,
                onClick = { onSelectTab(tab) },
            )
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            Text(
                "我的歌单",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onNewPlaylist, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Rounded.Add, contentDescription = "新建歌单", modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.height(4.dp))

        LazyColumn(modifier = Modifier.weight(1f)) {
            item {
                SidebarNavRow(
                    icon = Icons.Rounded.Favorite,
                    label = "我喜欢的音乐 ($likedCount)",
                    selected = activeDetailId == DesktopStore.LIKED_BROWSE_ID,
                    onClick = { onOpenDetail(DesktopStore.LIKED_BROWSE_ID, "我喜欢的音乐", null) },
                )
            }
            itemsIndexed(userPlaylists) { _, pl ->
                val bid = DesktopStore.PLAYLIST_PREFIX + pl.id
                SidebarNavRow(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    label = pl.title,
                    selected = activeDetailId == bid,
                    onClick = { onOpenDetail(bid, pl.title, pl.songs.firstNotNullOfOrNull { it.thumbnailUrl }) },
                )
            }
            itemsIndexed(cloudPlaylists.take(15)) { _, pl ->
                val bid = pl.browseId ?: return@itemsIndexed
                SidebarNavRow(
                    icon = Icons.Rounded.LibraryMusic,
                    label = pl.title,
                    selected = activeDetailId == bid,
                    onClick = { onOpenDetail(bid, pl.title, pl.thumbnailUrl) },
                )
            }
        }
    }
}

@Composable
private fun SidebarNavRow(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) AppleRed.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) AppleRed else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) AppleRed else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DesktopBottomPlayerBar(
    song: Song?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    positionMs: Long,
    durationMs: Long,
    volume: Float,
    liked: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onToggleLike: () -> Unit,
    onExpand: () -> Unit,
) {
    Surface(
        tonalElevation = 6.dp,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().height(80.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
            ) {
                // Track cover + info (click to expand full Apple Music player)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .width(260.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = song != null, onClick = onExpand)
                        .padding(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (song?.thumbnailUrl != null) {
                            AsyncImage(
                                model = song.thumbnailUrl,
                                contentDescription = song.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = song?.title ?: "夜莺音乐 · 未播放",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = song?.artist ?: "选择一首歌曲开始聆听",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (song != null) {
                        IconButton(onClick = onToggleLike, modifier = Modifier.size(34.dp)) {
                            Icon(
                                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "喜欢",
                                tint = if (liked) AppleRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }

                // Center transport + scrubber
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(onClick = onPrevious, enabled = song != null, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一首")
                        }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(if (song != null) AppleRed else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable(enabled = song != null, onClick = onPlayPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isBuffering) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = "播放/暂停",
                                    tint = Color.White,
                                )
                            }
                        }
                        IconButton(onClick = onNext, enabled = song != null, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "下一首")
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(formatTime(positionMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                        Slider(
                            value = progress,
                            onValueChange = { frac -> if (durationMs > 0L) onSeek((durationMs * frac).toLong()) },
                            enabled = song != null && durationMs > 0L,
                            modifier = Modifier.weight(1f).height(22.dp).padding(horizontal = 8.dp),
                        )
                        Text(formatTime(durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                // Right volume + expand
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.width(190.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    IconButton(
                        onClick = { onVolumeChange(if (volume > 0.01f) 0f else 0.85f) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            if (volume <= 0.01f) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "静音",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Slider(
                        value = volume,
                        onValueChange = onVolumeChange,
                        modifier = Modifier.width(105.dp),
                    )
                    TextButton(onClick = onExpand, enabled = song != null) {
                        Text("全屏")
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopDetailScreen(
    detail: DesktopDetailPage,
    loading: Boolean,
    currentSong: Song?,
    likedIds: Set<String>,
    onBack: () -> Unit,
    onPlayAll: (List<Song>, Int) -> Unit,
    onShuffleAll: (List<Song>) -> Unit,
    onToggleLike: (Song) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onRemoveFromPlaylist: ((Song) -> Unit)?,
) {
    Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (detail.coverUrl != null) {
                    AsyncImage(
                        model = detail.coverUrl,
                        contentDescription = detail.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, modifier = Modifier.size(36.dp))
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(detail.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(detail.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        enabled = detail.songs.isNotEmpty(),
                        onClick = { onPlayAll(detail.songs, 0) },
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("播放全部")
                    }
                    OutlinedButton(
                        enabled = detail.songs.isNotEmpty(),
                        onClick = { onShuffleAll(detail.songs) },
                    ) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("随机播放")
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(8.dp))

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (detail.songs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无歌曲", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                itemsIndexed(detail.songs) { idx, song ->
                    val active = currentSong?.videoId == song.videoId
                    val liked = DesktopStore.keyOf(song) in likedIds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) AppleRed.copy(alpha = 0.12f) else Color.Transparent)
                            .clickable { onPlayAll(detail.songs, idx) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(
                            "${idx + 1}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (active) AppleRed else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(34.dp),
                        )
                        Box(
                            modifier = Modifier.size(42.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (song.thumbnailUrl != null) {
                                AsyncImage(
                                    model = song.thumbnailUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                song.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) AppleRed else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                song.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        song.durationText?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                        }
                        IconButton(onClick = { onToggleLike(song) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "喜欢",
                                tint = if (liked) AppleRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(onClick = { onAddToPlaylist(song) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "加入歌单", modifier = Modifier.size(18.dp))
                        }
                        if (onRemoveFromPlaylist != null) {
                            IconButton(onClick = { onRemoveFromPlaylist(song) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Delete, contentDescription = "移出歌单", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopLocalMusicScreen(
    folders: List<String>,
    songs: List<Song>,
    scanning: Boolean,
    currentSong: Song?,
    likedIds: Set<String>,
    onAddFolder: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onRescan: () -> Unit,
    onPlaySong: (Int) -> Unit,
    onToggleLike: (Song) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("本地音乐", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    "支持 MP3 / FLAC / M4A / AAC / WAV / OGG / OPUS / APE · 共 ${songs.size} 首",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onRescan) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("重新扫描")
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onAddFolder) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("添加文件夹")
            }
        }

        if (folders.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                folders.forEach { path ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        ) {
                            Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(File(path).name.ifBlank { path }, style = MaterialTheme.typography.labelMedium)
                            IconButton(onClick = { onRemoveFolder(path) }, modifier = Modifier.size(22.dp)) {
                                Icon(Icons.Rounded.Delete, contentDescription = "移除", modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(8.dp))

        if (scanning) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else if (songs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("未扫描到本地音乐，请点击右上角「添加文件夹」", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                itemsIndexed(songs) { idx, song ->
                    val active = currentSong?.videoId == song.videoId
                    val liked = DesktopStore.keyOf(song) in likedIds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) AppleRed.copy(alpha = 0.12f) else Color.Transparent)
                            .clickable { onPlaySong(idx) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text("${idx + 1}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(36.dp))
                        Column(Modifier.weight(1f)) {
                            Text(song.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        IconButton(onClick = { onToggleLike(song) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "喜欢",
                                tint = if (liked) AppleRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopAccountsScreen(
    backend: DesktopMusicBackend,
    accountVersion: Int,
    onOpenLogin: (DesktopPlatformAccount) -> Unit,
    onRefresh: () -> Unit,
) {
    // Re-read status whenever accountVersion increments
    val neLogged = remember(accountVersion) { backend.isNeteaseLoggedIn() }
    val neName = remember(accountVersion) { backend.neteaseUserName() }
    val biliLogged = remember(accountVersion) { backend.isBiliLoggedIn() }
    val biliName = remember(accountVersion) { backend.biliUserName() }

    Column(modifier = Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("国内音乐平台账号", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "支持手机 App 扫码登录与 Cookie 导入。登录后可同步自建歌单、我喜欢的音乐与更高音质音频流。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        AccountCard(
            title = "网易云音乐",
            subtitle = if (neLogged) "已登录：$neName" else "未登录 · 支持扫码登录或粘贴 Cookie",
            loggedIn = neLogged,
            onLogin = { onOpenLogin(DesktopPlatformAccount.NETEASE) },
            onLogout = { backend.logoutNetease() },
        )

        AccountCard(
            title = "哔哩哔哩 (Bilibili 音乐)",
            subtitle = if (biliLogged) "已登录：$biliName" else "未登录 · 支持扫码同步 B站音乐收藏夹",
            loggedIn = biliLogged,
            onLogin = { onOpenLogin(DesktopPlatformAccount.BILIBILI) },
            onLogout = { backend.logoutBili() },
        )

        OutlinedButton(onClick = onRefresh) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("刷新已登录平台歌单")
        }
    }
}

@Composable
private fun AccountCard(
    title: String,
    subtitle: String,
    loggedIn: Boolean,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(18.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (loggedIn) {
                OutlinedButton(onClick = onLogout) { Text("退出登录") }
            } else {
                Button(onClick = onLogin) { Text("扫码 / 登录") }
            }
        }
    }
}

@Composable
private fun DesktopAboutScreen() {
    val credits = remember {
        listOf(
            Triple("NeriPlayer", "GPL-3.0", "网易云音乐、Bilibili 音乐、逐字歌词与多源解析架构参考"),
            Triple("BoomingMusic", "GPL-3.0", "专业音频引擎与智能歌单体验灵感"),
            Triple("MonsterMusic · Auralis", "MIT / Apache-2.0", "母带级 DSP 混音与高解析度音频管线参考"),
            Triple("KuGouMusicApi", "MIT", "酷狗音乐曲库、封面与逐字歌词接口参考"),
            Triple("FFmpeg · JavaCPP", "LGPL / GPL", "Windows / Linux 跨平台内置无损音频解码内核"),
        )
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 36.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(24.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(AppleRed),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    Spacer(Modifier.width(18.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Nightingale Music · 夜莺音乐",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "v1.22.1 Desktop · 开发者 Nekomi · GNU GPL v3.0",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppleRed,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "沿袭 Apple Music 视觉与动效美学，融合国内多源无损曲库与跨平台内置 FFmpeg 解码引擎。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            Text(
                "应用信息",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                    DesktopAboutInfoRow("开发者", "Nekomi")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DesktopAboutInfoRow("当前版本", "v1.22.1 (Windows x64 / Linux amd64)")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DesktopAboutInfoRow("开源协议", "GNU General Public License v3.0")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DesktopAboutInfoRow("音源与歌词", "网易云 · 酷狗曲库与 KRC 逐字歌词 · Bilibili · 本地无损")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DesktopAboutInfoRow("音频引擎", "内置 FFmpeg 6.1 无损解码 · 44.1 kHz 立体声 PCM")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DesktopAboutInfoRow("快捷键", "Space 播放/暂停 · Ctrl+←/→ 切歌 · Ctrl+↑/↓ 音量 · Ctrl+F 搜索 · Esc 返回")
                }
            }
        }
        item {
            Text(
                "开源致谢与二次开发说明",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                    credits.forEachIndexed { idx, (name, license, desc) ->
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.width(12.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = AppleRed.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    license,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppleRed,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopAboutInfoRow(label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(120.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DesktopAddToPlaylistDialog(
    song: Song,
    playlists: List<DesktopPlaylist>,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
    onCreateAndAdd: (String) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加到歌单：${song.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(modifier = Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                playlists.forEach { pl ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().clickable { onAdd(pl.id) },
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(pl.title, modifier = Modifier.weight(1f))
                            Text("${pl.songs.size} 首", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    placeholder = { Text("或输入新歌单名称…") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = newName.isNotBlank(),
                onClick = { onCreateAndAdd(newName) },
            ) { Text("新建并添加") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", m, s)
}
