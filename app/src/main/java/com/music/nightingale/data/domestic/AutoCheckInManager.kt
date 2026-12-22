package com.music.nightingale.data.domestic

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.neri.NeteaseCookieStore
import com.music.nightingale.data.DiagnosticReporting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

data class PlatformCheckInStatus(
    val platform: String,
    val loggedIn: Boolean,
    val lastDay: String,
    val summary: String,
    val success: Boolean,
)

data class AutoCheckInState(
    val enabled: Boolean = true,
    val running: Boolean = false,
    val lastRunTimestamp: String = "",
    val kugou: PlatformCheckInStatus = PlatformCheckInStatus("酷狗概念版", false, "", "未签到", false),
    val netease: PlatformCheckInStatus = PlatformCheckInStatus("网易云音乐", false, "", "未签到", false),
    val soda: PlatformCheckInStatus = PlatformCheckInStatus("汽水音乐", false, "", "未签到", false),
)

/**
 * Unified Daily Auto Check-In Manager (每日自动签到中心) for Nightingale Music:
 * - **酷狗音乐概念版**: 每日听歌上报 + 最多 8 次广告 VIP 领取 + 登录令牌周刷新（参考 develop202/kgcheckin）
 * - **网易云音乐**: 每日移动端 + 网页端双签到（领云贝 / 听歌经验）
 * - **汽水音乐**: 每日会话活跃打卡
 *
 * Scheduled automatically via WorkManager (every 12h with network) + Beijing-time (`Asia/Shanghai`)
 * once-per-day startup check so VIP and check-in rewards are claimed hands-free.
 */
object AutoCheckInManager {

    private const val PREF_NAME = "nightingale_auto_checkin"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_NE_DAY = "ne_day"
    private const val KEY_NE_MSG = "ne_msg"
    private const val KEY_LAST_TS = "last_ts"
    private const val WORK_NAME = "nightingale_daily_auto_checkin"

    private val BEIJING = ZoneId.of("Asia/Shanghai")
    private val DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val TS_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

    private var appContext: Context? = null

