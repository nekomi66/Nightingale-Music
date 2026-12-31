package com.music.nightingale.ui.onboarding

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

/**
 * Time-limited 2027 New Year announcement gate.
 * Active from 2027-01-01 00:00:00 to 2027-01-07 23:59:59 (device local time), shown once per device.
 */
object NewYearNoticeGate {
    private const val PREFS_NAME = "nightingale_settings"
    private const val KEY_SEEN_2027 = "new_year_2027_notice_seen"

    private fun windowStartMs(): Long =
        GregorianCalendar().apply {
            set(2027, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun windowEndMs(): Long =
        GregorianCalendar().apply {
            set(2027, Calendar.JANUARY, 7, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

    fun isWindowActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs in windowStartMs()..windowEndMs()

    fun shouldShow(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isWindowActive(nowMs)) return false
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getBoolean(KEY_SEEN_2027, false)
    }

    /**
     * Returns milliseconds remaining until 2027-01-01 00:00:00, `0L` if already inside the
     * active window and unseen, or `null` if already seen or past the window.
     */
    fun msUntilWindowStart(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SEEN_2027, false)) return null
        val end = windowEndMs()
        if (nowMs > end) return null
        val start = windowStartMs()
        return (start - nowMs).coerceAtLeast(0L)
    }

    fun markSeen(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SEEN_2027, true)
            .apply()
    }
}

@Composable
fun NewYearNoticeDialog(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = true) {
        onDismiss()
    }

    val surfaceColor = Color(0xFF14151A)
    val cardBorderColor = Color(0xFFE5534B).copy(alpha = 0.42f)
    val accentColor = Color(0xFFE5534B)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xD9090A0D))
            .pointerInput(Unit) { detectTapGestures { /* Keep focus on notice card */ } }
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 500.dp)
                .border(1.dp, cardBorderColor, RoundedCornerShape(24.dp)),
            shape = RoundedCornerShape(24.dp),
            color = surfaceColor,
            tonalElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 22.dp),
            ) {
                Text(
                    text = "2027 啦，新年快乐呀~",
                    color = Color.White,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "2027 零点限定小纸条 · 展示至 1 月 7 日",
                    color = accentColor.copy(alpha = 0.92f),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.10f))
                Spacer(Modifier.height(14.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "零点钟声敲响，2027 年悄悄来啦~ 先软软地抱一下，祝你新年快乐呀！新的一年要好好吃饭、早点睡觉，不开心的时候就戴上耳机，让喜欢的小曲儿陪你发会儿呆，开心的时候也要刚好随机到最爱的那一首喔。",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 14.sp,
                        lineHeight = 21.5.sp,
                    )
                    Text(
                        text = "趁着跨年前，我也把夜莺音乐里那些爱闹小脾气的地方好好收拾了一遍：",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                    )
                    NoticeBullet("把酷我音乐也抱进来啦，想听的歌又多了一个小窝，去音源页点开就能用~")
                    NoticeBullet("酷狗概念版和汽水音乐都乖乖的啦，登录、歌单连接和日常同步都哄好咯。")
                    NoticeBullet("推荐流往下刷不会再突然闹别扭报错，年度回顾里的网络歌曲现在也会乖乖出声啦。")
                    NoticeBullet("实时频谱重新捏得更顺滑啦，不过平时先默认帮你关着，免得挡住封面，想看的时候再去打开就行呀。")
                    NoticeBullet("还有藏在各个角落里的陈年小 Bug，也趁着年前一股脑儿清干净啦。")
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "谢谢这一年一直陪着夜莺音乐、帮忙捉虫的你呀，2027 年也请继续赖在这里慢慢听歌吧~",
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 13.sp,
                        lineHeight = 19.5.sp,
                    )
                }

                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Text(
                        text = "抱走啦，2027 见~",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun NoticeBullet(text: String) {
    Text(
        text = "• $text",
        color = Color.White.copy(alpha = 0.86f),
        fontSize = 13.sp,
        lineHeight = 19.5.sp,
    )
}
