package com.music.nightingale.ui.player

import android.content.Context
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.music.nightingale.data.Http
import com.music.nightingale.data.TrackLog
import com.music.nightingale.data.innertube.InnerTubeXResolver
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.settings.AppSettings
import com.music.nightingale.playback.ChunkedDataSource
import com.music.nightingale.playback.MusicOnlyPlayback
import com.music.nightingale.playback.toSong
import com.music.nightingale.ui.rememberIsForeground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A music video's picture, the way the web player's videoDeck plays one: a
 * second ExoPlayer, video only and silent, held to the main player's clock.
 *
 * The audio is untouched — it stays in [com.music.nightingale.playback.PlaybackService]
 * with everything that runs on it (the cache, the EQ, crossfade, Listen
 * Together) — and stays the clock. The picture follows it: its rate nudged a
 * few percent for small drift, a seek for a large one. It streams only while a
 * surface wants it, so a music video playing with the screen off or the player
 * shut costs no more data than the song.
 *
 * Surfaces take turns holding the one decoder, the last one mounted in front —
 * the full player over the mini player, the landscape player over either — as
 * only one of them is ever on screen at a time.
 */
@OptIn(UnstableApi::class)
object MusicVideoEngine {

    private const val TAG = "MusicVideo"

    /** Past this the picture jumps to the audio; under it, its rate is nudged smoothly. */
    private const val SEEK_DRIFT_MS = 900L
    private const val IGNORE_DRIFT_MS = 60L
    private const val SYNC_EVERY_MS = 250L

    /** No second seek inside this, while the first is still landing. */
    private const val SEEK_COOLDOWN_MS = 3_000L

    /** How long the picture outlives its last surface: a rotation, a sheet reopened. */
    private const val RELEASE_GRACE_MS = 4_000L

    /** Bounded ranges, for the same reason as the audio — see [ChunkedDataSource]. */
    private const val CHUNK_BYTES = 1L * 1024 * 1024

    /** A googlevideo URL lives about six hours; a resolved stream is reused well inside that. */
    private const val STREAM_TTL_MS = 60 * 60 * 1000L

    private val scope = MainScope()

    private var controller: Player? = null
    private var player: ExoPlayer? = null
    private class Surface(val view: TextureView, val priority: Int)

    private val surfaces = ArrayList<Surface>()

    /** The surface in front: the highest priority, the latest of equals. */
    private fun top(): TextureView? = surfaces.lastOrNull { s -> surfaces.none { it.priority > s.priority } }?.view

    /** The video loaded (or loading) into [player]. */
    private var loadedId: String? = null
    private var loadJob: Job? = null
    private var syncJob: Job? = null
    private var releaseJob: Job? = null
    private var lastSeekAt = 0L
    private var seekStartedAt = 0L

    /** How far ahead of the audio a seek is aimed: what the last one took to land. */
    private var seekLeadMs = 250L

    /** Resolved streams by video: the stream, the height it was asked at, and when. */
    private val streams = LinkedHashMap<String, Triple<InnerTubeXResolver.VideoStream, Int, Long>>()

    /**
     * Tracks with no picture to show, so a track change back to one doesn't ask
     * again — until the session changes, which can open an age gate.
     */
    private val noPicture = HashSet<String>()

    /** Videos the age gate stopped, asked as age-restricted from the start. */
    private val ageGated = HashSet<String>()

    /** Clients whose picture googlevideo refused mid-playback, by video. */
    private val refused = HashMap<String, MutableSet<String>>()

    /** The client that minted the loaded picture, for [refused]. */
    private var loadedProfile: String? = null

    init {
        // Signing in is what opens an age gate, so every "no picture" verdict
        // and every URL minted for the old session is owed a fresh ask.
        scope.launch {
            InnerTubeXResolver.sessionGeneration.drop(1).collect {
                noPicture.clear()
                streams.clear()
                refused.clear()
                refresh()
            }
        }
        scope.launch {
            AppSettings.preferMusicOnly.drop(1).collect { refresh() }
        }
    }

    private val _shownVideoId = MutableStateFlow<String?>(null)

    /** The video whose frames are on screen now, once its first one has landed. */
    val shownVideoId: StateFlow<String?> = _shownVideoId.asStateFlow()

