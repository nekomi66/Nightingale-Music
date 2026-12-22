package io.github.nekomi66.nightingale.desktop

import com.music.nightingale.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Properties

@Serializable
data class DesktopPlaylist(
    val id: String,
    val title: String,
    val songs: List<DesktopSavedSong> = emptyList(),
)

@Serializable
data class DesktopSavedSong(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationText: String? = null,
    val artistId: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val localUri: String? = null,
    val localPath: String? = null,
) {
    fun toSong(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        albumId = albumId,
        albumName = albumName,
        localUri = localUri,
        localPath = localPath,
    )

    companion object {
        fun from(song: Song): DesktopSavedSong = DesktopSavedSong(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            thumbnailUrl = song.thumbnailUrl,
            durationText = song.durationText,
            artistId = song.artistId,
            albumId = song.albumId,
            albumName = song.albumName,
            localUri = song.localUri,
            localPath = song.localPath,
        )
    }
}

@Serializable
private data class DesktopStoreData(
    val likedSongs: List<DesktopSavedSong> = emptyList(),
    val playlists: List<DesktopPlaylist> = emptyList(),
    val recentSongs: List<DesktopSavedSong> = emptyList(),
    val localFolders: List<String> = emptyList(),
)

/**
 * Persistent desktop store under `~/.nightingale-music/` (Windows & Linux).
 * Stores login cookies, user playlists, liked songs, recent history, and app preferences.
 */
object DesktopStore {
    const val LIKED_BROWSE_ID = "desktop:liked"
    const val PLAYLIST_PREFIX = "desktop:pl:"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val baseDir: File by lazy {
        val dir = File(System.getProperty("user.home"), ".nightingale-music")
        if (!dir.exists()) dir.mkdirs()
        dir
    }
    private val prefsFile: File get() = File(baseDir, "prefs.properties")
    private val libraryFile: File get() = File(baseDir, "library.json")
    private val lock = Any()
    private val props = Properties()

    private val _likedSongs = MutableStateFlow<List<Song>>(emptyList())
    val likedSongs: StateFlow<List<Song>> = _likedSongs.asStateFlow()

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()

    private val _playlists = MutableStateFlow<List<DesktopPlaylist>>(emptyList())
    val playlists: StateFlow<List<DesktopPlaylist>> = _playlists.asStateFlow()

    private val _recentSongs = MutableStateFlow<List<Song>>(emptyList())
    val recentSongs: StateFlow<List<Song>> = _recentSongs.asStateFlow()

    private val _localFolders = MutableStateFlow<List<String>>(emptyList())
    val localFolders: StateFlow<List<String>> = _localFolders.asStateFlow()

    private val _darkTheme = MutableStateFlow(true)
    val darkTheme: StateFlow<Boolean> = _darkTheme.asStateFlow()

    private val _volume = MutableStateFlow(0.85f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _accountVersion = MutableStateFlow(0)
    val accountVersion: StateFlow<Int> = _accountVersion.asStateFlow()

    fun init() {
        synchronized(lock) {
            if (prefsFile.isFile) {
                runCatching { prefsFile.inputStream().use { props.load(it) } }
            }
            _darkTheme.value = props.getProperty("dark_theme", "true").toBooleanStrictOrNull() ?: true
            _volume.value = (props.getProperty("volume", "0.85").toFloatOrNull() ?: 0.85f).coerceIn(0f, 1f)

            if (libraryFile.isFile) {
                runCatching {
                    val data = json.decodeFromString(DesktopStoreData.serializer(), libraryFile.readText())
                    val liked = data.likedSongs.map { it.toSong() }
                    _likedSongs.value = liked
                    _likedIds.value = liked.mapTo(HashSet()) { keyOf(it) }
                    _playlists.value = data.playlists
                    _recentSongs.value = data.recentSongs.map { it.toSong() }
                    _localFolders.value = data.localFolders
                }
            }
            if (_localFolders.value.isEmpty()) {
                val defaultMusic = File(System.getProperty("user.home"), "Music")
                if (defaultMusic.isDirectory) {
                    _localFolders.value = listOf(defaultMusic.absolutePath)
                }
            }
        }
    }

    fun keyOf(song: Song): String = song.localUri?.takeIf { it.isNotBlank() } ?: song.videoId

    fun getPref(key: String, default: String = ""): String =
        synchronized(lock) { props.getProperty(key, default) }

    fun setPref(key: String, value: String) {
        synchronized(lock) {
            if (value.isEmpty()) props.remove(key) else props.setProperty(key, value)
            savePrefsLocked()
        }
        if (key.startsWith("cookie_") || key.startsWith("uid_") || key.startsWith("user_")) {
            _accountVersion.value += 1
        }
    }

    fun setDarkTheme(dark: Boolean) {
        _darkTheme.value = dark
        setPref("dark_theme", dark.toString())
    }

    fun setVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        _volume.value = clamped
        setPref("volume", clamped.toString())
    }

