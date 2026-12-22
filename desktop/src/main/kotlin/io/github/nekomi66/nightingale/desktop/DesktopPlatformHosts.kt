package io.github.nekomi66.nightingale.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.nightingale.data.canvas.CanvasArtwork
import com.music.nightingale.data.lyrics.LyricLine
import com.music.nightingale.data.lyrics.LyricsSource
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.settings.AudioQuality
import com.music.nightingale.data.settings.LastPlayerScreen
import com.music.nightingale.data.settings.LibrarySort
import com.music.nightingale.data.settings.MixBlend
import com.music.nightingale.data.settings.MixTransitionView
import com.music.nightingale.data.settings.PlayerTheme
import com.music.nightingale.data.settings.SmartAnalysis
import com.music.nightingale.data.settings.TransitionWindow
import com.music.nightingale.ui.AppUi
import com.music.nightingale.ui.AppUiHost
import com.music.nightingale.ui.player.AudioOutputDevice
import com.music.nightingale.ui.player.AudioOutputKind
import com.music.nightingale.ui.player.CanvasVideoSpec
import com.music.nightingale.ui.player.LyricsRomanizationResult
import com.music.nightingale.ui.player.LyricsTranslationResult
import com.music.nightingale.ui.player.OutputFormatUi
import com.music.nightingale.ui.player.PartyUi
import com.music.nightingale.ui.player.PlayerHost
import com.music.nightingale.ui.player.PlayerPlatform
import com.music.nightingale.ui.player.PlayerSettingsSource
import com.music.nightingale.ui.player.SystemVolume
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Installs [AppUi] and [PlayerPlatform] bridges so `:sharedUi`'s Apple Music screens,
 * NowPlayingScreen, LandscapePlayer, MeshGradient, and SyncedLyricsPanel run natively on Desktop.
 */
object DesktopPlatformHosts {
    fun install(engine: DesktopAudioEngine, onToast: (String) -> Unit) {
        AppUi.install(object : AppUiHost {
            override val swipeToPlayNext: StateFlow<Boolean> = MutableStateFlow(true)
            override val pinnedPlaylists: StateFlow<List<String>> = MutableStateFlow(emptyList())
            override val librarySort: StateFlow<LibrarySort> = MutableStateFlow(LibrarySort.DEFAULT)

            @Composable
            override fun downloadedIds(): Set<String> = emptySet()
        })

        val settingsSource = DesktopPlayerSettingsSource()
        val systemVolume = object : SystemVolume {
            override val level: StateFlow<Float> = engine.volume
            override fun set(level: Float) = engine.setVolume(level)
            override fun refresh() = Unit
        }
        val outputFormatFlow = MutableStateFlow(OutputFormatUi(summary = engine.outputSummary.value))

        PlayerPlatform.install(object : PlayerHost {
            override val settings: PlayerSettingsSource = settingsSource
            override fun cachedCanvas(song: Song): CanvasArtwork? = null
            override suspend fun canvasFor(song: Song): CanvasArtwork? = null

            @Composable
            override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) {
                Box(modifier)
            }

            @Composable
            override fun rememberRemoteArtworkUrl(song: Song?): String? = song?.thumbnailUrl

            override val volume: SystemVolume = systemVolume

            @Composable
            override fun rememberAudioOutputs(): List<AudioOutputDevice> = listOf(
                AudioOutputDevice(
                    id = 0,
                    name = if (System.getProperty("os.name").lowercase().contains("win")) {
                        "Windows 系统音频输出"
                    } else {
                        "Linux PulseAudio / PipeWire 输出"
                    },
                    kind = AudioOutputKind.OTHER,
                    isActive = true,
                ),
            )

            @Composable
            override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit = onOpen

            override fun selectAudioOutput(id: Int?) = Unit

            override val outputFormat: StateFlow<OutputFormatUi> = outputFormatFlow.asStateFlow()
            override val party: StateFlow<PartyUi> = MutableStateFlow(PartyUi())

            override suspend fun translateLyrics(
                trackId: String,
                lines: List<LyricLine>,
                targetLanguageTag: String,
            ): LyricsTranslationResult {
                val target = targetLanguageTag.ifBlank { "zh-CN" }
                return when (val r = com.music.nightingale.data.lyrics.LyricsTranslation.translate(trackId, lines, target)) {
                    is com.music.nightingale.data.lyrics.LyricsTranslation.Result.Translated ->
                        LyricsTranslationResult.Translated(r.lines)
                    is com.music.nightingale.data.lyrics.LyricsTranslation.Result.SameLanguage ->
                        LyricsTranslationResult.SameLanguage(r.language)
                    com.music.nightingale.data.lyrics.LyricsTranslation.Result.Unavailable ->
                        LyricsTranslationResult.Unavailable
                }
            }

            override suspend fun romanizeLyrics(
                trackId: String,
                lines: List<LyricLine>,
                targetLanguageTag: String,
            ): LyricsRomanizationResult = LyricsRomanizationResult.Unavailable

            override fun showMessage(message: String) = onToast(message)

            @Composable
            override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit) {
                val summary by engine.outputSummary.collectAsState()
                AlertDialog(
                    onDismissRequest = onDismiss,
                    title = { Text("音频输出管线") },
                    text = {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text("解码引擎：内置 FFmpeg 6.1 无损解码", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(6.dp))
                            Text("输出规格：$summary", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(6.dp))
                            Text("PCM 管线：44.1 kHz · 16-bit Stereo · Java Sound", style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = onDismiss) { Text("确定") }
                    },
                )
            }
        })
    }
}