    private val _frameOn = MutableStateFlow<TextureView?>(null)

    /** The surface the last frame was drawn to. */
    internal val frameOn: StateFlow<TextureView?> = _frameOn.asStateFlow()

    private val _quality = MutableStateFlow(MusicVideoQualityUi())

    /** The heights the loaded video offers, the held one, and the one on screen. */
    val quality: StateFlow<MusicVideoQualityUi> = _quality.asStateFlow()

    private var prefs: android.content.SharedPreferences? = null

    /** What the loaded stream was asked for, so a failed high one can step down once. */
    private var loadedCap = 0

    /** Videos whose held height wouldn't decode here, played at [AUTO_HEIGHT] instead. */
    private val stepDown = HashSet<String>()

    private val _playing = MutableStateFlow(false)

    /** Whether the audio the picture follows is playing — what keeps the screen awake. */
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    private val _aspect = MutableStateFlow(16f / 9f)

    /** The picture's width over its height. */
    val aspect: StateFlow<Float> = _aspect.asStateFlow()

    private val controllerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = refresh()
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _playing.value = isPlaying
            sync()
        }
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = sync()
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            // A seek on the audio: follow it at once rather than on the next tick.
            lastSeekAt = 0L
            sync()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            _frameOn.value = top()
            _shownVideoId.value = loadedId
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            val width = videoSize.width * videoSize.pixelWidthHeightRatio
            if (width > 0f && videoSize.height > 0) {
                _aspect.value = width / videoSize.height
                _quality.value = _quality.value.copy(activeHeight = videoSize.height)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && seekStartedAt > 0L) {
                val took = System.currentTimeMillis() - seekStartedAt
                seekLeadMs = ((seekLeadMs + took) / 2).coerceIn(0L, 1_500L)
                seekStartedAt = 0L
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = loadedId ?: return
            TrackLog.w(TAG, "video: playback failed at ${loadedCap}p (${error.errorCodeName})", about = id)
            streams.remove(id)
            // googlevideo turned this client's URL away: the next client in
            // InnerTubeX's catalog gets a turn, as the audio's probe does.
            val profile = loadedProfile
            if (profile != null && isRefusal(error)) {
                val skip = refused.getOrPut(id) { HashSet() }
                if (skip.add(profile) && skip.size <= MAX_REFUSED_CLIENTS) {
                    TrackLog.w(TAG, "video: $profile refused; asking the next client", about = id)
                    InnerTubeXResolver.onVideoRefused()
                    load(id)
                    return
                }
            }
            // Above 1080p YouTube serves VP9 and AV1, which not every phone
            // decodes: one more try on the H.264 ladder before giving up.
            if (loadedCap > AUTO_HEIGHT && stepDown.add(id)) {
                load(id)
                return
            }
            noPicture += id
            unload()
        }
    }

    /** The app's MediaController, whose position the picture follows. Main thread. */
    fun attach(controller: Player?) {
        if (this.controller === controller) return
        this.controller?.removeListener(controllerListener)
        this.controller = controller
        controller?.addListener(controllerListener)
        _playing.value = controller?.isPlaying == true
        refresh()
    }

    /**
     * Puts the picture on [view] until the returned release is called, unless
     * a surface of higher [priority] holds it — the full player's outranks the
     * mini player's, whichever was mounted last. Main thread.
     */
    internal fun claim(view: TextureView, priority: Int): () -> Unit {
        releaseJob?.cancel()
        surfaces.removeAll { it.view === view }
        surfaces += Surface(view, priority)
        val app = view.context.applicationContext
        if (prefs == null) {
            prefs = app.getSharedPreferences("music_video", Context.MODE_PRIVATE).also { stored ->
                val held = stored.getInt(KEY_QUALITY, 0).takeIf { it > 0 }
                _quality.value = _quality.value.copy(held = held)
            }
        }
        val exo = ensurePlayer(app)
        if (top() === view) {
            _frameOn.value = null
            exo.setVideoTextureView(view)
            repaint()
        }
        refresh()
        return release@{
            val wasTop = top() === view
            surfaces.removeAll { it.view === view }
            if (!wasTop) return@release
            if (_frameOn.value === view) _frameOn.value = null
            val next = top()
            if (next != null) {
                exo.setVideoTextureView(next)
                repaint()
            } else {
                exo.clearVideoTextureView(view)
                releaseJob = scope.launch {
                    delay(RELEASE_GRACE_MS)
                    if (surfaces.isEmpty()) unload()
                }
            }
        }
    }

    private fun ensurePlayer(context: Context): ExoPlayer = player ?: ExoPlayer.Builder(context)
        .setLoadControl(
            androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    15_000, // minBufferMs
                    45_000, // maxBufferMs
                    1_500,  // bufferForPlaybackMs
                    3_000,  // bufferForPlaybackAfterRebufferMs
                )
                .build(),
        )
        .build()
        .apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
            addListener(playerListener)
        }
        .also { player = it }

    /** A paused decoder handed a new surface draws nothing until asked to. */
    private fun repaint() {
        val exo = player ?: return
        if (!exo.playWhenReady && exo.playbackState != Player.STATE_IDLE) {
            exo.seekTo(exo.currentPosition)
        }
    }

    /** The track the picture should be of: the controller's, when picture is enabled. */
    private fun wanted(): Song? {
        val song = controller?.currentMediaItem?.toSong() ?: return null
        return song.takeIf {
            it.videoId !in noPicture && MusicOnlyPlayback.showsPicture(it.videoId)
        }
    }

    private fun refresh() {
        val song = if (surfaces.isEmpty()) null else wanted()
        if (song == null) {
            // The picture is kept through the grace period after its last
            // surface goes; a track change to one with none drops it now.
            if (surfaces.isNotEmpty() || wanted()?.videoId != loadedId) unload()
            return
        }
        if (song.videoId == loadedId) {
            startSync()
            return
        }
        load(song.videoId)
    }

    /**
     * Holds the picture at [height] from now on, or lets it choose with null —
     * the web player's quality box. The playing video reloads at once, at the
     * moment the audio is at.
     */
    fun setQuality(height: Int?) {
        prefs?.edit()?.apply {
            if (height == null) remove(KEY_QUALITY) else putInt(KEY_QUALITY, height)
        }?.apply()
        _quality.value = _quality.value.copy(held = height)
        val id = loadedId ?: return
        streams.remove(id)
        stepDown.remove(id)
        load(id)
    }

    /** The height asked for: the held one, else what Auto opens at for this connection. */
    private fun capFor(videoId: String): Int {
        val metered = AppSettings.meteredConnection.value == true
        val auto = if (metered) METERED_HEIGHT else AUTO_HEIGHT
        val held = _quality.value.held ?: return auto
        return if (videoId in stepDown) minOf(held, AUTO_HEIGHT) else held
    }

    /** A refusal from googlevideo itself, as opposed to a decoder or network failure. */
    private fun isRefusal(error: PlaybackException): Boolean =
        generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .any { it.responseCode in REFUSAL_CODES }

    private val mvHttpClient by lazy {
        Http.client.newBuilder()
            .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /** Clears failure marker for [videoId] and refreshes without destroying a still-valid cached stream. */
    fun retry(videoId: String, forceEvict: Boolean = false) {
        noPicture.remove(videoId)
        if (forceEvict) streams.remove(videoId)
        if (loadedId == videoId) loadedId = null
        refresh()
    }

    /** Opportunistically warms the MV stream cache off the main thread so switching to video is instant. */
    fun prefetch(song: Song) {
        val id = song.videoId
        if (id.isBlank() || song.localUri != null) return
        val cap = capFor(id)
        if (cachedStream(id, cap) != null || id in noPicture) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                resolve(song, cap)?.also { stream ->
                    streams[id] = Triple(stream, cap, System.currentTimeMillis())
                }
            }
        }
    }

    /**
     * Resolves a domestic MV MP4 stream in parallel: races Netease official MV API
     * (direct mvId lookup or search) concurrently with Bilibili MV stream (reusing existing bvid if present).
     */
    private suspend fun resolve(song: Song, cap: Int): InnerTubeXResolver.VideoStream? =
        kotlinx.coroutines.coroutineScope {
            val artist = song.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() } ?: song.artist
            val keyword = listOf(song.title, artist)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .trim()
            if (keyword.isBlank()) return@coroutineScope null

            val neteaseDef = async(Dispatchers.IO) { resolveNeteaseMv(song, keyword, cap) }
            val biliDef = async(Dispatchers.IO) { resolveBilibiliMv(song, keyword) }

            // Prefer official Netease MV if it responds promptly; fall back to Bilibili immediately on miss.
            val ne = kotlinx.coroutines.withTimeoutOrNull(3_200L) { neteaseDef.await() }
            if (ne != null) {
                biliDef.cancel()
                return@coroutineScope ne
            }
            val bili = kotlinx.coroutines.withTimeoutOrNull(4_500L) { biliDef.await() }
            if (bili != null) {
                neteaseDef.cancel()
                return@coroutineScope bili
            }
            kotlinx.coroutines.withTimeoutOrNull(1_500L) { neteaseDef.await() }
        }

    private val MV_NOISE_WORDS = listOf(
        "翻唱", "cover", "reaction", "反应", "解说", "合集", "串烧", "联唱",
        "教程", "教学", "鬼畜", "游戏", "剪辑", "混剪", "伴奏", "卡拉ok",
        "ktv", "试听", "dj", "片段", "直播", "饭拍", "钢琴", "吉他", "舞蹈", "翻跳",
    )

    private val MV_OFFICIAL_WORDS = listOf(
        "官方mv", "official mv", "official music video", "music video",
        "官方版", "完整版", "原版", "mv", "4k", "1080p",
    )

    private fun normalizeMvText(raw: String): String =
        raw.replace(Regex("<[^>]+>"), " ")
            .lowercase(java.util.Locale.ROOT)
            .replace(Regex("""[（(\[【《][^）)\]】》]*[）)\]】》]"""), " ")
            .replace(Regex("""[^\p{L}\p{Nd}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun scoreMvCandidate(
        song: Song,
        candTitleRaw: String,
        candArtistRaw: String,
        candDurationMs: Long,
        isBilibili: Boolean,
    ): Int? {
        val candTitlePlain = candTitleRaw.replace(Regex("<[^>]+>"), " ")
        val wantTitle = normalizeMvText(song.title)
        val candTitle = normalizeMvText(candTitlePlain)
        if (wantTitle.isBlank() || candTitle.isBlank()) return null

        val rawLower = candTitlePlain.lowercase(java.util.Locale.ROOT)
        val wantLower = song.title.lowercase(java.util.Locale.ROOT)
        val candFullLower = "$rawLower ${candArtistRaw.lowercase(java.util.Locale.ROOT)}"

        // Title match gate: candidate must contain the core song title
        var score = when {
            candTitle == wantTitle -> 60
            candTitle.contains(wantTitle) -> 45
            rawLower.contains(wantTitle) -> 38
            wantTitle.length >= 4 && wantTitle.contains(candTitle) && candTitle.length >= 2 -> 25
            else -> return null
        }

        // Artist match gate: on Bilibili the singer is usually in the video title, not the UP author
        val wantArtists = song.artist.split(Regex("""\s*(?:,|/|、|&|\+|×|\bx\b|\bfeat\.?\b|\bft\.?\b)\s*""", RegexOption.IGNORE_CASE))
            .map(::normalizeMvText)
            .filter { it.isNotBlank() }
        val candArtistNorm = normalizeMvText(candArtistRaw)
        if (wantArtists.isNotEmpty()) {
            val matched = wantArtists.any { a ->
                candArtistNorm.contains(a) || a.contains(candArtistNorm).and(candArtistNorm.length >= 2) ||
                    (isBilibili && (candTitle.contains(a) || candFullLower.contains(a)))
            }
            if (!matched) return null
            score += 35
        }

        // Penalize non-MV junk unless the song itself explicitly asks for it
        for (noise in MV_NOISE_WORDS) {
            if (candFullLower.contains(noise) && !wantLower.contains(noise)) {
                score -= 38
            }
        }

        // Reward official MV markers
        if (MV_OFFICIAL_WORDS.any { candFullLower.contains(it) }) {
            score += 18
        }

        // Duration verification: reject clips (< 45s) and long compilations (> 2.5x or > 12 min)
        val wantDurMs = parseBiliDurationMs(song.durationText.orEmpty())
        if (candDurationMs > 0L) {
            if (candDurationMs < 45_000L) return null
            if (wantDurMs > 0L) {
                val ratio = candDurationMs.toDouble() / wantDurMs.toDouble()
                val diffMs = kotlin.math.abs(candDurationMs - wantDurMs)
                when {
                    diffMs <= 15_000L -> score += 25
                    diffMs <= 45_000L -> score += 12
                    ratio in 0.65..1.85 -> score += 0
                    ratio > 2.4 || candDurationMs > 12 * 60_000L -> return null
                    else -> score -= 25
                }
            } else if (candDurationMs > 12 * 60_000L) {
                return null
            }
        }

        return score.takeIf { it >= 55 }
    }

    private suspend fun resolveNeteaseMv(
        song: Song,
        keyword: String,
        cap: Int,
    ): InnerTubeXResolver.VideoStream? = runCatching {
        val parsed = com.music.nightingale.data.sources.SourceRegistry.parseTrackKey(song.videoId)
        var mvId = 0L
        // Fast path: if this is a Netease song, check its own official mvId directly first
        if (parsed != null &&
            com.music.nightingale.data.sources.SourceRegistry.config(parsed.first)?.kind ==
            com.music.nightingale.data.sources.SourceKind.NETEASE
        ) {
            val neSongId = parsed.second.toLongOrNull()
            if (neSongId != null) {
                val detail = kotlinx.coroutines.withTimeoutOrNull(2_000L) {
                    com.music.nightingale.data.neri.NeteaseClient.getSongDetail(neSongId)
                }
                mvId = detail?.mvId ?: 0L
            }
        }
        if (mvId <= 0L) {
            val encoded = java.net.URLEncoder.encode(keyword, "UTF-8")
            val searchReq = okhttp3.Request.Builder()
                .url("https://music.163.com/api/search/get?type=1004&s=$encoded&limit=8")
                .header("Referer", "https://music.163.com/")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .build()
            val searchBody = mvHttpClient.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body.string()
            }
            val mvs = org.json.JSONObject(searchBody).optJSONObject("result")?.optJSONArray("mvs")
                ?: return@runCatching null
            var bestId = 0L
            var bestScore = Int.MIN_VALUE
            for (i in 0 until minOf(mvs.length(), 8)) {
                val obj = mvs.optJSONObject(i) ?: continue
                val id = obj.optLong("id", 0L)
                if (id <= 0L) continue
                val name = obj.optString("name")
                val artistName = obj.optString("artistName")
                val durMs = obj.optLong("duration", 0L)
                val s = scoreMvCandidate(song, name, artistName, durMs, isBilibili = false) ?: continue
                if (s > bestScore) {
                    bestScore = s
                    bestId = id
                }
            }
            mvId = bestId
        }
        if (mvId <= 0L) return@runCatching null

        val detailReq = okhttp3.Request.Builder()
            .url("https://music.163.com/api/mv/detail?id=$mvId&type=mp4")
            .header("Referer", "https://music.163.com/")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .build()
        val detailBody = mvHttpClient.newCall(detailReq).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body.string()
        }
        val brs = org.json.JSONObject(detailBody).optJSONObject("data")?.optJSONObject("brs")
            ?: return@runCatching null
        val available = listOf(1080, 720, 480, 240).mapNotNull { h ->
            val u = brs.optString(h.toString()).trim()
            if (u.startsWith("http")) h to u.replaceFirst("http://", "https://") else null
        }
        if (available.isEmpty()) return@runCatching null
        val chosen = available.firstOrNull { it.first <= cap } ?: available.last()
        val height = chosen.first
        InnerTubeXResolver.VideoStream(
            videoId = song.videoId,
            url = chosen.second,
            width = (height * 16) / 9,
            height = height,
            mimeType = "video/mp4",
            headers = mapOf(
                "Referer" to "https://music.163.com/",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            ),
            heights = available.map { it.first },
            profileId = "netease_mv",
        )
    }.getOrNull()

    private fun parseBiliDurationMs(raw: String): Long {
        val parts = raw.trim().split(':').mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }
    }

    private suspend fun resolveBilibiliMv(song: Song, keyword: String): InnerTubeXResolver.VideoStream? = runCatching {
        val cookieHeader = com.music.nightingale.data.neri.BiliCookieStore.effectiveCookieHeader()
            .ifBlank { "buvid3=${java.util.UUID.randomUUID()}infoc" }

        // Fast path: reuse existing bvid/cid when this track already comes from Bilibili
        var bvid = ""
        var cid = 0L
        val parsed = com.music.nightingale.data.sources.SourceRegistry.parseTrackKey(song.videoId)
        if (parsed != null &&
            com.music.nightingale.data.sources.SourceRegistry.config(parsed.first)?.kind ==
            com.music.nightingale.data.sources.SourceKind.BILIBILI
        ) {
            val parts = parsed.second.split('#')
            bvid = parts.getOrNull(0).orEmpty()
            cid = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        }

        if (bvid.isBlank()) {
            val biliHits = kotlinx.coroutines.withTimeoutOrNull(2_800L) {
                com.music.nightingale.data.neri.BiliClient.searchMusic("$keyword MV", limit = 8)
            }.orEmpty()
            val bestHit = biliHits.mapNotNull { hit ->
                val s = scoreMvCandidate(
                    song = song,
                    candTitleRaw = hit.title,
                    candArtistRaw = hit.artist,
                    candDurationMs = hit.durationSec * 1000L,
                    isBilibili = true,
                ) ?: return@mapNotNull null
                s to hit
            }.maxByOrNull { it.first }?.second
            if (bestHit != null) {
                bvid = bestHit.bvid
                cid = bestHit.cid
            } else {
                val encoded = java.net.URLEncoder.encode("$keyword MV", "UTF-8")
                val searchReq = okhttp3.Request.Builder()
                    .url("https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=$encoded&page=1")
                    .header("Referer", "https://www.bilibili.com/")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Cookie", cookieHeader)
                    .build()
                val searchBody = mvHttpClient.newCall(searchReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    resp.body.string()
                }
                val results = org.json.JSONObject(searchBody)
                    .optJSONObject("data")?.optJSONArray("result") ?: return@runCatching null
                var bestBvid = ""
                var bestScore = Int.MIN_VALUE
                for (i in 0 until minOf(results.length(), 10)) {
                    val item = results.optJSONObject(i) ?: continue
                    val candBvid = item.optString("bvid")
                    if (candBvid.isBlank()) continue
                    val candTitle = item.optString("title")
                    val candAuthor = item.optString("author")
                    val candDurMs = parseBiliDurationMs(item.optString("duration"))
                    val s = scoreMvCandidate(song, candTitle, candAuthor, candDurMs, isBilibili = true) ?: continue
                    if (s > bestScore) {
                        bestScore = s
                        bestBvid = candBvid
                    }
                }
                bvid = bestBvid
            }
        }
        if (bvid.isBlank()) return@runCatching null

        if (cid <= 0L) {
            val viewReq = okhttp3.Request.Builder()
                .url("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
                .header("Referer", "https://www.bilibili.com/")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Cookie", cookieHeader)
                .build()
            val viewBody = mvHttpClient.newCall(viewReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body.string()
            }
            cid = org.json.JSONObject(viewBody).optJSONObject("data")?.optLong("cid", 0L) ?: 0L
        }
        if (cid <= 0L) return@runCatching null

        val playReq = okhttp3.Request.Builder()
            .url("https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&qn=64&fnval=1&platform=html5&high_quality=1")
            .header("Referer", "https://www.bilibili.com/")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .header("Cookie", cookieHeader)
            .build()
        val playBody = mvHttpClient.newCall(playReq).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body.string()
        }
        val durl = org.json.JSONObject(playBody)
            .optJSONObject("data")?.optJSONArray("durl") ?: return@runCatching null
        if (durl.length() == 0) return@runCatching null
        val mp4Url = durl.optJSONObject(0)?.optString("url").orEmpty().trim()
        if (!mp4Url.startsWith("http")) return@runCatching null

        InnerTubeXResolver.VideoStream(
            videoId = song.videoId,
            url = mp4Url.replaceFirst("http://", "https://"),
            width = 1280,
            height = 720,
            mimeType = "video/mp4",
            headers = mapOf(
                "Referer" to "https://www.bilibili.com/",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            ),
            heights = listOf(720),
            profileId = "bilibili_mv",
        )
    }.getOrNull()

    private fun load(videoId: String) {
        unload()
        val currentSong = controller?.currentMediaItem?.toSong() ?: return
        loadedId = videoId
        val cap = capFor(videoId)
        loadedCap = cap
        loadJob = scope.launch {
            val stream = try {
                cachedStream(videoId, cap)
                    ?: resolve(currentSong, cap)?.also { streams[videoId] = Triple(it, cap, System.currentTimeMillis()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TrackLog.w(TAG, "video: couldn't resolve the picture: ${e.message}", about = videoId)
                if (loadedId == videoId) loadedId = null
                return@launch
            }
            if (loadedId != videoId) return@launch
            if (stream == null || stream.aspect < MIN_VIDEO_ASPECT) {
                noPicture += videoId
                loadedId = null
                return@launch
            }
            val exo = player ?: return@launch
            val upstream = OkHttpDataSource.Factory(Http.client)
                .setDefaultRequestProperties(stream.headers)
            val isDomesticMp4 = stream.profileId == "netease_mv" || stream.profileId == "bilibili_mv"
            val dataSourceFactory = if (isDomesticMp4) {
                upstream
            } else {
                ChunkedDataSource.Factory(upstream, CHUNK_BYTES)
            }
            val source = ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(stream.url))
            if (stream.aspect > 0f) _aspect.value = stream.aspect
            _quality.value = _quality.value.copy(heights = stream.heights, activeHeight = stream.height)
            loadedProfile = stream.profileId
            val start = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
            exo.setMediaSource(source, start + seekLeadMs)
            exo.playWhenReady = controller?.isPlaying == true
            exo.prepare()
            lastSeekAt = System.currentTimeMillis()
            seekStartedAt = lastSeekAt
            startSync()
        }
    }

    private fun cachedStream(videoId: String, cap: Int): InnerTubeXResolver.VideoStream? {
        val (stream, askedFor, at) = streams[videoId] ?: return null
        if (askedFor != cap || System.currentTimeMillis() - at > STREAM_TTL_MS) {
            streams.remove(videoId)
            return null
        }
        return stream
    }

    private fun unload() {
        loadJob?.cancel()
        loadJob = null
        syncJob?.cancel()
        syncJob = null
        loadedId = null
        loadedProfile = null
        _shownVideoId.value = null
        _frameOn.value = null
        _quality.value = _quality.value.copy(heights = emptyList(), activeHeight = null)
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        while (streams.size > 24) streams.remove(streams.keys.first())
    }

    private fun startSync() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            while (isActive) {
                sync()
                delay(SYNC_EVERY_MS)
            }
        }
    }

    /** Holds the picture to the audio: same play state, same rate, the same moment. */
    private fun sync() {
        val audio = controller ?: return
        val exo = player ?: return
        if (loadedId == null || exo.playbackState == Player.STATE_IDLE) return
        val speed = audio.playbackParameters.speed
        val audioPos = audio.currentPosition
        val now = System.currentTimeMillis()
        if (exo.playbackState == Player.STATE_ENDED) {
            val videoDur = exo.duration
            if (videoDur > 0L && audioPos < videoDur - 500L && now - lastSeekAt > 120L) {
                seek(exo, audioPos)
                exo.playWhenReady = audio.isPlaying
            }
            return
        }
        if (!audio.isPlaying) {
            exo.playWhenReady = false
            setSpeed(exo, speed)
            // Paused: the exact frame, so a scrub shows where it lands.
            if (abs(exo.currentPosition - audioPos) > 40L && now - lastSeekAt > 120L) seek(exo, audioPos)
            return
        }
        exo.playWhenReady = true
        if (exo.playbackState == Player.STATE_BUFFERING) return
        val drift = exo.currentPosition - audioPos
        if (abs(drift) > SEEK_DRIFT_MS) {
            if (now - lastSeekAt > SEEK_COOLDOWN_MS) seek(exo, audioPos + seekLeadMs)
            return
        }
        // Gently catch up (or wait) without visible frame-rate jitter.
        val nudge = if (abs(drift) > IGNORE_DRIFT_MS) (-drift / 1800f).coerceIn(-0.06f, 0.06f) else 0f
        setSpeed(exo, speed * (1f + nudge))
    }

    private fun seek(exo: ExoPlayer, positionMs: Long) {
        lastSeekAt = System.currentTimeMillis()
        seekStartedAt = lastSeekAt
        exo.seekTo(positionMs.coerceAtLeast(0L))
    }

    private fun setSpeed(exo: ExoPlayer, speed: Float) {
        if (abs(exo.playbackParameters.speed - speed) > 0.005f) {
            exo.playbackParameters = PlaybackParameters(speed)
        }
    }

    /** Narrower than this is a cover held still, not a picture worth showing. */
    private const val MIN_VIDEO_ASPECT = 1.2f

    /** Where Auto opens, as on the web player: the top of YouTube's H.264 ladder. */
    private const val AUTO_HEIGHT = 1080
    private const val METERED_HEIGHT = 480
    private const val KEY_QUALITY = "quality"

    /** The same as the audio's: googlevideo's ways of refusing a URL. */
    private val REFUSAL_CODES = setOf(403, 404, 410)

    /** How many refused clients a picture is worth before it's given up — the audio's three. */
    private const val MAX_REFUSED_CLIENTS = 3
}

/**
 * Where the playing music video shows: [videoId]'s picture, fitted into or
 * cropped to these bounds. Shows nothing until a frame of that video has
 * landed here, so a caller keeps its still artwork underneath and the picture
 * fades in over it. Holds the picture only while the app is on screen.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun AndroidMusicVideo(
    videoId: String,
    fit: Boolean,
    onRenderedChanged: (Boolean) -> Unit,
    modifier: Modifier,
    /** Which surface wins when two are mounted: the full player's, over the mini player's. */
    priority: Int = 1,
) {
    val foreground = rememberIsForeground()
    var view by remember { mutableStateOf<TextureView?>(null) }
    DisposableEffect(view, foreground, priority) {
        val target = view
        val release = if (target != null && foreground) MusicVideoEngine.claim(target, priority) else null
        onDispose { release?.invoke() }
    }

    val shown by MusicVideoEngine.shownVideoId.collectAsStateWithLifecycle()
    val frameOn by MusicVideoEngine.frameOn.collectAsStateWithLifecycle()
    val aspect by MusicVideoEngine.aspect.collectAsStateWithLifecycle()
    val rendered = view != null && frameOn === view && shown == videoId
    val playing by MusicVideoEngine.playing.collectAsStateWithLifecycle()

    // A video being watched keeps the screen awake, as any video player does —
    // only while it plays, and only on the surface its frames are reaching.
    val awake = rendered && playing
    LaunchedEffect(view, awake) { view?.keepScreenOn = awake }

    val report by rememberUpdatedState(onRenderedChanged)
    LaunchedEffect(rendered) { report(rendered) }
    DisposableEffect(Unit) { onDispose { report(false) } }

    val alpha by animateFloatAsState(
        targetValue = if (rendered) 1f else 0f,
        animationSpec = tween(durationMillis = 320),
        label = "musicVideoAlpha",
    )

    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    // Blend rather than punch a hole: the still art stays
                    // visible underneath for the length of the fade.
                    isOpaque = false
                    this.alpha = 0f
                    view = this
                }
            },
            update = { it.alpha = alpha },
            onRelease = { if (view === it) view = null },
            // The picture at its own shape: letterboxed into the bounds, or
            // overflowing them and cropped by the clip above.
            modifier = Modifier.layout { measurable, constraints ->
                val width = constraints.maxWidth
                val height = if (constraints.hasBoundedHeight) {
                    constraints.maxHeight
                } else {
                    (width / aspect).roundToInt()
                }
                val boundsAspect = width.toFloat() / height.coerceAtLeast(1)
                val wider = boundsAspect > aspect
                val (w, h) = if (wider == fit) {
                    (height * aspect).roundToInt() to height
                } else {
                    width to (width / aspect).roundToInt()
                }
                val placeable = measurable.measure(Constraints.fixed(w.coerceAtLeast(1), h.coerceAtLeast(1)))
                layout(width, height) {
                    placeable.place((width - w) / 2, (height - h) / 2)
                }
            },
        )
    }
}
