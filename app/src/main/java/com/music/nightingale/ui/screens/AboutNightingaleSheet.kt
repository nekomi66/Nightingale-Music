package com.music.nightingale.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.nightingale.BuildConfig
import com.music.nightingale.R
import com.music.nightingale.ui.components.ContinuousCornerShape
import com.music.nightingale.ui.icons.SfIcons
import com.music.nightingale.ui.theme.AccentRed

private data class UpstreamCredit(
    val name: String,
    val repo: String,
    val license: String,
    val role: String,
    val contribution: String,
)

private val UPSTREAM_CREDITS = listOf(
    UpstreamCredit(
        name = "BitChord",
        repo = "https://github.com/TeamBitChord/BitChord",
        license = "GPL-3.0",
        role = "上游底座与二次开发来源",
        contribution = "Nightingale Music 基于 BitChord（TeamBitChord/BitChord）二次开发，继承其 Android 播放底座、Compose 视觉与动效体系、Liquid Glass / Haze、Media3 / USB DAC / FFmpeg / DSD 与插件系统。原始版权声明保留在相关源文件、LICENSE 与 NOTICE.md 中；本项目仅修改并扩展实现，不改变上游 GPL-3.0 许可。",
    ),
    UpstreamCredit(
        name = "NeriPlayer",
        repo = "https://github.com/cwuom/NeriPlayer",
        license = "GPL-3.0",
        role = "多源流媒体与云同步架构",
        contribution = "提供网易云音乐（WEAPI/EAPI/海外解密）、Bilibili 音乐（WBI/DASH FLAC/CC 字幕）、Navidrome / OpenSubsonic 1.16.1 多源引擎，YRC/KRC 逐字歌词、悬浮毛玻璃歌词与 WebDAV / GitHub 云同步。",
    ),
    UpstreamCredit(
        name = "BoomingMusic",
        repo = "https://github.com/mardous/BoomingMusic",
        license = "GPL-3.0",
        role = "本地曲库与 15 段均衡器",
        contribution = "提供本地曲库目录黑白名单与最短时长过滤、层级目录树、智能歌单、15 段 DynamicsProcessing 均衡器与 AutoEQ 耳机校准、TagLib ReplayGain 与 ListenBrainz Scrobbling。",
    ),
    UpstreamCredit(
        name = "MonsterMusic",
        repo = "https://github.com/ZTFtrue/MonsterMusic",
        license = "Apache-2.0",
        role = "Studio DSP 与实时频谱",
        contribution = "提供 Studio DSP 音频效果器套件（立体声展宽、乒乓延迟、Schroeder 混响、合唱、独立 Dry/Wet 与 Tanh 软限幅）、32 段对数 FFT 实时频谱可视化与 0.01x 精细变速变调。",
    ),
    UpstreamCredit(
        name = "Auralis（桌面端）",
        repo = "https://github.com/matiaszanolli/Auralis",
        license = "理念参考",
        role = "自动母带与声学特征理念",
        contribution = "参考实时 Auto-Mastering 自动母带处理与 Track Sonic Character 声学特征分析理念，基于 Android Media3 采用纯 Kotlin 零 GC 原创实现。",
    ),
    UpstreamCredit(
        name = "KuGouMusicApi · KuGouLiteVipAutoClaim",
        repo = "https://github.com/MakcRe/KuGouMusicApi",
        license = "MIT / 协议参考",
        role = "酷狗概念版接口与登录协议",
        contribution = "参考酷狗音乐概念版签名协议、多品质音流解析、逐字 KRC 歌词、二维码与网页登录，以及每日听歌上报协议参考。",
    ),
    UpstreamCredit(
        name = "JamesDSP",
        repo = "https://github.com/james34602/JamesDSPManager",
        license = "GPL-3.0",
        role = "专业智能音效台声学参考",
        contribution = "参考其双耳交叉馈送、动态低频强化、立体声场展开与电子管谐波染色设计理念，用于构建夜莺音乐的至尊全景声、5.1 虚拟环绕与 Hi-Fi 胆机模式（纯 Kotlin 零 GC 浮点实现）。",
    ),
    UpstreamCredit(
        name = "Airwindows · BS2B · Freeverb",
        repo = "https://github.com/airwindows/airwindows",
        license = "MIT / Public Domain",
        role = "母带泛音激励与双耳环绕模型",
        contribution = "参考 Airwindows (MIT) 泛音激励与空气感高频处理、BS2B (MIT) Bauer 双耳头影交叉馈送模型，以及 Freeverb (Public Domain) 早期反射声场拓扑，实现至臻母带增强与智能自适应声学控制。",
    ),
    UpstreamCredit(
        name = "mygo-music-qishui · MeloX-Android · qishui-api",
        repo = "https://github.com/DaviRain-Su/mygo-music-qishui",
        license = "MIT / 开源协议参考",
        role = "汽水音乐曲库与推荐流",
        contribution = "参考汽水音乐（Soda Music / Luna）网页与扫码登录、个人歌单、搜索、推荐流与音轨解析设计，公开音轨按实际返回的 AAC/M4A 播放。",
    ),
)

