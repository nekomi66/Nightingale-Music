package io.github.nekomi66.nightingale.desktop

import com.music.nightingale.data.lyrics.LyricLine
import com.music.nightingale.data.lyrics.LyricsRepository
import com.music.nightingale.data.lyrics.LyricsSource
import com.music.nightingale.data.model.Song
import com.music.nightingale.ui.LyricsProviderState
import com.music.nightingale.ui.player.RepeatModes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bytedeco.javacpp.Loader
import java.io.File
import java.util.Locale
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.roundToInt

/**
 * Cross-platform (Windows & Linux) audio player powered by bundled native FFmpeg
 * (`org.bytedeco:ffmpeg`) piped directly as 44.1kHz 16-bit stereo PCM to `SourceDataLine`.
 *
 * Zero external codec requirements: decodes MP3, FLAC, M4A/AAC, OGG/Opus, WAV, and
 * Bilibili DASH HTTP streams with custom headers identically on Windows and Linux.
 */
class DesktopAudioEngine(
    private val backend: DesktopMusicBackend,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatModes.OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _volume = MutableStateFlow(DesktopStore.volume.value)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _lyrics = MutableStateFlow<List<LyricLine>?>(null)
    val lyrics: StateFlow<List<LyricLine>?> = _lyrics.asStateFlow()

    private val _lyricsSource = MutableStateFlow<LyricsSource?>(null)
    val lyricsSource: StateFlow<LyricsSource?> = _lyricsSource.asStateFlow()

    private val _lyricsChecked = MutableStateFlow(false)
    val lyricsChecked: StateFlow<Boolean> = _lyricsChecked.asStateFlow()

    private val _lyricsProviders = MutableStateFlow<Map<LyricsSource, LyricsProviderState>>(emptyMap())
    val lyricsProviders: StateFlow<Map<LyricsSource, LyricsProviderState>> = _lyricsProviders.asStateFlow()

    private val _outputSummary = MutableStateFlow("16-bit PCM · 44.1 kHz")
    val outputSummary: StateFlow<String> = _outputSummary.asStateFlow()

    @Volatile private var paused = false
    @Volatile private var activeProcess: Process? = null
    @Volatile private var activeLine: SourceDataLine? = null
    @Volatile private var currentResolved: DesktopResolvedStream? = null
    @Volatile private var playbackToken: Long = 0L

    private var playJob: Job? = null
    private var lyricsJob: Job? = null

    private val ffmpegBinary: String by lazy {
        runCatching { Loader.load(org.bytedeco.ffmpeg.ffmpeg::class.java) }
            .getOrElse { if (System.getProperty("os.name").lowercase().contains("win")) "ffmpeg.exe" else "ffmpeg" }
    }

    private val audioFormat = AudioFormat(
        AudioFormat.Encoding.PCM_SIGNED,
        44100f,
        16,
        2,
        4,
        44100f,
        false,
    )

    fun setVolume(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        _volume.value = clamped
        DesktopStore.setVolume(clamped)
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun playQueue(songs: List<Song>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        val idx = startIndex.coerceIn(0, songs.lastIndex)
        _queue.value = songs
        _currentIndex.value = idx
        playTrackAt(idx, seekMs = 0L)
    }

    fun playNext(song: Song) {
        val list = _queue.value.toMutableList()
        val cur = _currentIndex.value
        if (list.isEmpty() || cur !in list.indices) {
            playQueue(listOf(song), 0)
            return
        }
        list.add(cur + 1, song)
        _queue.value = list
        _statusMessage.value = "已添加到下一首播放：${song.title}"
    }

    fun addToQueue(song: Song) {
        val list = _queue.value.toMutableList()
        if (list.isEmpty()) {
            playQueue(listOf(song), 0)
            return
        }
        list.add(song)
        _queue.value = list
        _statusMessage.value = "已添加到播放队列：${song.title}"
    }

    fun skipToQueueIndex(index: Int) {
        if (index !in _queue.value.indices) return
        _currentIndex.value = index
        playTrackAt(index, seekMs = 0L)
    }

    fun removeFromQueue(index: Int) {
        val list = _queue.value.toMutableList()
        if (index !in list.indices) return
        val cur = _currentIndex.value
        list.removeAt(index)
        _queue.value = list
        if (list.isEmpty()) {
            stopInternal()
            _currentIndex.value = -1
            _currentSong.value = null
            return
        }
        when {
            index < cur -> _currentIndex.value = cur - 1
            index == cur -> {
                val nextIdx = cur.coerceAtMost(list.lastIndex)
                _currentIndex.value = nextIdx
                playTrackAt(nextIdx, 0L)
            }
        }
    }

    fun moveQueueItem(from: Int, to: Int) {
        val list = _queue.value.toMutableList()
        if (from !in list.indices || to !in list.indices || from == to) return
        val cur = _currentIndex.value
        val item = list.removeAt(from)
        list.add(to, item)
        _queue.value = list
        _currentIndex.value = when {
            cur == from -> to
            from < cur && to >= cur -> cur - 1
            from > cur && to <= cur -> cur + 1
            else -> cur
        }
    }

    fun togglePlayPause() {
        val song = _currentSong.value ?: return
        if (_isPlaying.value) {
            paused = true
            _isPlaying.value = false
            runCatching { activeLine?.stop() }
        } else {
            if (activeProcess?.isAlive == true && activeLine != null) {
                paused = false
                _isPlaying.value = true
                runCatching { activeLine?.start() }
            } else {
                val idx = _currentIndex.value.takeIf { it in _queue.value.indices } ?: 0
                playTrackAt(idx, _positionMs.value)
            }
        }
    }

    fun seekTo(targetMs: Long) {
        val clamped = targetMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        val resolved = currentResolved
        if (resolved != null) {
            startStreamPipeline(resolved, clamped, ++playbackToken, autoPlay = !paused)
        } else {
            val idx = _currentIndex.value
            if (idx in _queue.value.indices) playTrackAt(idx, clamped)
        }
    }

    fun next(fromAutoEnd: Boolean = false) {
        val list = _queue.value
        if (list.isEmpty()) return
        val cur = _currentIndex.value
        if (fromAutoEnd && _repeatMode.value == RepeatModes.ONE && cur in list.indices) {
            playTrackAt(cur, 0L)
            return
        }
        val nextIdx = when {
            _shuffleEnabled.value && list.size > 1 -> {
                val candidates = list.indices.filter { it != cur }
                candidates.random()
            }
            cur + 1 < list.size -> cur + 1
            _repeatMode.value == RepeatModes.ALL -> 0
            else -> {
                if (fromAutoEnd) {
                    _isPlaying.value = false
                    paused = true
                }
                return
            }
        }
        _currentIndex.value = nextIdx
        playTrackAt(nextIdx, 0L)
    }

    fun previous() {
        val list = _queue.value
        if (list.isEmpty()) return
        if (_positionMs.value > 3_500L) {
            seekTo(0L)
            return
        }
        val cur = _currentIndex.value
        val prevIdx = when {
            cur - 1 >= 0 -> cur - 1
            _repeatMode.value == RepeatModes.ALL -> list.lastIndex
            else -> 0
        }
        _currentIndex.value = prevIdx
        playTrackAt(prevIdx, 0L)
    }

    fun toggleShuffle() {
        _shuffleEnabled.value = !_shuffleEnabled.value
    }

    fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            RepeatModes.OFF -> RepeatModes.ALL
            RepeatModes.ALL -> RepeatModes.ONE
            else -> RepeatModes.OFF
        }
    }

    fun selectLyricsProvider(source: LyricsSource) {
        val song = _currentSong.value ?: return
        loadLyrics(song, preferredOrder = listOf(source) + LyricsSource.entries.filter { it != source })
    }

    fun shutdown() {
        stopInternal()
        playJob?.cancel()
        lyricsJob?.cancel()
    }

    private fun playTrackAt(index: Int, seekMs: Long) {
        val song = _queue.value.getOrNull(index) ?: return
        val token = ++playbackToken
        stopInternal()
        _currentSong.value = song
        _positionMs.value = seekMs
        _durationMs.value = parseDurationText(song.durationText)
        _isBuffering.value = true
        _isPlaying.value = false
        paused = false
        currentResolved = null
        DesktopStore.recordPlay(song)
        loadLyrics(song)

        playJob?.cancel()
        playJob = scope.launch {
            val resolved = backend.resolveStream(song)
            if (token != playbackToken) return@launch
            if (resolved == null) {
                _isBuffering.value = false
                _isPlaying.value = false
                _statusMessage.value = "无法解析音源：${song.title}"
                return@launch
            }
            currentResolved = resolved
            if (resolved.durationMs > 0L) _durationMs.value = resolved.durationMs
            _outputSummary.value = resolved.qualityLabel
            startStreamPipeline(resolved, seekMs, token, autoPlay = true)
        }
    }

    private fun startStreamPipeline(
        stream: DesktopResolvedStream,
        startMs: Long,
        token: Long,
        autoPlay: Boolean,
    ) {
        stopInternal()
        paused = !autoPlay
        _isBuffering.value = true
        playJob = scope.launch {
            var process: Process? = null
            var line: SourceDataLine? = null
            try {
                val cmd = ArrayList<String>().apply {
                    add(ffmpegBinary)
                    add("-hide_banner")
                    add("-loglevel")
                    add("error")
                    if (stream.url.startsWith("http://") || stream.url.startsWith("https://")) {
                        add("-reconnect")
                        add("1")
                        add("-reconnect_streamed")
                        add("1")
                        add("-reconnect_delay_max")
                        add("5")
                        if (stream.headers.isNotEmpty()) {
                            val headerStr = stream.headers.entries.joinToString("\r\n") { (k, v) -> "$k: $v" } + "\r\n"
                            add("-headers")
                            add(headerStr)
                        }
                    }
                    if (startMs > 0L) {
                        add("-ss")
                        add(String.format(Locale.US, "%.3f", startMs / 1000.0))
                    }
                    add("-i")
                    add(stream.url)
                    add("-vn")
                    add("-f")
                    add("s16le")
                    add("-ac")
                    add("2")
                    add("-ar")
                    add("44100")
                    add("pipe:1")
                }

                val pb = ProcessBuilder(cmd)
                pb.redirectError(ProcessBuilder.Redirect.DISCARD)
                process = pb.start()
                activeProcess = process

                val info = DataLine.Info(SourceDataLine::class.java, audioFormat)
                line = (AudioSystem.getLine(info) as SourceDataLine).apply {
                    open(audioFormat, 44100 * 4 / 5) // ~200ms buffer for low-latency pause/seek
                    if (autoPlay) start()
                }
                activeLine = line

                val input = process.inputStream
                val buf = ByteArray(4096)
                var pending = 0
                var totalBytesWritten = 0L
                var firstChunk = true
                var lastEmit = 0L
                val knownDurationMs = _durationMs.value

                while (isActive && token == playbackToken) {
                    if (paused) {
                        if (firstChunk && _isBuffering.value) {
                            _isBuffering.value = false
                        }
                        Thread.sleep(25L)
                        continue
                    }
                    val read = input.read(buf, pending, buf.size - pending)
                    if (read <= 0) break
                    if (firstChunk) {
                        firstChunk = false
                        _isBuffering.value = false
                        _isPlaying.value = true
                    }
                    val total = pending + read
                    // Ensure multiple of frame size (4 bytes) and carry trailing bytes to next read
                    val aligned = total - (total % 4)
                    val leftover = total - aligned
                    if (aligned > 0) {
                        val vol = _volume.value
                        if (vol < 0.999f) {
                            scalePcm16Le(buf, aligned, vol)
                        }
                        line.write(buf, 0, aligned)
                        totalBytesWritten += aligned
                        val elapsedMs = startMs + (totalBytesWritten * 1000L) / (44100L * 4L)
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 50L) {
                            lastEmit = now
                            _positionMs.value = elapsedMs
                            if (knownDurationMs <= 0L && _durationMs.value < elapsedMs + 500L) {
                                _durationMs.value = elapsedMs + 1000L
                            }
                        }
                    }
                    if (leftover > 0) {
                        System.arraycopy(buf, aligned, buf, 0, leftover)
                    }
                    pending = leftover
                }

                if (token == playbackToken && !firstChunk) {
                    line.drain()
                    val finalMs = startMs + (totalBytesWritten * 1000L) / (44100L * 4L)
                    if (knownDurationMs <= 0L || _durationMs.value <= 0L) _durationMs.value = finalMs
                    _positionMs.value = _durationMs.value
                    next(fromAutoEnd = true)
                } else if (token == playbackToken && firstChunk) {
                    _isBuffering.value = false
                    _isPlaying.value = false
                    _statusMessage.value = "音频解码失败，请切换音源或重试"
                }
            } catch (_: CancellationException) {
                // normal cancel on track switch or seek
            } catch (e: Throwable) {
                if (token == playbackToken) {
                    _isBuffering.value = false
                    _isPlaying.value = false
                    _statusMessage.value = "播放异常：${e.message ?: "音频设备不可用"}"
                }
            } finally {
                runCatching { line?.stop(); line?.flush(); line?.close() }
                runCatching { process?.destroyForcibly() }
                if (activeLine === line) activeLine = null
                if (activeProcess === process) activeProcess = null
            }
        }
    }

    private fun stopInternal() {
        runCatching { activeLine?.stop(); activeLine?.flush(); activeLine?.close() }
        runCatching { activeProcess?.destroyForcibly() }
        activeLine = null
        activeProcess = null
    }

    private fun scalePcm16Le(buf: ByteArray, length: Int, volume: Float) {
        val gain = volume * volume // perceptual curve
        var i = 0
        while (i + 1 < length) {
            val sample = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
            val scaled = (sample * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buf[i] = (scaled and 0xFF).toByte()
            buf[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    private fun loadLyrics(
        song: Song,
        preferredOrder: List<LyricsSource> = LyricsSource.offered,
    ) {
        lyricsJob?.cancel()
        _lyrics.value = null
        _lyricsSource.value = null
        _lyricsChecked.value = false
        _lyricsProviders.value = emptyMap()

        lyricsJob = scope.launch {
            val dur = _durationMs.value.takeIf { it > 0L } ?: parseDurationText(song.durationText)
            val result = runCatching {
                LyricsRepository.lyrics(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationMs = dur,
                    album = song.albumName,
                    sources = LyricsSource.offered.toSet(),
                    order = preferredOrder,
                    prioritizeSyllableSync = true,
                    onSourceStarted = { src ->
                        _lyricsProviders.value = _lyricsProviders.value + (src to LyricsProviderState.FETCHING)
                    },
                    onSourceResult = { src, res ->
                        _lyricsProviders.value = _lyricsProviders.value + (
                            src to if (res != null) LyricsProviderState.FOUND else LyricsProviderState.NOT_FOUND
                        )
                    },
                    onSourceCancelled = { src ->
                        _lyricsProviders.value = _lyricsProviders.value + (src to LyricsProviderState.NOT_FETCHED)
                    },
                )
            }.getOrNull()

            if (_currentSong.value?.videoId != song.videoId) return@launch

            if (result != null && result.lines.isNotEmpty()) {
                _lyrics.value = result.lines
                _lyricsSource.value = result.source
                _lyricsChecked.value = true
                return@launch
            }

            // Fallback: fetch Netease LRC directly when it's a Netease track
            val neteaseLines = backend.fetchNeteaseLyrics(song)
            if (_currentSong.value?.videoId != song.videoId) return@launch
            if (!neteaseLines.isNullOrEmpty()) {
                _lyrics.value = neteaseLines
                _lyricsSource.value = LyricsSource.KUGOU
            }
            _lyricsChecked.value = true
        }
    }

    companion object {
        fun parseDurationText(text: String?): Long {
            if (text.isNullOrBlank()) return 0L
            val parts = text.trim().split(":").mapNotNull { it.toLongOrNull() }
            return when (parts.size) {
                2 -> (parts[0] * 60L + parts[1]) * 1000L
                3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
                else -> 0L
            }
        }
    }
}
