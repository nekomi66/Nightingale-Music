package com.music.nightingale.ui.components

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.nightingale.data.domestic.KugouConceptClient
import com.music.nightingale.data.domestic.KugouConceptStore
import com.music.nightingale.data.domestic.KugouLoginVerification
import com.music.nightingale.data.domestic.SodaMusicClient
import com.music.nightingale.data.domestic.SodaMusicStore
import com.music.nightingale.data.domestic.SodaQrLoginHandle
import com.music.nightingale.data.domestic.SodaQrPollResult
import com.music.nightingale.data.domestic.SodaQrStatus
import com.music.nightingale.data.domestic.domesticCookieMarker
import com.music.nightingale.data.domestic.domesticCookieValue
import com.music.nightingale.data.domestic.mergeDomesticCookies
import com.music.nightingale.data.domestic.parseKugouCookieOrPair
import com.music.nightingale.data.domestic.sodaHasSessionCookie
import com.music.nightingale.data.neri.BiliClient
import com.music.nightingale.data.neri.BiliCookieStore
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.neri.NeteaseCookieStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Strips common copy-paste wrappers (`Cookie:`, `curl -H 'cookie: ...'`, quotes, newlines)
 * so users pasting directly from browser DevTools or cURL still get a clean Cookie header.
 */
internal fun normalizePastedCookieHeader(raw: String): String {
    var text = raw.trim()
    val curlCookie = Regex("""(?i)(?:-H|--header)\s+['"]cookie\s*:\s*([^'"]+)['"]""").find(text)
    if (curlCookie != null) {
        text = curlCookie.groupValues[1].trim()
    } else {
        text = text.replaceFirst(Regex("""(?i)^cookie\s*:\s*"""), "").trim()
    }
    if ((text.startsWith("\"") && text.endsWith("\"")) || (text.startsWith("'") && text.endsWith("'"))) {
        text = text.substring(1, text.length - 1).trim()
    }
    return text.replace("\r", "").replace("\n", "; ").trim()
}

/**
 * Parses and server-validates a Kugou credential before anything is persisted.
 * Returns null on success, or a user-facing failure message.
 */
private suspend fun validateAndSaveKugouLogin(merged: String): String? {
    val parsed = parseKugouCookieOrPair(merged)
        ?: return "未找到有效的 token/t 与 userid/KugooID（也支持 userid:token）"
    return when (val result = KugouConceptClient.verifyLogin(parsed.token, parsed.userid)) {
        is KugouLoginVerification.Valid -> {
            val current = KugouConceptStore.state.value
            KugouConceptStore.saveLogin(
                token = parsed.token,
                userid = parsed.userid,
                dfid = parsed.dfid.ifBlank { current.dfid },
                nickname = result.nickname.ifBlank { parsed.nickname },
                vipType = if (result.vipType > 0) result.vipType else parsed.vipType,
                vipToken = parsed.vipToken,
                tokenFresh = false,
            )
            null
        }
        is KugouLoginVerification.Invalid -> result.message
        is KugouLoginVerification.Unavailable -> result.message
    }
}

