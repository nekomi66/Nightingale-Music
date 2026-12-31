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
 * Active from 2026-12-31 00:00:00 to 2027-01-07 23:59:59 (UTC+8), shown once per device.
 */
object NewYearNoticeGate {
    private const val PREFS_NAME = "nightingale_settings"
    private const val KEY_SEEN_2027 = "new_year_2027_notice_seen"

    private val windowStartMs: Long by lazy {
        GregorianCalendar(TimeZone.getTimeZone("GMT+8")).apply {
            set(2026, Calendar.DECEMBER, 31, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private val windowEndMs: Long by lazy {
        GregorianCalendar(TimeZone.getTimeZone("GMT+8")).apply {
            set(2027, Calendar.JANUARY, 7, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis
    }

    fun isWindowActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs in windowStartMs..windowEndMs

    fun shouldShow(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isWindowActive(nowMs)) return false
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getBoolean(KEY_SEEN_2027, false)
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
                    text = "2027 新年快乐",
                    color = Color.White,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "跨年限定公告 · 展示至 2027 年 1 月 7 日",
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
                        text = "明天就是 2027 年了，先祝大家新年快乐。新的一年少点烦心事，多听几首喜欢的歌。",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                    )
                    Text(
                        text = "趁着跨年把之前提得最多的几个老毛病和欠账一口气清了，顺手加了个新音源，这次主要改了这些：",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                    )
                    NoticeBullet("新增酷我音乐音源：搜索、榜单、无损/高品音质和歌词都已经接好，音源页可直接开启。")
                    NoticeBullet("修复酷狗概念版广告 VIP 领取失败：补全了设备注册与请求签名参数，自动签到和手动领取均可正常完成。")
                    NoticeBullet("修复汽水音乐登录与权益解析：默认切换为更稳定的网页登录，权益与无损音质解析已按新接口重写。")
                    NoticeBullet("修复推荐流滑到底部报错：补齐榜单循环与空页兜底，连续往下刷不会再弹出请求出错。")
                    NoticeBullet("修复年度回顾网络歌曲无声：替换了残留的旧播放接口，现在正常走国内音源解析播放。")
                    NoticeBullet("全仓历史隐患清理：同步修掉了后台播放、本地缓存、桌面端音频对齐、电视版焦点及一批老问题。")
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "谢谢这一年里帮忙抓 Bug、提建议的每一位朋友，2027 年继续慢慢打磨。",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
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
                        text = "知道了，2027 见",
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
