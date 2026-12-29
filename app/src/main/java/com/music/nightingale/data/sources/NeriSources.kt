package com.music.nightingale.data.sources

import com.music.nightingale.data.model.Song
import com.music.nightingale.data.neri.BiliClient
import com.music.nightingale.data.neri.BiliTrack
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.neri.NeteaseCookieStore
import com.music.nightingale.data.neri.NeteaseTrack
import com.music.nightingale.data.neri.SubsonicClient
import com.music.nightingale.data.neri.SubsonicCredentials
import com.music.nightingale.data.neri.SubsonicProfileStore
import com.music.nightingale.data.neri.SubsonicTrack

private fun formatSec(totalSec: Int): String? {
    if (totalSec <= 0) return null
    val m = totalSec / 60
    val s = totalSec % 60
    return "%d:%02d".format(m, s)
}

/**
 * Netease Cloud Music [MusicSource] adapter (ported from NeriPlayer).
 */
class NeteaseSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.NETEASE
    override val displayName: String get() = config.label.ifBlank { SourceKind.NETEASE.label }

    override suspend fun health(): SourceHealth =
        SourceHealth.Ok(
            if (NeteaseCookieStore.isLoggedIn) {
                NeteaseCookieStore.nickname.value?.let { "已登录: $it" } ?: "已登录网易云"
            } else {
                "游客模式可用"
            },
        )

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        // TrackMatcher already builds the title/artist and title-only variants;
        // honour its query instead of repeating the first one on every pass.
        val searchQuery = query.trim()
        return NeteaseClient.searchSongs(searchQuery, limit = limit).map { it.toSong(configId) }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val songId = trackId.toLongOrNull() ?: return null
        val preferredLevel = when (request) {
            StreamRequest.Lossless -> "jymaster"
            StreamRequest.Best -> "exhigh"
            is StreamRequest.Capped -> if (request.maxKbps >= 320) "exhigh" else "standard"
        }
        val resolved = NeteaseClient.resolveStreamUrl(
            songId = songId,
            preferredLevel = preferredLevel,
            allowPreview = false,
        ) ?: return null
        if (resolved.isPreview) return null
        val lossless = resolved.type == "flac" || resolved.level in setOf("jymaster", "hires", "lossless")
        val bitDepth = when {
            lossless && (resolved.level in setOf("jymaster", "hires") || resolved.sampleRateHz >= 88_200) -> 24
            lossless -> 16
            else -> null
        }
        return SourceStream(
            url = resolved.url,
            format = StreamFormat(
                codec = resolved.type.ifBlank { "mp3" },
                kbps = resolved.bitrateKbps.takeIf { it > 0 },
                sampleRateHz = resolved.sampleRateHz.takeIf { it > 0 },
                bitDepth = bitDepth,
            ),
            belowRequest = request == StreamRequest.Lossless && !lossless,
            durationSec = (resolved.durationMs / 1000L).toInt().takeIf { it > 0 },
            isPreview = resolved.isPreview,
        )
    }

    companion object {
        fun NeteaseTrack.toSong(configId: String): Song = Song(
            videoId = SourceRegistry.trackKey(configId, id.toString()),
            title = title,
            artist = artist,
            thumbnailUrl = coverUrl,
            durationText = formatSec((durationMs / 1000L).toInt()),
            albumName = album,
            sourceQuality = when {
                hasLossless -> "LOSSLESS"
                else -> "HIGH"
            },
            sourceHiRes = hasHiRes,
            playbackSource = "网易云音乐",
        )
    }
}

/**
 * Bilibili Music [MusicSource] adapter (ported from NeriPlayer).
 */
class BiliSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.BILIBILI
    override val displayName: String get() = config.label.ifBlank { SourceKind.BILIBILI.label }

    override suspend fun health(): SourceHealth = SourceHealth.Ok("Bilibili 音乐区已就绪")

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        // TrackMatcher already builds the title/artist and title-only variants;
        // honour its query instead of repeating the first one on every pass.
        val searchQuery = query.trim()
        val tracks = BiliClient.searchMusic(searchQuery, limit = limit)
        if (target == null) return tracks.map { it.toSong(configId) }

        val targetTitleLower = target.title.lowercase(java.util.Locale.ROOT)
        val targetArtistTokens = target.artist
            .split('/', ',', '、', '&', '×', 'x', 'X')
            .map { it.trim() }
            .filter { it.length >= 2 }

        return tracks.mapNotNull { track ->
            val rawLower = track.title.lowercase(java.util.Locale.ROOT)
            // Skip covers/karaoke/previews/reactions unless the user explicitly asked for them
            val badKeyword = BILI_NOISE_KEYWORDS.any { kw ->
                rawLower.contains(kw) && !targetTitleLower.contains(kw)
            }
            if (badKeyword) return@mapNotNull null

            val base = track.toSong(configId)
            // Bilibili `author` is usually the UP主 handle rather than the real singer.
            // When the video title itself contains the target artist name, attribute the
            // normalized artist so TrackMatcher accepts genuine full-length Hi-Res mirrors.
            val titleMentionsArtist = targetArtistTokens.any { token ->
                track.title.contains(token, ignoreCase = true)
            }
            val cleanedTitle = if (titleMentionsArtist) {
                track.title
                    .replace(BILI_TAG_BRACKETS, " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { track.title }
            } else {
                track.title
            }
            if (titleMentionsArtist && target.artist.isNotBlank()) {
                base.copy(title = cleanedTitle, artist = target.artist)
            } else {
                base
            }
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val parts = trackId.split('#')
        val bvid = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val cid = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        val preferLossless = request == StreamRequest.Lossless
        val resolved = BiliClient.resolveAudioStream(bvid, cid, preferLossless) ?: return null
        if (resolved.isPreview) return null
        return SourceStream(
            url = resolved.url,
            fallbackUrls = resolved.fallbackUrls,
            format = StreamFormat(
                codec = resolved.codec,
                kbps = (resolved.bandwidth / 1000L).toInt().takeIf { it > 0 },
                sampleRateHz = resolved.sampleRateHz,
                bitDepth = if (resolved.isLossless) 24 else null,
            ),
            headers = resolved.headers,
            belowRequest = preferLossless && !resolved.isLossless,
            durationSec = resolved.durationSec.takeIf { it > 0 },
            isPreview = resolved.isPreview,
        )
    }

    companion object {
        private val BILI_NOISE_KEYWORDS = listOf(
            "翻唱", "伴奏", "消音", "鬼畜", "教学", "教程", "试听", "片段",
            "预告", "反应", "reaction", "cover", "karaoke", "instrumental",
            "ktv", "钢琴版", "吉他版", "纯音乐", "钢琴", "吉他", "改编", "编曲", "八音盒",
            "piano", "rearrange", "arrange", "arrangement", "musicbox", "music box",
            "off vocal", "offvocal", "acoustic", "remix", "ピアノ", "アレンジ",
            "sped up", "0.8x", "1.2x", "降调", "升调",
        )
        private val BILI_TAG_BRACKETS = Regex("""[\[【(（](?:[^\]】)）]{0,18}(?:hi-?res|flac|无损|音质|歌词|mv|动态|4k|1080p|杜比|全景声)[^\]】)）]{0,18})[\]】)）]""", RegexOption.IGNORE_CASE)

        fun BiliTrack.toSong(configId: String): Song {
            val rawId = if (cid > 0L) "$bvid#$cid" else bvid
            return Song(
                videoId = SourceRegistry.trackKey(configId, rawId),
                title = title,
                artist = artist,
                thumbnailUrl = coverUrl,
                durationText = formatSec(durationSec),
                albumName = "Bilibili 音乐",
                sourceQuality = "HIGH",
                playbackSource = "Bilibili 音乐",
            )
        }
    }
}

/**
 * Navidrome / OpenSubsonic [MusicSource] adapter (ported from NeriPlayer).
 */
class SubsonicSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.SUBSONIC
    override val displayName: String get() = config.label.ifBlank { SourceKind.SUBSONIC.label }

    private fun credentials(): SubsonicCredentials? =
        SubsonicProfileStore.get(configId) ?: config.baseUrl.takeIf { it.isNotBlank() }?.let {
            SubsonicCredentials(serverUrl = it, username = "", password = "")
        }

    override suspend fun health(): SourceHealth {
        val creds = credentials() ?: return SourceHealth.Rejected("请配置服务器地址与账号")
        return if (SubsonicClient.ping(creds)) {
            SourceHealth.Ok("Navidrome / OpenSubsonic 已连接")
        } else {
            SourceHealth.Unreachable("无法连接到服务器")
        }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        val creds = credentials() ?: return emptyList()
        // TrackMatcher already builds the title/artist and title-only variants;
        // honour its query instead of repeating the first one on every pass.
        val searchQuery = query.trim()
        return SubsonicClient.searchSongs(creds, searchQuery, limit).map { it.toSong(configId, creds) }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val creds = credentials() ?: return null
        val url = SubsonicClient.streamUrl(creds, trackId, raw = request == StreamRequest.Lossless) ?: return null
        return SourceStream(
            url = url,
            format = StreamFormat(codec = if (request == StreamRequest.Lossless) "flac" else "aac"),
        )
    }

    companion object {
        fun SubsonicTrack.toSong(configId: String, creds: SubsonicCredentials): Song {
            val cover = coverArtId?.let { SubsonicClient.coverArtUrl(creds, it) }
            val isFlac = suffix.equals("flac", ignoreCase = true) || suffix.equals("wav", ignoreCase = true)
            return Song(
                videoId = SourceRegistry.trackKey(configId, id),
                title = title,
                artist = artist,
                thumbnailUrl = cover,
                durationText = formatSec(durationSec),
                albumName = album,
                sourceQuality = if (isFlac) "LOSSLESS" else "HIGH",
                playbackSource = "Navidrome",
            )
        }
    }
}