    private val _state = MutableStateFlow(AutoCheckInState())
    val state: StateFlow<AutoCheckInState> = _state.asStateFlow()
    private val runMutex = Mutex()
    private val triggerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var triggerJob: Job? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val kg = KugouConceptStore.state.value
        val soda = SodaMusicStore.state.value
        _state.value = AutoCheckInState(
            enabled = enabled,
            lastRunTimestamp = prefs.getString(KEY_LAST_TS, "").orEmpty(),
            kugou = PlatformCheckInStatus(
                platform = "酷狗概念版",
                loggedIn = kg.isLoggedIn,
                lastDay = kg.lastCheckInDay,
                summary = kg.lastCheckInMessage.ifBlank { if (kg.isLoggedIn) "等待今日签到" else "未登录" },
                success = kg.lastCheckInDay == todayBeijing(),
            ),
            netease = PlatformCheckInStatus(
                platform = "网易云音乐",
                loggedIn = NeteaseCookieStore.isLoggedIn,
                lastDay = prefs.getString(KEY_NE_DAY, "").orEmpty(),
                summary = prefs.getString(KEY_NE_MSG, "").orEmpty()
                    .ifBlank { if (NeteaseCookieStore.isLoggedIn) "等待今日签到" else "未登录" },
                success = prefs.getString(KEY_NE_DAY, "") == todayBeijing(),
            ),
            soda = PlatformCheckInStatus(
                platform = "汽水音乐",
                loggedIn = soda.isLoggedIn,
                lastDay = soda.lastCheckInDay,
                summary = soda.lastCheckInMessage.ifBlank { if (soda.isLoggedIn) "等待今日打卡" else "未登录" },
                success = soda.lastCheckInDay == todayBeijing(),
            ),
        )
        if (enabled) {
            scheduleBackgroundWork(ctx)
        }
    }

    fun setEnabled(enabled: Boolean) {
        val ctx = appContext
        ctx?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putBoolean(KEY_ENABLED, enabled)?.apply()
        _state.value = _state.value.copy(enabled = enabled)
        if (ctx != null) {
            if (enabled) scheduleBackgroundWork(ctx)
            else runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME) }
        }
    }

    private fun scheduleBackgroundWork(context: Context) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<DailyCheckInWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }
    }

    fun todayBeijing(): String = ZonedDateTime.now(BEIJING).format(DAY_FMT)

    /** Fire-and-forget check-in after a fresh login; serialized with the other callers. */
    fun triggerSoon() {
        if (triggerJob?.isActive == true) return
        triggerJob = triggerScope.launch {
            try {
                runCatching { runIfDue() }.onFailure {
                    DiagnosticReporting.reportThrowable(it, "auto_checkin", "trigger")
                }
            } finally {
                triggerJob = null
            }
        }
    }

    /** Runs automatic check-in if enabled and not yet completed today (Beijing Time). */
    suspend fun runIfDue(): AutoCheckInState = runMutex.withLock {
        if (!_state.value.enabled) return@withLock _state.value
        val today = todayBeijing()
        val kgDue = KugouConceptStore.isLoggedIn &&
            KugouConceptStore.state.value.autoCheckInEnabled &&
            KugouConceptStore.state.value.lastCheckInDay != today
        val neDue = NeteaseCookieStore.isLoggedIn && _state.value.netease.lastDay != today
        val sodaDue = SodaMusicStore.isLoggedIn &&
            SodaMusicStore.state.value.autoCheckInEnabled &&
            SodaMusicStore.state.value.lastCheckInDay != today
        if (!kgDue && !neDue && !sodaDue) return@withLock _state.value
        runAllCheckInsLocked(force = false)
    }

    /** Executes check-in across all logged-in platforms immediately. */
    suspend fun runAllCheckIns(force: Boolean = true): AutoCheckInState = runMutex.withLock {
        runAllCheckInsLocked(force)
    }

    private suspend fun runAllCheckInsLocked(force: Boolean = true): AutoCheckInState = withContext(Dispatchers.IO) {
        val today = todayBeijing()
        val nowTs = ZonedDateTime.now(BEIJING).format(TS_FMT)
        _state.value = _state.value.copy(running = true)
        try {

        // 1. Kugou Concept Edition daily VIP claim + concept VIP upgrade
        val kgStatus = if (KugouConceptStore.isLoggedIn &&
            (force || (KugouConceptStore.state.value.autoCheckInEnabled &&
                KugouConceptStore.state.value.lastCheckInDay != today))
        ) {
            val res = KugouConceptClient.claimDailyVip()
            PlatformCheckInStatus("酷狗概念版", true, res.receiveDay, res.summary, res.success)
        } else {
            val kg = KugouConceptStore.state.value
            PlatformCheckInStatus(
                "酷狗概念版",
                kg.isLoggedIn,
                kg.lastCheckInDay,
                kg.lastCheckInMessage.ifBlank { if (kg.isLoggedIn) "今日已签到" else "未登录（登录后可自动领概念版VIP）" },
                kg.lastCheckInDay == today,
            )
        }

        // 2. Netease Cloud Music daily check-in
        val neStatus = if (NeteaseCookieStore.isLoggedIn && (force || _state.value.netease.lastDay != today)) {
            val (ok, msg) = NeteaseClient.dailySignIn()
            val prefs = appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            if (ok) {
                prefs?.edit()?.putString(KEY_NE_DAY, today)?.putString(KEY_NE_MSG, msg)?.apply()
            } else {
                prefs?.edit()?.putString(KEY_NE_MSG, msg)?.apply()
            }
            PlatformCheckInStatus(
                "网易云音乐",
                true,
                if (ok) today else _state.value.netease.lastDay,
                msg,
                ok,
            )
        } else {
            _state.value.netease.copy(
                loggedIn = NeteaseCookieStore.isLoggedIn,
                summary = if (NeteaseCookieStore.isLoggedIn) _state.value.netease.summary else "未登录（登录后可自动领云贝）",
            )
        }

        // 3. Soda Music daily check-in
        val sodaStatus = if (SodaMusicStore.isLoggedIn &&
            (force || (SodaMusicStore.state.value.autoCheckInEnabled &&
                SodaMusicStore.state.value.lastCheckInDay != today))
        ) {
            val (ok, msg) = SodaMusicClient.dailyCheckIn()
            PlatformCheckInStatus(
                "汽水音乐",
                true,
                SodaMusicStore.state.value.lastCheckInDay,
                msg,
                ok,
            )
        } else {
            val s = SodaMusicStore.state.value
            PlatformCheckInStatus(
                "汽水音乐",
                s.isLoggedIn,
                s.lastCheckInDay,
                s.lastCheckInMessage.ifBlank { if (s.isLoggedIn) "今日已打卡" else "未登录（配置 Cookie 后可每日自动打卡）" },
                s.lastCheckInDay == today,
            )
        }

        appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_LAST_TS, nowTs)
            ?.apply()

        val updated = AutoCheckInState(
            enabled = _state.value.enabled,
            running = false,
            lastRunTimestamp = nowTs,
            kugou = kgStatus,
            netease = neStatus,
            soda = sodaStatus,
        )
        _state.value = updated
        listOf(kgStatus, neStatus, sodaStatus).forEach { status ->
            if (status.loggedIn && !status.success) {
                val platform = when (status.platform) {
                    "酷狗概念版" -> "kugou"
                    "网易云音乐" -> "netease"
                    "汽水音乐" -> "soda"
                    else -> "other"
                }
                DiagnosticReporting.reportMessage(
                    "Auto check-in failed",
                    "auto_checkin",
                    operation = platform,
                    tags = mapOf("platform" to platform),
                )
            }
        }
        updated
        } finally {
            if (_state.value.running) {
                _state.value = _state.value.copy(running = false)
            }
        }
    }
}

class DailyCheckInWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        return try {
            NeteaseCookieStore.init(applicationContext)
            KugouConceptStore.init(applicationContext)
            SodaMusicStore.init(applicationContext)
            AutoCheckInManager.init(applicationContext)
            AutoCheckInManager.runIfDue()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticReporting.reportThrowable(e, "auto_checkin", "worker")
            Result.retry()
        }
    }
}