private class DesktopPlayerSettingsSource : PlayerSettingsSource {
    private val _lastPlayerScreen = MutableStateFlow(LastPlayerScreen.MAIN)
    private val _lyricsOffsetMs = MutableStateFlow(0)

    override val animatedCanvas: StateFlow<Boolean> = MutableStateFlow(true)
    override val audioQualityCellular: StateFlow<AudioQuality> = MutableStateFlow(AudioQuality.HIGH)
    override val audioQualityWifi: StateFlow<AudioQuality> = MutableStateFlow(AudioQuality.HIGH)
    override val canvasOverCellular: StateFlow<Boolean> = MutableStateFlow(true)
    override val fullBleedArtwork: StateFlow<Boolean> = MutableStateFlow(false)
    override val showTotalDuration: StateFlow<Boolean> = MutableStateFlow(true)
    override val hideSongStatus: StateFlow<Boolean> = MutableStateFlow(false)
    override val hideLyricsPreview: StateFlow<Boolean> = MutableStateFlow(false)
    override val showQueueHistory: StateFlow<Boolean> = MutableStateFlow(true)
    override val hideVolumeBar: StateFlow<Boolean> = MutableStateFlow(false)
    override val hideStatusBar: StateFlow<Boolean> = MutableStateFlow(false)
    override val lastPlayerScreen: StateFlow<LastPlayerScreen> = _lastPlayerScreen.asStateFlow()
    override val playerTheme: StateFlow<PlayerTheme> = MutableStateFlow(PlayerTheme.DEFAULT)
    override val lyricsBlur: StateFlow<Boolean> = MutableStateFlow(true)
    override val lyricsOffsetMs: StateFlow<Int> = _lyricsOffsetMs.asStateFlow()
    override val lyricsSourceOrder: StateFlow<List<LyricsSource>> = MutableStateFlow(LyricsSource.offered)
    override val meteredConnection: StateFlow<Boolean?> = MutableStateFlow(false)
    override val streamCeilingOverride: StateFlow<AudioQuality?> = MutableStateFlow(null)
    override val preferUsbDac: StateFlow<Boolean> = MutableStateFlow(false)
    override val disableSpotifyCanvas: StateFlow<Boolean> = MutableStateFlow(true)
    override val prioritizeSpotifyCanvas: StateFlow<Boolean> = MutableStateFlow(false)
    override val reduceAnimation: StateFlow<Boolean> = MutableStateFlow(false)
    override val reduceDynamicBlur: StateFlow<Boolean> = MutableStateFlow(false)
    override val disableBlendEffects: StateFlow<Boolean> = MutableStateFlow(false)
    override val showNerdStats: StateFlow<Boolean> = MutableStateFlow(false)
    override val showBestPart: StateFlow<Boolean> = MutableStateFlow(false)
    override val showListenTogetherButton: StateFlow<Boolean> = MutableStateFlow(false)
    override val smartAnalysis: StateFlow<SmartAnalysis> = MutableStateFlow(SmartAnalysis())
    override val automixDetail: StateFlow<String?> = MutableStateFlow(null)
    override val smartFadeEnabled: StateFlow<Boolean> = MutableStateFlow(false)
    override val smartMixInProgress: StateFlow<Boolean> = MutableStateFlow(false)
    override val smartMixBlend: StateFlow<MixBlend?> = MutableStateFlow(null)
    override val smartMixView: StateFlow<MixTransitionView?> = MutableStateFlow(null)
    override val smartMixProgress: StateFlow<Float> = MutableStateFlow(0f)
    override val smartMixPreview: StateFlow<MixTransitionView?> = MutableStateFlow(null)
    override val smartTransitionWindow: StateFlow<TransitionWindow?> = MutableStateFlow(null)
    override val spotifyCanvasAutoHide: StateFlow<Boolean> = MutableStateFlow(false)
    override val syncedLyrics: StateFlow<Boolean> = MutableStateFlow(true)
    override val translationLanguage: StateFlow<String> = MutableStateFlow("")
    override val versionAlignmentInProgress: StateFlow<Boolean> = MutableStateFlow(false)

    override fun setLastPlayerScreen(value: LastPlayerScreen) {
        _lastPlayerScreen.value = value
    }

    override fun setLyricsOffsetMs(value: Int) {
        _lyricsOffsetMs.value = value
    }

    override fun setMixViewOpen(open: Boolean) = Unit
}
