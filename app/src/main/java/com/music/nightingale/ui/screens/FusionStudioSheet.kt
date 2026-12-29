package com.music.nightingale.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.nightingale.data.booming.BoomingLocalFilter
import com.music.nightingale.data.booming.BoomingSmartPlaylists
import com.music.nightingale.data.booming.ListenBrainzScrobbler
import com.music.nightingale.data.neri.BiliCookieStore
import com.music.nightingale.data.neri.CloudSyncConfig
import com.music.nightingale.data.neri.MusicLibrarySnapshot
import com.music.nightingale.data.neri.NeriCloudSync
import com.music.nightingale.data.neri.NeriLyricsBridge
import com.music.nightingale.data.neri.NeteaseCookieStore
import com.music.nightingale.data.sources.SourceRegistry
import com.music.nightingale.playback.booming.Booming15BandEq
import com.music.nightingale.playback.fusion.AuralisMasteringEngine
import com.music.nightingale.playback.fusion.MonsterAudioBus
import com.music.nightingale.playback.harmony.HarmonyMediaControlAdapter
import com.music.nightingale.ui.components.ContinuousCornerShape
import com.music.nightingale.ui.components.IosSwitch
import com.music.nightingale.ui.theme.AccentRed
import kotlinx.coroutines.launch
import java.util.Locale

private enum class FusionTab(val label: String) {
    PRO_SOUND("专业音效台"),
    SOURCES("多源·签到"),
    EQ15("15段EQ·AutoEQ"),
    AURALIS("Auralis母带"),
    MONSTER("MonsterDSP"),
    HARMONY("系统联动·同步"),
    ABOUT("关于"),
}

@Composable
private fun tabIconFor(tab: FusionTab) = when (tab) {
    FusionTab.PRO_SOUND -> com.music.nightingale.ui.icons.SfIcons.SurroundSound
    FusionTab.SOURCES -> com.music.nightingale.ui.icons.SfIcons.MusicNote
    FusionTab.EQ15 -> com.music.nightingale.ui.icons.SfIcons.GraphicEq
    FusionTab.AURALIS -> com.music.nightingale.ui.icons.SfIcons.AutoAwesome
    FusionTab.MONSTER -> com.music.nightingale.ui.icons.SfIcons.Tune
    FusionTab.HARMONY -> com.music.nightingale.ui.icons.SfIcons.Cloud
    FusionTab.ABOUT -> com.music.nightingale.ui.icons.SfIcons.Info
}

/**
 * Unified Fusion Studio built strictly with Nightingale's Apple Music design specification & animation aesthetics:
 * SF Pro Display typography, GroupShape (14dp) inset grouped cards, Dark/Light monochrome surfaces with
 * primary accent, IosSwitch controls, and smooth spring transitions.
 */
