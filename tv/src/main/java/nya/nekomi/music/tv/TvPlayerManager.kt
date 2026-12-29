package nya.nekomi.music.tv

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class TvRepeatMode(val label: String) {
    LIST("列表循环"),
    ONE("单曲循环"),
    SHUFFLE("随机播放"),
}

interface TvPlaybackListener {
    fun onTrackChanged(track: TvTrack?)
    fun onPlaybackStateChanged(isPlaying: Boolean, isBuffering: Boolean)
    fun onProgressChanged(positionMs: Long, durationMs: Long, activeLyricIndex: Int)
    fun onLyricsLoaded(lines: List<TvLyricLine>)
    fun onError(message: String)
}

/**
 * Ultra-lightweight native android.media.MediaPlayer playback manager.
 * Works smoothly across Android 4.4 (API 19) through Android 16 with minimal memory footprint.
 */
class TvPlayerManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var resolveJob: Job? = null

    var queue: List<TvTrack> = emptyList()
        private set
    var currentIndex: Int = -1
        private set
    var currentTrack: TvTrack? = null
        private set
    var currentStreamLabel: String = ""
        private set
    var lyrics: List<TvLyricLine> = emptyList()
        private set
    var repeatMode: TvRepeatMode = TvRepeatMode.LIST
        private set
    var isPrepared: Boolean = false
        private set
    var isBuffering: Boolean = false
        private set

    var listener: TvPlaybackListener? = null

    val isPlaying: Boolean
        get() = runCatching { isPrepared && mediaPlayer?.isPlaying == true }.getOrDefault(false)

    private val progressTicker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && isPrepared) {
                val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                val dur = runCatching { mp.duration.toLong() }.getOrDefault(currentTrack?.durationMs ?: 0L)
                val lyricIdx = findActiveLyricIndex(pos)
                listener?.onProgressChanged(pos, dur, lyricIdx)
            }
            handler.postDelayed(this, 250L)
        }
    }

    fun playQueue(tracks: List<TvTrack>, startIndex: Int) {
        if (tracks.isEmpty()) return
        queue = tracks
        playIndex(startIndex.coerceIn(tracks.indices))
    }

    fun appendQueue(more: List<TvTrack>) {
        if (more.isEmpty()) return
        val existing = queue.mapTo(HashSet()) { it.id }
        val unique = more.filter { it.id !in existing }
        if (unique.isNotEmpty()) {
            queue = queue + unique
        }
    }

    fun playIndex(index: Int) {
        if (queue.isEmpty()) return
        currentIndex = index.coerceIn(queue.indices)
        val track = queue[currentIndex]
        currentTrack = track
        currentStreamLabel = ""
        lyrics = emptyList()
        isPrepared = false
        isBuffering = true
        listener?.onTrackChanged(track)
        listener?.onLyricsLoaded(emptyList())
        listener?.onPlaybackStateChanged(isPlaying = false, isBuffering = true)

        resolveJob?.cancel()
        releasePlayer()

        resolveJob = scope.launch {
            launch {
                val fetchedLyrics = TvDomesticBackend.fetchLyrics(track)
                if (currentTrack?.id == track.id) {
                    lyrics = fetchedLyrics
                    listener?.onLyricsLoaded(fetchedLyrics)
                }
            }

            val stream = TvDomesticBackend.resolveStream(track)
            if (currentTrack?.id != track.id) return@launch
            if (stream == null) {
                isBuffering = false
                listener?.onPlaybackStateChanged(false, false)
                listener?.onError("未找到《${track.title}》的完整可用音源，尝试下一首")
                if (queue.size > 1) next()
                return@launch
            }
            currentStreamLabel = stream.qualityLabel
            startMediaPlayer(track, stream, triedSources = setOf(stream.source))
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun startMediaPlayer(
        track: TvTrack,
        stream: TvResolvedStream,
        triedSources: Set<String> = emptySet(),
    ) {
        withContext(Dispatchers.Main) {
            runCatching {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)

                val mp = MediaPlayer().apply {
                    setAudioStreamType(AudioManager.STREAM_MUSIC)
                    setDataSource(context.applicationContext, Uri.parse(stream.url), stream.headers)
                    setOnPreparedListener { player ->
                        if (currentTrack?.id != track.id) return@setOnPreparedListener
                        val decodedMs = runCatching { player.duration.toLong() }.getOrDefault(0L)
                        val expectedMs = track.durationMs
                        val looksLikeTrial = expectedMs >= 75_000L &&
                            decodedMs in 1_000L..65_000L &&
                            decodedMs < (expectedMs * 55L / 100L)
                        if (looksLikeTrial && triedSources.size < 3) {
                            releasePlayer()
                            resolveJob?.cancel()
                            resolveJob = scope.launch {
                                val alt = TvDomesticBackend.resolveStream(track, excludeSources = triedSources)
                                if (currentTrack?.id != track.id) return@launch
                                if (alt != null) {
                                    startMediaPlayer(track, alt, triedSources = triedSources + alt.source)
                                } else {
                                    isBuffering = false
                                    listener?.onPlaybackStateChanged(false, false)
                                    listener?.onError("《${track.title}》无完整版音源，自动切换下一首")
                                    if (queue.size > 1) next()
                                }
                            }
                            return@setOnPreparedListener
                        }
                        isPrepared = true
                        isBuffering = false
                        player.start()
                        listener?.onPlaybackStateChanged(isPlaying = true, isBuffering = false)
                        startTicker()
                    }
                    setOnCompletionListener {
                        onTrackCompleted()
                    }
                    setOnErrorListener { _, what, extra ->
                        isPrepared = false
                        isBuffering = false
                        listener?.onPlaybackStateChanged(false, false)
                        listener?.onError("播放异常 ($what/$extra)，自动切换下一首")
                        if (queue.size > 1) {
                            handler.postDelayed({ next() }, 700L)
                        }
                        true
                    }
                    prepareAsync()
                }
                mediaPlayer = mp
            }.onFailure { e ->
                isBuffering = false
                listener?.onPlaybackStateChanged(false, false)
                listener?.onError("解码失败：${e.message}")
            }
        }
    }

    private fun onTrackCompleted() {
        when (repeatMode) {
            TvRepeatMode.ONE -> {
                runCatching {
                    mediaPlayer?.seekTo(0)
                    mediaPlayer?.start()
                }
            }
            TvRepeatMode.SHUFFLE -> {
                if (queue.size <= 1) playIndex(currentIndex)
                else playIndex(queue.indices.random())
            }
            TvRepeatMode.LIST -> next()
        }
    }

    fun togglePlayPause() {
        val mp = mediaPlayer ?: run {
            if (currentIndex in queue.indices) playIndex(currentIndex)
            return
        }
        if (!isPrepared) return
        if (mp.isPlaying) {
            mp.pause()
            stopTicker()
            listener?.onPlaybackStateChanged(isPlaying = false, isBuffering = false)
        } else {
            mp.start()
            startTicker()
            listener?.onPlaybackStateChanged(isPlaying = true, isBuffering = false)
        }
    }

    fun next() {
        if (queue.isEmpty()) return
        val nextIdx = if (repeatMode == TvRepeatMode.SHUFFLE && queue.size > 1) {
            queue.indices.random()
        } else {
            (currentIndex + 1) % queue.size
        }
        playIndex(nextIdx)
    }

    fun previous() {
        if (queue.isEmpty()) return
        val prevIdx = if (currentIndex - 1 < 0) queue.lastIndex else currentIndex - 1
        playIndex(prevIdx)
    }

    fun seekBy(deltaMs: Long) {
        val mp = mediaPlayer ?: return
        if (!isPrepared) return
        val dur = runCatching { mp.duration }.getOrDefault(0)
        if (dur <= 0) return
        val target = (mp.currentPosition + deltaMs.toInt()).coerceIn(0, dur)
        mp.seekTo(target)
    }

    fun cycleRepeatMode(): TvRepeatMode {
        val all = TvRepeatMode.values()
        repeatMode = all[(repeatMode.ordinal + 1) % all.size]
        return repeatMode
    }

    private fun findActiveLyricIndex(positionMs: Long): Int {
        if (lyrics.isEmpty()) return -1
        var idx = 0
        for (i in lyrics.indices) {
            if (lyrics[i].timeMs <= positionMs + 180L) idx = i else break
        }
        return idx
    }

    private fun startTicker() {
        handler.removeCallbacks(progressTicker)
        handler.post(progressTicker)
    }

    private fun stopTicker() {
        handler.removeCallbacks(progressTicker)
    }

    private fun releasePlayer() {
        stopTicker()
        runCatching {
            mediaPlayer?.stop()
        }
        runCatching {
            mediaPlayer?.release()
        }
        mediaPlayer = null
        isPrepared = false
    }

    fun destroy() {
        listener = null
        resolveJob?.cancel()
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        scope.cancel()
    }
}