enum class DomesticLoginPlatform(
    val displayName: String,
    val loginUrl: String,
    val cookieDomains: List<String>,
    val hint: String,
    val useDesktopUa: Boolean = false,
    val supportsQr: Boolean = false,
    val supportsWebLogin: Boolean = true,
) {
    NETEASE(
        displayName = "网易云音乐",
        loginUrl = "https://music.163.com/m/login",
        cookieDomains = listOf("https://music.163.com", "https://interface.music.163.com", "https://163.com"),
        hint = "登录成功后将自动识别并保存网易云账号状态",
    ),
    KUGOU(
        displayName = "酷狗音乐概念版",
        loginUrl = "https://www.kugou.com/",
        cookieDomains = listOf(
            "https://www.kugou.com",
            "https://login-user.kugou.com",
            "https://m.kugou.com",
            "https://h5.kugou.com",
            "https://kugou.com",
        ),
        hint = "支持酷狗官方扫码或网页登录（打开网页后手动点击右上角「登录」）",
        useDesktopUa = true,
        supportsQr = true,
    ),
    SODA(
        displayName = "汽水音乐",
        loginUrl = "https://music.douyin.com/",
        cookieDomains = listOf(
            "https://music.douyin.com",
            "https://www.qishui.com",
            "https://qishui.com",
            "https://api.qishui.com",
            "https://bff-pc.qishui.com",
            "https://www.douyin.com",
            "https://sso.douyin.com",
            "https://luna.douyin.com",
            "https://douyin.com",
        ),
        hint = "推荐使用汽水音乐 App 扫码登录；若遇风控可切换内置网页登录或粘贴 Cookie",
        useDesktopUa = true,
        supportsQr = true,
        supportsWebLogin = true,
    ),
    BILI(
        displayName = "Bilibili 音乐",
        loginUrl = "https://passport.bilibili.com/login",
        cookieDomains = listOf(
            "https://passport.bilibili.com",
            "https://m.bilibili.com",
            "https://www.bilibili.com",
            "https://api.bilibili.com",
            "https://bilibili.com",
        ),
        hint = "支持 B站网页登录或官方扫码登录，解锁无损与收藏夹",
        supportsQr = true,
    ),
    KUWO(
        displayName = "酷我音乐",
        loginUrl = "https://www.kuwo.cn/",
        cookieDomains = listOf(
            "https://www.kuwo.cn",
            "https://m.kuwo.cn",
            "https://kuwo.cn",
        ),
        hint = "打开网页后点击右上角登录，或切换「粘贴 Cookie」保存酷我登录态",
        useDesktopUa = true,
        supportsQr = false,
        supportsWebLogin = true,
    ),
    QQ(
        displayName = "QQ 音乐",
        loginUrl = "https://y.qq.com/",
        cookieDomains = listOf(
            "https://y.qq.com",
            "https://c.y.qq.com",
            "https://u.y.qq.com",
            "https://qq.com",
        ),
        hint = "打开网页后点击右上角登录（支持 QQ / 微信扫码），自动同步歌单与推荐流",
        useDesktopUa = true,
        supportsQr = false,
        supportsWebLogin = true,
    ),
    MIGU(
        displayName = "咪咕音乐",
        loginUrl = "https://music.migu.cn/v5/",
        cookieDomains = listOf(
            "https://music.migu.cn",
            "https://passport.migu.cn",
            "https://m.music.migu.cn",
            "https://app.c.nf.migu.cn",
            "https://migu.cn",
        ),
        hint = "打开网页后点击右上角登录，自动捕获 pacmtoken 并同步收藏歌单",
        useDesktopUa = true,
        supportsQr = false,
        supportsWebLogin = true,
    ),
    APPLE(
        displayName = "Apple Music",
        loginUrl = "https://music.apple.com/cn/new",
        cookieDomains = listOf(
            "https://music.apple.com",
            "https://amp-api.music.apple.com",
            "https://apple.com",
        ),
        hint = "登录 Apple ID 或切换「粘贴 Cookie」直接粘贴 media-user-token",
        useDesktopUa = true,
        supportsQr = false,
        supportsWebLogin = true,
    ),
    HUAWEI(
        displayName = "华为音乐",
        loginUrl = "https://oauth-login.platform.hicloud.com/oauth2/v3/authorize",
        cookieDomains = listOf(
            "https://oauth-login.platform.hicloud.com",
            "https://oauth-login.cloud.huawei.com",
            "https://id1.cloud.huawei.com",
        ),
        hint = "使用华为官方账号 OAuth 授权登录（支持扫码或密码），自动同步我喜欢与个人歌单",
        useDesktopUa = false,
        supportsQr = false,
        supportsWebLogin = true,
    ),
}

private const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

