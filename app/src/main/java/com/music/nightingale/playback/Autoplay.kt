package com.music.nightingale.playback

import com.music.nightingale.data.listentogether.ListenTogether
import com.music.nightingale.data.model.QueueTier
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.neri.BiliClient
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.sources.BiliSource.Companion.toSong
import com.music.nightingale.data.sources.NeteaseSource.Companion.toSong
import com.music.nightingale.data.sources.SourceKind
import com.music.nightingale.data.sources.SourceRegistry
import com.music.nightingale.playback.QueueCoordinator.asQueueEntry

/** Most AutoPlay / Heartbeat / Similar-track suggestions kept queued ahead of the current one at once. */
const val MAX_QUEUED_AUTOPLAY = 12

fun autoplayEnabledFor(party: ListenTogether.State, localPreference: Boolean): Boolean =
    localPreference

fun autoplaySupplierId(party: ListenTogether.State): String? = null

fun autoplayQueueNeedsRefresh(
    enabled: Boolean,
    repeatAll: Boolean,
    currentIndex: Int,
    itemCount: Int,
    loadInProgress: Boolean,
): Boolean = enabled &&
    !repeatAll &&
    !loadInProgress &&
    currentIndex >= 0 &&
    currentIndex == itemCount - 1

/**
 * Legacy helper signature retained for compatibility; resolves a domestic Netease song ID
 * rather than YouTube Music.
 */
suspend fun youtubeSeedFor(song: Song): String? =
    NeteaseClient.resolveSongIdFor(song.videoId, song.title, song.artist)?.toString()

/**
 * Domestic Similar Tracks & Heartbeat Mode (网易云相似推荐 / 心动模式) AutoPlay loader.
 * Completely replaces YouTube Music radio with:
 * 1) Netease Cloud Music Heartbeat Mode (`/api/playmode/intelligence/list`) + `simiSong`
 * 2) Netease Personalized New Songs (`/weapi/personalized/newsong`)
 * 3) Bilibili Music Zone Chart fallback when Netease is disabled
 */
suspend fun loadAutoplayTracks(
    existing: List<Song>,
    seedSong: Song,
    limit: Int = MAX_QUEUED_AUTOPLAY,
): Result<List<Song>> = runCatching {
    val neteaseConfigId = SourceRegistry.configs.value
        .firstOrNull { it.kind == SourceKind.NETEASE }?.id
    val biliConfigId = SourceRegistry.configs.value
        .firstOrNull { it.kind == SourceKind.BILIBILI && it.enabled }?.id

    val candidates = mutableListOf<Song>()

    if (neteaseConfigId != null) {
        val neteaseId = NeteaseClient.resolveSongIdFor(seedSong.videoId, seedSong.title, seedSong.artist)
        val heartbeat = if (neteaseId != null) {
            NeteaseClient.getHeartbeatSongs(seedSongId = neteaseId, limit = limit + 6)
        } else {
            NeteaseClient.getDailyRecommendedSongs(limit = limit + 6)
        }
        candidates += heartbeat.map { track ->
            track.toSong(neteaseConfigId).copy(
                radioName = seedSong.radioName ?: "心动推荐 · ${seedSong.title}",
                playbackSource = "网易云心动推荐",
            )
        }
    }

    if (candidates.size < limit && biliConfigId != null) {
        val biliRelated = runCatching {
            BiliClient.searchMusic("${seedSong.artist} ${seedSong.title}".trim(), limit = 10)
        }.getOrDefault(emptyList())
        candidates += biliRelated.map { it.toSong(biliConfigId) }
    }

    val existingIds = existing.map { it.videoId }.toHashSet()
    val existingTitles = existing.map { "${it.title.lowercase()}::${it.artist.lowercase()}" }.toHashSet()

    candidates
        .filter { song ->
            song.videoId !in existingIds &&
                "${song.title.lowercase()}::${song.artist.lowercase()}" !in existingTitles
        }
        .distinctBy { it.videoId }
        .take(limit)
        .map {
            it.copy(
                radioName = seedSong.radioName ?: "心动推荐",
                playbackSource = it.playbackSource ?: "网易云相似推荐",
                playbackSourceType = seedSong.playbackSourceType,
                playbackSourceId = seedSong.playbackSourceId,
            ).asQueueEntry(QueueTier.AUTOPLAY)
        }
}
