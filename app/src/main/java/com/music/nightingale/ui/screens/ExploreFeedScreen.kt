package com.music.nightingale.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.nightingale.data.domestic.ExploreFeedItem
import com.music.nightingale.data.domestic.ExploreFeedRepository
import com.music.nightingale.data.domestic.ExploreFeedSource
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.settings.AppSettings
import kotlinx.coroutines.launch

/**
 * Full-screen vertical swipeable Explore recommendation music feed.
 * Integrates NetEase Cloud Music, Kugou Concept Edition, and Soda Music recommendation streams
 * with automatic playback on swipe, infinite pagination, and source switching synced with Settings.
 */
@Composable
fun ExploreFeedScreen(
    currentSong: Song?,
    isPlaying: Boolean,
    isLoadingPlayback: Boolean,
    positionMs: Long,
    durationMs: Long,
    isFavoritedOf: (Song) -> Boolean,
    onBack: () -> Unit,
    onPlaySong: (Song, List<Song>) -> Unit,
    onPlayPause: () -> Unit,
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
    var sourceMenuOpen by remember { mutableStateOf(false) }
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

    // Reset pager to top when a fresh feed replaces the old one.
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
            .background(Color(0xFF0B0D14)),
    ) {
        when {
            loadingInitial -> {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(34.dp),
                    )
                    Text(
                        text = "正在加载${feedSource.label}…",
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            items.isEmpty() -> {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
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
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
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
                    modifier = Modifier.fillMaxSize(),
                ) { pageIndex ->
                    val item = items[pageIndex]
                    val isThisSong = currentSong?.videoId == item.song.videoId
                    val isThisPlaying = isThisSong && isPlaying
                    val isThisLoading = isThisSong && isLoadingPlayback
                    val isFavorited = isFavoritedOf(item.song)

                    ExploreFeedPage(
                        item = item,
                        pageIndex = pageIndex,
                        totalCount = items.size,
                        isActiveSong = isThisSong,
                        isPlaying = isThisPlaying,
                        isLoading = isThisLoading,
                        positionMs = if (isThisSong) positionMs else 0L,
                        durationMs = if (isThisSong && durationMs > 0L) durationMs else parseDurationTextMs(item.song.durationText),
                        isFavorited = isFavorited,
                        showSwipeHint = pageIndex == 0 && items.size > 1,
                        onTogglePlay = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (isThisSong) {
                                onPlayPause()
                            } else {
                                lastAutoPlayedVideoId = item.song.videoId
                                onPlaySong(item.song, items.map { it.song })
                            }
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
                    )
                }
            }
        }

        // Top floating overlay chrome: Back | Source Switcher Pill | Refresh & Settings
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.34f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回首页",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }

            Box {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.36f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                        .clickable { sourceMenuOpen = true }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = sourceAccentColor(feedSource),
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "探索 · ${feedSource.shortLabel}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.size(16.dp),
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
                                if (option != feedSource) {
                                    AppSettings.setExploreFeedSource(option.key)
                                }
                            },
                        )
                    }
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

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.34f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            reloadFeed()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = "换一批",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExploreFeedPage(
    item: ExploreFeedItem,
    pageIndex: Int,
    totalCount: Int,
    isActiveSong: Boolean,
    isPlaying: Boolean,
    isLoading: Boolean,
    positionMs: Long,
    durationMs: Long,
    isFavorited: Boolean,
    showSwipeHint: Boolean,
    onTogglePlay: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenFullPlayer: () -> Unit,
) {
    val artworkScale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.92f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "exploreArtworkScale",
    )
    val accent = sourceAccentColor(item.source)

    Box(modifier = Modifier.fillMaxSize()) {
        // Blurred dynamic artwork backdrop
        if (!item.song.thumbnailUrl.isNullOrBlank()) {
            AsyncImage(
                model = item.song.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(48.dp)
                    .graphicsLayer {
                        scaleX = 1.18f
                        scaleY = 1.18f
                        alpha = 0.78f
                    },
            )
        }
        // Rich dark gradient scrim for consistent legibility across bright & dark covers
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Black.copy(alpha = 0.45f),
                            0.35f to Color.Black.copy(alpha = 0.28f),
                            0.70f to Color.Black.copy(alpha = 0.62f),
                            1.0f to Color.Black.copy(alpha = 0.88f),
                        ),
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(top = 68.dp, bottom = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.55f))

            // Source & recommendation reason pill
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    text = item.reason,
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }

            Spacer(Modifier.height(18.dp))

            // Center album cover card (tap to toggle play/pause)
            Box(
                modifier = Modifier
                    .widthIn(max = 286.dp)
                    .fillMaxWidth(0.76f)
                    .aspectRatio(1f)
                    .graphicsLayer {
                        scaleX = artworkScale
                        scaleY = artworkScale
                    }
                    .shadow(24.dp, RoundedCornerShape(24.dp), clip = false)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onTogglePlay,
                    ),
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
                        tint = Color.White.copy(alpha = 0.45f),
                        modifier = Modifier.size(64.dp),
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = !isPlaying || isLoading,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.46f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp),
                            )
                        } else {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = "播放",
                                tint = Color.White,
                                modifier = Modifier.size(38.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.weight(0.7f))

            // Track title, artist, favorite & more buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.song.title,
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = buildString {
                            append(item.song.artist)
                            if (!item.song.albumName.isNullOrBlank()) {
                                append(" · ")
                                append(item.song.albumName)
                            }
                        },
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable(onClick = onToggleFavorite),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isFavorited) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = "收藏",
                        tint = if (isFavorited) Color(0xFFFFD54F) else Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable(onClick = onOpenMenu),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.MoreHoriz,
                        contentDescription = "更多操作",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            // Playback progress bar & timestamps
            val safeDuration = durationMs.coerceAtLeast(1L)
            val progress = if (isActiveSong) (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.24f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.92f)),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatFeedTime(if (isActiveSong) positionMs else 0L),
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 11.sp,
                )
                Text(
                    text = if (durationMs > 0L) formatFeedTime(durationMs) else "--:--",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 11.sp,
                )
            }

            Spacer(Modifier.height(14.dp))

            // Transport controls row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onPrevPage,
                    enabled = pageIndex > 0,
                ) {
                    Icon(
                        Icons.Rounded.SkipPrevious,
                        contentDescription = "上一首推荐",
                        tint = Color.White.copy(alpha = if (pageIndex > 0) 0.92f else 0.32f),
                        modifier = Modifier.size(34.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                        .clickable(onClick = onTogglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(26.dp),
                        )
                    } else {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }

                IconButton(
                    onClick = onNextPage,
                    enabled = pageIndex < totalCount - 1,
                ) {
                    Icon(
                        Icons.Rounded.SkipNext,
                        contentDescription = "下一首推荐",
                        tint = Color.White.copy(alpha = if (pageIndex < totalCount - 1) 0.92f else 0.32f),
                        modifier = Modifier.size(34.dp),
                    )
                }

                IconButton(onClick = onOpenFullPlayer) {
                    Icon(
                        Icons.Rounded.OpenInFull,
                        contentDescription = "打开完整播放页",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Subtle swipe hint
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.graphicsLayer { alpha = if (showSwipeHint) 0.72f else 0.38f },
            ) {
                Icon(
                    Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (showSwipeHint) "上下滑动切换推荐歌曲" else "${pageIndex + 1} / $totalCount",
                    color = Color.White,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

private fun sourceAccentColor(source: ExploreFeedSource): Color = when (source) {
    ExploreFeedSource.SODA -> Color(0xFF00E5A0)
    ExploreFeedSource.NETEASE -> Color(0xFFFF4D4F)
    ExploreFeedSource.KUGOU -> Color(0xFF3DA9FC)
    ExploreFeedSource.MIXED -> Color(0xFFA78BFA)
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
