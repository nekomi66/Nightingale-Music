package com.music.nightingale

import com.music.nightingale.data.domestic.AutoCheckInManager
import com.music.nightingale.data.domestic.AutoCheckInState
import com.music.nightingale.data.domestic.PlatformCheckInStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Pure rules behind the daily check-in manager: AUTO-001 (manual force still
 * respects per-platform switches), AUTO-002 (retry only transient failures) and
 * NET-001 (a different Netease account clears the stored day/message).
 */
class AutoCheckInTest {

    @Test
    fun `force skips already-checked-in-today but never the per-platform switch`() {
        assertFalse(
            AutoCheckInManager.autoCheckInDue(
                force = true,
                enabled = false,
                loggedIn = true,
                lastCheckInDay = "2026-01-01",
                today = "2026-01-02",
            ),
        )
        assertTrue(
            AutoCheckInManager.autoCheckInDue(
                force = true,
                enabled = true,
                loggedIn = true,
                lastCheckInDay = "2026-01-02",
                today = "2026-01-02",
            ),
        )
        assertFalse(
            AutoCheckInManager.autoCheckInDue(
                force = false,
                enabled = true,
                loggedIn = true,
                lastCheckInDay = "2026-01-02",
                today = "2026-01-02",
            ),
        )
        assertTrue(
            AutoCheckInManager.autoCheckInDue(
                force = false,
                enabled = true,
                loggedIn = true,
                lastCheckInDay = "",
                today = "2026-01-02",
            ),
        )
        assertFalse(
            AutoCheckInManager.autoCheckInDue(
                force = true,
                enabled = true,
                loggedIn = false,
                lastCheckInDay = "",
                today = "2026-01-02",
            ),
        )
    }

    @Test
    fun `switching netease account clears the old check-in day and message`() {
        // A pre-upgrade install has no stored account key: adopt it, keep the day.
        assertFalse(AutoCheckInManager.neteaseCheckInResetRequired(null, "account-a"))
        assertFalse(AutoCheckInManager.neteaseCheckInResetRequired("account-a", "account-a"))
        assertTrue(AutoCheckInManager.neteaseCheckInResetRequired("account-a", "account-b"))
        // Logging out is also a change: the old account's result must not show.
        assertTrue(AutoCheckInManager.neteaseCheckInResetRequired("account-a", ""))
    }

    @Test
    fun `only transient failures are retryable`() {
        assertTrue(AutoCheckInManager.isRetryableCheckInFailure("客户端:网络异常"))
        assertTrue(AutoCheckInManager.isRetryableCheckInFailure("请求未返回"))
        assertTrue(
            AutoCheckInManager.isRetryableCheckInFailure(
                "汽水音乐权益查询失败（网络或接口错误），未尝试领取",
            ),
        )
        assertTrue(AutoCheckInManager.isRetryableCheckInFailure("活动VIP请求已提交，但权益尚未确认，请稍后重试"))

        assertFalse(AutoCheckInManager.isRetryableCheckInFailure("今日广告VIP次数已用光"))
        assertFalse(AutoCheckInManager.isRetryableCheckInFailure("未登录网易云音乐"))
        assertFalse(AutoCheckInManager.isRetryableCheckInFailure("未配置汽水音乐 Cookie（游客搜索直连可用）"))
        assertFalse(AutoCheckInManager.isRetryableCheckInFailure("今日已打卡"))
    }

    @Test
    fun `only transport exceptions are retried when a platform call throws`() {
        assertTrue(AutoCheckInManager.isTransientCheckInException(IOException("timeout")))
        assertTrue(
            AutoCheckInManager.isTransientCheckInException(
                IllegalStateException("wrapped", IOException("connection reset")),
            ),
        )
        assertFalse(AutoCheckInManager.isTransientCheckInException(IllegalArgumentException("bad json")))
    }

    @Test
    fun `retryable state is carried on the platform and aggregate result`() {
        val retryable = PlatformCheckInStatus(
            platform = "酷狗概念版",
            loggedIn = true,
            lastDay = "",
            summary = "网络异常，稍后重试",
            success = false,
            retryable = true,
        )
        val state = AutoCheckInState(kugou = retryable, retryable = true)
        assertTrue(state.retryable)
        assertTrue(state.kugou.retryable)

        val businessFailure = PlatformCheckInStatus(
            platform = "酷狗概念版",
            loggedIn = true,
            lastDay = "",
            summary = "今日广告VIP次数已用光",
            success = false,
        )
        assertFalse(businessFailure.retryable)
        assertFalse(AutoCheckInState(kugou = businessFailure).retryable)
    }
}
