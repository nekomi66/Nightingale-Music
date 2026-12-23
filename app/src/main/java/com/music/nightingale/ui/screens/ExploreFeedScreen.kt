package com.music.nightingale.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.nightingale.data.domestic.ExploreFeedItem
import com.music.nightingale.data.domestic.ExploreFeedRepository
import com.music.nightingale.data.domestic.ExploreFeedSource
import com.music.nightingale.data.lyrics.LyricLine
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.settings.AppSettings
import kotlinx.coroutines.launch

/**
 * Vertical swipeable Explore recommendation music feed styled after Nightingale's
 * Apple Music-inspired Now Playing & Synced Lyrics screen.
 *
 * Lives directly on the bottom navigation bar (to the left of Home) and integrates
 * NetEase Cloud Music, Kugou Concept Edition, and Soda Music recommendation streams.
 */
@Composable
fun ExploreFeedScreen(
    currentSong: Song?,
    isPlaying: Boolean,
    isLoadingPlayback: Boolean,
    positionMs: Long,
    durationMs: Long,
    lyrics: List<LyricLine>?,
    isFavoritedOf: (Song) -> Boolean,
    bottomInset: Dp = 96.dp,
    onPlaySong: (Song, List<Song>) -> Unit,
    onPlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onOpenSongMenu: (Song) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onOpenFeedSourceSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sourceKey by AppSettings.exploreFeedSource.collectAsStateWithLifecycle()
    val feedSource = remember(sourceKey) { ExploreFeedSource.fromKey(sourceKey) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    var items by remember { mutableStateOf<List<ExploreFeedItem>>(emptyList()) }
    var nextPage by remember { mutableIntStateOf(1) }
    var loadingInitial by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var lyricsMode by remember { mutableStateOf(false) }
    var lastAutoPlayedVideoId by remember { mutableStateOf<String?>(null) }

    fun reloadFeed() {
        refreshNonce++
    }

    // Load page 1 whenever feedSource or refreshNonce changes.
    LaunchedEffect(feedSource, refreshNonce) {
        loadingInitial = true
        loadingMore = false
        errorMessage = null
        nextPage = 1
        lastAutoPlayedVideoId = null
        val batch = runCatching {
            ExploreFeedRepository.fetchBatch(
                source = feedSource,
                page = 1,
                seenKeys = emptySet(),
                pageSize = 18,
            )
        }.getOrDefault(emptyList())
        items = batch
        nextPage = 2
        loadingInitial = false
        if (batch.isEmpty()) {
            errorMessage = "暂时未能获取到${feedSource.shortLabel}推荐流，请检查网络或切换其他推荐源"
        }
    }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { items.size },
    )

    LaunchedEffect(feedSource, refreshNonce) {
        if (pagerState.currentPage != 0) {
            runCatching { pagerState.scrollToPage(0) }
        }
    }

    // Auto-play the settled track and prefetch the next batch near the tail.
    LaunchedEffect(pagerState.settledPage, items.size) {
        if (items.isEmpty()) return@LaunchedEffect
        val idx = pagerState.settledPage.coerceIn(0, items.lastIndex)
        val item = items[idx]
        if (item.song.videoId != lastAutoPlayedVideoId && currentSong?.videoId != item.song.videoId) {
            lastAutoPlayedVideoId = item.song.videoId
            onPlaySong(item.song, items.map { it.song })
        }
        if (!loadingMore && idx >= items.size - 4) {
            loadingMore = true
            val seen = items.mapTo(HashSet()) {
                ExploreFeedRepository.dedupKey(it.song.title, it.song.artist)
            }
            val more = runCatching {
                ExploreFeedRepository.fetchBatch(
                    source = feedSource,
                    page = nextPage,
                    seenKeys = seen,
                    pageSize = 15,
                )
            }.getOrDefault(emptyList())
            if (more.isNotEmpty()) {
                items = items + more
                nextPage++
            }
            loadingMore = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF14161D)),
    ) {
        when {
            loadingInitial -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(bottom = bottomInset, start = 32.dp, end = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CircularProgressIndicator(
                        color = Color.White.copy(alpha = 0.9f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = "正在加载${feedSource.label}…",
                        color = Color.White.copy(alpha = 0.82f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(bottom = bottomInset, start = 32.dp, end = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.size(44.dp),
                    )
                    Text(
                        text = errorMessage ?: "暂无推荐歌曲",
                        color = Color.White.copy(alpha = 0.82f),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(
                            color = Color.White.copy(alpha = 0.16f),
                            shape = CircleShape,
                            modifier = Modifier.clickable { reloadFeed() },
                        ) {
                            Text(
                                text = "重新加载",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
                            shape = CircleShape,
                            modifier = Modifier.clickable { onOpenFeedSourceSettings() },
                        ) {
                            Text(
                                text = "切换推荐源",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }

            else -> {
                VerticalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    userScrollEnabled = !lyricsMode,
                    modifier = Modifier.fillMaxSize(),
                ) { pageIndex ->
                    val item = items[pageIndex]
                    val isThisSong = currentSong?.videoId == item.song.videoId
                    val isThisPlaying = isThisSong && isPlaying
                    val isThisLoading = isThisSong && isLoadingPlayback
                    val isFavorited = isFavoritedOf(item.song)
                    val activeLyrics = if (isThisSong) lyrics else null

                    NowPlayingStyleExplorePage(
                        item = item,
                        feedSource = feedSource,
                        pageIndex = pageIndex,
                        totalCount = items.size,
                        isActiveSong = isThisSong,
                        isPlaying = isThisPlaying,
                        isLoading = isThisLoading,
                        positionMs = if (isThisSong) positionMs else 0L,
                        durationMs = if (isThisSong && durationMs > 0L) {
                            durationMs
                        } else {
                            parseDurationTextMs(item.song.durationText)
                        },
                        lyrics = activeLyrics,
                        lyricsMode = lyricsMode,
                        isFavorited = isFavorited,
                        bottomInset = bottomInset,
                        onToggleLyricsMode = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            lyricsMode = !lyricsMode
                        },
                        onTogglePlay = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (isThisSong) {
                                onPlayPause()
                            } else {
                                lastAutoPlayedVideoId = item.song.videoId
                                onPlaySong(item.song, items.map { it.song })
                            }
                        },
                        onSeekTo = { targetMs ->
                            if (isThisSong) onSeekTo(targetMs)
                        },
                        onPrevPage = {
                            if (pageIndex > 0) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch { pagerState.animateScrollToPage(pageIndex - 1) }
                            }
                        },
                        onNextPage = {
                            if (pageIndex < items.lastIndex) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch { pagerState.animateScrollToPage(pageIndex + 1) }
                            }
                        },
                        onToggleFavorite = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleFavorite(item.song)
                        },
                        onOpenMenu = { onOpenSongMenu(item.song) },
                        onOpenFullPlayer = {
                            if (!isThisSong) {
                                lastAutoPlayedVideoId = item.song.videoId
                                onPlaySong(item.song, items.map { it.song })
                            }
                            onOpenFullPlayer()
                        },
                        onRefresh = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            reloadFeed()
                        },
                        onSelectSource = { selected ->
                            if (selected != feedSource) {
                                AppSettings.setExploreFeedSource(selected.key)
                            }
                        },
                        onOpenFeedSourceSettings = onOpenFeedSourceSettings,
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingStyleExplorePage(
    item: ExploreFeedItem,
    feedSource: ExploreFeedSource,
    pageIndex: Int,
    totalCount: Int,
    isActiveSong: Boolean,
    isPlaying: Boolean,
    isLoading: Boolean,
    positionMs: Long,
    durationMs: Long,
    lyrics: List<LyricLine>?,
    lyricsMode: Boolean,
    isFavorited: Boolean,
    bottomInset: Dp,
    onToggleLyricsMode: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenFullPlayer: () -> Unit,
    onRefresh: () -> Unit,
    onSelectSource: (ExploreFeedSource) -> Unit,
    onOpenFeedSourceSettings: () -> Unit,
) {
    val activeLyricIndex = remember(lyrics, positionMs, isActiveSong) {
        if (!isActiveSong || lyrics.isNullOrEmpty()) -1
        else findActiveLyricIndex(lyrics, positionMs)
    }
    val currentLyricText = remember(lyrics, activeLyricIndex) {
        lyrics?.getOrNull(activeLyricIndex)?.text?.takeIf { it.isNotBlank() }
            ?: lyrics?.firstOrNull { !it.isGap && it.text.isNotBlank() }?.text
    }
    var sourceMenuOpen by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1) Fluid luminous blurred artwork backdrop (Apple Music / Lyrics page style)
        if (!item.song.thumbnailUrl.isNullOrBlank()) {
            AsyncImage(
                model = item.song.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(64.dp)
                    .graphicsLayer {
                        scaleX = 1.32f
                        scaleY = 1.32f
                    },
            )
        }
        // Subtle Apple Music readability wash: luminous in middle, gently shaded for white type
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Black.copy(alpha = if (lyricsMode) 0.42f else 0.16f),
                            0.42f to Color.Black.copy(alpha = if (lyricsMode) 0.46f else 0.24f),
                            0.72f to Color.Black.copy(alpha = 0.44f),
                            1.0f to Color.Black.copy(alpha = 0.62f),
                        ),
                    ),
                ),
        )

        // 2) Full-bleed top hero artwork dissolving seamlessly into the backdrop (cover mode)
        if (!lyricsMode && !item.song.thumbnailUrl.isNullOrBlank()) {
            AsyncImage(
                model = item.song.thumbnailUrl,
                contentDescription = item.song.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.96f)
                    .align(Alignment.TopCenter)
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Black,
                                    0.56f to Color.Black,
                                    0.86f to Color.Black.copy(alpha = 0.30f),
                                    1.0f to Color.Transparent,
                                ),
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onTogglePlay,
                    ),
            )
        }

        // 3) Main foreground layout mirroring NowPlayingScreen / Lyrics page
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = bottomInset),
        ) {
            if (lyricsMode) {
                // --- Compact Apple Music Lyrics Header ---
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(onClick = onToggleLyricsMode),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!item.song.thumbnailUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = item.song.thumbnailUrl,
                                contentDescription = item.song.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.6f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.song.title,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.song.artist,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    ActionCircleIcon(
                        onClick = onToggleFavorite,
                    ) {
                        Icon(
                            if (isFavorited) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorited) Color(0xFFFFD54F) else Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    ActionCircleIcon(onClick = onOpenMenu) {
                        Icon(
                            Icons.Rounded.MoreHoriz,
                            contentDescription = "更多",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // --- Apple Music Synced Lyrics List ---
                SyncedExploreLyricsPane(
                    lyrics = lyrics,
                    activeIndex = activeLyricIndex,
                    isActiveSong = isActiveSong,
                    onSeekTo = onSeekTo,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            } else {
                // --- Cover Hero Mode (matches user's NowPlaying screenshot) ---
                // Top handle indicator (subtle pill just like NowPlayingSheet)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(38.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.35f)),
                    )
                }

                // Upper space occupied visually by the full-bleed hero artwork
                Spacer(Modifier.weight(1f))

                // Centered subtle source / reason caption (mirrors audio format caption in screenshot)
                Text(
                    text = item.reason,
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp),
                )

                Spacer(Modifier.height(10.dp))

                // Title & Artist on left + dark-translucent Star & More circles on right
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.song.title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = item.song.artist,
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    ActionCircleIcon(onClick = onToggleFavorite) {
                        Icon(
                            if (isFavorited) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorited) Color(0xFFFFD54F) else Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    ActionCircleIcon(onClick = onOpenMenu) {
                        Icon(
                            Icons.Rounded.MoreHoriz,
                            contentDescription = "更多",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))

                // Inline live synced lyric line preview (tap to enter Synced Lyrics mode)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onToggleLyricsMode,
                        )
                        .padding(horizontal = 28.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedContent(
                        targetState = currentLyricText ?: "上下滑动探索下一首 · 点击查看歌词",
                        transitionSpec = {
                            fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                        },
                        label = "inlineExploreLyric",
                        modifier = Modifier.weight(1f, fill = false),
                    ) { line ->
                        Text(
                            text = line,
                            color = Color.White.copy(alpha = if (currentLyricText != null) 0.88f else 0.58f),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "查看歌词",
                        tint = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.size(18.dp),
                    )
                }

                Spacer(Modifier.height(10.dp))
            }

            // --- Shared Bottom Player Chrome (Progress Bar + Apple Music Transport + Utility Row) ---
            ExploreScrubber(
                positionMs = if (isActiveSong) positionMs else 0L,
                durationMs = durationMs,
                sourceLabel = item.source.shortLabel,
                onSeekTo = onSeekTo,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp),
            )

            Spacer(Modifier.height(14.dp))

            // Clean Apple Music style transport glyphs (no bulky circle borders)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 34.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onPrevPage,
                    enabled = pageIndex > 0,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        Icons.Rounded.FastRewind,
                        contentDescription = "上一首推荐",
                        tint = Color.White.copy(alpha = if (pageIndex > 0) 0.94f else 0.34f),
                        modifier = Modifier.size(44.dp),
                    )
                }

                IconButton(
                    onClick = onTogglePlay,
                    modifier = Modifier.size(64.dp),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.8.dp,
                            modifier = Modifier.size(30.dp),
                        )
                    } else {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(52.dp),
                        )
                    }
                }

                IconButton(
                    onClick = onNextPage,
                    enabled = pageIndex < totalCount - 1,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        Icons.Rounded.FastForward,
                        contentDescription = "下一首推荐",
                        tint = Color.White.copy(alpha = if (pageIndex < totalCount - 1) 0.94f else 0.34f),
                        modifier = Modifier.size(44.dp),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Bottom utility row matching NowPlayingScreen's Lyrics | Source | Full Player row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 36.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Lyrics toggle (highlighted rounded square like Apple Music)
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (lyricsMode) Color.White.copy(alpha = 0.88f) else Color.Transparent,
                        )
                        .clickable(onClick = onToggleLyricsMode),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.FormatQuote,
                        contentDescription = "歌词模式",
                        tint = if (lyricsMode) Color(0xFF1A1C22) else Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.size(24.dp),
                    )
                }

                // Center source selector (synced with Settings)
                Box {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { sourceMenuOpen = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = "切换推荐源",
                            tint = Color.White.copy(alpha = 0.82f),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = feedSource.shortLabel,
                            color = Color.White.copy(alpha = 0.86f),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }

                    DropdownMenu(
                        expanded = sourceMenuOpen,
                        onDismissRequest = { sourceMenuOpen = false },
                    ) {
                        ExploreFeedSource.entries.forEach { option ->
                            val selected = option == feedSource
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = option.label,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                        Text(
                                            text = option.subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                trailingIcon = if (selected) {
                                    {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else null,
                                onClick = {
                                    sourceMenuOpen = false
                                    onSelectSource(option)
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("换一批推荐") },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                            onClick = {
                                sourceMenuOpen = false
                                onRefresh()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("在设置中管理推荐源…") },
                            leadingIcon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                            onClick = {
                                sourceMenuOpen = false
                                onOpenFeedSourceSettings()
                            },
                        )
                    }
                }

                // Right: open full Now Playing / Queue
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenFullPlayer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.FormatListBulleted,
                        contentDescription = "打开完整播放页",
                        tint = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun ActionCircleIcon(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun SyncedExploreLyricsPane(
    lyrics: List<LyricLine>?,
    activeIndex: Int,
    isActiveSong: Boolean,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleLines = remember(lyrics) {
        lyrics?.filter { !it.isGap && it.text.isNotBlank() }.orEmpty()
    }
    val activeVisibleIndex = remember(visibleLines, lyrics, activeIndex) {
        val activeLine = lyrics?.getOrNull(activeIndex) ?: return@remember -1
        visibleLines.indexOfFirst { it.timeMs == activeLine.timeMs && it.text == activeLine.text }
    }
    val listState = rememberLazyListState()

    LaunchedEffect(activeVisibleIndex) {
        if (activeVisibleIndex >= 0) {
            runCatching {
                listState.animateScrollToItem(
                    index = (activeVisibleIndex - 1).coerceAtLeast(0),
                    scrollOffset = 0,
                )
            }
        }
    }

    if (visibleLines.isEmpty()) {
        Box(
            modifier = modifier.padding(horizontal = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isActiveSong) "正在匹配同步歌词…" else "播放后将显示同步歌词",
                color = Color.White.copy(alpha = 0.58f),
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.08f to Color.Black,
                            0.88f to Color.Black,
                            1.0f to Color.Transparent,
                        ),
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        itemsIndexed(visibleLines) { index, line ->
            val isActive = index == activeVisibleIndex
            val alpha by animateFloatAsState(
                targetValue = if (isActive) 1f else 0.40f,
                animationSpec = tween(260, easing = FastOutSlowInEasing),
                label = "exploreLyricAlpha",
            )
            val scale by animateFloatAsState(
                targetValue = if (isActive) 1f else 0.96f,
                animationSpec = tween(260, easing = FastOutSlowInEasing),
                label = "exploreLyricScale",
            )
            Text(
                text = line.text,
                color = Color.White.copy(alpha = alpha),
                fontSize = 24.sp,
                lineHeight = 32.sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSeekTo(line.timeMs) }
                    .padding(vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun ExploreScrubber(
    positionMs: Long,
    durationMs: Long,
    sourceLabel: String,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    var barWidthPx by remember { mutableFloatStateOf(1f) }
    var draggingFraction by remember { mutableStateOf<Float?>(null) }
    val shownFraction = draggingFraction
        ?: (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val shownPosMs = (shownFraction * safeDuration).toLong()
    val remainingMs = (durationMs - shownPosMs).coerceAtLeast(0L)

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(durationMs) {
                    detectTapGestures { offset ->
                        if (durationMs > 0L) {
                            val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                            onSeekTo((frac * durationMs).toLong())
                        }
                    }
                }
                .pointerInput(durationMs) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (durationMs > 0L) {
                                draggingFraction = (offset.x / barWidthPx).coerceIn(0f, 1f)
                            }
                        },
                        onDragEnd = {
                            draggingFraction?.let { frac ->
                                if (durationMs > 0L) onSeekTo((frac * durationMs).toLong())
                            }
                            draggingFraction = null
                        },
                        onDragCancel = { draggingFraction = null },
                        onHorizontalDrag = { change, _ ->
                            if (durationMs > 0L) {
                                draggingFraction = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                            }
                        },
                    )
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (draggingFraction != null) 7.dp else 5.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.28f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(shownFraction)
                        .height(if (draggingFraction != null) 7.dp else 5.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.94f)),
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatFeedTime(shownPosMs),
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 11.sp,
            )
            Text(
                text = sourceLabel,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = if (durationMs > 0L) "-${formatFeedTime(remainingMs)}" else "--:--",
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 11.sp,
            )
        }
    }
}

private fun findActiveLyricIndex(lyrics: List<LyricLine>, positionMs: Long): Int {
    var active = -1
    for (i in lyrics.indices) {
        if (lyrics[i].timeMs <= positionMs + 150L) {
            if (!lyrics[i].isGap && lyrics[i].text.isNotBlank()) active = i
        } else {
            break
        }
    }
    return active
}

private fun formatFeedTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}

private fun parseDurationTextMs(text: String?): Long {
    val parts = text?.trim()?.split(":")?.mapNotNull { it.toLongOrNull() } ?: return 0L
    return when (parts.size) {
        2 -> (parts[0] * 60L + parts[1]) * 1000L
        3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
        else -> 0L
    }
}
