package com.music.nightingale.data.booming

import android.content.Context
import com.music.nightingale.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class SmartTrackRecord(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val albumName: String? = null,
    val durationText: String? = null,
    val localUri: String? = null,
    val localPath: String? = null,
    val playCount: Int = 0,
    val skipCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
    val favorite: Boolean = false,
) {
    fun toSong(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        albumName = albumName,
        localUri = localUri,
        localPath = localPath,
        playbackSource = "智能歌单",
    )
}

@Serializable
private data class SmartPlaylistStorePayload(
    val records: List<SmartTrackRecord> = emptyList(),
)

/**
 * Ported from BoomingMusic (GPL-3.0): Persistent Smart Playlists engine tracking
 * Recently Played (History), Most Played (Top Tracks), Favorites, Last Added, and Not Recently Played.
 */
object BoomingSmartPlaylists {
    private const val STORE_FILE = "booming_smart_playlists.json"
    private const val MAX_RECORDS = 500
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var storeFile: File? = null
    private val lock = Any()
    private val map = LinkedHashMap<String, SmartTrackRecord>()

    private val _records = MutableStateFlow<List<SmartTrackRecord>>(emptyList())
    val records: StateFlow<List<SmartTrackRecord>> = _records.asStateFlow()

    fun init(context: Context) {
        val file = File(context.applicationContext.filesDir, STORE_FILE)
        storeFile = file
        if (file.exists()) {
            runCatching {
                val payload = json.decodeFromString(SmartPlaylistStorePayload.serializer(), file.readText())
                synchronized(lock) {
                    map.clear()
                    payload.records.forEach { map[it.videoId] = it }
                    _records.value = map.values.toList()
                }
            }
        }
    }

    fun recordPlay(song: Song) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val prev = map[song.videoId]
            map[song.videoId] = SmartTrackRecord(
                videoId = song.videoId,
                title = song.title,
                artist = song.artist,
                thumbnailUrl = song.thumbnailUrl ?: prev?.thumbnailUrl,
                albumName = song.albumName ?: prev?.albumName,
                durationText = song.durationText ?: prev?.durationText,
                localUri = song.localUri ?: prev?.localUri,
                localPath = song.localPath ?: prev?.localPath,
                playCount = (prev?.playCount ?: 0) + 1,
                skipCount = prev?.skipCount ?: 0,
                lastPlayedAtMs = now,
                favorite = prev?.favorite ?: false,
            )
            trimAndPersistLocked()
        }
    }

    fun recordSkip(song: Song) {
        synchronized(lock) {
            val prev = map[song.videoId] ?: return
            map[song.videoId] = prev.copy(skipCount = prev.skipCount + 1)
            trimAndPersistLocked()
        }
    }

    fun toggleFavorite(song: Song): Boolean {
        synchronized(lock) {
            val prev = map[song.videoId]
            val nextFav = !(prev?.favorite ?: false)
            map[song.videoId] = SmartTrackRecord(
                videoId = song.videoId,
                title = song.title,
                artist = song.artist,
                thumbnailUrl = song.thumbnailUrl ?: prev?.thumbnailUrl,
                albumName = song.albumName ?: prev?.albumName,
                durationText = song.durationText ?: prev?.durationText,
                localUri = song.localUri ?: prev?.localUri,
                localPath = song.localPath ?: prev?.localPath,
                playCount = prev?.playCount ?: 0,
                skipCount = prev?.skipCount ?: 0,
                lastPlayedAtMs = prev?.lastPlayedAtMs ?: System.currentTimeMillis(),
                favorite = nextFav,
            )
            trimAndPersistLocked()
            return nextFav
        }
    }

    fun isFavorite(videoId: String): Boolean = synchronized(lock) { map[videoId]?.favorite == true }

    fun recentlyPlayed(limit: Int = 50): List<Song> = synchronized(lock) {
        map.values
            .filter { it.lastPlayedAtMs > 0L && it.playCount > 0 }
            .sortedByDescending { it.lastPlayedAtMs }
            .take(limit)
            .map { it.toSong() }
    }

    fun mostPlayed(limit: Int = 50): List<Song> = synchronized(lock) {
        map.values
            .filter { it.playCount > 0 }
            .sortedWith(compareByDescending<SmartTrackRecord> { it.playCount }.thenByDescending { it.lastPlayedAtMs })
            .take(limit)
            .map { it.toSong() }
    }

    fun favorites(limit: Int = 200): List<Song> = synchronized(lock) {
        map.values
            .filter { it.favorite }
            .sortedByDescending { it.lastPlayedAtMs }
            .take(limit)
            .map { it.toSong() }
    }

    fun favoriteIds(): List<String> = synchronized(lock) {
        map.values.filter { it.favorite }.map { it.videoId }
    }

    fun lastAdded(localSongs: List<Song>, limit: Int = 50): List<Song> =
        BoomingLocalFilter.filterSongs(localSongs)
            .sortedByDescending { it.localDateAddedSeconds ?: 0L }
            .take(limit)

    fun notRecentlyPlayed(localSongs: List<Song>, cutoffDays: Int = 14, limit: Int = 50): List<Song> {
        val cutoffMs = System.currentTimeMillis() - cutoffDays * 86_400_000L
        val playedRecently = synchronized(lock) {
            map.values.filter { it.lastPlayedAtMs >= cutoffMs }.map { it.videoId }.toSet()
        }
        return BoomingLocalFilter.filterSongs(localSongs)
            .filterNot { it.videoId in playedRecently }
            .take(limit)
    }

    private fun trimAndPersistLocked() {
        if (map.size > MAX_RECORDS) {
            val keep = map.values
                .sortedWith(compareByDescending<SmartTrackRecord> { it.favorite }.thenByDescending { it.lastPlayedAtMs })
                .take(MAX_RECORDS)
            map.clear()
            keep.forEach { map[it.videoId] = it }
        }
        val list = map.values.toList()
        _records.value = list
        val file = storeFile ?: return
        runCatching {
            file.writeText(json.encodeToString(SmartPlaylistStorePayload.serializer(), SmartPlaylistStorePayload(list)))
        }
    }
}