/**
 * Kugou Music Concept Edition (酷狗音乐概念版) [MusicSource] adapter.
 */
class KugouConceptSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.KUGOU_CONCEPT
    override val displayName: String get() = config.label.ifBlank { SourceKind.KUGOU_CONCEPT.label }

    override suspend fun health(): SourceHealth {
        val st = com.music.nightingale.data.domestic.KugouConceptStore.state.value
        return SourceHealth.Ok(
            if (st.isLoggedIn) {
                val vip = if (st.vipType > 0) " · 概念版VIP" else ""
                "已登录 ${st.nickname.ifBlank { st.userid }}$vip"
            } else {
                "未登录：仅免费曲目可播；登录并领取每日VIP后可播VIP曲"
            },
        )
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        // TrackMatcher already builds the title/artist and title-only variants;
        // honour its query instead of repeating the first one on every pass.
        val searchQuery = query.trim()
        val store = com.music.nightingale.data.domestic.KugouConceptStore.state.value
        val canPlayVip = store.isLoggedIn && store.vipType > 0
        return com.music.nightingale.data.domestic.KugouConceptClient.searchSongs(searchQuery, limit)
            .filter { canPlayVip || (!it.vipRequired && !it.trialOnly) }
            .map { it.toSong(configId) }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val parts = trackId.split('|')
        val hash = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val albumId = parts.getOrNull(1) ?: "0"
        val albumAudioId = parts.getOrNull(2) ?: "0"
        val sqHash = parts.getOrNull(3)?.takeIf { it.isNotBlank() }
        val hqHash = parts.getOrNull(4)?.takeIf { it.isNotBlank() }
        val preferLossless = request == StreamRequest.Lossless
        val resolved = com.music.nightingale.data.domestic.KugouConceptClient.resolveStreamUrl(
            hash = hash,
            albumId = albumId,
            albumAudioId = albumAudioId,
            preferLossless = preferLossless,
            sqHash = sqHash,
            hqHash = hqHash,
            maxKbps = (request as? StreamRequest.Capped)?.maxKbps,
        ) ?: return null
        if (resolved.isPreview) return null
        return SourceStream(
            url = resolved.url,
            fallbackUrls = resolved.fallbackUrls,
            format = StreamFormat(
                codec = resolved.codec,
                kbps = resolved.bitrateKbps.takeIf { it > 0 },
                bitDepth = if (resolved.isLossless) 16 else null,
            ),
            headers = com.music.nightingale.data.domestic.KugouConceptClient.streamHeaders(),
            belowRequest = preferLossless && !resolved.isLossless,
            durationSec = resolved.durationSec.takeIf { it > 0 },
            isPreview = resolved.isPreview,
        )
    }

    companion object {
        fun com.music.nightingale.data.domestic.KugouTrack.toSong(configId: String): Song {
            val rawId = "$hash|$albumId|$albumAudioId|${sqHash.orEmpty()}|${hqHash.orEmpty()}"
            return Song(
                videoId = SourceRegistry.trackKey(configId, rawId),
                title = title,
                artist = artist,
                thumbnailUrl = coverUrl,
                durationText = formatSec(durationSec),
                albumName = album,
                sourceQuality = if (!sqHash.isNullOrBlank()) "LOSSLESS" else "HIGH",
                playbackSource = "酷狗概念版",
            )
        }
    }
}

/**
 * Soda Music (汽水音乐 / ByteDance Luna) [MusicSource] adapter.
 */
class SodaMusicSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.QISHUI
    override val displayName: String get() = config.label.ifBlank { SourceKind.QISHUI.label }

    override suspend fun health(): SourceHealth {
        val loggedIn = com.music.nightingale.data.domestic.SodaMusicStore.isLoggedIn
        return SourceHealth.Ok(
            if (loggedIn) {
                "汽水已登录；可访问个人歌单，播放使用公开 H5 音轨（通常为 AAC/M4A，试听按实际时长识别）"
            } else {
                "汽水推荐流和搜索可匿名使用；扫码登录后可访问个人歌单，完整播放以公开 H5 音轨为准"
            },
        )
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        // TrackMatcher already builds the title/artist and title-only variants;
        // honour its query instead of repeating the first one on every pass.
        val searchQuery = query.trim()
        return com.music.nightingale.data.domestic.SodaMusicClient.searchTracks(searchQuery, limit)
            .map { it.toSong(configId) }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val parts = trackId.split('|')
        val id = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val title = parts.getOrNull(1).orEmpty()
        val artist = parts.getOrNull(2).orEmpty()
        val preferLossless = request == StreamRequest.Lossless
        val resolved = com.music.nightingale.data.domestic.SodaMusicClient.resolveStream(
            trackId = id,
            fallbackTitle = title,
            fallbackArtist = artist,
            preferLossless = preferLossless,
        ) ?: return null
        if (resolved.isPreview) return null
        return SourceStream(
            url = resolved.url,
            format = StreamFormat(
                codec = resolved.codec,
                kbps = resolved.bitrateKbps.takeIf { it > 0 },
                bitDepth = if (resolved.isLossless) 16 else null,
            ),
            headers = com.music.nightingale.data.domestic.SodaMusicClient.streamHeaders(),
            belowRequest = preferLossless && !resolved.isLossless,
            durationSec = resolved.durationSec.takeIf { it > 0 },
            isPreview = resolved.isPreview,
        )
    }

    companion object {
        fun com.music.nightingale.data.domestic.SodaTrack.toSong(configId: String): Song {
            val safeTitle = title.replace("|", " ")
            val safeArtist = artist.replace("|", " ")
            val rawId = "$id|$safeTitle|$safeArtist"
            return Song(
                videoId = SourceRegistry.trackKey(configId, rawId),
                title = title,
                artist = artist,
                thumbnailUrl = coverUrl,
                durationText = formatSec((durationMs / 1000L).toInt()),
                albumName = album,
                sourceQuality = "HIGH",
                playbackSource = "汽水音乐",
            )
        }
    }
}

/**
 * Kuwo Music (酷我音乐) [MusicSource] adapter.
 */
class KuwoSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.KUWO
    override val displayName: String get() = config.label.ifBlank { SourceKind.KUWO.label }

    override suspend fun health(): SourceHealth =
        SourceHealth.Ok("酷我音乐已就绪；免登录支持搜索、多档音质（FLAC / 320k / 128k）与同步歌词")

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        val searchQuery = query.trim()
        if (searchQuery.isEmpty()) return emptyList()
        return com.music.nightingale.data.domestic.KuwoMusicClient.searchSongs(searchQuery, limit)
            .map { it.toSong(configId) }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val rid = trackId.substringBefore('|').trim()
        if (rid.isEmpty()) return null
        val preferLossless = request == StreamRequest.Lossless
        val maxKbps = when (request) {
            is StreamRequest.Capped -> request.maxKbps
            else -> Int.MAX_VALUE
        }
        val resolved = com.music.nightingale.data.domestic.KuwoMusicClient.resolveStreamUrl(
            rid = rid,
            preferLossless = preferLossless,
            maxKbps = maxKbps,
        ) ?: return null
        if (resolved.isPreview) return null
        val isLossless = resolved.format.equals("flac", ignoreCase = true) || resolved.bitrateKbps >= 900
        return SourceStream(
            url = resolved.url,
            format = StreamFormat(
                codec = resolved.format.uppercase(),
                kbps = resolved.bitrateKbps.takeIf { it > 0 },
                bitDepth = if (isLossless) 16 else null,
            ),
            headers = com.music.nightingale.data.domestic.KuwoMusicClient.streamHeaders(),
            belowRequest = preferLossless && !isLossless,
            durationSec = resolved.durationSec.takeIf { it > 0 },
            isPreview = resolved.isPreview,
            fallbackUrls = resolved.fallbackUrls,
        )
    }

    companion object {
        fun com.music.nightingale.data.domestic.KuwoTrack.toSong(configId: String): Song = Song(
            videoId = SourceRegistry.trackKey(configId, rid),
            title = title,
            artist = artist,
            thumbnailUrl = coverUrl,
            durationText = formatSec(durationSec),
            albumName = album,
            sourceQuality = if (hasLossless) "LOSSLESS" else "HIGH",
            playbackSource = "酷我音乐",
        )
    }
}