@Composable
fun FusionStudioDialog(
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf(FusionTab.PRO_SOUND) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 780.dp)
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    // Header aligned with Nightingale's SettingsPageTitle layout
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "音频与多源工坊",
                                style = MaterialTheme.typography.displayLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "专业智能音效台 · 全景声 · 5.1 环绕 · 至臻母带 · 15 段均衡器 · 多源曲库",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = onDismiss) {
                            Text(
                                text = "完成",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    // Capsule tab strip aligned with Nightingale's monochrome + primary pill palette
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = GROUP_INSET, vertical = 4.dp)
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FusionTab.entries.forEach { tab ->
                            val active = tab == selectedTab
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(
                                        if (active) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant,
                                    )
                                    .clickable { selectedTab = tab }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                androidx.compose.material3.Icon(
                                    imageVector = tabIconFor(tab),
                                    contentDescription = null,
                                    tint = if (active) Color.White else MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (active) Color.White else MaterialTheme.colorScheme.onBackground,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }

                    // Tab content with smooth fade transition
                    AnimatedContent(
                        targetState = selectedTab,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        modifier = Modifier.weight(1f),
                        label = "FusionStudioTab",
                    ) { tab ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(bottom = 36.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            when (tab) {
                                FusionTab.PRO_SOUND -> ProSoundConsoleSection(topSpacing = 6.dp)
                                FusionTab.SOURCES -> SourcesAndLyricsTab()
                                FusionTab.EQ15 -> BoomingEq15Tab()
                                FusionTab.AURALIS -> AuralisMasteringTab()
                                FusionTab.MONSTER -> MonsterDspTab()
                                FusionTab.HARMONY -> HarmonyAndSyncTab()
                                FusionTab.ABOUT -> AboutNightingaleContent()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FusionCard(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    SettingsGroup(
        header = title,
        footer = subtitle,
        topSpacing = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ROW_INSET, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun FusionToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IosSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SourcesAndLyricsTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val neteaseNick by NeteaseCookieStore.nickname.collectAsStateWithLifecycle()
    val neteaseCookies by NeteaseCookieStore.cookies.collectAsStateWithLifecycle()
    val biliCookies by BiliCookieStore.cookies.collectAsStateWithLifecycle()
    val kugouState by com.music.nightingale.data.domestic.KugouConceptStore.state.collectAsStateWithLifecycle()
    val sodaState by com.music.nightingale.data.domestic.SodaMusicStore.state.collectAsStateWithLifecycle()
    val checkInState by com.music.nightingale.data.domestic.AutoCheckInManager.state.collectAsStateWithLifecycle()
    val floatingLyrics by NeriLyricsBridge.floatingLyricsEnabled.collectAsStateWithLifecycle()
    val btLyrics by NeriLyricsBridge.bluetoothLyricsEnabled.collectAsStateWithLifecycle()
    val localFilter by BoomingLocalFilter.config.collectAsStateWithLifecycle()
    val smartRecords by BoomingSmartPlaylists.records.collectAsStateWithLifecycle()

    var neteaseInput by remember { mutableStateOf("") }
    var biliInput by remember { mutableStateOf("") }
    var kugouInput by remember { mutableStateOf("") }
    var sodaCookieInput by remember { mutableStateOf("") }
    var sodaBaseInput by remember { mutableStateOf(sodaState.customBaseUrl) }
    var subUrl by remember { mutableStateOf("") }
    var subUser by remember { mutableStateOf("") }
    var subPass by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var blacklistInput by remember { mutableStateOf("") }

    // 1. 每日自动签到中心（酷狗概念版 VIP · 网易云 · 汽水音乐）
    FusionCard(
        title = "每日自动签到中心（酷狗概念版 VIP · 网易云 · 汽水）",
        subtitle = "参考 KuGouMusicApi / KuGouLiteVipAutoClaim · 按北京时间自动执行并后台每 12 小时巡检",
    ) {
        FusionToggleRow(
            title = "启用每日自动签到",
            subtitle = if (checkInState.lastRunTimestamp.isNotBlank()) "上次执行：${checkInState.lastRunTimestamp}" else "启动时及后台联网自动签到领 VIP / 云贝",
            checked = checkInState.enabled,
            onCheckedChange = com.music.nightingale.data.domestic.AutoCheckInManager::setEnabled,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        Text(
            text = "酷狗概念版：${checkInState.kugou.summary}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "网易云音乐：${checkInState.netease.summary}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "汽水音乐：${checkInState.soda.summary}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Button(
            onClick = {
                com.music.nightingale.data.domestic.AutoCheckInManager.launchAllCheckIns(force = true)
                statusMsg = "已在后台启动全部签到（关闭弹窗不会中断酷狗广告 VIP 领取）"
            },
            enabled = !checkInState.running,
            colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
        ) {
            Text(if (checkInState.running) "后台签到中..." else "立即全部签到", color = Color.White)
        }
    }

    // 2. 酷狗音乐概念版（appid=3116）
    FusionCard(
        title = "酷狗音乐概念版（自动领每日概念版 VIP）",
        subtitle = "支持无损/320k 解析与每日听歌上报 / 广告次数自动领 VIP",
    ) {
        Text(
            text = if (kugouState.isLoggedIn) {
                "酷狗已登录：${kugouState.nickname.ifBlank { "UID ${kugouState.userid}" }}${if (kugouState.vipType > 0) " · VIP" else ""}"
            } else {
                "酷狗状态：未登录（仅免费曲目可搜索/播放；VIP/付费曲需登录酷狗概念版）"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        OutlinedTextField(
            value = kugouInput,
            onValueChange = { kugouInput = it },
            label = { Text("粘贴酷狗 Cookie（token=...; userid=...; dfid=...）或 userid:token") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val raw = kugouInput.trim()
                    if (raw.isNotEmpty()) {
                        scope.launch {
                            val parsed = com.music.nightingale.data.domestic.parseKugouCookieOrPair(raw)
                            if (parsed == null) {
                                statusMsg = "未找到有效的 token/t 与 userid/KugooID（也支持 userid:token）"
                                return@launch
                            }
                            when (val verified = com.music.nightingale.data.domestic.KugouConceptClient
                                .verifyLogin(parsed.token, parsed.userid)) {
                                is com.music.nightingale.data.domestic.KugouLoginVerification.Valid -> {
                                    val current = com.music.nightingale.data.domestic.KugouConceptStore.state.value
                                    com.music.nightingale.data.domestic.KugouConceptStore.saveLogin(
                                        token = parsed.token,
                                        userid = parsed.userid,
                                        dfid = parsed.dfid.ifBlank { current.dfid },
                                        nickname = verified.nickname.ifBlank { parsed.nickname },
                                        vipType = if (verified.vipType > 0) verified.vipType else parsed.vipType,
                                        vipToken = parsed.vipToken,
                                        tokenFresh = false,
                                    )
                                    kugouInput = ""
                                    statusMsg = "酷狗概念版登录成功 · ${verified.nickname.ifBlank { "已登录" }}"
                                    com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                                }
                                is com.music.nightingale.data.domestic.KugouLoginVerification.Invalid ->
                                    statusMsg = verified.message
                                is com.music.nightingale.data.domestic.KugouLoginVerification.Unavailable ->
                                    statusMsg = verified.message
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            ) { Text("保存酷狗凭证", color = Color.White) }
            if (kugouState.isLoggedIn) {
                TextButton(
                    onClick = {
                        com.music.nightingale.data.domestic.AutoCheckInManager.launchKugouClaim()
                        statusMsg = "已在后台领取酷狗听歌+广告 VIP（关闭页面不中断）"
                    },
                    enabled = !checkInState.running,
                ) { Text("领今日VIP", color = AccentRed) }
                TextButton(
                    onClick = {
                        com.music.nightingale.data.domestic.KugouConceptStore.clear()
                        statusMsg = "已清除酷狗登录"
                    },
                ) { Text("退出") }
            }
        }
    }

    // 3. 汽水音乐（Soda Music / Luna）
    FusionCard(
        title = "汽水音乐（Soda Music / Luna）",
        subtitle = "参考 MeloX-Android / mygo-music-qishui · 支持多源搜索、猜你喜欢推荐流与权益检查",
    ) {
        Text(
            text = if (sodaState.isLoggedIn) "汽水状态：已绑定账号 Cookie" else "汽水状态：游客可浏览推荐与搜索（用登录弹窗网页/扫码登录后可访问个人歌单）",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        OutlinedTextField(
            value = sodaCookieInput,
            onValueChange = { sodaCookieInput = it },
            label = { Text("粘贴汽水音乐 Cookie（含 sessionid / ttwid）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = sodaBaseInput,
            onValueChange = { sodaBaseInput = it },
            label = { Text("可选：自建汽水签名代理地址（留空则直连 api.qishui.com）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val baseChanged = sodaBaseInput.trim() != sodaState.customBaseUrl.trim()
                    if (sodaCookieInput.isNotBlank() || baseChanged) {
                        com.music.nightingale.data.domestic.SodaMusicStore.saveCookie(
                            rawCookie = sodaCookieInput.ifBlank { sodaState.cookie },
                            customBaseUrl = sodaBaseInput.trim(),
                        )
                        sodaCookieInput = ""
                        statusMsg = "汽水音乐配置已加密保存"
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            ) { Text("保存汽水配置", color = Color.White) }
            if (sodaState.isLoggedIn) {
                TextButton(
                    onClick = {
                        com.music.nightingale.data.domestic.SodaMusicStore.clear()
                        sodaBaseInput = ""
                        statusMsg = "已清除汽水音乐登录"
                    },
                ) { Text("退出") }
            }
        }
    }

    FusionCard(
        title = "网易云音乐 · Bilibili（NeriPlayer 引擎）",
        subtitle = "YouTube Music 已彻底移除；支持匿名免登录播放与 Cookie 登录获取 VIP/无损音质",
    ) {
        Text(
            text = if (neteaseCookies["MUSIC_U"].isNullOrBlank()) "网易云状态：游客模式可用" else "网易云已登录：${neteaseNick ?: "账号已绑定"}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        OutlinedTextField(
            value = neteaseInput,
            onValueChange = { neteaseInput = it },
            label = { Text("粘贴网易云 Cookie（包含 MUSIC_U）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (neteaseInput.isNotBlank()) {
                        NeteaseCookieStore.saveCookieString(neteaseInput)
                        neteaseInput = ""
                        statusMsg = "网易云 Cookie 已加密保存"
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            ) { Text("保存网易云 Cookie", color = Color.White) }
            if (!neteaseCookies["MUSIC_U"].isNullOrBlank()) {
                TextButton(onClick = { NeteaseCookieStore.clear(); statusMsg = "已清除网易云登录" }) {
                    Text("退出")
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        Text(
            text = if (biliCookies["SESSDATA"].isNullOrBlank()) "Bilibili 状态：匿名 WBI 模式可用" else "Bilibili 已登录（支持大会员 Hi-Res FLAC）",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        OutlinedTextField(
            value = biliInput,
            onValueChange = { biliInput = it },
            label = { Text("粘贴 Bilibili Cookie（包含 SESSDATA）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (biliInput.isNotBlank()) {
                        BiliCookieStore.saveCookieString(biliInput)
                        biliInput = ""
                        statusMsg = "Bilibili Cookie 已加密保存"
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            ) { Text("保存 B站 Cookie", color = Color.White) }
            if (!biliCookies["SESSDATA"].isNullOrBlank()) {
                TextButton(onClick = { BiliCookieStore.clear(); statusMsg = "已清除 B站登录" }) {
                    Text("退出")
                }
            }
        }
    }

    FusionCard(
        title = "Navidrome / OpenSubsonic 自建曲库",
        subtitle = "接入自建无损服务器，与网易云/B站/本地曲库共用队列与 夜莺音乐 播放器",
    ) {
        OutlinedTextField(value = subUrl, onValueChange = { subUrl = it }, label = { Text("服务器地址 (https://...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = subUser, onValueChange = { subUser = it }, label = { Text("用户名") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = subPass, onValueChange = { subPass = it }, label = { Text("密码") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Button(
            onClick = {
                if (subUrl.isNotBlank() && subUser.isNotBlank()) {
                    SourceRegistry.addSubsonicServer("Navidrome", subUrl, subUser, subPass)
                    subUrl = ""; subUser = ""; subPass = ""
                    statusMsg = "Navidrome 服务器已添加"
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
        ) { Text("添加 Navidrome 服务器", color = Color.White) }
    }

    FusionCard(
        title = "多端歌词输出（NeriPlayer + 夜莺音乐 动效）",
        subtitle = "支持 YRC/KRC/TTML/Enhanced-LRC/SRT/VTT 逐字歌词与双语翻译",
    ) {
        FusionToggleRow(
            title = "悬浮毛玻璃桌面歌词",
            subtitle = "夜莺音乐 暗色胶囊悬浮窗，支持上下拖拽",
            checked = floatingLyrics,
            onCheckedChange = { want ->
                if (want && !Settings.canDrawOverlays(context)) {
                    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    runCatching { context.startActivity(intent) }
                    statusMsg = "请先授予悬浮窗权限，再重新开启"
                } else {
                    NeriLyricsBridge.setFloatingLyricsEnabled(want)
                }
            },
        )
        FusionToggleRow(
            title = "蓝牙 / 车载 AVRCP 歌词输出",
            subtitle = "连接蓝牙耳机或车载时实时同步当前歌词",
            checked = btLyrics,
            onCheckedChange = NeriLyricsBridge::setBluetoothLyricsEnabled,
        )
    }

    FusionCard(
        title = "本地曲库过滤与智能歌单（BoomingMusic）",
        subtitle = "已统计 ${smartRecords.size} 首播放记录 · 最短曲目时长 ${localFilter.minDurationSec}s",
    ) {
        Text(
            text = "黑名单目录：${localFilter.blacklistPaths.joinToString(", ").ifBlank { "无" }}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = blacklistInput,
                onValueChange = { blacklistInput = it },
                label = { Text("屏蔽目录名（如 VoiceRecorder）") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    if (blacklistInput.isNotBlank()) {
                        BoomingLocalFilter.addBlacklistPath(blacklistInput)
                        blacklistInput = ""
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            ) { Text("屏蔽", color = Color.White) }
        }
        Text("过滤短音频阈值：${localFilter.minDurationSec} 秒", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = localFilter.minDurationSec.toFloat(),
            onValueChange = { BoomingLocalFilter.setMinDurationSec(it.toInt()) },
            valueRange = 0f..180f,
            colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
        )
    }

    statusMsg?.let { msg ->
        Text(msg, style = MaterialTheme.typography.labelMedium, color = AccentRed, modifier = Modifier.padding(4.dp))
    }
}

@Composable
private fun BoomingEq15Tab() {
    val eqState by Booming15BandEq.state.collectAsStateWithLifecycle()
    var customAutoEqText by remember { mutableStateOf("") }
    var importFeedback by remember { mutableStateOf<String?>(null) }

    FusionCard(
        title = "15 段图形均衡器（BoomingMusic DynamicsProcessing）",
        subtitle = "25 Hz – 16 kHz 高精度 PreEQ + 防削波限幅器 · 当前配置：${eqState.activeProfileName ?: "自定义"}",
    ) {
        FusionToggleRow(
            title = "启用 15 段均衡器",
            subtitle = "API 28+ 自动使用高分辨率 DynamicsProcessing 引擎",
            checked = eqState.enabled,
            onCheckedChange = Booming15BandEq::setEnabled,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Booming15BandEq.FREQUENCIES_HZ.forEachIndexed { idx, hz ->
                val gain = eqState.bandsDb.getOrElse(idx) { 0f }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(56.dp),
                ) {
                    Text(
                        text = String.format(Locale.US, "%+.1f", gain),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (gain != 0f) AccentRed else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = gain,
                        onValueChange = { Booming15BandEq.setBandGain(idx, it) },
                        valueRange = -15f..15f,
                        colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
                    )
                    Text(
                        text = Booming15BandEq.formatFreqLabel(hz),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        TextButton(onClick = { Booming15BandEq.resetFlat() }) {
            Text("重置为平直 (0 dB)", color = AccentRed)
        }
    }

    FusionCard(
        title = "AutoEQ 耳机声学校准预设",
        subtitle = "对数频率插值映射到 15 段均衡器，一键还原耳机参考频响",
    ) {
        Booming15BandEq.BUILTIN_AUTOEQ_PROFILES.forEach { profile ->
            val selected = eqState.activeProfileName == profile.name
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) AccentRed.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { Booming15BandEq.applyAutoEqProfile(profile) }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    profile.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) AccentRed else MaterialTheme.colorScheme.onBackground,
                )
                if (selected) Text("已应用", style = MaterialTheme.typography.labelSmall, color = AccentRed)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        OutlinedTextField(
            value = customAutoEqText,
            onValueChange = { customAutoEqText = it },
            label = { Text("粘贴 GraphicEQ.txt 或 ParametricEQ.txt 导入") },
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                val ok = Booming15BandEq.importAutoEqText("自定义 AutoEQ", customAutoEqText)
                importFeedback = if (ok) "AutoEQ 曲线已导入并生效" else "格式无法识别，请粘贴标准 GraphicEQ / ParametricEQ 文本"
                if (ok) customAutoEqText = ""
            },
            colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
        ) { Text("导入并应用 AutoEQ", color = Color.White) }
        importFeedback?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = AccentRed) }
    }
}

@Composable
private fun AuralisMasteringTab() {
    val enabled by AuralisMasteringEngine.enabled.collectAsStateWithLifecycle()
    val intensity by AuralisMasteringEngine.intensity.collectAsStateWithLifecycle()
    val character by AuralisMasteringEngine.character.collectAsStateWithLifecycle()

    FusionCard(
        title = "Auralis Auto-Mastering 实时自动母带",
        subtitle = "源自 Auralis 桌面端：实时分析响度与三频能量，动态施加平衡母带链与 -0.3 dBFS 峰值保护（支持播放中无爆音切换）",
    ) {
        FusionToggleRow(
            title = "启用实时自动母带增强",
            subtitle = if (enabled) "正在处理 · 增益 ${String.format(Locale.US, "%+.1f dB", character.masterGainDb)}" else "已直通旁路",
            checked = enabled,
            onCheckedChange = AuralisMasteringEngine::setEnabled,
        )
        Text(
            text = "母带增强强度：${(intensity * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Slider(
            value = intensity,
            onValueChange = AuralisMasteringEngine::setIntensity,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
        )
    }

    FusionCard(
        title = "Track Sonic Character · 实时声学指纹",
        subtitle = "实时估算 LUFS：${String.format(Locale.US, "%.1f", character.estimatedLufs)} LUFS · 峰值动态 Crest：${String.format(Locale.US, "%.1f dB", character.crestDb)}",
    ) {
        CharacterMeterRow("能量感 (Energy)", character.energy)
        CharacterMeterRow("温暖度 (Warmth)", character.warmth)
        CharacterMeterRow("明亮度 (Brightness)", character.brightness)
        CharacterMeterRow("动态范围 (Dynamics)", character.dynamics)
    }
}

@Composable
private fun CharacterMeterRow(label: String, value: Float) {
    val animVal by animateFloatAsState(
        targetValue = value.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 260f),
        label = label,
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onBackground)
            Text("${(animVal * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animVal.coerceAtLeast(0.02f))
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Brush.horizontalGradient(listOf(AccentRed, Color(0xFFFF7A59)))),
            )
        }
    }
}

@Composable
private fun MonsterDspTab() {
    val cfg by MonsterAudioBus.config.collectAsStateWithLifecycle()
    val spectrum by MonsterAudioBus.spectrum32.collectAsStateWithLifecycle()
    val chain by MonsterAudioBus.signalChain.collectAsStateWithLifecycle()

    FusionCard(
        title = "32 段对数 FFT 实时频谱可视化（MonsterMusic）",
        subtitle = "512 点零 GC 音频线程 FFT · 32 Hz – 16 kHz 对数频段平滑衰减",
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(92.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF0A0A0D))
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            val count = spectrum.size.coerceAtLeast(1)
            val gap = 3.dp.toPx()
            val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
            for (i in 0 until count) {
                val mag = spectrum[i].coerceIn(0.04f, 1f)
                val barH = size.height * mag
                val x = i * (barW + gap)
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(AccentRed, Color(0xFFFF9F6E)), startY = size.height - barH, endY = size.height),
                    topLeft = Offset(x, size.height - barH),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                )
            }
        }
        FusionToggleRow(
            title = "开启实时频谱采集",
            checked = cfg.visualizerEnabled,
            onCheckedChange = { v -> MonsterAudioBus.update { it.copy(visualizerEnabled = v) } },
        )
    }

    FusionCard(
        title = "Studio DSP 效果器套件与软限幅",
        subtitle = "独立 Dry/Wet 干湿比 + 立体声展宽 + 乒乓延迟 + Schroeder 混响 + 合唱 + Tanh 软限幅",
    ) {
        FusionToggleRow(
            title = "启用 Monster Studio DSP 总开关",
            checked = cfg.enabled,
            onCheckedChange = { v -> MonsterAudioBus.update { it.copy(enabled = v) } },
        )
        Text("立体声展宽 (Spatializer)：${String.format(Locale.US, "%.2fx", cfg.stereoWidth)}", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = cfg.stereoWidth,
            onValueChange = { v -> MonsterAudioBus.update { it.copy(stereoWidth = v) } },
            valueRange = 0f..2f,
            colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
        )
        FusionToggleRow(
            title = "乒乓立体声延迟 (Ping-Pong Echo)",
            subtitle = "延迟 ${cfg.echoDelayMs.toInt()}ms · 湿声 ${(cfg.echoWet * 100).toInt()}%",
            checked = cfg.echoEnabled,
            onCheckedChange = { v -> MonsterAudioBus.update { it.copy(echoEnabled = v) } },
        )
        if (cfg.echoEnabled) {
            Slider(
                value = cfg.echoWet,
                onValueChange = { v -> MonsterAudioBus.update { it.copy(echoWet = v) } },
                valueRange = 0f..0.8f,
                colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
            )
        }
        FusionToggleRow(
            title = "录音室混响 (Studio Reverb)",
            subtitle = "混响湿声 ${(cfg.reverbWet * 100).toInt()}%",
            checked = cfg.reverbEnabled,
            onCheckedChange = { v -> MonsterAudioBus.update { it.copy(reverbEnabled = v) } },
        )
        if (cfg.reverbEnabled) {
            Slider(
                value = cfg.reverbWet,
                onValueChange = { v -> MonsterAudioBus.update { it.copy(reverbWet = v) } },
                valueRange = 0f..0.8f,
                colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
            )
        }
        FusionToggleRow(
            title = "LFO 合唱效果 (Chorus)",
            checked = cfg.chorusEnabled,
            onCheckedChange = { v -> MonsterAudioBus.update { it.copy(chorusEnabled = v) } },
        )
        FusionToggleRow(
            title = "主输出 Tanh 软限幅器",
            checked = cfg.softLimiterEnabled,
            onCheckedChange = { v -> MonsterAudioBus.update { it.copy(softLimiterEnabled = v) } },
        )
    }

    FusionCard(
        title = "精细变速 (0.01x) 与独立变调",
        subtitle = "基于 Sonic 引擎独立调节速度与音高",
    ) {
        Text("播放速度：${String.format(Locale.US, "%.2fx", cfg.playbackSpeed)}", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = cfg.playbackSpeed,
            onValueChange = { v -> MonsterAudioBus.update { it.copy(playbackSpeed = (v * 100).toInt() / 100f) } },
            valueRange = 0.25f..3.0f,
            colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
        )
        Text("独立音高 (Pitch)：${String.format(Locale.US, "%.2fx", cfg.playbackPitch)}", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = cfg.playbackPitch,
            onValueChange = { v -> MonsterAudioBus.update { it.copy(playbackPitch = (v * 100).toInt() / 100f) } },
            valueRange = 0.5f..2.0f,
            colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed),
        )
        TextButton(onClick = { MonsterAudioBus.update { it.copy(playbackSpeed = 1f, playbackPitch = 1f) } }) {
            Text("恢复 1.00x 原速原调", color = AccentRed)
        }
    }

    FusionCard(
        title = "Audio Signal Chain Inspector · 实时音频信号链",
        subtitle = "端到端解码、增益、母带与输出管线状态",
    ) {
        Text(
            text = "1. 采样率与位深：${chain.sampleRateHz} Hz · ${chain.channels}ch · ${chain.encoding}\n" +
                "2. ReplayGain：${String.format(Locale.US, "%+.1f dB", chain.replayGainDb)}\n" +
                "3. 15段EQ / AutoEQ：${if (chain.eq15Enabled) (chain.eq15Profile ?: "自定义") else "旁路"}\n" +
                "4. Auralis 自动母带：${if (chain.auralisMasterEnabled) "${(chain.auralisIntensity * 100).toInt()}%" else "旁路"}\n" +
                "5. Monster Studio DSP：${if (chain.monsterDspEnabled) "已激活" else "旁路"}\n" +
                "6. 速度 / 音高：${String.format(Locale.US, "%.2fx / %.2fx", chain.speed, chain.pitch)}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HarmonyAndSyncTab() {
    val harmony by HarmonyMediaControlAdapter.state.collectAsStateWithLifecycle()
    val lbUser by ListenBrainzScrobbler.username.collectAsStateWithLifecycle()
    val lbEnabled by ListenBrainzScrobbler.enabled.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var lbTokenInput by remember { mutableStateOf("") }
    var syncCfg by remember { mutableStateOf(NeriCloudSync.loadConfig()) }
    var feedback by remember { mutableStateOf<String?>(null) }

    FusionCard(
        title = "系统媒体卡片与状态同步",
        subtitle = "当前系统：${harmony.detectedOsLabel}",
    ) {
        Text(
            text = if (harmony.connectedControllers.isEmpty()) {
                "系统媒体会话已就绪，支持锁屏控制、蓝牙歌词与外部媒体卡片联动"
            } else {
                "已连接系统媒体服务：${harmony.connectedControllers.joinToString(", ")}"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        FusionToggleRow(
            title = "启用系统媒体深度兼容",
            subtitle = "自动同步通知栏、锁屏与跨设备媒体控制会话",
            checked = harmony.harmonyControlCenterEnabled,
            onCheckedChange = HarmonyMediaControlAdapter::setHarmonyControlCenterEnabled,
        )
        FusionToggleRow(
            title = "内嵌封面 Bitmap 同步",
            subtitle = "避免系统卡片读取防盗链或远程封面时显示空白",
            checked = harmony.embedArtworkBitmap,
            onCheckedChange = HarmonyMediaControlAdapter::setEmbedArtworkBitmap,
        )
        FusionToggleRow(
            title = "推送自定义按钮（红心 / 随机）",
            subtitle = "向系统媒体卡片同步附加播控指令并保留上下曲槽位",
            checked = harmony.pushCustomActions,
            onCheckedChange = HarmonyMediaControlAdapter::setPushCustomActions,
        )
    }

    FusionCard(
        title = "ListenBrainz 听歌记录同步（BoomingMusic）",
        subtitle = if (lbUser != null) "已连接：$lbUser" else "未登录",
    ) {
        OutlinedTextField(
            value = lbTokenInput,
            onValueChange = { lbTokenInput = it },
            label = { Text("输入 ListenBrainz User Token") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    scope.launch {
                        feedback = ListenBrainzScrobbler.loginWithToken(lbTokenInput).fold(
                            onSuccess = { lbTokenInput = ""; "ListenBrainz 已登录：$it" },
                            onFailure = { it.message ?: "验证失败" },
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            ) { Text("绑定 Token", color = Color.White) }
            if (lbUser != null) {
                TextButton(onClick = { ListenBrainzScrobbler.logout(); feedback = "已解绑 ListenBrainz" }) {
                    Text("解绑")
                }
            }
        }
        if (lbUser != null) {
            FusionToggleRow(
                title = "启用自动 Scrobble",
                checked = lbEnabled,
                onCheckedChange = ListenBrainzScrobbler::setEnabled,
            )
        }
    }

    FusionCard(
        title = "自建云同步（NeriPlayer · WebDAV / GitHub）",
        subtitle = "同步红心收藏、目录过滤规则、15 段 EQ 与 Auralis 母带配置",
    ) {
        OutlinedTextField(
            value = syncCfg.webDavUrl,
            onValueChange = { syncCfg = syncCfg.copy(webDavUrl = it) },
            label = { Text("WebDAV 目录地址") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = syncCfg.webDavUser,
                onValueChange = { syncCfg = syncCfg.copy(webDavUser = it) },
                label = { Text("WebDAV 账号") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = syncCfg.webDavPassword,
                onValueChange = { syncCfg = syncCfg.copy(webDavPassword = it) },
                label = { Text("WebDAV 密码") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedTextField(
            value = syncCfg.githubRepo,
            onValueChange = { syncCfg = syncCfg.copy(githubRepo = it) },
            label = { Text("GitHub 同步仓库 (owner/repo)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = syncCfg.githubToken,
            onValueChange = { syncCfg = syncCfg.copy(githubToken = it) },
            label = { Text("GitHub PAT Token") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    NeriCloudSync.saveConfig(syncCfg)
                    scope.launch {
                        val snap = MusicLibrarySnapshot(
                            favoriteIds = BoomingSmartPlaylists.favoriteIds(),
                            folderWhitelist = BoomingLocalFilter.config.value.whitelistPaths,
                            folderBlacklist = BoomingLocalFilter.config.value.blacklistPaths,
                            autoMasterEnabled = AuralisMasteringEngine.enabled.value,
                            autoMasterIntensity = AuralisMasteringEngine.intensity.value,
                            eqBands15Db = Booming15BandEq.state.value.bandsDb,
                            activeAutoEqName = Booming15BandEq.state.value.activeProfileName,
                        )
                        feedback = if (syncCfg.webDavUrl.isNotBlank()) {
                            NeriCloudSync.pushWebDav(snap).fold({ "已推送到 WebDAV" }, { it.message })
                        } else {
                            NeriCloudSync.pushGitHub(snap).fold({ "已推送到 GitHub" }, { it.message })
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            ) { Text("上传同步", color = Color.White) }
            TextButton(
                onClick = {
                    NeriCloudSync.saveConfig(syncCfg)
                    scope.launch {
                        val res = if (syncCfg.webDavUrl.isNotBlank()) NeriCloudSync.pullWebDav() else NeriCloudSync.pullGitHub()
                        feedback = res.fold(
                            onSuccess = { snap ->
                                AuralisMasteringEngine.setEnabled(snap.autoMasterEnabled)
                                AuralisMasteringEngine.setIntensity(snap.autoMasterIntensity)
                                "已拉取并恢复配置快照"
                            },
                            onFailure = { it.message ?: "拉取失败" },
                        )
                    }
                },
            ) { Text("从云端恢复", color = AccentRed) }
        }
    }

    feedback?.let { msg ->
        Text(msg, style = MaterialTheme.typography.labelMedium, color = AccentRed, modifier = Modifier.padding(4.dp))
    }
}
