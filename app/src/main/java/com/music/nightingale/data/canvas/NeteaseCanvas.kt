package com.music.nightingale.data.canvas

import android.util.Log
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.sources.SourceKind
import com.music.nightingale.data.sources.SourceRegistry
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Domestic China dynamic cover provider backed by Netease Cloud Music's official
 * dynamic cover endpoint (`/weapi/song/dynamic/cover`), with fast songId resolution
 * for non-Netease tracks as well.
 */
object NeteaseCanvas {
    private const val TAG = "NeteaseCanvas"

    suspend fun search(song: Song, title: String, artist: String): CanvasArtwork? {
        val songId = resolveNeteaseSongId(song, title, artist) ?: return null
        val videoUrl = withTimeoutOrNull(4_000L) {
            NeteaseClient.getDynamicCoverUrl(songId)
        }
        if (!videoUrl.isNullOrBlank()) {
            Log.d(TAG, "Netease dynamic cover hit for '$title' ($songId)")
            return CanvasArtwork(
                url = videoUrl,
                title = title,
                artist = artist,
                album = song.albumName,
                source = CanvasSource.OTHER,
                portraitUrl = videoUrl,
            )
        }
        return null
    }

    private suspend fun resolveNeteaseSongId(song: Song, title: String, artist: String): Long? {
        val parsed = SourceRegistry.parseTrackKey(song.videoId)
        if (parsed != null && SourceRegistry.config(parsed.first)?.kind == SourceKind.NETEASE) {
            parsed.second.toLongOrNull()?.let { return it }
        }
        if (song.videoId.startsWith("netease:")) {
            song.videoId.removePrefix("netease:").toLongOrNull()?.let { return it }
        }
        val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (query.isBlank()) return null
        val hit = withTimeoutOrNull(3_000L) {
            NeteaseClient.searchSongs(query, limit = 3)
        }.orEmpty().firstOrNull { track ->
            track.title.normalizeForMatch() == title.normalizeForMatch() ||
                track.title.contains(title, ignoreCase = true)
        }
        return hit?.id
    }
}
