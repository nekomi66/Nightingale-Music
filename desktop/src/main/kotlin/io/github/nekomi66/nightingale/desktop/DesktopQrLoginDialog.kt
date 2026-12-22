package io.github.nekomi66.nightingale.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class DesktopPlatformAccount(val label: String) {
    NETEASE("网易云音乐"),
    BILIBILI("哔哩哔哩"),
}

@Composable
fun DesktopQrLoginDialog(
    platform: DesktopPlatformAccount,
    backend: DesktopMusicBackend,
    onDismiss: () -> Unit,
    onLoggedIn: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var modeTab by remember { mutableIntStateOf(0) } // 0 = QR, 1 = Cookie
    var qrSession by remember { mutableStateOf<QrSession?>(null) }
    var statusText by remember { mutableStateOf("正在生成登录二维码…") }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var cookieInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(platform, modeTab, reloadNonce) {
        if (modeTab != 0) return@LaunchedEffect
        qrSession = null
        statusText = "正在生成${platform.label}登录二维码…"
        val session = when (platform) {
            DesktopPlatformAccount.NETEASE -> backend.createNeteaseQr()
            DesktopPlatformAccount.BILIBILI -> backend.createBiliQr()
        }
        if (session == null) {
            statusText = "二维码获取失败，请检查网络后重试或切换 Cookie 登录"
            return@LaunchedEffect
        }
        qrSession = session
        statusText = "请打开手机端 ${platform.label} App 扫描二维码"

        while (true) {
            delay(2_200L)
            val poll = when (platform) {
                DesktopPlatformAccount.NETEASE -> backend.pollNeteaseQr(session.key)
                DesktopPlatformAccount.BILIBILI -> backend.pollBiliQr(session.key)
            }
            statusText = poll.message
            when (poll.status) {
                QrPollStatus.SUCCESS -> {
                    onLoggedIn(poll.nickname)
                    return@LaunchedEffect
                }
                QrPollStatus.EXPIRED -> return@LaunchedEffect
                else -> Unit
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("登录 ${platform.label}") },
        text = {
            Column(
                modifier = Modifier.width(360.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TabRow(selectedTabIndex = modeTab) {
                    Tab(selected = modeTab == 0, onClick = { modeTab = 0 }, text = { Text("扫码登录") })
                    Tab(selected = modeTab == 1, onClick = { modeTab = 1 }, text = { Text("Cookie 导入") })
                }
                Spacer(Modifier.height(16.dp))
                if (modeTab == 0) {
                    val session = qrSession
                    if (session != null) {
                        QrCodeCanvas(
                            content = session.qrUrl,
                            modifier = Modifier
                                .size(210.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White)
                                .padding(12.dp),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(210.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(statusText, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { reloadNonce++ }) {
                        Text("刷新二维码")
                    }
                } else {
                    Text(
                        text = if (platform == DesktopPlatformAccount.NETEASE) {
                            "粘贴包含 MUSIC_U=... 的网易云网页 Cookie"
                        } else {
                            "粘贴包含 SESSDATA=... 的 Bilibili 网页 Cookie"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = cookieInput,
                        onValueChange = { cookieInput = it },
                        modifier = Modifier.fillMaxWidth().height(110.dp),
                        placeholder = { Text("MUSIC_U=...; __csrf=...") },
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(
                            enabled = !busy && cookieInput.isNotBlank(),
                            onClick = {
                                busy = true
                                scope.launch {
                                    val name = when (platform) {
                                        DesktopPlatformAccount.NETEASE -> backend.saveNeteaseCookie(cookieInput)
                                        DesktopPlatformAccount.BILIBILI -> backend.saveBiliCookie(cookieInput)
                                    }
                                    busy = false
                                    if (name != null) onLoggedIn(name)
                                }
                            },
                        ) {
                            Text(if (busy) "验证中…" else "保存并登录")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun QrCodeCanvas(content: String, modifier: Modifier = Modifier) {
    val matrix = remember(content) {
        runCatching {
            val hints = mapOf(EncodeHintType.MARGIN to 1)
            QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        }.getOrNull()
    }
    Canvas(modifier = modifier) {
        val m = matrix ?: return@Canvas
        val w = m.width
        val h = m.height
        val cellW = size.width / w.toFloat()
        val cellH = size.height / h.toFloat()
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (m.get(x, y)) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(x * cellW, y * cellH),
                        size = Size(cellW + 0.5f, cellH + 0.5f),
                    )
                }
            }
        }
    }
}
