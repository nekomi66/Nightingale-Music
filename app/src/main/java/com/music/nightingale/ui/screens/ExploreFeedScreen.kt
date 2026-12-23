package com.music.nightingale.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.nightingale.data.domestic.ExploreFeedItem
import com.music.nightingale.data.domestic.ExploreFeedRepository
import com.music.nightingale.data.domestic.ExploreFeedSource
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.settings.AppSettings
import kotlinx.coroutines.launch

/**
 * Explore recommendation music feed that embeds Nightingale's genuine native [NowPlayingScreen]
 * directly — preserving 100% of the original fluid mesh backdrop, dynamic motion artwork,
 * 32-band FFT spectrum, spring play/pause & skip animations, ThinSlider, and word-by-word
 * synced lyrics — while adding vertical swipe track switching across NetEase Cloud Music,
 * Kugou Concept Edition, and Soda Music recommendation streams.
 */
@Composable
fun ExploreFeedScreen(
    currentSong: Song?,
    onPlayFeedAt: (List<Song>, Int) -> Unit,
    onOpenFeedSourceSettings: () -> Unit,
    playerContent: @Composable (Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sourceKey by AppSettings.exploreFeedSource.collectAsStateWithLifecycle()
    val feedSource = remember(sourceKey) { ExploreFeedSource.fromKey(sourceKey) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val swipeThresholdPx = with(LocalDensity.current) { 76.dp.toPx() }

    var items by remember { mutableStateOf<List<ExploreFeedItem>>(emptyList()) }
    var activeIndex by remember { mutableIntStateOf(0) }
    var nextPage by remember { mutableIntStateOf(1) }
    var loadingInitial by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var sourceMenuOpen by remember { mutableStateOf(false) }

    val dragOffset = remember { Animatable(0f) }

    fun reloadFeed() {
        refreshNonce++
    }

    // Fetch initial batch when source changes or user refreshes.
    LaunchedEffect(feedSource, refreshNonce) {
        loadingInitial = true
        loadingMore = false
        errorMessage = null
        activeIndex = 0
        nextPage = 1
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
        if (batch.isNotEmpty()) {
            onPlayFeedAt(batch.map { it.song }, 0)
        } else {
            errorMessage = "暂时未能获取到${feedSource.shortLabel}推荐流，请检查网络或切换其他推荐源"
        }
    }

    // Keep activeIndex in sync when user skips via NowPlayingScreen's native ⏮ / ⏭ buttons.
    LaunchedEffect(currentSong?.videoId, items.size) {
        val id = currentSong?.videoId ?: return@LaunchedEffect
        val idx = items.indexOfFirst { it.song.videoId == id }
        if (idx >= 0 && idx != activeIndex) {
            activeIndex = idx
        }
    }

    // Prefetch next page automatically when approaching the tail of the recommendation list.
    LaunchedEffect(activeIndex, items.size) {
        if (items.isNotEmpty() && !loadingMore && activeIndex >= items.size - 4) {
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

    fun stepTo(targetIndex: Int) {
        if (items.isEmpty()) return
        val clamped = targetIndex.coerceIn(0, items.lastIndex)
        if (clamped == activeIndex) return
        activeIndex = clamped
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onPlayFeedAt(items.map { it.song }, clamped)
    }

    val activeItem = items.getOrNull(activeIndex)
    val displayedSong = when {
        currentSong != null && activeItem != null && currentSong.videoId == activeItem.song.videoId -> currentSong
        activeItem != null -> activeItem.song
        else -> currentSong
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF101218)),
    ) {
        when {
            loadingInitial && displayedSong == null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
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

            displayedSong == null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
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
                // Embed the genuine native NowPlayingScreen directly.
                // Vertical drag on non-scrollable regions (cover/backdrop) switches recommended tracks
                // with a subtle damped spring follow, while scrollable panels (lyrics/queue) consume
                // their own scrolls naturally without conflict.
                var accumulatedDrag by remember { mutableFloatStateOf(0f) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(items.size, activeIndex) {
                            detectVerticalDragGestures(
                                onDragStart = { accumulatedDrag = 0f },
                                onVerticalDrag = { _, dragAmount ->
                                    accumulatedDrag += dragAmount
                                    val damped = (accumulatedDrag * 0.28f).coerceIn(-120f, 120f)
                                    scope.launch { dragOffset.snapTo(damped) }
                                },
                                onDragEnd = {
                                    val total = accumulatedDrag
                                    accumulatedDrag = 0f
                                    when {
                                        total <= -swipeThresholdPx && activeIndex < items.lastIndex -> {
                                            stepTo(activeIndex + 1)
                                        }
                                        total >= swipeThresholdPx && activeIndex > 0 -> {
                                            stepTo(activeIndex - 1)
                                        }
                                    }
                                    scope.launch {
                                        dragOffset.animateTo(
                                            0f,
                                            animationSpec = spring(
                                                dampingRatio = 0.78f,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                    }
                                },
                                onDragCancel = {
                                    accumulatedDrag = 0f
                                    scope.launch {
                                        dragOffset.animateTo(0f, spring(dampingRatio = 0.8f))
                                    }
                                },
                            )
                        }
                        .graphicsLayer {
                            translationY = dragOffset.value
                        },
                ) {
                    playerContent(displayedSong)
                }
            }
        }

        // Minimal translucent source switcher pill tucked cleanly in the top-right status bar area
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 8.dp, end = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.28f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .clickable { sourceMenuOpen = true }
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = "切换推荐源",
                    tint = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = activeItem?.source?.shortLabel ?: feedSource.shortLabel,
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(15.dp),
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
                    text = { Text("换一批推荐") },
                    leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                    onClick = {
                        sourceMenuOpen = false
                        reloadFeed()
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
    }
}