    fun isLiked(song: Song): Boolean = keyOf(song) in _likedIds.value

    fun toggleLike(song: Song): Boolean {
        val key = keyOf(song)
        var nowLiked = false
        synchronized(lock) {
            val current = _likedSongs.value
            val exists = current.any { keyOf(it) == key }
            val next = if (exists) {
                nowLiked = false
                current.filterNot { keyOf(it) == key }
            } else {
                nowLiked = true
                listOf(song) + current
            }
            _likedSongs.value = next
            _likedIds.value = next.mapTo(HashSet()) { keyOf(it) }
            saveLibraryLocked()
        }
        return nowLiked
    }

    fun recordPlay(song: Song) {
        val key = keyOf(song)
        synchronized(lock) {
            val next = (listOf(song) + _recentSongs.value.filterNot { keyOf(it) == key }).take(100)
            _recentSongs.value = next
            saveLibraryLocked()
        }
    }

    fun createPlaylist(title: String, initialSongs: List<Song> = emptyList()): DesktopPlaylist {
        val clean = title.trim().ifBlank { "新建歌单" }
        val pl = DesktopPlaylist(
            id = "p" + System.currentTimeMillis().toString(36),
            title = clean,
            songs = initialSongs.distinctBy(::keyOf).map(DesktopSavedSong::from),
        )
        synchronized(lock) {
            _playlists.value = _playlists.value + pl
            saveLibraryLocked()
        }
        return pl
    }

    fun addSongToPlaylist(playlistId: String, song: Song): Boolean {
        val key = keyOf(song)
        var added = false
        synchronized(lock) {
            _playlists.value = _playlists.value.map { pl ->
                if (pl.id != playlistId) pl
                else if (pl.songs.any { (it.localUri ?: it.videoId) == key }) pl
                else {
                    added = true
                    pl.copy(songs = pl.songs + DesktopSavedSong.from(song))
                }
            }
            if (added) saveLibraryLocked()
        }
        return added
    }

    fun removeSongFromPlaylist(playlistId: String, song: Song) {
        val key = keyOf(song)
        synchronized(lock) {
            _playlists.value = _playlists.value.map { pl ->
                if (pl.id != playlistId) pl
                else pl.copy(songs = pl.songs.filterNot { (it.localUri ?: it.videoId) == key })
            }
            saveLibraryLocked()
        }
    }

    fun deletePlaylist(playlistId: String) {
        synchronized(lock) {
            _playlists.value = _playlists.value.filterNot { it.id == playlistId }
            saveLibraryLocked()
        }
    }

    fun addLocalFolder(path: String) {
        val clean = path.trim()
        if (clean.isEmpty() || !File(clean).isDirectory) return
        synchronized(lock) {
            if (clean !in _localFolders.value) {
                _localFolders.value = _localFolders.value + clean
                saveLibraryLocked()
            }
        }
    }

    fun removeLocalFolder(path: String) {
        synchronized(lock) {
            _localFolders.value = _localFolders.value.filterNot { it == path }
            saveLibraryLocked()
        }
    }

    private fun savePrefsLocked() {
        runCatching { prefsFile.outputStream().use { props.store(it, "Nightingale Music Desktop") } }
    }

    private fun saveLibraryLocked() {
        runCatching {
            val payload = DesktopStoreData(
                likedSongs = _likedSongs.value.map(DesktopSavedSong::from),
                playlists = _playlists.value,
                recentSongs = _recentSongs.value.map(DesktopSavedSong::from),
                localFolders = _localFolders.value,
            )
            libraryFile.writeText(json.encodeToString(DesktopStoreData.serializer(), payload))
        }
    }
}
