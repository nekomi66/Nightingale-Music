package com.music.nightingale.data.booming

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

@Serializable
data class LocalFilterConfig(
    val whitelistPaths: List<String> = emptyList(),
    val blacklistPaths: List<String> = listOf("Alarms", "Notifications", "Ringtones", "Recordings", "Call"),
    val minDurationSec: Int = 30,
)

data class LocalFolderNode(
    val name: String,
    val path: String,
    val subFolders: List<LocalFolderNode>,
    val songs: List<Song>,
) {
    val totalSongCount: Int
        get() = songs.size + subFolders.sumOf { it.totalSongCount }
}

/**
 * Ported from BoomingMusic (GPL-3.0): Whitelist/Blacklist folder filtering, minimum track
 * duration filter, and hierarchical folder tree builder for local device libraries.
 */
object BoomingLocalFilter {
    private const val PREF_NAME = "nightingale_booming_local_filter"
    private const val KEY_CONFIG = "filter_config"

    private var prefs: SharedPreferences? = null
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _config = MutableStateFlow(LocalFilterConfig())
    val config: StateFlow<LocalFilterConfig> = _config.asStateFlow()

    fun init(context: Context) {
        val store = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        val raw = store.getString(KEY_CONFIG, null)
        if (raw != null) {
            runCatching { json.decodeFromString(LocalFilterConfig.serializer(), raw) }
                .getOrNull()
                ?.let { _config.value = it }
        }
    }

    fun update(transform: (LocalFilterConfig) -> LocalFilterConfig) {
        val next = transform(_config.value)
        _config.value = next
        prefs?.edit()?.putString(KEY_CONFIG, json.encodeToString(LocalFilterConfig.serializer(), next))?.apply()
    }

    fun addBlacklistPath(path: String) = update {
        val clean = path.trim()
        if (clean.isBlank() || clean in it.blacklistPaths) it else it.copy(blacklistPaths = it.blacklistPaths + clean)
    }

    fun removeBlacklistPath(path: String) = update {
        it.copy(blacklistPaths = it.blacklistPaths.filterNot { p -> p == path })
    }

    fun addWhitelistPath(path: String) = update {
        val clean = path.trim()
        if (clean.isBlank() || clean in it.whitelistPaths) it else it.copy(whitelistPaths = it.whitelistPaths + clean)
    }

    fun removeWhitelistPath(path: String) = update {
        it.copy(whitelistPaths = it.whitelistPaths.filterNot { p -> p == path })
    }

    fun setMinDurationSec(seconds: Int) = update {
        it.copy(minDurationSec = seconds.coerceIn(0, 600))
    }

    fun permits(path: String?, durationMs: Long): Boolean {
        val cfg = _config.value
        if (durationMs > 0L && durationMs < cfg.minDurationSec * 1000L) return false
        val normalized = path?.replace('\\', '/')?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isBlank()) return true

        if (cfg.whitelistPaths.isNotEmpty()) {
            val matched = cfg.whitelistPaths.any { rule ->
                val r = rule.replace('\\', '/').lowercase(Locale.ROOT).trim('/')
                r.isNotBlank() && normalized.contains(r)
            }
            if (!matched) return false
        }
        val blocked = cfg.blacklistPaths.any { rule ->
            val r = rule.replace('\\', '/').lowercase(Locale.ROOT).trim('/')
            r.isNotBlank() && (normalized.contains("/$r/") || normalized.endsWith("/$r"))
        }
        return !blocked
    }

    fun filterSongs(songs: List<Song>): List<Song> =
        songs.filter { song -> permits(song.localPath, parseDurationMs(song.durationText)) }

    /** Builds a hierarchical folder tree (BoomingMusic hierarchy view) from local songs. */
    fun buildFolderTree(songs: List<Song>): LocalFolderNode {
        class MutableNode(val name: String, val path: String) {
            val children = LinkedHashMap<String, MutableNode>()
            val songs = mutableListOf<Song>()
            fun freeze(): LocalFolderNode = LocalFolderNode(
                name = name,
                path = path,
                subFolders = children.values.map { it.freeze() }.sortedBy { it.name.lowercase(Locale.ROOT) },
                songs = songs.sortedBy { it.title.lowercase(Locale.ROOT) },
            )
        }

        val root = MutableNode("本地存储", "/")
        for (song in filterSongs(songs)) {
            val parent = song.localPath?.let { File(it).parent } ?: "/Music"
            val segments = parent.replace('\\', '/').split('/').filter { it.isNotBlank() }
            var cursor = root
            var currentPath = ""
            for (seg in segments) {
                currentPath += "/$seg"
                cursor = cursor.children.getOrPut(seg) { MutableNode(seg, currentPath) }
            }
            cursor.songs.add(song)
        }
        return root.freeze()
    }

    private fun parseDurationMs(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.split(':').mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60 + parts[1]) * 1000L
            3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
            else -> 0L
        }
    }
}
