package com.music.nightingale.data.domestic

import android.content.Context
import android.util.Log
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
    /** True when this failure is transient (network/timeout) and a retry may succeed. */
    val retryable: Boolean = false,
)

data class AutoCheckInState(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val lastRunTimestamp: String = "",
    val kugou: PlatformCheckInStatus = PlatformCheckInStatus("酷狗概念版", false, "", "未签到", false),
    val netease: PlatformCheckInStatus = PlatformCheckInStatus("网易云音乐", false, "", "未签到", false),
    val soda: PlatformCheckInStatus = PlatformCheckInStatus("汽水音乐", false, "", "未签到", false),
    /** True when at least one platform's last run failed for a transient reason. */
    val retryable: Boolean = false,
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
    private const val KEY_NE_ACCOUNT = "ne_account"
    private const val KEY_LAST_TS = "last_ts"
    private const val WORK_NAME = "nightingale_daily_auto_checkin"

    /**
     * Messages that mean the platform call did not complete for a transient
     * reason. Business refusals ("not eligible", "quota exhausted") are not in
     * this list and must not make the worker retry.
     */
    private val RETRYABLE_FAILURE_HINTS = listOf(
        "请求未返回", "网络", "超时", "timeout", "timed out",
        "unknownhost", "connect", "socket", "请稍后重试", "尚未确认",
        "接口错误", "暂时", "稍后再试", "http 5", "500", "502", "503", "504",
    )

    private val BEIJING = ZoneId.of("Asia/Shanghai")
    private val DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val TS_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

    private var appContext: Context? = null
    @Volatile
    private var neteaseAccountAtLastSync: String? = null

    private val _state = MutableStateFlow(AutoCheckInState())
    val state: StateFlow<AutoCheckInState> = _state.asStateFlow()
    private val runMutex = Mutex()
    private val triggerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var triggerJob: Job? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_ENABLED, false)
        val neAccount = NeteaseCookieStore.accountKey()
        val storedNeAccount = prefs.getString(KEY_NE_ACCOUNT, null)
        val resetNe = neteaseCheckInResetRequired(storedNeAccount, neAccount)
        if (storedNeAccount != neAccount) {
            prefs.edit().putString(KEY_NE_ACCOUNT, neAccount).apply()
        }
        if (resetNe) {
            prefs.edit().remove(KEY_NE_DAY).remove(KEY_NE_MSG).apply()
        }
        neteaseAccountAtLastSync = neAccount
        val neDay = if (resetNe) "" else prefs.getString(KEY_NE_DAY, "").orEmpty()
        val neMsg = if (resetNe) "" else prefs.getString(KEY_NE_MSG, "").orEmpty()
        if (_state.value.running) return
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
                lastDay = neDay,
                summary = neMsg
                    .ifBlank { if (NeteaseCookieStore.isLoggedIn) "等待今日签到" else "未登录" },
                success = neDay == todayBeijing(),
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

    /**
     * Whether [loggedIn] platform should be asked now. [force] (the user's
     * manual run) skips "already checked in today" but never the platform's
     * own auto-check-in switch; disabling a platform in Settings must be
     * honoured by manual runs too.
     */
    internal fun autoCheckInDue(
        force: Boolean,
        enabled: Boolean,
        loggedIn: Boolean,
        lastCheckInDay: String,
        today: String,
    ): Boolean = loggedIn && enabled && (force || lastCheckInDay != today)

    /**
     * Whether a stored Netease check-in result belongs to another account.
     *
     * A null stored key is a pre-upgrade install: keep the existing result and
     * adopt the current account. Any non-null difference — including logging
     * out, where the current key is empty — clears the old account's day and
     * message.
     */
    internal fun neteaseCheckInResetRequired(storedAccount: String?, currentAccount: String): Boolean =
        storedAccount != null && storedAccount != currentAccount

    /** Whether a failed platform call is transient enough to retry. */
    internal fun isRetryableCheckInFailure(message: String): Boolean {
        val text = message.lowercase(Locale.ROOT)
        return RETRYABLE_FAILURE_HINTS.any { text.contains(it) }
    }

    /**
     * An exception escaping a platform client is retryable only when it is a
     * transport failure. A programming error or malformed response must not
     * make WorkManager spin on the same endpoint.
     */
    internal fun isTransientCheckInException(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is java.io.IOException || current is java.util.concurrent.TimeoutException) return true
            val next = current.cause
            if (next === current) break
            current = next
            depth++
        }
        return false
    }

    /**
     * Keeps the stored Netease check-in result tied to the account behind the
     * current cookies. Called whenever cookies are saved or cleared, and at
     * [init]; switching accounts discards the previous account's day/message.
     */
    fun syncNeteaseAccount() {
        val current = NeteaseCookieStore.accountKey()
        val ctx = appContext
        val prefs = ctx?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val stored = prefs?.getString(KEY_NE_ACCOUNT, null) ?: neteaseAccountAtLastSync
        val reset = neteaseCheckInResetRequired(stored, current)
        neteaseAccountAtLastSync = current
        if (prefs != null) {
            val editor = prefs.edit().putString(KEY_NE_ACCOUNT, current)
            if (reset) editor.remove(KEY_NE_DAY).remove(KEY_NE_MSG)
            editor.apply()
        }
        val day = if (reset) "" else prefs?.getString(KEY_NE_DAY, "").orEmpty()
        val msg = if (reset) "" else prefs?.getString(KEY_NE_MSG, "").orEmpty()
        val loggedIn = NeteaseCookieStore.isLoggedIn
        val old = _state.value.netease
        _state.value = _state.value.copy(
            netease = PlatformCheckInStatus(
                platform = "网易云音乐",
                loggedIn = loggedIn,
                lastDay = day,
                summary = msg.ifBlank { if (loggedIn) "等待今日签到" else "未登录" },
                success = day == todayBeijing(),
                retryable = if (reset) false else old.retryable,
            ),
        )
    }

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
        if (!_state.value.enabled || !com.music.nightingale.data.settings.AppSettings.legalDisclaimerAccepted.value) {
            return@withLock _state.value.copy(retryable = false)
        }
        val today = todayBeijing()
        val kg = KugouConceptStore.state.value
        val soda = SodaMusicStore.state.value
        val kgDue = autoCheckInDue(
            force = false,
            enabled = kg.autoCheckInEnabled,
            loggedIn = KugouConceptStore.isLoggedIn,
            lastCheckInDay = kg.lastCheckInDay,
            today = today,
        )
        val neDue = autoCheckInDue(
            force = false,
            enabled = true,
            loggedIn = NeteaseCookieStore.isLoggedIn,
            lastCheckInDay = _state.value.netease.lastDay,
            today = today,
        )
        val sodaDue = autoCheckInDue(
            force = false,
            enabled = soda.autoCheckInEnabled,
            loggedIn = SodaMusicStore.isLoggedIn,
            lastCheckInDay = soda.lastCheckInDay,
            today = today,
        )
        if (!kgDue && !neDue && !sodaDue) return@withLock _state.value.copy(retryable = false)
        runAllCheckInsLocked(force = false)
    }

    /** Executes check-in across all logged-in platforms immediately. */
    suspend fun runAllCheckIns(force: Boolean = true): AutoCheckInState = runMutex.withLock {
        runAllCheckInsLocked(force)
    }

    /**
     * Fires a full check-in on the application-scoped [triggerScope] so UI
     * sheets/screens can be closed without cancelling Kugou's 3.5-minute ad-VIP
     * cooldown loop.
     */
    fun launchAllCheckIns(force: Boolean = true) {
        triggerScope.launch {
            runCatching { runAllCheckIns(force = force) }.onFailure {
                DiagnosticReporting.reportThrowable(it, "auto_checkin", "manual_all")
            }
        }
    }

    /**
     * Fires a standalone Kugou Concept VIP claim on [triggerScope] and mirrors
     * live progress + final status into [state].
     */
    fun launchKugouClaim() {
        triggerScope.launch {
            runCatching {
                runMutex.withLock {
                    val kgBefore = KugouConceptStore.state.value
                    _state.value = _state.value.copy(
                        running = true,
                        kugou = _state.value.kugou.copy(summary = "正在领取酷狗概念版 VIP…"),
                    )
                    try {
                        val kgStatus = checkInPlatform("酷狗概念版", kgBefore.isLoggedIn, kgBefore.lastCheckInDay) {
                            val res = KugouConceptClient.claimDailyVip { step ->
                                _state.value = _state.value.copy(
                                    kugou = _state.value.kugou.copy(summary = step),
                                )
                            }
                            PlatformCheckInStatus(
                                "酷狗概念版",
                                true,
                                res.receiveDay,
                                res.summary,
                                res.success,
                                retryable = !res.success && isRetryableCheckInFailure(res.summary),
                            )
                        }
                        _state.value = _state.value.copy(running = false, kugou = kgStatus)
                    } finally {
                        if (_state.value.running) {
                            _state.value = _state.value.copy(running = false)
                        }
                    }
                }
            }.onFailure {
                DiagnosticReporting.reportThrowable(it, "auto_checkin", "manual_kugou")
            }
        }
    }

    /**
     * Runs one platform's check-in, turning an unexpected exception into a
     * retryable status instead of aborting the other platforms. Only genuinely
     * unexpected exceptions (network errors escaping the client, for example)
     * reach here; normal business failures are returned by the client itself.
     */
    private suspend fun checkInPlatform(
        platformName: String,
        loggedIn: Boolean,
        lastDay: String,
        block: suspend () -> PlatformCheckInStatus,
    ): PlatformCheckInStatus = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("夜莺音乐", "auto check-in $platformName failed: ${e.javaClass.simpleName}")
        val transient = isTransientCheckInException(e)
        PlatformCheckInStatus(
            platform = platformName,
            loggedIn = loggedIn,
            lastDay = lastDay,
            summary = if (transient) "网络异常，稍后重试" else "签到异常（${e.javaClass.simpleName}）",
            success = false,
            retryable = transient,
        )
    }

    private suspend fun runAllCheckInsLocked(force: Boolean = true): AutoCheckInState = withContext(Dispatchers.IO) {
        val today = todayBeijing()
        val nowTs = ZonedDateTime.now(BEIJING).format(TS_FMT)
        _state.value = _state.value.copy(running = true)
        try {

        // 1. Kugou Concept Edition daily VIP claim + concept VIP upgrade
        val kgBefore = KugouConceptStore.state.value
        val kgStatus = if (autoCheckInDue(
                force = force,
                enabled = kgBefore.autoCheckInEnabled,
                loggedIn = KugouConceptStore.isLoggedIn,
                lastCheckInDay = kgBefore.lastCheckInDay,
                today = today,
            )
        ) {
            checkInPlatform("酷狗概念版", true, kgBefore.lastCheckInDay) {
                val res = KugouConceptClient.claimDailyVip { step ->
                    _state.value = _state.value.copy(
                        kugou = _state.value.kugou.copy(summary = step),
                    )
                }
                PlatformCheckInStatus(
                    "酷狗概念版",
                    true,
                    res.receiveDay,
                    res.summary,
                    res.success,
                    retryable = !res.success && isRetryableCheckInFailure(res.summary),
                )
            }
        } else {
            PlatformCheckInStatus(
                "酷狗概念版",
                kgBefore.isLoggedIn,
                kgBefore.lastCheckInDay,
                kgBefore.lastCheckInMessage.ifBlank { if (kgBefore.isLoggedIn) "今日已签到" else "未登录（登录后可自动领概念版VIP）" },
                kgBefore.lastCheckInDay == today,
            )
        }

        // 2. Netease Cloud Music daily check-in (no per-platform switch)
        val neBefore = _state.value.netease
        val neStatus = if (autoCheckInDue(
                force = force,
                enabled = true,
                loggedIn = NeteaseCookieStore.isLoggedIn,
                lastCheckInDay = neBefore.lastDay,
                today = today,
            )
        ) {
            checkInPlatform("网易云音乐", true, neBefore.lastDay) {
                val result = NeteaseClient.dailySignInDetailed()
                val prefs = appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                if (result.success) {
                    prefs?.edit()?.putString(KEY_NE_DAY, today)?.putString(KEY_NE_MSG, result.message)?.apply()
                } else {
                    prefs?.edit()?.putString(KEY_NE_MSG, result.message)?.apply()
                }
                PlatformCheckInStatus(
                    "网易云音乐",
                    true,
                    if (result.success) today else neBefore.lastDay,
                    result.message,
                    result.success,
                    retryable = !result.success && result.retryable,
                )
            }
        } else {
            neBefore.copy(
                loggedIn = NeteaseCookieStore.isLoggedIn,
                summary = if (NeteaseCookieStore.isLoggedIn) neBefore.summary else "未登录（登录后可自动领云贝）",
                retryable = false,
            )
        }

        // 3. Soda Music daily check-in
        val sodaBefore = SodaMusicStore.state.value
        val sodaStatus = if (autoCheckInDue(
                force = force,
                enabled = sodaBefore.autoCheckInEnabled,
                loggedIn = SodaMusicStore.isLoggedIn,
                lastCheckInDay = sodaBefore.lastCheckInDay,
                today = today,
            )
        ) {
            checkInPlatform("汽水音乐", true, sodaBefore.lastCheckInDay) {
                val (ok, msg) = SodaMusicClient.dailyCheckIn()
                PlatformCheckInStatus(
                    "汽水音乐",
                    true,
                    SodaMusicStore.state.value.lastCheckInDay,
                    msg,
                    ok,
                    retryable = !ok && isRetryableCheckInFailure(msg),
                )
            }
        } else {
            PlatformCheckInStatus(
                "汽水音乐",
                sodaBefore.isLoggedIn,
                sodaBefore.lastCheckInDay,
                sodaBefore.lastCheckInMessage.ifBlank { if (sodaBefore.isLoggedIn) "今日已打卡" else "未登录（配置 Cookie 后可每日自动打卡）" },
                sodaBefore.lastCheckInDay == today,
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
            retryable = listOf(kgStatus, neStatus, sodaStatus).any { it.retryable },
        )
        _state.value = updated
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
            val state = AutoCheckInManager.runIfDue()
            if (state.retryable) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticReporting.reportThrowable(e, "auto_checkin", "worker")
            Result.retry()
        }
    }
}
