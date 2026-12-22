package com.music.nightingale.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.nightingale.data.LikeState
import com.music.nightingale.data.booming.BoomingLocalFilter
import com.music.nightingale.data.model.LikeStatus
import com.music.nightingale.data.neri.CloudSyncConfig
import com.music.nightingale.data.neri.MusicLibrarySnapshot
import com.music.nightingale.data.neri.NeriCloudSync
import com.music.nightingale.data.settings.AppSettings
import com.music.nightingale.playback.booming.AutoEqParser
import com.music.nightingale.playback.booming.Booming15BandEq
import com.music.nightingale.playback.fusion.AuralisMasteringEngine
import com.music.nightingale.playback.fusion.MonsterAudioBus
import com.music.nightingale.playback.fusion.MonsterDspConfig
import com.music.nightingale.ui.components.IosSwitch
import com.music.nightingale.ui.components.PillTextField
import com.music.nightingale.ui.icons.SfIcons
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Native Apple Music-styled Settings subpage for Auralis Real-Time Auto-Mastering
 * and live Track Sonic Character acoustic telemetry.
 */
@Composable
fun AutoMasteringScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val enabled by AuralisMasteringEngine.enabled.collectAsStateWithLifecycle()
    val intensity by AuralisMasteringEngine.intensity.collectAsStateWithLifecycle()
    val character by AuralisMasteringEngine.character.collectAsStateWithLifecycle()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding),
        ) {
            SettingsPageTitle("自动母带与声学分析")

            SettingsGroup(
                header = "Auralis 自动母带",
                footer = "在 32 位浮点精度音频管线中实时执行三频段动态均衡、响度自适应对齐与温和类比饱和，可随播放即时调节。",
                topSpacing = 0.dp,
            ) {
                SettingsRow(
                    icon = SfIcons.AutoAwesome,
                    title = "启用自动母带处理",
                    subtitle = if (enabled) "实时运行中 · 强度 ${(intensity * 100).roundToInt()}%" else "关闭（保持原始频响）",
                    trailing = {
                        IosSwitch(
                            checked = enabled,
                            onCheckedChange = AuralisMasteringEngine::setEnabled,
                        )
                    },
                    onClick = { AuralisMasteringEngine.setEnabled(!enabled) },
                )
                RowDivider()
                SliderRow(
                    icon = SfIcons.Tune,
                    title = "母带处理强度",
                    subtitle = "调节低频温暖度、空气感高频与响度压缩混合比例",
                    value = "${(intensity * 100).roundToInt()}%",
                    sliderValue = intensity,
                    onSliderValue = { AuralisMasteringEngine.setIntensity(it) },
                    valueRange = 0f..1f,
                    steps = 19,
                )
            }

            SettingsGroup(
                header = "实时声学画像",
                footer = "实时测算当前播放曲目的响度 (LUFS)、动态波峰比与三频段能量分布。",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SonicMetricBar("能量感 (Energy)", character.energy)
                    SonicMetricBar("温暖度 (Warmth)", character.warmth)
                    SonicMetricBar("明亮度 (Brightness)", character.brightness)
                    SonicMetricBar("动态范围 (Dynamics)", character.dynamics)
                }
                RowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    SonicStatCell(
                        label = "实时响度",
                        value = String.format(Locale.US, "%.1f LUFS", character.estimatedLufs),
                        modifier = Modifier.weight(1f),
                    )
                    SonicStatCell(
                        label = "动态波峰比",
                        value = String.format(Locale.US, "%.1f dB", character.crestDb),
                        modifier = Modifier.weight(1f),
                    )
                    SonicStatCell(
                        label = "母带增益",
                        value = String.format(Locale.US, "%+.1f dB", character.masterGainDb),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SonicMetricBar(label: String, value: Float) {
    val clamped = value.coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "${(clamped * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped.coerceAtLeast(0.02f))
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
private fun SonicStatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * Native Apple Music-styled Settings subpage for the Real-Time 32-Band FFT Spectrum Analyzer,
 * Monster Studio DSP effects (Stereo Width, Ping-Pong Echo, Schroeder Reverb, Chorus, Limiter),
 * and Fine 0.01x Speed / Independent Pitch controls.
 */
@Composable
fun StudioDspScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val cfg by MonsterAudioBus.config.collectAsStateWithLifecycle()
    val showCoverSpectrum by AppSettings.showNowPlayingSpectrum.collectAsStateWithLifecycle()
    val speed by AppSettings.playbackSpeed.collectAsStateWithLifecycle()
    val pitch by AppSettings.playbackPitch.collectAsStateWithLifecycle()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding),
        ) {
            SettingsPageTitle("实时频谱与 Studio DSP")

            SettingsGroup(
                header = "实时 32 段对数 FFT 频谱分析",
                footer = "直接解析 32 位浮点 PCM 音频流（32 Hz – 16 kHz），无需麦克风权限；无界面观察时自动零功耗休眠。",
                topSpacing = 0.dp,
            ) {
                LiveSpectrumCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 14.dp),
                )
                RowDivider()
                SettingsRow(
                    icon = SfIcons.GraphicEq,
                    title = "播放页封面实时频谱",
                    subtitle = "在播放界面专辑封面底缘叠加半透明极简频谱律动",
                    trailing = {
                        IosSwitch(
                            checked = showCoverSpectrum,
                            onCheckedChange = {
                                AppSettings.setShowNowPlayingSpectrum(it)
                                if (it && !cfg.visualizerEnabled) {
                                    MonsterAudioBus.update { c -> c.copy(visualizerEnabled = true) }
                                }
                            },
                        )
                    },
                    onClick = {
                        val next = !showCoverSpectrum
                        AppSettings.setShowNowPlayingSpectrum(next)
                        if (next && !cfg.visualizerEnabled) {
                            MonsterAudioBus.update { c -> c.copy(visualizerEnabled = true) }
                        }
                    },
                )
                RowDivider()
                SettingsRow(
                    icon = SfIcons.Sliders,
                    title = "启用 FFT 频谱分析引擎",
                    subtitle = if (cfg.visualizerEnabled) "运行中 · 32 段实时对数频率分析" else "已关闭",
                    trailing = {
                        IosSwitch(
                            checked = cfg.visualizerEnabled,
                            onCheckedChange = { MonsterAudioBus.update { c -> c.copy(visualizerEnabled = it) } },
                        )
                    },
                    onClick = { MonsterAudioBus.update { c -> c.copy(visualizerEnabled = !c.visualizerEnabled) } },
                )
            }

            SettingsGroup(
                header = "Studio DSP 效果器",
                footer = "启用后将在浮点 DSP 管线中实时叠加声场宽度、乒乓延时回声、录音室混响、合唱与防削波软限幅。",
            ) {
                SettingsRow(
                    icon = SfIcons.SurroundSound,
                    title = "启用 Studio DSP 效果器",
                    subtitle = if (cfg.enabled) "已开启 · 实时处理中" else "关闭（纯净直通）",
                    trailing = {
                        IosSwitch(
                            checked = cfg.enabled,
                            onCheckedChange = { MonsterAudioBus.update { c -> c.copy(enabled = it) } },
                        )
                    },
                    onClick = { MonsterAudioBus.update { c -> c.copy(enabled = !c.enabled) } },
                )
                if (cfg.enabled) {
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.SurroundSound,
                        title = "立体声场宽度",
                        value = "${(cfg.stereoWidth * 100).roundToInt()}%",
                        sliderValue = cfg.stereoWidth,
                        onSliderValue = { MonsterAudioBus.update { c -> c.copy(stereoWidth = it) } },
                        valueRange = 0f..2f,
                        steps = 19,
                    )
                    RowDivider()
                    SettingsSubRow(
                        title = "乒乓延时回声 (Echo)",
                        checked = cfg.echoEnabled,
                        onCheckedChange = { MonsterAudioBus.update { c -> c.copy(echoEnabled = it) } },
                        subtitle = "延迟 ${cfg.echoDelayMs.roundToInt()} ms · 干湿比 ${(cfg.echoWet * 100).roundToInt()}%",
                    )
                    if (cfg.echoEnabled) {
                        SliderRow(
                            icon = SfIcons.Tune,
                            title = "回声干湿比",
                            value = "${(cfg.echoWet * 100).roundToInt()}%",
                            sliderValue = cfg.echoWet,
                            onSliderValue = { MonsterAudioBus.update { c -> c.copy(echoWet = it) } },
                            valueRange = 0.05f..0.75f,
                            steps = 13,
                        )
                        SliderRow(
                            icon = SfIcons.Tune,
                            title = "回声延迟时间",
                            value = "${cfg.echoDelayMs.roundToInt()} ms",
                            sliderValue = cfg.echoDelayMs,
                            onSliderValue = { MonsterAudioBus.update { c -> c.copy(echoDelayMs = it) } },
                            valueRange = 60f..540f,
                            steps = 15,
                        )
                    }
                    RowDivider()
                    SettingsSubRow(
                        title = "Schroeder 录音室混响",
                        checked = cfg.reverbEnabled,
                        onCheckedChange = { MonsterAudioBus.update { c -> c.copy(reverbEnabled = it) } },
                        subtitle = "空间感 ${(cfg.reverbRoomSize * 100).roundToInt()}% · 干湿比 ${(cfg.reverbWet * 100).roundToInt()}%",
                    )
                    if (cfg.reverbEnabled) {
                        SliderRow(
                            icon = SfIcons.Tune,
                            title = "混响干湿比",
                            value = "${(cfg.reverbWet * 100).roundToInt()}%",
                            sliderValue = cfg.reverbWet,
                            onSliderValue = { MonsterAudioBus.update { c -> c.copy(reverbWet = it) } },
                            valueRange = 0.05f..0.75f,
                            steps = 13,
                        )
                        SliderRow(
                            icon = SfIcons.Tune,
                            title = "混响空间大小",
                            value = "${(cfg.reverbRoomSize * 100).roundToInt()}%",
                            sliderValue = cfg.reverbRoomSize,
                            onSliderValue = { MonsterAudioBus.update { c -> c.copy(reverbRoomSize = it) } },
                            valueRange = 0.15f..0.90f,
                            steps = 14,
                        )
                    }
                    RowDivider()
                    SettingsSubRow(
                        title = "LFO 立体声合唱 (Chorus)",
                        checked = cfg.chorusEnabled,
                        onCheckedChange = { MonsterAudioBus.update { c -> c.copy(chorusEnabled = it) } },
                        subtitle = "调制深度 ${(cfg.chorusWet * 100).roundToInt()}%",
                    )
                    if (cfg.chorusEnabled) {
                        SliderRow(
                            icon = SfIcons.Tune,
                            title = "合唱混合度",
                            value = "${(cfg.chorusWet * 100).roundToInt()}%",
                            sliderValue = cfg.chorusWet,
                            onSliderValue = { MonsterAudioBus.update { c -> c.copy(chorusWet = it) } },
                            valueRange = 0.05f..0.70f,
                            steps = 12,
                        )
                    }
                    RowDivider()
                    SettingsSubRow(
                        title = "Tanh 柔和防削波限幅器",
                        checked = cfg.softLimiterEnabled,
                        onCheckedChange = { MonsterAudioBus.update { c -> c.copy(softLimiterEnabled = it) } },
                        subtitle = "防止多效果器叠加产生数字爆音削波",
                    )
                }
            }

            SettingsGroup(
                header = "精细变速与独立变调",
                footer = "支持 0.01x 精度微调倍速与独立音调升降，自动保存并作用于所有音频队列。",
            ) {
                SliderRow(
                    icon = SfIcons.Performance,
                    title = "播放倍速",
                    value = String.format(Locale.US, "%.2fx", speed),
                    sliderValue = speed.coerceIn(0.5f, 2.0f),
                    onSliderValue = { raw ->
                        val snapped = (raw * 100f).roundToInt() / 100f
                        MonsterAudioBus.update { c -> c.copy(playbackSpeed = snapped) }
                    },
                    valueRange = 0.5f..2.0f,
                    steps = 149,
                )
                RowDivider()
                SliderRow(
                    icon = SfIcons.Tune,
                    title = "独立音高 (Pitch)",
                    value = String.format(Locale.US, "%.2fx", pitch),
                    sliderValue = pitch.coerceIn(0.5f, 2.0f),
                    onSliderValue = { raw ->
                        val snapped = (raw * 100f).roundToInt() / 100f
                        MonsterAudioBus.update { c -> c.copy(playbackPitch = snapped) }
                    },
                    valueRange = 0.5f..2.0f,
                    steps = 149,
                )
                RowDivider()
                DestructiveRow(label = "重置 Studio DSP 与倍速音高") {
                    MonsterAudioBus.update {
                        MonsterDspConfig(visualizerEnabled = it.visualizerEnabled)
                    }
                    AppSettings.setPlaybackSpeed(1.0f)
                    AppSettings.setPlaybackPitch(1.0f)
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

/**
 * Refined Apple Music-styled live 32-band logarithmic FFT spectrum card.
 * Isolated composable leaf: reads State inside Canvas so 30 Hz spectrum ticks
 * invalidate ONLY draw phase without recomposing even this composable.
 */
@Composable
fun LiveSpectrumCard(
    modifier: Modifier = Modifier,
    heightDp: Int = 92,
    monochrome: Boolean = false,
) {
    val bandsState = MonsterAudioBus.spectrum32.collectAsStateWithLifecycle()
    val accent = if (monochrome) Color.White else MaterialTheme.colorScheme.primary
    val secondary = if (monochrome) Color.White.copy(alpha = 0.38f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)
    val trackBg = if (monochrome) Color.Transparent else MaterialTheme.colorScheme.background.copy(alpha = 0.45f)

    Box(
        modifier = modifier
            .height(heightDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(trackBg)
            .clipToBounds()
            .padding(horizontal = if (monochrome) 0.dp else 10.dp, vertical = if (monochrome) 0.dp else 10.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val bands = bandsState.value
            val count = bands.size.coerceAtLeast(1)
            val gap = (size.width / count) * 0.32f
            val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
            val radius = CornerRadius(barW / 2f, barW / 2f)
            val activeBrush = Brush.verticalGradient(
                colors = listOf(accent.copy(alpha = 0.92f), accent.copy(alpha = 0.44f)),
                startY = 0f,
                endY = size.height,
            )
            for (i in 0 until count) {
                val mag = bands[i].coerceIn(0f, 1f)
                val barH = (mag * size.height).coerceAtLeast(barW)
                val x = i * (barW + gap)
                val y = size.height - barH
                if (mag > 0.04f) {
                    drawRoundRect(
                        brush = activeBrush,
                        topLeft = Offset(x, y),
                        size = Size(barW, barH),
                        cornerRadius = radius,
                    )
                } else {
                    drawRoundRect(
                        color = secondary,
                        topLeft = Offset(x, y),
                        size = Size(barW, barH),
                        cornerRadius = radius,
                    )
                }
            }
        }
    }
}

/**
 * Native Apple Music-styled 15-Band Graphic EQ + AutoEQ Headphone Calibration panel,
 * embedded cleanly as the 3rd segment ("15段 · AutoEQ") inside [EqualizerScreen].
 * Uses Nightingale's vertical canvas [BandFader] — zero horizontal slider overflow!
 */
@Composable
internal fun Eq15BandAutoEqSection(enabled: Boolean) {
    val eq15 by Booming15BandEq.state.collectAsStateWithLifecycle()
    var showImportBox by remember { mutableStateOf(false) }
    var importName by remember { mutableStateOf("自定义 AutoEQ") }
    var importText by remember { mutableStateOf("") }
    var importStatus by remember { mutableStateOf<String?>(null) }

    SettingsGroup(
        header = "15 段硬件级均衡器 (DynamicsProcessing)",
        footer = "基于 Android DynamicsProcessing 15 段高精度参量滤波，左右滑动可调节全部 25 Hz – 16 kHz 频段。",
    ) {
        SettingsRow(
            icon = SfIcons.Sliders,
            title = "启用 15 段高精度均衡器",
            subtitle = if (eq15.enabled) {
                eq15.activeProfileName?.let { "已启用 · $it" } ?: "已启用 · 自定义曲线"
            } else {
                "关闭"
            },
            trailing = {
                IosSwitch(
                    checked = eq15.enabled,
                    onCheckedChange = { Booming15BandEq.setEnabled(it) },
                    enabled = enabled,
                )
            },
            onClick = { if (enabled) Booming15BandEq.setEnabled(!eq15.enabled) },
            enabled = enabled,
        )
        RowDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = ROW_INSET - 4.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Booming15BandEq.FREQUENCIES_HZ.forEachIndexed { index, hz ->
                val value = eq15.bandsDb.getOrElse(index) { 0f }
                Column(
                    modifier = Modifier.width(38.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (abs(value) < 0.05f) "0" else String.format(Locale.US, "%+.0f", value),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (abs(value) < 0.05f) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        maxLines = 1,
                        softWrap = false,
                    )
                    Spacer(Modifier.height(6.dp))
                    BandFader(
                        value = value,
                        enabled = enabled && eq15.enabled,
                        range = 15f,
                        onChange = { updated -> Booming15BandEq.setBandGain(index, updated) },
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (hz < 1000f) hz.roundToInt().toString() else {
                            val khz = hz / 1000f
                            if (hz % 1000f == 0f) "${khz.roundToInt()}k" else String.format(Locale.US, "%.1fk", khz)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        RowDivider()
        DestructiveRow(
            label = "重置 15 段均衡器为平坦",
            enabled = enabled,
        ) {
            Booming15BandEq.resetFlat()
        }
    }

    SettingsGroup(
        header = "AutoEQ 耳机频响校准",
        footer = "内置主流耳机 Harman 2019 目标频响曲线，同时支持导入 GraphicEQ / Equalizer APO ParametricEQ 配置。",
    ) {
        Booming15BandEq.BUILTIN_AUTOEQ_PROFILES.forEachIndexed { idx, profile ->
            if (idx > 0) RowDivider()
            val selected = eq15.enabled && eq15.activeProfileName == profile.name
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled) {
                        Booming15BandEq.applyAutoEqProfile(profile)
                    }
                    .padding(horizontal = ROW_INSET, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = SfIcons.Bluetooth,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = profile.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (selected) {
                    Icon(
                        imageVector = SfIcons.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        RowDivider()
        SettingsRow(
            icon = SfIcons.Tune,
            title = if (showImportBox) "收起自定义 AutoEQ 导入" else "导入 GraphicEQ / ParametricEQ 曲线",
            subtitle = importStatus ?: "粘贴 AutoEQ / Wavelet / Equalizer APO 文本即可应用",
            onClick = { showImportBox = !showImportBox },
            enabled = enabled,
        )
        if (showImportBox) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ROW_INSET, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PillTextField(
                    value = importName,
                    onValueChange = { importName = it },
                    placeholder = "配置名称（如 IE600）",
                    container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                )
                PillTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    placeholder = "粘贴 GraphicEQ: 25 -1.2; ... 或 Filter 1: ON PK Fc ...",
                    container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                )
                Button(
                    onClick = {
                        val parsed = AutoEqParser.parse(importName.ifBlank { "自定义 AutoEQ" }, importText)
                        if (parsed != null) {
                            Booming15BandEq.applyAutoEqProfile(parsed)
                            importStatus = "已应用：${parsed.name}（${parsed.points.size} 个频点）"
                            showImportBox = false
                        } else {
                            importStatus = "解析失败：请确认包含 GraphicEQ: 或 Filter 频点行"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("解析并应用到 15 段均衡器")
                }
            }
        }
    }
}

/**
 * Native Apple Music-styled Settings subpage for self-hosted WebDAV & GitHub Cloud Sync.
 * Restores all snapshot fields (favorites, local folder filter, Auralis mastering, 15-band EQ).
 */
@Composable
fun CloudSyncScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val initial = remember { NeriCloudSync.loadConfig() }
    var webDavUrl by remember { mutableStateOf(initial.webDavUrl) }
    var webDavUser by remember { mutableStateOf(initial.webDavUser) }
    var webDavPass by remember { mutableStateOf(initial.webDavPassword) }
    var ghToken by remember { mutableStateOf(initial.githubToken) }
    var ghRepo by remember { mutableStateOf(initial.githubRepo) }
    var ghBranch by remember { mutableStateOf(initial.githubBranch.ifBlank { "main" }) }
    var statusText by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun saveAll() {
        NeriCloudSync.saveConfig(
            CloudSyncConfig(
                webDavUrl = webDavUrl.trim(),
                webDavUser = webDavUser.trim(),
                webDavPassword = webDavPass,
                githubToken = ghToken.trim(),
                githubRepo = ghRepo.trim(),
                githubBranch = ghBranch.trim().ifBlank { "main" },
            ),
        )
    }

    fun buildSnapshot(): MusicLibrarySnapshot {
        val filter = BoomingLocalFilter.config.value
        val eq15 = Booming15BandEq.state.value
        val favorites = LikeState.overrides.value
            .filterValues { it == LikeStatus.LIKE }
            .keys
            .toList()
        return MusicLibrarySnapshot(
            favoriteIds = favorites,
            folderWhitelist = filter.whitelistPaths,
            folderBlacklist = filter.blacklistPaths,
            autoMasterEnabled = AuralisMasteringEngine.enabled.value,
            autoMasterIntensity = AuralisMasteringEngine.intensity.value,
            eqBands15Db = eq15.bandsDb,
            activeAutoEqName = eq15.activeProfileName,
        )
    }

    fun applySnapshot(snap: MusicLibrarySnapshot) {
        AuralisMasteringEngine.setEnabled(snap.autoMasterEnabled)
        AuralisMasteringEngine.setIntensity(snap.autoMasterIntensity)
        BoomingLocalFilter.update {
            it.copy(
                whitelistPaths = snap.folderWhitelist,
                blacklistPaths = snap.folderBlacklist,
            )
        }
        if (snap.eqBands15Db.size == Booming15BandEq.FREQUENCIES_HZ.size) {
            snap.eqBands15Db.forEachIndexed { idx, gain -> Booming15BandEq.setBandGain(idx, gain) }
            if (snap.eqBands15Db.any { abs(it) > 0.05f }) {
                Booming15BandEq.setEnabled(true)
            }
        }
        snap.favoriteIds.forEach { id -> LikeState.set(id, LikeStatus.LIKE) }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding),
        ) {
            SettingsPageTitle("自建云同步")

            if (!statusText.isNullOrBlank()) {
                SettingsGroup(topSpacing = 0.dp) {
                    SettingsRow(
                        icon = SfIcons.Cloud,
                        title = "同步状态",
                        subtitle = statusText,
                    )
                }
            }

            SettingsGroup(
                header = "WebDAV 同步",
                footer = "可将喜爱曲目、本地扫描过滤规则、Auralis 母带及 15 段均衡器加密同步至坚果云、Nextcloud 或 AList。",
                topSpacing = if (statusText.isNullOrBlank()) 0.dp else 18.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PillTextField(
                        value = webDavUrl,
                        onValueChange = { webDavUrl = it },
                        placeholder = "WebDAV 目录地址 (https://...)",
                        container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                    )
                    PillTextField(
                        value = webDavUser,
                        onValueChange = { webDavUser = it },
                        placeholder = "用户名",
                        container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                    )
                    PillTextField(
                        value = webDavPass,
                        onValueChange = { webDavPass = it },
                        placeholder = "应用密码",
                        isPassword = true,
                        container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                saveAll()
                                statusText = "正在上传至 WebDAV…"
                                scope.launch {
                                    statusText = NeriCloudSync.pushWebDav(buildSnapshot()).fold(
                                        onSuccess = { "WebDAV 同步上传成功" },
                                        onFailure = { "上传失败：${it.message}" },
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(SfIcons.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("上传")
                        }
                        OutlinedButton(
                            onClick = {
                                saveAll()
                                statusText = "正在从 WebDAV 恢复…"
                                scope.launch {
                                    statusText = NeriCloudSync.pullWebDav().fold(
                                        onSuccess = { snap ->
                                            applySnapshot(snap)
                                            "已从 WebDAV 恢复（${snap.favoriteIds.size} 首喜爱及全部音效配置）"
                                        },
                                        onFailure = { "恢复失败：${it.message}" },
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(SfIcons.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("恢复")
                        }
                    }
                }
            }

            SettingsGroup(
                header = "GitHub 仓库同步",
                footer = "使用 Personal Access Token 将 JSON 快照保存到你的私有或公开 GitHub 仓库。",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PillTextField(
                        value = ghRepo,
                        onValueChange = { ghRepo = it },
                        placeholder = "仓库 (owner/repo)",
                        container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                    )
                    PillTextField(
                        value = ghBranch,
                        onValueChange = { ghBranch = it },
                        placeholder = "分支 (默认 main)",
                        container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                    )
                    PillTextField(
                        value = ghToken,
                        onValueChange = { ghToken = it },
                        placeholder = "GitHub Personal Access Token",
                        isPassword = true,
                        container = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                saveAll()
                                statusText = "正在推送至 GitHub…"
                                scope.launch {
                                    statusText = NeriCloudSync.pushGitHub(buildSnapshot()).fold(
                                        onSuccess = { "GitHub 同步上传成功" },
                                        onFailure = { "推送失败：${it.message}" },
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(SfIcons.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("推送")
                        }
                        OutlinedButton(
                            onClick = {
                                saveAll()
                                statusText = "正在从 GitHub 拉取…"
                                scope.launch {
                                    statusText = NeriCloudSync.pullGitHub().fold(
                                        onSuccess = { snap ->
                                            applySnapshot(snap)
                                            "已从 GitHub 恢复（${snap.favoriteIds.size} 首喜爱及全部音效配置）"
                                        },
                                        onFailure = { "拉取失败：${it.message}" },
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(SfIcons.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("拉取")
                        }
                    }
                }
                RowDivider()
                SettingsRow(
                    icon = SfIcons.Check,
                    title = "仅保存同步配置",
                    subtitle = "加密存储到本地，不立即上传",
                    onClick = {
                        saveAll()
                        statusText = "同步配置已加密保存"
                    },
                )
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}
