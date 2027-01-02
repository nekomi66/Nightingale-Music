package com.music.nightingale.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LocalDrink
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.nightingale.data.domestic.ExploreFeedRepository
import com.music.nightingale.data.domestic.ExploreFeedSession
import com.music.nightingale.data.domestic.ExploreFeedSource
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.settings.AppSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Explore recommendation music feed that embeds Nightingale's genuine native [NowPlayingScreen]
 * directly, backed by process-lifetime [ExploreFeedSession] so returning to the Explore tab
 * resumes right where the listener left off without restarting from song #1, refreshes
 * automatically upon reaching the 25th track, and keeps the Media3 queue in sync.
 */
@Composable
fun ExploreFeedScreen(
    currentSong: Song?,
    onPlayFeedAt: (List<Song>, Int) -> Unit,
    onAppendToFeedQueue: (List<Song>) -> Unit = {},
    onOpenFeedSourceSettings: () -> Unit,
    playerContent: @Composable (
        song: Song,
        topHeaderSlot: @Composable () -> Unit,
        onVerticalSwipe: (Int) -> Unit,
    ) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sourceKey by AppSettings.exploreFeedSource.collectAsStateWithLifecycle()
    val feedSource = remember(sourceKey) { ExploreFeedSource.fromKey(sourceKey) }
    val session by ExploreFeedSession.state.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var loadingInitial by remember { mutableStateOf(false) }
    var refreshingBatch by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var pendingAdvanceAfterLoad by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var sourceSheetOpen by remember { mutableStateOf(false) }
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var prefetchJob by remember { mutableStateOf<Job?>(null) }
    var loadGeneration by remember { mutableStateOf(0) }

    BackHandler(enabled = sourceSheetOpen) {
        sourceSheetOpen = false
    }

    fun loadFreshBatch(targetSource: ExploreFeedSource, isExplicitRefresh: Boolean) {
        loadJob?.cancel()
        prefetchJob?.cancel()
        loadingMore = false
        pendingAdvanceAfterLoad = false
        val gen = ++loadGeneration
        loadJob = scope.launch {
            if (isExplicitRefresh) {
                refreshingBatch = true
            } else {
                loadingInitial = true
            }
            errorMessage = null
            try {
                val cur = ExploreFeedSession.state.value
                val startPage = if (cur.source == targetSource && isExplicitRefresh) {
                    cur.nextPage.coerceAtLeast(2)
                } else {
                    1
                }
                val allSeen = HashSet<String>(cur.seenKeys).apply {
                    if (isExplicitRefresh) {
                        cur.items.forEach { add(ExploreFeedRepository.dedupKey(it.song.title, it.song.artist)) }
                    }
                }
                val (batch, nextPageAfter) = runCatching {
                    ExploreFeedRepository.fetchFreshBatch(
                        source = targetSource,
                        startPage = startPage,
                        seenKeys = allSeen,
                        pageSize = ExploreFeedSession.AUTO_REFRESH_AT_TRACK,
                    )
                }.getOrDefault(emptyList<com.music.nightingale.data.domestic.ExploreFeedItem>() to (startPage + 1))

                if (!isActive || gen != loadGeneration) return@launch
                if (ExploreFeedSource.fromKey(AppSettings.exploreFeedSource.value) != targetSource) return@launch

                if (batch.isNotEmpty()) {
                    val firstKey = ExploreFeedRepository.dedupKey(batch[0].song.title, batch[0].song.artist)
                    ExploreFeedSession.update { prev ->
                        prev.copy(
                            source = targetSource,
                            items = batch,
                            activeIndex = 0,
                            nextPage = nextPageAfter,
                            seenKeys = allSeen + firstKey,
                            batchId = prev.batchId + 1,
                        )
                    }
                    onPlayFeedAt(batch.map { it.song }, 0)
                } else {
                    errorMessage = "暂时未能获取到${targetSource.shortLabel}推荐流，请检查网络或切换其他推荐源"
                }
            } finally {
                if (gen == loadGeneration) {
                    loadingInitial = false
                    refreshingBatch = false
                }
            }
        }
    }

    /**
     * Continuously appends the next page of recommendations onto the active feed and Media3 queue.
     * Never cancels an already in-flight append request when the user swipes repeatedly at the tail;
     * instead marks [pendingAdvanceAfterLoad] so playback advances seamlessly as soon as tracks land.
     */
    var lastAppendFailedAtMs by remember { mutableStateOf(0L) }

    fun appendMoreTracks(targetSource: ExploreFeedSource, advanceAfterLoad: Boolean) {
        if (advanceAfterLoad) pendingAdvanceAfterLoad = true
        if (loadingMore || refreshingBatch || loadingInitial) return
        val cur = ExploreFeedSession.state.value
        if (cur.source != targetSource || cur.items.isEmpty()) {
            loadFreshBatch(targetSource, isExplicitRefresh = true)
            return
        }
        val expectedBatchId = cur.batchId
        val gen = loadGeneration
        loadingMore = true
        if (advanceAfterLoad) errorMessage = null
        prefetchJob = scope.launch {
            try {
                val snap = ExploreFeedSession.state.value
                val seen = HashSet<String>(snap.seenKeys).apply {
                    snap.items.forEach { add(ExploreFeedRepository.dedupKey(it.song.title, it.song.artist)) }
                }
                val (more, nextPageAfter) = runCatching {
                    ExploreFeedRepository.fetchFreshBatch(
                        source = targetSource,
                        startPage = snap.nextPage.coerceAtLeast(2),
                        seenKeys = seen,
                        pageSize = ExploreFeedSession.AUTO_REFRESH_AT_TRACK,
                    )
                }.getOrDefault(emptyList<com.music.nightingale.data.domestic.ExploreFeedItem>() to 1)

                if (!isActive || gen != loadGeneration) return@launch
                if (ExploreFeedSource.fromKey(AppSettings.exploreFeedSource.value) != targetSource) return@launch

                if (more.isNotEmpty()) {
                    lastAppendFailedAtMs = 0L
                    errorMessage = null
                    var appendedSongs: List<Song> = emptyList()
                    var updatedAllSongs: List<Song> = emptyList()
                    var targetNextIndex = -1
                    var replacedWholeBatch = false
                    ExploreFeedSession.update { prev ->
                        appendedSongs = emptyList()
                        updatedAllSongs = emptyList()
                        targetNextIndex = -1
                        replacedWholeBatch = false
                        if (prev.source != targetSource || prev.batchId != expectedBatchId) {
                            prev
                        } else {
                            val existingIds = prev.items.mapTo(HashSet()) { it.song.videoId }
                            val uniqueMore = more.filter { it.song.videoId !in existingIds }
                            if (uniqueMore.isNotEmpty()) {
                                val nextItems = prev.items + uniqueMore
                                appendedSongs = uniqueMore.map { it.song }
                                updatedAllSongs = nextItems.map { it.song }
                                targetNextIndex = (prev.activeIndex + 1).coerceIn(0, nextItems.lastIndex)
                                prev.copy(
                                    items = nextItems,
                                    nextPage = nextPageAfter,
                                    seenKeys = prev.seenKeys + uniqueMore.map {
                                        ExploreFeedRepository.dedupKey(it.song.title, it.song.artist)
                                    },
                                )
                            } else {
                                // Upstream cycled back to previously seen IDs: start a fresh shuffled batch cleanly.
                                replacedWholeBatch = true
                                val fresh = more.shuffled()
                                updatedAllSongs = fresh.map { it.song }
                                targetNextIndex = 0
                                prev.copy(
                                    items = fresh,
                                    activeIndex = 0,
                                    nextPage = nextPageAfter,
                                    batchId = prev.batchId + 1,
                                )
                            }
                        }
                    }
                    if (replacedWholeBatch && updatedAllSongs.isNotEmpty()) {
                        pendingAdvanceAfterLoad = false
                        onPlayFeedAt(updatedAllSongs, 0)
                    } else if (appendedSongs.isNotEmpty()) {
                        if (pendingAdvanceAfterLoad && targetNextIndex in updatedAllSongs.indices) {
                            pendingAdvanceAfterLoad = false
                            ExploreFeedSession.setActiveIndex(targetNextIndex)
                            onPlayFeedAt(updatedAllSongs, targetNextIndex)
                        } else {
                            onAppendToFeedQueue(appendedSongs)
                        }
                    }
                } else {
                    lastAppendFailedAtMs = android.os.SystemClock.elapsedRealtime()
                    // Reset nextPage so the next retry does not hammer a dead page.
                    ExploreFeedSession.update { prev ->
                        if (prev.source == targetSource && prev.batchId == expectedBatchId) {
                            prev.copy(nextPage = 1)
                        } else prev
                    }
                    val shouldAdvance = advanceAfterLoad || pendingAdvanceAfterLoad
                    pendingAdvanceAfterLoad = false
                    if (shouldAdvance) {
                        errorMessage = "加载更多推荐失败，请稍后重试或切换推荐源"
                    }
                }
            } finally {
                if (gen == loadGeneration) {
                    loadingMore = false
                }
            }
        }
    }

    // Load when Explore has not loaded yet OR the user switched to a different source.
    // Returning to Explore while another song from Home/Search/Library is playing cleanly
    // switches playback to the current Explore track so UI, audio, and lyrics stay in sync.
    LaunchedEffect(feedSource) {
        val cur = ExploreFeedSession.state.value
        if (cur.source == feedSource && cur.items.isNotEmpty()) {
            val playingId = currentSong?.videoId
            val idx = if (playingId != null) cur.items.indexOfFirst { it.song.videoId == playingId } else -1
            if (idx >= 0) {
                if (idx != cur.activeIndex) {
                    ExploreFeedSession.setActiveIndex(idx)
                }
            } else {
                // Another song from outside Explore was playing (or playback was idle):
                // sync playback to the saved Explore track so cover/audio/lyrics never desync.
                onPlayFeedAt(cur.items.map { it.song }, cur.activeIndex.coerceIn(0, cur.items.lastIndex))
            }
            return@LaunchedEffect
        }
        loadFreshBatch(feedSource, isExplicitRefresh = false)
    }

    // Keep session activeIndex in sync when user skips via NowPlayingScreen's native ⏮ / ⏭ buttons.
    LaunchedEffect(currentSong?.videoId, session.items.size) {
        val song = currentSong ?: return@LaunchedEffect
        val idx = session.items.indexOfFirst { it.song.videoId == song.videoId }
        if (idx >= 0) {
            if (idx != session.activeIndex) {
                ExploreFeedSession.setActiveIndex(idx)
            } else {
                ExploreFeedSession.markHeard(song)
            }
        }
    }

    // Proactively prefetch and append the next batch whenever the listener is within 5 tracks
    // of the end of the current feed — with a 10s failure cooldown so offline/rate-limited
    // states never spin in a tight loop.
    LaunchedEffect(session.activeIndex, session.items.size, session.batchId, feedSource) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (
            session.source == feedSource &&
            session.items.isNotEmpty() &&
            !loadingMore &&
            !refreshingBatch &&
            !loadingInitial &&
            (lastAppendFailedAtMs == 0L || now - lastAppendFailedAtMs >= 10_000L) &&
            session.activeIndex >= (session.items.size - 5).coerceAtLeast(0)
        ) {
            appendMoreTracks(feedSource, advanceAfterLoad = false)
        }
    }

    fun stepBy(delta: Int) {
        val cur = ExploreFeedSession.state.value
        if (cur.items.isEmpty()) return
        val nextRaw = cur.activeIndex + delta
        // Swiping past the last item smoothly appends more tracks and advances without cancelling in-flight loads.
        if (delta > 0 && nextRaw >= cur.items.size) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            appendMoreTracks(feedSource, advanceAfterLoad = true)
            return
        }
        val clamped = nextRaw.coerceIn(0, cur.items.lastIndex)
        if (clamped == cur.activeIndex) return
        pendingAdvanceAfterLoad = false
        ExploreFeedSession.setActiveIndex(clamped)
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onPlayFeedAt(cur.items.map { it.song }, clamped)
    }

    val activeItem = session.items.getOrNull(session.activeIndex)
    val displayedSong = when {
        currentSong != null && activeItem != null && currentSong.videoId == activeItem.song.videoId -> currentSong
        activeItem != null -> activeItem.song
        else -> currentSong
    }

    val topHeader: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.28f))
                .border(0.6.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                .clickable {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    sourceSheetOpen = true
                }
                .padding(horizontal = 13.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (refreshingBatch || (loadingMore && pendingAdvanceAfterLoad)) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 1.8.dp,
                    modifier = Modifier.size(13.dp),
                )
            } else {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = "切换推荐源",
                    tint = Color.White.copy(alpha = 0.90f),
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = if (loadingMore && pendingAdvanceAfterLoad) {
                    "正在加载更多推荐…"
                } else {
                    activeItem?.reason ?: feedSource.label
                },
                color = Color.White.copy(alpha = 0.94f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.76f),
                modifier = Modifier.size(15.dp),
            )
        }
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
                            modifier = Modifier.clickable {
                                loadFreshBatch(feedSource, isExplicitRefresh = true)
                            },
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
                            modifier = Modifier.clickable { sourceSheetOpen = true },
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
                playerContent(displayedSong, topHeader, ::stepBy)
            }
        }

        if (displayedSong != null && errorMessage != null && !loadingMore && !refreshingBatch) {
            Surface(
                color = Color(0xCC181A22),
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 74.dp, start = 20.dp, end = 20.dp)
                    .border(0.8.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .clickable {
                        errorMessage = null
                        appendMoreTracks(feedSource, advanceAfterLoad = true)
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "${errorMessage.orEmpty()} · 点此重试",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Native frosted dark glass provider switcher sheet (matches PlayerDrawer / LyricsProviderSheet)
        ExploreSourceSheet(
            visible = sourceSheetOpen,
            currentSource = feedSource,
            refreshing = refreshingBatch,
            onSelectSource = { selected ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                sourceSheetOpen = false
                if (selected != feedSource) {
                    AppSettings.setExploreFeedSource(selected.key)
                }
            },
            onRefreshBatch = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                sourceSheetOpen = false
                loadFreshBatch(feedSource, isExplicitRefresh = true)
            },
            onOpenSettings = {
                sourceSheetOpen = false
                onOpenFeedSourceSettings()
            },
            onDismiss = { sourceSheetOpen = false },
        )
    }
}

