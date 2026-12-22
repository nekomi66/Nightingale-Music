package com.music.nightingale.ui.components

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.music.nightingale.data.domestic.SodaMusicClient
import com.music.nightingale.data.domestic.SodaMusicStore
import com.music.nightingale.data.domestic.sodaHasSessionCookie
import com.music.nightingale.data.neri.BiliClient
import com.music.nightingale.data.neri.BiliCookieStore
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.neri.NeteaseCookieStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class DomesticLoginPlatform(
    val displayName: String,
    val loginUrl: String,
    val cookieDomains: List<String>,
    val hint: String,
    val useDesktopUa: Boolean = false,
    val supportsQr: Boolean = false,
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
        hint = "支持酷狗官方扫码或网页登录（打开网页后点击右上角「登录」）",
        useDesktopUa = true,
        supportsQr = true,
    ),
    SODA(
        displayName = "汽水音乐",
        loginUrl = "https://www.qishui.com/",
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
        hint = "使用抖音/汽水账号短信或扫码登录，成功后自动捕获",
        useDesktopUa = true,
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
    var progress by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(platform.loginUrl) }
    var captured by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showPaste by remember { mutableStateOf(false) }
    var showQr by remember(platform) { mutableStateOf(platform == DomesticLoginPlatform.KUGOU) }
    var pasteText by remember { mutableStateOf("") }

    // QR login state
    var qrKey by remember(platform) { mutableStateOf<String?>(null) }
    var qrUrl by remember(platform) { mutableStateOf<String?>(null) }
    var qrFailed by remember(platform) { mutableStateOf(false) }
    var qrHint by remember(platform) { mutableStateOf("正在获取登录二维码…") }
    var qrNonce by remember(platform) { mutableIntStateOf(0) }

    val scope = rememberCoroutineScope()

    fun collectMergedCookies(extraRaw: String = ""): String {
        val cm = CookieManager.getInstance()
        cm.flush()
        val map = LinkedHashMap<String, String>()
        val domains = buildList {
            add(currentUrl)
            addAll(platform.cookieDomains)
        }
        fun ingest(raw: String) {
            if (raw.isBlank()) return
            raw.split(';').forEach { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) return@forEach
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isEmpty() || v.isEmpty()) return@forEach
                map[k] = v
                if (k.equals("KuGoo", ignoreCase = true) && v.contains('&') && v.contains('=')) {
                    v.split('&').forEach { sub ->
                        val si = sub.indexOf('=')
                        if (si > 0) {
                            val sk = sub.substring(0, si).trim()
                            val sv = sub.substring(si + 1).trim()
                            if (sk.isNotEmpty() && sv.isNotEmpty()) map.putIfAbsent(sk, sv)
                        }
                    }
                }
            }
        }
        for (domain in domains) ingest(cm.getCookie(domain).orEmpty())
        if (extraRaw.isNotBlank()) ingest(extraRaw)
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun cookieValue(header: String, name: String): String =
        header.split(';').map { it.trim() }
            .firstOrNull { it.startsWith("$name=", ignoreCase = true) }
            ?.substringAfter('=')
            .orEmpty()

    /** Platform identity marker used to distinguish fresh login from pre-existing stale cookies. */
    fun marker(header: String): String {
        val names = when (platform) {
            DomesticLoginPlatform.NETEASE -> listOf("MUSIC_U")
            DomesticLoginPlatform.BILI -> listOf("SESSDATA")
            DomesticLoginPlatform.SODA -> listOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard")
            DomesticLoginPlatform.KUGOU -> listOf("token", "t", "userid", "KugooID")
        }
        names.forEach { name ->
            val value = cookieValue(header, name)
            if (value.isNotBlank() && value != "0") return "$name=$value"
        }
        return ""
    }

    // Always snapshot what is already in the shared WebView jar. A previous
    // account's HttpOnly cookie survives app logout, so without a baseline it
    // would be captured as a brand-new login the moment the dialog opens.
    val baseline = remember(platform) {
        marker(collectMergedCookies())
    }

    fun finish(message: String) {
        if (captured) return
        captured = true
        onSuccess(message)
    }

    fun tryCapture(force: Boolean = false, extraCookieRaw: String = "") {
        if (captured || checking) return
        val merged = collectMergedCookies(extraCookieRaw)
        if (merged.isBlank()) {
            if (force) status = "还没拿到 Cookie，先在页面里完成登录"
            return
        }
        val kgUid = cookieValue(merged, "userid").ifBlank { cookieValue(merged, "KugooID") }
        val kgTok = cookieValue(merged, "token").ifBlank { cookieValue(merged, "t") }
        val matched = when (platform) {
            DomesticLoginPlatform.NETEASE -> cookieValue(merged, "MUSIC_U").isNotBlank()
            DomesticLoginPlatform.BILI -> cookieValue(merged, "SESSDATA").isNotBlank()
            DomesticLoginPlatform.SODA -> sodaHasSessionCookie(merged)
            DomesticLoginPlatform.KUGOU ->
                kgTok.isNotBlank() && kgUid.isNotBlank() && kgUid != "0"
        }
        if (!matched && !force) return
        if (!force && (platform == DomesticLoginPlatform.SODA || platform == DomesticLoginPlatform.KUGOU)) {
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
                            if (force) status = "未检测到汽水/抖音登录态，请先完成短信或扫码登录"
                            return@launch
                        }
                        val session = SodaMusicClient.verifySession(merged)
                        if (session == null) {
                            status = "汽水登录态未通过账号验证，请确认已登录汽水音乐后重试"
                            return@launch
                        }
                        SodaMusicStore.saveCookie(merged)
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        finish("汽水音乐登录成功")
                    }
                    DomesticLoginPlatform.KUGOU -> {
                        val saved = KugouConceptStore.saveFromCookieOrPair(merged)
                        if (!saved) {
                            if (force) status = "未检测到酷狗登录凭证，请先在网页右上角登录，或切到「扫码」登录"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        val nick = KugouConceptStore.state.value.nickname.ifBlank { "已登录" }
                        finish("酷狗音乐概念版登录成功 · $nick")
                    }
                }
            } finally {
                checking = false
            }
        }
    }

    // Periodic 2-second cookie + JS document.cookie poll while WebView is visible
    LaunchedEffect(platform, showQr, showPaste, captured) {
        if (showQr || showPaste || captured) return@LaunchedEffect
        while (isActive && !captured) {
            delay(2_000L)
            if (platform == DomesticLoginPlatform.KUGOU) {
                webViewRef?.evaluateJavascript("document.cookie") { jsRaw ->
                    val cleaned = jsRaw?.trim('"')?.replace("\\\"", "\"")?.replace("\\\\", "\\").orEmpty()
                    tryCapture(force = false, extraCookieRaw = cleaned)
                } ?: tryCapture(force = false)
            } else {
                tryCapture(force = false)
            }
        }
    }

    // QR Code login flow for Kugou Concept Edition & Bilibili
    LaunchedEffect(platform, showQr, qrNonce) {
        if (!showQr || !platform.supportsQr || captured) return@LaunchedEffect
        qrKey = null
        qrUrl = null
        qrFailed = false
        qrHint = "正在生成官方登录二维码…"
        val pair = when (platform) {
            DomesticLoginPlatform.KUGOU -> KugouConceptClient.createQrLoginKey()
            DomesticLoginPlatform.BILI -> BiliClient.createQrLoginKey()
            else -> null
        }
        if (pair == null) {
            qrFailed = true
            qrHint = "二维码获取失败，请点下方刷新或切回网页登录"
            return@LaunchedEffect
        }
        qrKey = pair.first
        qrUrl = pair.second
        qrHint = when (platform) {
            DomesticLoginPlatform.KUGOU -> "请使用酷狗音乐或酷狗概念版 App 扫描二维码（可截图后用扫一扫相册识别）"
            DomesticLoginPlatform.BILI -> "请使用 Bilibili App 扫描二维码（可截图后用扫一扫相册识别）"
            else -> ""
        }
        var networkErrors = 0
        while (isActive && !captured && showQr) {
            delay(2_500L)
            val key = qrKey ?: break
            when (platform) {
                DomesticLoginPlatform.KUGOU -> {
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
                            qrHint = "酷狗未返回有效登录凭证，请刷新二维码或改用网页登录"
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
                else -> break
            }
        }
    }

    fun submitPasted() {
        if (checking) return
        val raw = pasteText.trim()
        if (raw.isEmpty()) {
            status = "请先粘贴 Cookie 内容"
            return
        }
        if ('=' !in raw && ':' !in raw && platform != DomesticLoginPlatform.NETEASE) {
            status = "要贴 name=value 的整段 Cookie"
            return
        }
        val merged = if ('=' in raw || ':' in raw) raw else "MUSIC_U=$raw"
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
                        if (!sodaHasSessionCookie(merged)) {
                            status = "未找到 sessionid / sid_tt，请粘贴完整登录 Cookie"
                            return@launch
                        }
                        val session = SodaMusicClient.verifySession(merged)
                        if (session == null) {
                            status = "这段汽水 Cookie 未通过账号验证"
                            return@launch
                        }
                        SodaMusicStore.saveCookie(merged)
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        showPaste = false
                        finish("汽水音乐登录成功")
                    }
                    DomesticLoginPlatform.KUGOU -> {
                        if (!KugouConceptStore.saveFromCookieOrPair(merged)) {
                            status = "未找到有效的 token/t 与 userid/KugooID（也支持 userid:token）"
                            return@launch
                        }
                        com.music.nightingale.data.domestic.AutoCheckInManager.triggerSoon()
                        showPaste = false
                        finish("酷狗音乐概念版登录成功")
                    }
                }
            } finally {
                checking = false
            }
        }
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
                            if (platform.supportsQr) {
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
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(220.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (qrFailed) {
                                        Text(
                                            text = "二维码不可用\n请点击下方刷新或改用网页登录",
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
                                        .clickable { qrNonce++ }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                                Text(
                                    text = "改用网页登录",
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .clickable { showQr = false }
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
                                        webViewRef?.destroy()
                                        webViewRef = this
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                        settings.javaScriptEnabled = true
                                        settings.javaScriptCanOpenWindowsAutomatically = true
                                        settings.domStorageEnabled = true
                                        settings.useWideViewPort = true
                                        settings.loadWithOverviewMode = true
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
                                                if (url.startsWith("http://") || url.startsWith("https://")) {
                                                    currentUrl = url
                                                    return false
                                                }
                                                return true
                                            }

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                if (!url.isNullOrBlank()) currentUrl = url
                                                if (platform == DomesticLoginPlatform.KUGOU &&
                                                    url?.contains("www.kugou.com", ignoreCase = true) == true
                                                ) {
                                                    view?.evaluateJavascript(
                                                        """(function(){
                                                            var btn = document.querySelector('#login_btn, .login_btn, .kg_uc_login, a[href*="login"]');
                                                            if (btn && !document.cookie.includes('KugooID=')) { btn.click(); }
                                                            return document.cookie;
                                                        })();""",
                                                    ) { jsRaw ->
                                                        val cleaned = jsRaw?.trim('"')?.replace("\\\"", "\"")?.replace("\\\\", "\\").orEmpty()
                                                        tryCapture(force = false, extraCookieRaw = cleaned)
                                                    }
                                                } else {
                                                    tryCapture(force = false)
                                                }
                                            }
                                        }
                                        loadUrl(platform.loginUrl)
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
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = pasteText,
                                onValueChange = { pasteText = it; status = "" },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 5,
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
