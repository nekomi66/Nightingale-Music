package com.music.nightingale.ui.screens

import com.music.nightingale.ui.icons.SfIcons
import com.music.nightingale.auth.clearSpotifyWebSession
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.material3.HorizontalDivider
import com.music.nightingale.sharedui.resources.Res
import com.music.nightingale.sharedui.resources.spotify_logo
import org.jetbrains.compose.resources.painterResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.SwitchAccount
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import com.music.nightingale.ui.components.IosSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.nightingale.R
import com.music.nightingale.data.model.Account
import com.music.nightingale.data.settings.AppSettings
import kotlin.math.roundToInt

@Composable
fun AccountAndScrobblingScreen(
    signedIn: Boolean,
    account: Account?,
    channelName: String?,
    onSignIn: () -> Unit,
    onSwitchChannel: () -> Unit,
    onSignOut: () -> Unit,
    onOpenListenBrainzLogin: () -> Unit,
    onOpenLastfmLogin: () -> Unit,
    onOpenDiscord: () -> Unit,
    onOpenSpotify: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val lastfmEnabled by AppSettings.lastfmEnabled.collectAsStateWithLifecycle()
    val lastfmUsername by AppSettings.lastfmUsername.collectAsStateWithLifecycle()
    val lastfmSessionKey by AppSettings.lastfmSessionKey.collectAsStateWithLifecycle()
    val lastfmScrobbleEnabled by AppSettings.lastfmScrobbleEnabled.collectAsStateWithLifecycle()
    val lastfmNowPlayingEnabled by AppSettings.lastfmNowPlaying.collectAsStateWithLifecycle()
    val lastfmPrimaryArtistOnly by AppSettings.lastfmPrimaryArtistOnly.collectAsStateWithLifecycle()
    val scrobbleMinDuration by AppSettings.scrobbleMinDuration.collectAsStateWithLifecycle()
    val scrobbleDelayPercent by AppSettings.scrobbleDelayPercent.collectAsStateWithLifecycle()
    val scrobbleDelaySeconds by AppSettings.scrobbleDelaySeconds.collectAsStateWithLifecycle()
    val listenBrainzEnabled by AppSettings.listenBrainzEnabled.collectAsStateWithLifecycle()
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()
    val listenBrainzPrimaryArtistOnly by AppSettings.listenBrainzPrimaryArtistOnly.collectAsStateWithLifecycle()
    val discordToken by AppSettings.discordToken.collectAsStateWithLifecycle()
    val discordUsername by AppSettings.discordUsername.collectAsStateWithLifecycle()
    val discordRpcEnabled by AppSettings.discordRpcEnabled.collectAsStateWithLifecycle()
    val spotifyConnected by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    val youtubePremiumAudio by AppSettings.youtubePremiumAudio.collectAsStateWithLifecycle()

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
    Column(
        modifier = Modifier
            .widthIn(max = 780.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.account_integrations))

        val neteaseNick by com.music.nightingale.data.neri.NeteaseCookieStore.nickname.collectAsStateWithLifecycle()
        val neteaseCookies by com.music.nightingale.data.neri.NeteaseCookieStore.cookies.collectAsStateWithLifecycle()
        val biliCookies by com.music.nightingale.data.neri.BiliCookieStore.cookies.collectAsStateWithLifecycle()
        val kugouState by com.music.nightingale.data.domestic.KugouConceptStore.state.collectAsStateWithLifecycle()
        val sodaState by com.music.nightingale.data.domestic.SodaMusicStore.state.collectAsStateWithLifecycle()
        val kuwoState by com.music.nightingale.data.domestic.KuwoMusicStore.state.collectAsStateWithLifecycle()
        val qqState by com.music.nightingale.data.domestic.QqMusicStore.state.collectAsStateWithLifecycle()
        val miguState by com.music.nightingale.data.domestic.MiguMusicStore.state.collectAsStateWithLifecycle()
        val huaweiState by com.music.nightingale.data.domestic.HuaweiMusicStore.state.collectAsStateWithLifecycle()
        val xiaomiState by com.music.nightingale.data.domestic.XiaomiMusicStore.state.collectAsStateWithLifecycle()
        val appleState by com.music.nightingale.data.domestic.AppleMusicStore.state.collectAsStateWithLifecycle()
        val neteaseLoggedIn = !neteaseCookies["MUSIC_U"].isNullOrBlank()
        val biliLoggedIn = !biliCookies["SESSDATA"].isNullOrBlank()

        var activeLoginPlatform by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf<com.music.nightingale.ui.components.DomesticLoginPlatform?>(null)
        }
        var checkInStatus by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
        val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()

        SettingsGroup(
            header = "音乐平台账号（内置一键登录）",
            footer = "点击任意平台即可在应用内直接登录，自动捕获并保存登录态，同步个人收藏歌单与专属推荐流。",
            topSpacing = 0.dp,
        ) {
            SettingsRow(
                icon = SfIcons.Person,
                title = "网易云音乐",
                subtitle = if (neteaseLoggedIn) "已登录${neteaseNick?.let { " · $it" }.orEmpty()} · 点击重新登录" else "点击打开内置登录（解锁心动推荐与高清音质）",
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.NETEASE },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.MusicNote,
                title = "QQ 音乐",
                subtitle = if (qqState.isLoggedIn) {
                    "已登录 ${qqState.nickname.ifBlank { qqState.uin.ifBlank { "QQ 账号" } }} · 已同步歌单"
                } else {
                    "点击打开内置登录（同步 QQ 音乐收藏歌单与推荐流）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.QQ },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.GraphicEq,
                title = "酷狗音乐概念版",
                subtitle = if (kugouState.isLoggedIn) {
                    "已登录 ${kugouState.nickname.ifBlank { kugouState.userid }} · ${kugouState.lastCheckInMessage.ifBlank { "每日自动签到" }}"
                } else {
                    "点击打开内置登录（同步酷狗概念版曲库与歌单）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.KUGOU },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = "汽水音乐",
                subtitle = if (sodaState.isLoggedIn) {
                    "已登录 · ${sodaState.lastCheckInMessage.ifBlank { "每日自动打卡已开启" }}"
                } else {
                    "点击打开内置登录（解锁推荐流与每日打卡）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.SODA },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.MusicNote,
                title = "酷我音乐",
                subtitle = if (kuwoState.isLoggedIn) {
                    "已登录 ${kuwoState.nickname.ifBlank { kuwoState.userid.ifBlank { "酷我账号" } }} · 已同步歌单"
                } else {
                    "点击打开内置登录（同步酷我歌单与高品音质）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.KUWO },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.GraphicEq,
                title = "咪咕音乐",
                subtitle = if (miguState.isLoggedIn) {
                    "已登录 ${miguState.nickname.ifBlank { miguState.userId.ifBlank { "咪咕账号" } }} · 已同步歌单"
                } else {
                    "点击打开内置登录（同步咪咕音乐收藏歌单与推荐流）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.MIGU },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = "华为音乐",
                subtitle = if (huaweiState.isLoggedIn) {
                    "已登录 ${huaweiState.nickname.ifBlank { huaweiState.userId.ifBlank { "华为账号" } }} · 已同步歌单"
                } else {
                    "点击打开内置登录（同步华为音乐收藏歌单与推荐流）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.HUAWEI },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = "小米音乐",
                subtitle = if (xiaomiState.isLoggedIn) {
                    "已登录 ${xiaomiState.nickname.ifBlank { xiaomiState.userId.ifBlank { "小米账号" } }} · 已同步歌单"
                } else {
                    "点击打开内置登录（同步小米音乐收藏歌单与推荐流）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.XIAOMI },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.MusicNote,
                title = "Apple Music",
                subtitle = if (appleState.isLoggedIn) {
                    "已登录 ${appleState.nickname.ifBlank { "Apple Music" }} · 已同步资料库歌单"
                } else {
                    "点击打开内置登录（同步 Apple Music 资料库歌单与热播榜）"
                },
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.APPLE },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.MusicNote,
                title = "Bilibili 音乐",
                subtitle = if (biliLoggedIn) "已登录 · 支持无损音质与 MV 视频流" else "点击打开内置登录（解锁 Hi-Res 与 MV）",
                onClick = { activeLoginPlatform = com.music.nightingale.ui.components.DomesticLoginPlatform.BILI },
            )
        }

        val autoCheckInState by com.music.nightingale.data.domestic.AutoCheckInManager.state.collectAsStateWithLifecycle()

        SettingsGroup(
            header = "每日自动签到",
            footer = "开启后每 12 小时按北京时间自动执行酷狗概念版领 VIP、网易云云贝签到与汽水音乐打卡。" +
                if (autoCheckInState.lastRunTimestamp.isNotBlank()) " 上次执行：${autoCheckInState.lastRunTimestamp}。" else "",
        ) {
            SettingsRow(
                icon = SfIcons.Clock,
                title = "启用后台定时自动签到",
                subtitle = if (autoCheckInState.enabled) {
                    if (autoCheckInState.lastRunTimestamp.isNotBlank()) {
                        "已开启 · 上次执行 ${autoCheckInState.lastRunTimestamp}"
                    } else {
                        "已开启 · 每 12 小时按北京时间自动检查"
                    }
                } else {
                    "已暂停后台定时任务"
                },
                trailing = {
                    IosSwitch(
                        checked = autoCheckInState.enabled,
                        onCheckedChange = { com.music.nightingale.data.domestic.AutoCheckInManager.setEnabled(it) },
                    )
                },
                onClick = {
                    com.music.nightingale.data.domestic.AutoCheckInManager.setEnabled(!autoCheckInState.enabled)
                },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = "酷狗概念版每日领 VIP",
                subtitle = kugouState.lastCheckInMessage.ifBlank { autoCheckInState.kugou.summary },
                trailing = {
                    IosSwitch(
                        checked = kugouState.autoCheckInEnabled,
                        onCheckedChange = { com.music.nightingale.data.domestic.KugouConceptStore.setAutoCheckInEnabled(it) },
                    )
                },
                onClick = {
                    com.music.nightingale.data.domestic.KugouConceptStore.setAutoCheckInEnabled(!kugouState.autoCheckInEnabled)
                },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = "汽水音乐每日权益检查",
                subtitle = autoCheckInState.soda.summary.ifBlank { sodaState.lastCheckInMessage },
                trailing = {
                    IosSwitch(
                        checked = sodaState.autoCheckInEnabled,
                        onCheckedChange = { com.music.nightingale.data.domestic.SodaMusicStore.setAutoCheckInEnabled(it) },
                    )
                },
                onClick = {
                    com.music.nightingale.data.domestic.SodaMusicStore.setAutoCheckInEnabled(!sodaState.autoCheckInEnabled)
                },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.History,
                title = if (autoCheckInState.running) "正在执行签到（后台持续运行）…" else "立即执行全部签到",
                subtitle = "酷狗：${autoCheckInState.kugou.summary} · 网易云：${autoCheckInState.netease.summary} · 汽水：${autoCheckInState.soda.summary}",
                onClick = {
                    if (autoCheckInState.running) return@SettingsRow
                    checkInStatus = "已转入后台执行全部签到（关闭页面不中断）"
                    com.music.nightingale.data.domestic.AutoCheckInManager.launchAllCheckIns(force = true)
                },
            )
        }

        activeLoginPlatform?.let { platform ->
            com.music.nightingale.ui.components.DomesticWebLoginDialog(
                platform = platform,
                onSuccess = { msg ->
                    checkInStatus = msg
                    activeLoginPlatform = null
                },
                onDismiss = { activeLoginPlatform = null },
            )
        }

        SettingsGroup(
            header = stringResource(R.string.spotify),
            footer = stringResource(R.string.spotify_connect_subtitle),
        ) {
            SettingsRow(
                iconPainter = painterResource(Res.drawable.spotify_logo),
                title = stringResource(R.string.spotify),
                subtitle = stringResource(
                    if (spotifyConnected.isNotBlank()) R.string.connected else R.string.tap_to_connect,
                ),
                onClick = onOpenSpotify,
            )
            if (spotifyConnected.isNotBlank()) {
                FullWidthDivider()
                DestructiveRow(
                    label = stringResource(R.string.spotify_disconnect),
                    onClick = {
                        clearSpotifyWebSession()
                        AppSettings.setSpotifySpdcToken("")
                    },
                )
            }
        }

        SettingsGroup(
            header = stringResource(R.string.rich_presence),
            footer = stringResource(R.string.rich_presence_footer),
        ) {
            SettingsRow(
                icon = ImageVector.vectorResource(R.drawable.ic_discord),
                title = "Discord",
                subtitle = when {
                    discordToken.isEmpty() -> stringResource(R.string.tap_to_connect)
                    !discordRpcEnabled -> stringResource(R.string.connected_presence_off)
                    discordUsername.isNotEmpty() -> stringResource(R.string.sharing_as, discordUsername)
                    else -> stringResource(R.string.sharing_listens)
                },
                onClick = onOpenDiscord,
            )
        }

        if (AppSettings.scrobblingAvailable) {
            SettingsGroup(
                header = stringResource(R.string.scrobbling),
                footer = stringResource(R.string.scrobbling_footer),
            ) {
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = "ListenBrainz",
                    subtitle = if (listenBrainzEnabled && listenBrainzToken.isNotBlank()) {
                        stringResource(R.string.connected)
                    } else {
                        stringResource(R.string.enter_token_to_enable)
                    },
                    trailing = {
                        IosSwitch(
                            checked = listenBrainzEnabled,
                            onCheckedChange = { checked ->
                                if (checked && listenBrainzToken.isBlank()) {
                                    onOpenListenBrainzLogin()
                                } else {
                                    AppSettings.setListenBrainzEnabled(checked)
                                }
                            },
                        )
                    },
                    onClick = onOpenListenBrainzLogin,
                )
                if (listenBrainzEnabled && listenBrainzToken.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_primary_artist_only),
                        subtitle = stringResource(R.string.scrobble_primary_artist_only_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = listenBrainzPrimaryArtistOnly,
                                onCheckedChange = AppSettings::setListenBrainzPrimaryArtistOnly,
                            )
                        },
                        onClick = { AppSettings.setListenBrainzPrimaryArtistOnly(!listenBrainzPrimaryArtistOnly) },
                    )
                }
                RowDivider()
                SettingsRow(
                    icon = SfIcons.History,
                    title = "Last.fm",
                    subtitle = if (lastfmSessionKey.isNotBlank()) {
                        stringResource(R.string.signed_in_as, lastfmUsername)
                    } else {
                        stringResource(R.string.tap_to_sign_in)
                    },
                    trailing = {
                        IosSwitch(
                            checked = lastfmEnabled,
                            onCheckedChange = { checked ->
                                if (checked && lastfmSessionKey.isBlank()) {
                                    onOpenLastfmLogin()
                                } else {
                                    AppSettings.setLastfmEnabled(checked)
                                }
                            },
                        )
                    },
                    onClick = {
                        if (lastfmSessionKey.isNotBlank()) {
                            AppSettings.setLastfmSessionKey("")
                            AppSettings.setLastfmUsername("")
                            AppSettings.setLastfmEnabled(false)
                            AppSettings.setLastfmScrobbleEnabled(false)
                            AppSettings.setLastfmNowPlaying(false)
                        } else {
                            onOpenLastfmLogin()
                        }
                    },
                )
                if (lastfmEnabled && lastfmSessionKey.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_tracks),
                        subtitle = stringResource(R.string.scrobble_tracks_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmScrobbleEnabled,
                                onCheckedChange = AppSettings::setLastfmScrobbleEnabled,
                            )
                        },
                        onClick = { AppSettings.setLastfmScrobbleEnabled(!lastfmScrobbleEnabled) },
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_primary_artist_only),
                        subtitle = stringResource(R.string.scrobble_primary_artist_only_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmPrimaryArtistOnly,
                                onCheckedChange = AppSettings::setLastfmPrimaryArtistOnly,
                            )
                        },
                        onClick = { AppSettings.setLastfmPrimaryArtistOnly(!lastfmPrimaryArtistOnly) },
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.now_playing),
                        subtitle = stringResource(R.string.lastfm_now_playing_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmNowPlayingEnabled,
                                onCheckedChange = AppSettings::setLastfmNowPlaying,
                            )
                        },
                        onClick = { AppSettings.setLastfmNowPlaying(!lastfmNowPlayingEnabled) },
                    )
                }
            }

            if (lastfmEnabled && lastfmSessionKey.isNotBlank()) {
                SettingsGroup(header = stringResource(R.string.scrobble_timing)) {
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.min_song_duration),
                        subtitle = stringResource(R.string.min_song_duration_subtitle),
                        value = "${scrobbleMinDuration}s",
                        sliderValue = scrobbleMinDuration.toFloat(),
                        onSliderValue = { AppSettings.setScrobbleMinDuration(it.roundToInt()) },
                        valueRange = 15f..120f,
                        steps = 20,
                    )
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.scrobble_delay),
                        subtitle = stringResource(R.string.scrobble_delay_subtitle),
                        value = "${(scrobbleDelayPercent * 100).roundToInt()}%",
                        sliderValue = scrobbleDelayPercent,
                        onSliderValue = { AppSettings.setScrobbleDelayPercent(it) },
                        valueRange = 0.1f..1.0f,
                        steps = 8,
                    )
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.max_delay),
                        subtitle = stringResource(R.string.max_delay_subtitle),
                        value = "${scrobbleDelaySeconds}s",
                        sliderValue = scrobbleDelaySeconds.toFloat(),
                        onSliderValue = { AppSettings.setScrobbleDelaySeconds(it.roundToInt()) },
                        valueRange = 30f..300f,
                        steps = 26,
                    )
                }
            }
        } else {
            // Left in place rather than dropped: a section that simply vanishes
            // reads as a feature that never existed, and this one is coming back.
            // The rows are dimmed and inert via `enabled = false`.
            SettingsGroup(
                header = stringResource(R.string.scrobbling),
                footer = stringResource(R.string.scrobbling_paused_footer),
            ) {
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = "ListenBrainz",
                    subtitle = stringResource(R.string.back_in_future_version),
                    enabled = false,
                )
                RowDivider()
                SettingsRow(
                    icon = SfIcons.History,
                    title = "Last.fm",
                    subtitle = stringResource(R.string.back_in_future_version),
                    enabled = false,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
    }
}

/** A hairline across the whole card, for setting a destructive row apart from the rows above it. */
@Composable
private fun FullWidthDivider() {
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
}