/**
 * Built-in login dialog for domestic music platforms:
 * - WebView login with periodic SPA cookie polling + compound KuGoo cookie unpacking
 * - Official QR code login for Kugou Concept Edition & Bilibili
 * - Manual Cookie fallback with clear inline validation feedback
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DomesticWebLoginDialog(
    platform: DomesticLoginPlatform,
    onSuccess: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    // Some ROMs ship without a WebView provider; constructing WebView or
    // touching CookieManager then throws MissingWebViewPackageException.
    // Probe once, catching Throwable, and never touch either below if false.
    val webViewAvailable = remember(context) {
        runCatching {
            WebView(context).also { it.destroy() }
            true
        }.getOrDefault(false)
    }
    var progress by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(platform.loginUrl) }
    var captured by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showPaste by remember { mutableStateOf(false) }
    var showQr by remember(platform, webViewAvailable) {
        mutableStateOf(
            platform.supportsQr &&
                (platform == DomesticLoginPlatform.KUGOU || !webViewAvailable),
        )
    }
    var lastCheckedSodaCookie by remember(platform) { mutableStateOf("") }
    var pasteText by remember { mutableStateOf("") }

    // QR login state
    var qrKey by remember(platform) { mutableStateOf<String?>(null) }
    var qrUrl by remember(platform) { mutableStateOf<String?>(null) }
    var qrFailed by remember(platform) { mutableStateOf(false) }
    var qrHint by remember(platform) { mutableStateOf("正在获取登录二维码…") }
    var qrNonce by remember(platform) { mutableIntStateOf(0) }
    var sodaQr by remember(platform) { mutableStateOf<SodaQrLoginHandle?>(null) }

    val scope = rememberCoroutineScope()

    fun collectMergedCookies(extraRaw: String = ""): String {
        val raws = ArrayList<String>()
        // Freshest source first: a page/pasted cookie must win over stale jar
        // entries, and the current URL beats the static domain list.
        if (extraRaw.isNotBlank()) raws += extraRaw
        if (webViewAvailable) {
            val cm = runCatching { CookieManager.getInstance() }.getOrNull()
            if (cm != null) {
                runCatching { cm.flush() }
                val domains = buildList {
                    if (currentUrl.isNotBlank()) add(currentUrl)
                    addAll(platform.cookieDomains)
                }
                for (domain in domains) {
                    runCatching { cm.getCookie(domain) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { raws += it }
                }
            }
        }
        return mergeDomesticCookies(raws)
    }

    fun cookieValue(header: String, name: String): String =
        domesticCookieValue(header, name)

    /** Platform identity marker used to distinguish fresh login from pre-existing stale cookies. */
    fun marker(header: String): String {
        val names = when (platform) {
            DomesticLoginPlatform.NETEASE -> listOf("MUSIC_U")
            DomesticLoginPlatform.BILI -> listOf("SESSDATA")
            DomesticLoginPlatform.SODA -> listOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard")
            DomesticLoginPlatform.KUGOU -> listOf("token", "t", "userid", "KugooID")
            DomesticLoginPlatform.KUWO -> listOf("userid", "websid", "kw_token", "uid")
            DomesticLoginPlatform.QQ -> listOf("qm_keyst", "qqmusic_key", "uin", "wxuin")
            DomesticLoginPlatform.MIGU -> listOf("pacmtoken", "migu_music_uid", "migu_music_passid", "migu_music_status", "SESSION")
            DomesticLoginPlatform.APPLE -> listOf("media-user-token", "MEDIA_USER_TOKEN", "myacinfo", "itua")
            DomesticLoginPlatform.HUAWEI -> emptyList()
        }
        return domesticCookieMarker(header, names)
    }

    // Always snapshot what is already in the shared WebView jar. A previous
    // account's HttpOnly cookie survives app logout, so without a baseline it
    // would be captured as a brand-new login the moment the dialog opens.
    val baseline = remember(platform, webViewAvailable) {
        if (!webViewAvailable || !platform.supportsWebLogin) {
            ""
        } else {
            runCatching { marker(collectMergedCookies()) }.getOrDefault("")
        }
    }

    fun finish(message: String) {
        if (captured) return
        captured = true
        onSuccess(message)
    }

    fun tryCapture(force: Boolean = false, extraCookieRaw: String = "") {
        if (captured || checking) return
        if (platform == DomesticLoginPlatform.HUAWEI) {
            if (force) {
                if (com.music.nightingale.data.domestic.HuaweiMusicStore.isLoggedIn) {
                    val nick = com.music.nightingale.data.domestic.HuaweiMusicStore.state.value.nickname.ifBlank { "已登录" }
                    finish("华为音乐登录成功 · $nick")
                } else {
                    status = "请在页面中完成华为账号授权登录，授权后会自动完成"
                }
            }
            return
        }
        val merged = collectMergedCookies(extraCookieRaw)
        if (merged.isBlank()) {
            if (force) status = "还没拿到 Cookie，先在页面里完成登录"
            return
        }
        val kgUid = cookieValue(merged, "userid").ifBlank { cookieValue(merged, "KugooID") }
        val kgTok = cookieValue(merged, "token").ifBlank { cookieValue(merged, "t") }
        val kwUid = cookieValue(merged, "userid").ifBlank { cookieValue(merged, "uid") }
        val kwSid = cookieValue(merged, "websid").ifBlank { cookieValue(merged, "sid") }
        val qqKey = cookieValue(merged, "qm_keyst").ifBlank { cookieValue(merged, "qqmusic_key") }
        val qqUin = cookieValue(merged, "uin").ifBlank { cookieValue(merged, "wxuin") }
        val miguTok = cookieValue(merged, "pacmtoken").ifBlank { cookieValue(merged, "migu_music_uid") }.ifBlank { cookieValue(merged, "migu_music_passid") }
        val miguSt = cookieValue(merged, "migu_music_status")
        val apTok = cookieValue(merged, "media-user-token").ifBlank { cookieValue(merged, "myacinfo") }.ifBlank { cookieValue(merged, "itua") }
        val matched = when (platform) {
            DomesticLoginPlatform.NETEASE -> cookieValue(merged, "MUSIC_U").isNotBlank()
            DomesticLoginPlatform.BILI -> cookieValue(merged, "SESSDATA").isNotBlank()
            DomesticLoginPlatform.SODA -> sodaHasSessionCookie(merged)
            DomesticLoginPlatform.KUGOU ->
                kgTok.isNotBlank() && kgUid.isNotBlank() && kgUid != "0"
            DomesticLoginPlatform.KUWO ->
                (kwUid.isNotBlank() && kwUid != "0") || kwSid.isNotBlank()
            DomesticLoginPlatform.QQ ->
                qqKey.isNotBlank() || (qqUin.isNotBlank() && qqUin != "0")
            DomesticLoginPlatform.MIGU ->
                miguTok.isNotBlank() || miguSt.equals("true", ignoreCase = true)
            DomesticLoginPlatform.APPLE -> apTok.isNotBlank()
            DomesticLoginPlatform.HUAWEI -> false
        }
        if (!matched && !force) return
        if (!force) {
            val current = marker(merged)
            if (current.isEmpty() || (baseline.isNotEmpty() && current == baseline)) return
        }
        checking = true
        scope.launch {
            try {
                when (platform) {
                    DomesticLoginPlatform.NETEASE -> {
                        val nick = NeteaseClient.verifyCookie(merged)
                        if (nick == null) {
                            if (force) status = "未检测到有效网易云登录，请先完成登录再点「完成」"
                            return@launch
                        }
                        NeteaseCookieStore.saveCookieString(merged, nick)
                        finish("网易云音乐登录成功 · $nick")
                    }
                    DomesticLoginPlatform.BILI -> {
                        val nick = BiliClient.verifyCookie(merged)
                        if (nick == null) {
                            if (force) status = "未检测到有效 Bilibili 登录，请先完成登录或使用「扫码」"
                            return@launch
                        }
                        BiliCookieStore.saveCookieString(merged)
                        finish("Bilibili 登录成功 · $nick")
                    }
                    DomesticLoginPlatform.SODA -> {
                        if (!sodaHasSessionCookie(merged)) {
                            if (force) status = "未检测到汽水/抖音登录态，请先在网页点击登录或切换扫码 / 粘贴 Cookie"
                            return@launch
                        }
                        if (!force && merged == lastCheckedSodaCookie) return@launch
                        lastCheckedSodaCookie = merged
                        val session = SodaMusicClient.verifySession(merged)
                        if (session == null && !force) {
                            return@launch
                        }
                        SodaMusicStore.saveCookie(merged)
                        val nick = session?.nickname.orEmpty()
                        if (nick.isNotBlank()) {
                            val cfg = SodaMusicStore.state.value
                            SodaMusicStore.recordCheckIn(cfg.lastCheckInDay, cfg.lastCheckInMessage, nick)
                        }
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        finish("汽水音乐登录成功" + nick.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty())
                    }
                    DomesticLoginPlatform.KUGOU -> {
                        val failure = validateAndSaveKugouLogin(merged)
                        if (failure != null) {
                            if (force || failure.isNotBlank()) status = failure
                            return@launch
                        }
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        val nick = KugouConceptStore.state.value.nickname.ifBlank { "已登录" }
                        finish("酷狗音乐概念版登录成功 · $nick")
                    }
                    DomesticLoginPlatform.KUWO -> {
                        if (!matched) {
                            if (force) status = "未检测到酷我登录态（userid / websid），请先在网页登录或粘贴 Cookie"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.KuwoMusicStore.saveCookie(merged)
                        val nick = com.music.nightingale.data.domestic.KuwoMusicStore.state.value.let {
                            it.nickname.ifBlank { it.userid.ifBlank { "已登录" } }
                        }
                        finish("酷我音乐登录成功 · $nick")
                    }
                    DomesticLoginPlatform.QQ -> {
                        if (!matched) {
                            if (force) status = "未检测到 QQ 音乐登录态（qm_keyst / uin），请先完成登录或粘贴 Cookie"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.QqMusicStore.saveCookie(merged)
                        val nick = com.music.nightingale.data.domestic.QqMusicStore.state.value.let {
                            it.nickname.ifBlank { it.uin.ifBlank { "已登录" } }
                        }
                        finish("QQ 音乐登录成功 · $nick")
                    }
                    DomesticLoginPlatform.MIGU -> {
                        if (!matched) {
                            if (force) status = "未检测到咪咕音乐登录态（pacmtoken），请先完成登录或粘贴 Cookie"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.MiguMusicStore.saveCookie(merged)
                        val nick = com.music.nightingale.data.domestic.MiguMusicStore.state.value.let {
                            it.nickname.ifBlank { it.uid.ifBlank { "已登录" } }
                        }
                        finish("咪咕音乐登录成功 · $nick")
                    }
                    DomesticLoginPlatform.APPLE -> {
                        if (!matched) {
                            if (force) status = "未检测到 Apple Music 登录态，请先登录 Apple ID 或粘贴 media-user-token"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.AppleMusicStore.saveCookie(merged)
                        val nick = com.music.nightingale.data.domestic.AppleMusicStore.state.value.nickname.ifBlank { "已登录" }
                        finish("Apple Music 登录成功 · $nick")
                    }
                    DomesticLoginPlatform.HUAWEI -> Unit
                }
            } finally {
                checking = false
            }
        }
    }

    // Periodic 2-second cookie poll while WebView is visible. (No page script
    // is injected; the old Kugou click-the-login-button script caused loops.)
    LaunchedEffect(platform, showQr, showPaste, captured) {
        if (showQr || showPaste || captured) return@LaunchedEffect
        while (isActive && !captured) {
            delay(2_000L)
            tryCapture(force = false)
        }
    }

    // QR Code login flow for Kugou Concept Edition, Soda Music & Bilibili
    LaunchedEffect(platform, showQr, qrNonce) {
        if (!showQr || !platform.supportsQr || captured) return@LaunchedEffect
        qrKey = null
        qrUrl = null
        sodaQr = null
        qrFailed = false
        qrHint = "正在生成官方登录二维码…"
        when (platform) {
            DomesticLoginPlatform.SODA -> {
                qrHint = "正在获取汽水音乐登录二维码…"
                val created = runCatching { SodaMusicClient.createQrLogin() }.getOrNull()
                val handle = created?.handle
                if (handle == null) {
                    qrFailed = true
                    qrHint = created?.error?.takeIf { it.isNotBlank() }
                        ?.let { "二维码获取失败：$it" }
                        ?: "二维码获取失败，请点下方刷新或使用 Cookie 登录"
                    return@LaunchedEffect
                }
                sodaQr = handle
                qrUrl = handle.scanContent
                qrHint = "请使用汽水音乐 App 扫描二维码（可截图后用扫一扫相册识别）"
            }
            DomesticLoginPlatform.KUGOU, DomesticLoginPlatform.BILI -> {
                val pair = when (platform) {
                    DomesticLoginPlatform.KUGOU -> KugouConceptClient.createQrLoginKey()
                    DomesticLoginPlatform.BILI -> BiliClient.createQrLoginKey()
                    else -> null
                }
                if (pair == null) {
                    qrFailed = true
                    qrHint = if (platform.supportsWebLogin && webViewAvailable) {
                        "二维码获取失败，请点下方刷新或切回网页登录"
                    } else {
                        "二维码获取失败，请点下方刷新或使用 Cookie 登录"
                    }
                    return@LaunchedEffect
                }
                qrKey = pair.first
                qrUrl = pair.second
                qrHint = when (platform) {
                    DomesticLoginPlatform.KUGOU -> "请使用酷狗音乐或酷狗概念版 App 扫描二维码（可截图后用扫一扫相册识别）"
                    DomesticLoginPlatform.BILI -> "请使用 Bilibili App 扫描二维码（可截图后用扫一扫相册识别）"
                    else -> ""
                }
            }
            else -> return@LaunchedEffect
        }
        var networkErrors = 0
        while (isActive && !captured && showQr) {
            delay(2_500L)
            when (platform) {
                DomesticLoginPlatform.KUGOU -> {
                    val key = qrKey ?: break
                    val (code, nick) = KugouConceptClient.pollQrLogin(key)
                    when (code) {
                        4 -> {
                            com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                            finish("酷狗概念版登录成功 · ${nick ?: "已登录"}")
                            break
                        }
                        1 -> {
                            networkErrors = 0
                            qrHint = "请使用酷狗音乐或酷狗概念版 App 扫描二维码…"
                        }
                        2 -> {
                            networkErrors = 0
                            qrHint = "已扫码，请在酷狗 App 内确认登录…"
                        }
                        0 -> {
                            qrFailed = true
                            qrHint = "二维码已过期，请点击下方刷新"
                            break
                        }
                        -2 -> {
                            qrFailed = true
                            qrHint = "酷狗未返回有效登录凭证，请刷新二维码或改用 Cookie 登录"
                            break
                        }
                        -1 -> {
                            networkErrors++
                            qrHint = if (networkErrors >= 3) {
                                "轮询登录状态失败，请检查网络后刷新二维码"
                            } else {
                                "网络波动，正在重试登录状态…"
                            }
                            if (networkErrors >= 3) {
                                qrFailed = true
                                break
                            }
                        }
                    }
                }
                DomesticLoginPlatform.BILI -> {
                    val key = qrKey ?: break
                    val (code, nick) = BiliClient.pollQrLogin(key)
                    when (code) {
                        0 -> {
                            finish("Bilibili 登录成功 · ${nick ?: "已登录"}")
                            break
                        }
                        86090 -> qrHint = "已扫码，请在 Bilibili App 内确认登录…"
                        86038 -> {
                            qrFailed = true
                            qrHint = "二维码已过期，请点击下方刷新"
                            break
                        }
                    }
                }
                DomesticLoginPlatform.SODA -> {
                    val handle = sodaQr ?: break
                    val result = runCatching { SodaMusicClient.pollQrLogin(handle) }.getOrElse { error ->
                        SodaQrPollResult(
                            status = SodaQrStatus.ERROR,
                            cookies = handle.cookies,
                            message = error.message.orEmpty(),
                        )
                    }
                    // Keep the isolated cookie jar updated for the next poll.
                    sodaQr = handle.copy(cookies = result.cookies)
                    when (result.status) {
                        SodaQrStatus.CONFIRMED -> {
                            networkErrors = 0
                            com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                            finish(result.message.ifBlank { "汽水音乐登录成功" })
                            break
                        }
                        SodaQrStatus.WAITING -> {
                            networkErrors = 0
                            qrHint = "请使用 汽水音乐 App 或 抖音 App 扫描二维码…"
                        }
                        SodaQrStatus.SCANNED -> {
                            networkErrors = 0
                            qrHint = "已扫码，请在 汽水音乐 / 抖音 App 内确认登录…"
                        }
                        SodaQrStatus.EXPIRED -> {
                            qrFailed = true
                            qrHint = "二维码已过期，请点击下方刷新"
                            break
                        }
                        SodaQrStatus.RATE_LIMITED -> {
                            qrFailed = true
                            qrHint = result.message.ifBlank {
                                "汽水音乐登录请求被限流，请稍后刷新二维码重试"
                            }
                            break
                        }
                        SodaQrStatus.VERIFICATION_REQUIRED -> {
                            qrFailed = true
                            qrHint = result.message.ifBlank {
                                "汽水音乐要求安全验证，请在汽水音乐 App 内完成确认"
                            }
                            break
                        }
                        SodaQrStatus.VERIFICATION_FAILED -> {
                            qrFailed = true
                            qrHint = result.message.ifBlank {
                                "扫码成功但账号校验失败，请刷新二维码重试"
                            }
                            break
                        }
                        SodaQrStatus.ERROR -> {
                            networkErrors++
                            if (networkErrors >= 3) {
                                qrFailed = true
                                qrHint = result.message.ifBlank {
                                    "轮询登录状态失败，请检查网络后刷新二维码"
                                }
                                break
                            }
                            qrHint = result.message.ifBlank {
                                "网络波动，正在重试登录状态…"
                            }
                        }
                    }
                }
                else -> break
            }
        }
    }

    fun submitPasted() {
        if (checking) return
        val raw = normalizePastedCookieHeader(pasteText.trim())
        if (raw.isEmpty()) {
            status = "请先粘贴 Cookie 内容"
            return
        }
        if ('=' !in raw && ':' !in raw && platform != DomesticLoginPlatform.NETEASE && platform != DomesticLoginPlatform.APPLE && platform != DomesticLoginPlatform.HUAWEI) {
            status = "要贴 name=value 的整段 Cookie"
            return
        }
        val merged = when {
            '=' in raw || ':' in raw -> raw
            platform == DomesticLoginPlatform.APPLE -> "media-user-token=$raw"
            platform == DomesticLoginPlatform.HUAWEI -> raw
            else -> "MUSIC_U=$raw"
        }
        checking = true
        status = "正在验证…"
        scope.launch {
            try {
                when (platform) {
                    DomesticLoginPlatform.NETEASE -> {
                        val nick = NeteaseClient.verifyCookie(merged)
                        if (nick == null) { status = "这段 Cookie 没通过网易云验证"; return@launch }
                        NeteaseCookieStore.saveCookieString(merged, nick)
                        showPaste = false
                        finish("网易云音乐登录成功 · $nick")
                    }
                    DomesticLoginPlatform.BILI -> {
                        val nick = BiliClient.verifyCookie(merged)
                        if (nick == null) { status = "这段 Cookie 没通过 B站验证"; return@launch }
                        BiliCookieStore.saveCookieString(merged)
                        showPaste = false
                        finish("Bilibili 登录成功 · $nick")
                    }
                    DomesticLoginPlatform.SODA -> {
                        val cleanedSoda = merged
                        if (!sodaHasSessionCookie(cleanedSoda)) {
                            status = "未找到 sessionid / sid_tt / sid_guard，请粘贴完整登录 Cookie"
                            return@launch
                        }
                        val session = SodaMusicClient.verifySession(cleanedSoda)
                        SodaMusicStore.saveCookie(cleanedSoda)
                        val nick = session?.nickname.orEmpty()
                        if (nick.isNotBlank()) {
                            val cfg = SodaMusicStore.state.value
                            SodaMusicStore.recordCheckIn(cfg.lastCheckInDay, cfg.lastCheckInMessage, nick)
                        }
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        showPaste = false
                        val suffix = if (nick.isNotBlank()) " · $nick" else if (session == null) "（已保存 Cookie）" else ""
                        finish("汽水音乐登录成功$suffix")
                    }
                    DomesticLoginPlatform.KUGOU -> {
                        val failure = validateAndSaveKugouLogin(merged)
                        if (failure != null) {
                            status = failure
                            return@launch
                        }
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        showPaste = false
                        finish("酷狗音乐概念版登录成功")
                    }
                    DomesticLoginPlatform.KUWO -> {
                        val uid = cookieValue(merged, "userid").ifBlank { cookieValue(merged, "uid") }
                        val sid = cookieValue(merged, "websid").ifBlank { cookieValue(merged, "sid") }
                        if (uid.isBlank() && sid.isBlank()) {
                            status = "未找到 userid / websid，请粘贴完整酷我登录 Cookie"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.KuwoMusicStore.saveCookie(merged)
                        showPaste = false
                        finish("酷我音乐登录成功")
                    }
                    DomesticLoginPlatform.QQ -> {
                        val key = cookieValue(merged, "qm_keyst").ifBlank { cookieValue(merged, "qqmusic_key") }
                        val uin = cookieValue(merged, "uin").ifBlank { cookieValue(merged, "wxuin") }
                        if (key.isBlank() && uin.isBlank()) {
                            status = "未找到 qm_keyst / uin，请粘贴完整 QQ 音乐 Cookie"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.QqMusicStore.saveCookie(merged)
                        showPaste = false
                        finish("QQ 音乐登录成功")
                    }
                    DomesticLoginPlatform.MIGU -> {
                        com.music.nightingale.data.domestic.MiguMusicStore.saveCookie(merged)
                        showPaste = false
                        finish("咪咕音乐登录成功")
                    }
                    DomesticLoginPlatform.APPLE -> {
                        com.music.nightingale.data.domestic.AppleMusicStore.saveCookie(merged)
                        showPaste = false
                        finish("Apple Music 登录成功")
                    }
                    DomesticLoginPlatform.HUAWEI -> {
                        if (merged.startsWith("hms://redirect_uri", ignoreCase = true)) {
                            val res = com.music.nightingale.data.domestic.HuaweiMusicClient.completeOAuth(merged)
                            if (res.isFailure) {
                                status = res.exceptionOrNull()?.message ?: "华为音乐授权回调交换失败"
                                return@launch
                            }
                            showPaste = false
                            finish("华为音乐登录成功 · ${res.getOrDefault("已登录")}")
                        } else {
                            com.music.nightingale.data.domestic.HuaweiMusicStore.saveManualToken(merged)
                            if (!com.music.nightingale.data.domestic.HuaweiMusicStore.isLoggedIn) {
                                status = "未检测到有效华为音乐 token 或 hms://redirect_uri 回调链接"
                                return@launch
                            }
                            showPaste = false
                            finish("华为音乐登录成功")
                        }
                    }
                }
            } finally {
                checking = false
            }
        }
    }

    fun refreshQr() {
        // Reset immediately so a tap on the QR image itself gives feedback even
        // while the previous create/poll coroutine is still cancelling.
        qrFailed = false
        qrUrl = null
        qrKey = null
        sodaQr = null
        qrHint = "正在刷新登录二维码…"
        qrNonce++
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "取消",
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                        ) {
                            Text(
                                text = "登录 ${platform.displayName}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = status.ifBlank { platform.hint },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (platform.supportsQr && platform.supportsWebLogin && webViewAvailable) {
                                Text(
                                    text = if (showQr) "网页" else "扫码",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            showQr = !showQr
                                            status = ""
                                        }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                            Text(
                                text = "Cookie",
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 14.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        showPaste = true
                                        status = ""
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                            if (!showQr) {
                                Text(
                                    text = if (checking) "验证中" else "完成",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { tryCapture(force = true) }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }

                    if (!showQr && progress in 1..99) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                        )
                    } else {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }

                    if (showQr && platform.supportsQr) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            if (qrUrl != null && !qrFailed) {
                                QrCode(
                                    content = qrUrl!!,
                                    size = 220.dp,
                                    modifier = Modifier.clickable { refreshQr() },
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(220.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .clickable { refreshQr() },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (qrFailed) {
                                        Text(
                                            text = if (platform.supportsWebLogin && webViewAvailable) {
                                                "二维码不可用\n请点击下方刷新或改用网页登录"
                                            } else {
                                                "二维码不可用\n请点击下方刷新，或使用「Cookie」手动粘贴"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(16.dp),
                                        )
                                    } else {
                                        CircularProgressIndicator()
                                    }
                                }
                            }
                            Spacer(Modifier.height(20.dp))
                            Text(
                                text = qrHint,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                Text(
                                    text = "刷新二维码",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                        .clickable { refreshQr() }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                                if (platform.supportsWebLogin && webViewAvailable) {
                                    Text(
                                        text = "改用网页登录",
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable { showQr = false }
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                    )
                                } else {
                                    Text(
                                        text = "改用 Cookie 登录",
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable {
                                                showPaste = true
                                                status = ""
                                            }
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }
                    } else if (!webViewAvailable) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "当前设备缺少可用的系统 WebView，无法打开网页登录。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "请使用官方扫码登录，或手动粘贴 Cookie。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                if (platform.supportsQr) {
                                    Text(
                                        text = "使用扫码登录",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                            .clickable {
                                                showQr = true
                                                status = ""
                                            }
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                    )
                                }
                                Text(
                                    text = "粘贴 Cookie",
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .clickable {
                                            showPaste = true
                                            status = ""
                                        }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                            }
                        }
                    } else {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    CookieManager.getInstance().setAcceptCookie(true)
                                    WebView(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                        )
                                        webViewRef?.destroy()
                                        webViewRef = this
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                        settings.javaScriptEnabled = true
                                        settings.javaScriptCanOpenWindowsAutomatically = true
                                        settings.domStorageEnabled = true
                                        settings.databaseEnabled = true
                                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                        settings.setSupportZoom(true)
                                        settings.builtInZoomControls = true
                                        settings.displayZoomControls = false
                                        settings.useWideViewPort = true
                                        settings.loadWithOverviewMode = true
                                        isHorizontalScrollBarEnabled = true
                                        isVerticalScrollBarEnabled = true
                                        settings.userAgentString = if (platform.useDesktopUa) DESKTOP_UA else MOBILE_UA
                                        webChromeClient = object : WebChromeClient() {
                                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                                progress = newProgress
                                            }
                                        }
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                view: WebView?,
                                                request: WebResourceRequest?,
                                            ): Boolean {
                                                val url = request?.url?.toString().orEmpty()
                                                if (platform == DomesticLoginPlatform.HUAWEI && url.startsWith("hms://redirect_uri", ignoreCase = true)) {
                                                    if (!captured && !checking) {
                                                        checking = true
                                                        status = "正在交换华为音乐登录凭证…"
                                                        scope.launch {
                                                            try {
                                                                val res = com.music.nightingale.data.domestic.HuaweiMusicClient.completeOAuth(url)
                                                                if (res.isSuccess) {
                                                                    finish("华为音乐登录成功 · ${res.getOrDefault("已登录")}")
                                                                } else {
                                                                    status = res.exceptionOrNull()?.message ?: "华为音乐授权失败，请重试"
                                                                }
                                                            } finally {
                                                                checking = false
                                                            }
                                                        }
                                                    }
                                                    return true
                                                }
                                                if (url.startsWith("http://") || url.startsWith("https://")) {
                                                    currentUrl = url
                                                    return false
                                                }
                                                return true
                                            }

                                            override fun onReceivedError(
                                                view: WebView?,
                                                request: WebResourceRequest?,
                                                error: WebResourceError?,
                                            ) {
                                                if (request?.isForMainFrame == true) {
                                                    status = "网页加载失败（${error?.description ?: "网络异常"}），可重试或改用扫码/Cookie登录"
                                                }
                                            }

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                if (!url.isNullOrBlank()) currentUrl = url
                                                // Unlock pinch-to-zoom and fit desktop login pages (e.g. Soda/Kugou)
                                                // into phone width without using setInitialScale(1), which shrinks
                                                // modern Chromium WebView to 1% and renders a blank white screen.
                                                if (view != null) {
                                                    val viewportContent = if (platform.useDesktopUa) {
                                                        val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
                                                        val widthDp = if (view.width > 0) view.width / density else 390f
                                                        val fitScale = (widthDp / 1280f).coerceIn(0.25f, 1.0f)
                                                        val scaleStr = "%.3f".format(java.util.Locale.US, fitScale)
                                                        "width=1280, initial-scale=$scaleStr, minimum-scale=0.2, maximum-scale=4.0, user-scalable=yes"
                                                    } else {
                                                        "width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=4.0, user-scalable=yes"
                                                    }
                                                    view.evaluateJavascript(
                                                        "(function(){try{var m=document.querySelector('meta[name=viewport]');" +
                                                            "if(!m&&document.head){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}" +
                                                            "if(m){m.setAttribute('content','$viewportContent');}}catch(e){}})();",
                                                        null,
                                                    )
                                                }
                                                // Do not inject click/navigation scripts here:
                                                // repeatedly clicking Kugou's login button reloaded
                                                // the page in a loop. Only observe cookies.
                                                tryCapture(force = false)
                                            }
                                        }
                                        val initialUrl = if (platform == DomesticLoginPlatform.HUAWEI) {
                                            com.music.nightingale.data.domestic.HuaweiMusicClient.beginOAuth()
                                        } else {
                                            platform.loginUrl
                                        }
                                        currentUrl = initialUrl
                                        loadUrl(initialUrl)
                                    }
                                },
                            )
                        }
                    }
                }

                if (showPaste) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .imePadding()
                                .navigationBarsPadding()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = "手动填写 ${platform.displayName} Cookie",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = when (platform) {
                                    DomesticLoginPlatform.NETEASE -> "整段 MUSIC_U=…; __csrf=… 或者只贴 MUSIC_U 的值都行。"
                                    DomesticLoginPlatform.KUGOU -> "粘贴 token=…; userid=… 或 t=…; KugooID=…，也支持 userid:token。"
                                    DomesticLoginPlatform.SODA -> "粘贴包含 sessionid / sid_tt 的完整 Cookie。"
                                    DomesticLoginPlatform.BILI -> "粘贴包含 SESSDATA 的完整 Bilibili Cookie。"
                                    DomesticLoginPlatform.KUWO -> "粘贴包含 userid / websid 的完整酷我音乐 Cookie。"
                                    DomesticLoginPlatform.QQ -> "粘贴包含 qm_keyst / uin 的完整 QQ 音乐 Cookie。"
                                    DomesticLoginPlatform.MIGU -> "粘贴包含 pacmtoken / migu_music_uid 的完整咪咕音乐 Cookie。"
                                    DomesticLoginPlatform.APPLE -> "直接粘贴 media-user-token 或包含 media-user-token=… 的完整 Cookie。"
                                    DomesticLoginPlatform.HUAWEI -> "粘贴 hms://redirect_uri?code=… 回调链接，或直接粘贴华为音乐会话 token。"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = pasteText,
                                onValueChange = { pasteText = it; status = "" },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 4,
                                maxLines = 8,
                                placeholder = {
                                    Text(if (platform == DomesticLoginPlatform.NETEASE) "MUSIC_U=…" else "name=value; …")
                                },
                                singleLine = false,
                            )
                            if (status.isNotBlank()) {
                                Text(
                                    text = status,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                Text(
                                    text = "返回",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 16.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { showPaste = false; status = "" }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (checking) "验证中" else "验证并保存",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { submitPasted() }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