/**
 * Dedicated About page for Nightingale Music following Nightingale's Apple Music grouped-settings
 * visual specification with responsive centering on tablets and ultra-wide displays.
 */
@Composable
fun AboutNightingaleDialog(
    onDismiss: () -> Unit,
) {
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "关于",
                            style = MaterialTheme.typography.displayLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        TextButton(onClick = onDismiss) {
                            Text(
                                text = "完成",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 36.dp),
                    ) {
                        AboutNightingaleContent()
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AboutNightingaleContent() {
    val context = LocalContext.current
    val primary = MaterialTheme.colorScheme.primary
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "universal"

    // 1. Exquisite Apple Music style Hero Identity Banner
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = GROUP_INSET, vertical = 6.dp)
            .clip(GroupShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        primary.copy(alpha = 0.14f),
                        surfaceVariant,
                        surfaceVariant,
                    ),
                ),
            )
            .border(
                width = 0.5.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                shape = GroupShape,
            )
            .padding(vertical = 26.dp, horizontal = 20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_nightingale_logo),
                contentDescription = "Nightingale Music",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(84.dp)
                    .clip(
                        ContinuousCornerShape(
                            CornerSize(22.dp),
                            CornerSize(22.dp),
                            CornerSize(22.dp),
                            CornerSize(22.dp),
                        ),
                    )
                    .border(
                        width = 0.8.dp,
                        color = Color.White.copy(alpha = 0.2f),
                        shape = ContinuousCornerShape(
                            CornerSize(22.dp),
                            CornerSize(22.dp),
                            CornerSize(22.dp),
                            CornerSize(22.dp),
                        ),
                    ),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Nightingale Music",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "夜莺音乐",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AboutPillBadge(
                    text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    accent = true,
                )
                AboutPillBadge(
                    text = "开发者 Nekomi",
                    accent = false,
                )
                AboutPillBadge(
                    text = "GPL-3.0",
                    accent = false,
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = "沿袭 Apple Music 设计语言与弹簧动效美学，融合国内多源高解析度曲库、全屏流光背景、逐字歌词与专业 DSP 音频管线的全平台音乐播放器。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
    }

    // 2. Build, Developer & Repository Info (Native Nightingale SettingsGroup)
    SettingsGroup(header = "版本与开发信息") {
        SettingsRow(
            icon = SfIcons.Person,
            title = "开发者",
            value = "Nekomi",
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Info,
            title = "当前版本",
            subtitle = "点击复制完整构建与设备信息",
            value = "v${BuildConfig.VERSION_NAME}",
            onClick = {
                val info = buildString {
                    appendLine("Nightingale Music v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Package: ${BuildConfig.APPLICATION_ID}")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · $primaryAbi")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    append("Repo: https://github.com/nekomi66/Nightingale-Music")
                }
                runCatching {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Nightingale Build Info", info))
                    Toast.makeText(context, "已复制版本与设备信息", Toast.LENGTH_SHORT).show()
                }
            },
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Apps,
            title = "应用包名",
            subtitle = BuildConfig.APPLICATION_ID,
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Storage,
            title = "运行环境",
            subtitle = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · $primaryAbi",
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Info,
            title = "上游项目",
            subtitle = "BitChord（TeamBitChord · GPL-3.0）· 本项目基于其二次开发",
            onClick = { openUrl(context, "https://github.com/TeamBitChord/BitChord") },
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Miscellaneous,
            title = "开源协议",
            value = "GNU GPL v3.0",
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Cloud,
            title = "GitHub 代码仓库",
            subtitle = "nekomi66/Nightingale-Music",
            onClick = { openUrl(context, "https://github.com/nekomi66/Nightingale-Music") },
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Download,
            title = "获取多平台发行版",
            subtitle = "查看手机 / 平板 / Windows / Linux / TV / 手表安装包",
            onClick = { openUrl(context, "https://github.com/nekomi66/Nightingale-Music/releases") },
        )
    }

    // 3. Multi-Platform & Core Capabilities
    SettingsGroup(header = "核心架构与特性亮点") {
        SettingsRow(
            icon = SfIcons.MusicNote,
            title = "多源高解析度曲库",
            subtitle = "网易云音乐 · 酷狗音乐概念版 · 汽水音乐 · Bilibili · Navidrome / Subsonic · 本地无损",
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.GraphicEq,
            title = "专业级音频信号链",
            subtitle = "Hi-Res FLAC / DSD 解码 · USB DAC 独占 Bit-Perfect · 15 段 EQ 与 AutoEQ · Auralis 自动母带 · Monster Studio DSP",
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Appearance,
            title = "沉浸视觉与歌词体验",
            subtitle = "主界面自适应动态流光背景 · 动态专辑封面 · 酷狗 / 网易云逐字歌词 · 多语言直接翻译 · 极速 MV 切换",
        )
        RowDivider()
        SettingsRow(
            icon = SfIcons.Watch,
            title = "全终端形态适配",
            subtitle = "手机 / 折叠屏 / 平板超宽屏侧栏 · Windows & Linux 桌面端 · Android 4.4+ 流畅 TV 端",
        )
    }

    // 4. Upstream Open-Source Projects & Secondary Development Attribution
    SettingsGroup(
        header = "二次开发基于以下开源项目",
        footer = "Nightingale Music 在上述优秀开源项目的基础上进行二次开发、重构与原创扩展，严格遵守 GNU GPL v3.0 及各上游仓库开源协议。点击任意条目可访问对应 GitHub 项目主页。",
    ) {
        UPSTREAM_CREDITS.forEachIndexed { index, credit ->
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = ROW_INSET),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openUrl(context, credit.repo) }
                    .padding(horizontal = ROW_INSET, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = credit.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = credit.role,
                            style = MaterialTheme.typography.labelSmall,
                            color = primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(primary.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = credit.license,
                            style = MaterialTheme.typography.labelSmall,
                            color = primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Icon(
                        imageVector = SfIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = credit.contribution,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = credit.repo.removePrefix("https://"),
                    style = MaterialTheme.typography.labelSmall,
                    color = primary.copy(alpha = 0.85f),
                )
            }
        }
    }

    // 5. License & Colophon
    Text(
        text = "Nightingale Music · Crafted by Nekomi\n依据 GNU General Public License v3.0 开源分发 · 仅供个人学习与高解析度音乐欣赏",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 22.dp),
    )
}

@Composable
private fun AboutPillBadge(
    text: String,
    accent: Boolean,
) {
    val bg = if (accent) {
        AccentRed.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f)
    }
    val fg = if (accent) AccentRed else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