/**
 * Frosted dark glass provider picker sheet matching Nightingale's native [PlayerDrawer]
 * and [LyricsProviderSheet] design language (replacing stock Material DropdownMenu).
 */
@Composable
private fun ExploreSourceSheet(
    visible: Boolean,
    currentSource: ExploreFeedSource,
    refreshing: Boolean,
    onSelectSource: (ExploreFeedSource) -> Unit,
    onRefreshBatch: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.48f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow),
            initialOffsetY = { it },
        ) + fadeIn(),
        exit = slideOutVertically(
            animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium),
            targetOffsetY = { it },
        ) + fadeOut(),
        modifier = Modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp)
                .padding(top = 24.dp, bottom = 86.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val sheetMaxHeight = (maxHeight * 0.64f).coerceIn(320.dp, 540.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = sheetMaxHeight)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xEE181B24))
                    .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(28.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                // Grab handle
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.28f)),
                )

                Spacer(Modifier.height(12.dp))

                Text(
                    text = "选择探索推荐源",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "上下滑动选择推荐源，切换后立即拉取新一批歌曲",
                    color = Color.White.copy(alpha = 0.56f),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ExploreFeedSource.entries.forEach { option ->
                        val selected = option == currentSource
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.White.copy(alpha = if (selected) 0.13f else 0.06f))
                                .border(
                                    width = if (selected) 0.8.dp else 0.dp,
                                    color = if (selected) Color.White.copy(alpha = 0.22f) else Color.Transparent,
                                    shape = RoundedCornerShape(16.dp),
                                )
                                .clickable { onSelectSource(option) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(sourceBadgeColor(option).copy(alpha = if (selected) 0.26f else 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = sourceIcon(option),
                                    contentDescription = null,
                                    tint = sourceBadgeColor(option),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.label,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = option.subtitle,
                                    color = Color.White.copy(alpha = 0.60f),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.18f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = "当前推荐源",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Bottom frosted action pills: Refresh next batch | Settings
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(enabled = !refreshing, onClick = onRefreshBatch)
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (refreshing) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (refreshing) "正在换一批…" else "换一批推荐",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable(onClick = onOpenSettings)
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.Settings,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.86f),
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "推荐源设置",
                            color = Color.White.copy(alpha = 0.90f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

private fun sourceIcon(source: ExploreFeedSource): ImageVector = when (source) {
    ExploreFeedSource.MIXED -> Icons.Rounded.AutoAwesome
    ExploreFeedSource.SODA -> Icons.Rounded.LocalDrink
    ExploreFeedSource.NETEASE -> Icons.Rounded.Cloud
    ExploreFeedSource.KUGOU -> Icons.Rounded.GraphicEq
    ExploreFeedSource.KUWO -> Icons.Rounded.MusicNote
    ExploreFeedSource.QQ -> Icons.Rounded.MusicNote
    ExploreFeedSource.MIGU -> Icons.Rounded.GraphicEq
    ExploreFeedSource.HUAWEI -> Icons.Rounded.AutoAwesome
    ExploreFeedSource.XIAOMI -> Icons.Rounded.AutoAwesome
    ExploreFeedSource.APPLE -> Icons.Rounded.MusicNote
}

private fun sourceBadgeColor(source: ExploreFeedSource): Color = when (source) {
    ExploreFeedSource.MIXED -> Color(0xFFB794F4)
    ExploreFeedSource.SODA -> Color(0xFF2EE59D)
    ExploreFeedSource.NETEASE -> Color(0xFFFF6B6B)
    ExploreFeedSource.KUGOU -> Color(0xFF4DA6FF)
    ExploreFeedSource.KUWO -> Color(0xFFFFC107)
    ExploreFeedSource.QQ -> Color(0xFF31C27C)
    ExploreFeedSource.MIGU -> Color(0xFFE91E63)
    ExploreFeedSource.HUAWEI -> Color(0xFFCF0A2C)
    ExploreFeedSource.XIAOMI -> Color(0xFFFF6900)
    ExploreFeedSource.APPLE -> Color(0xFFFA243C)
}
