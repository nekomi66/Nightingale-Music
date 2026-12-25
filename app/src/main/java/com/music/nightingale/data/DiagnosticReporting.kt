package com.music.nightingale.data

import android.content.Context
import android.content.SharedPreferences
import io.sentry.Sentry
import io.sentry.SentryLevel
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import com.music.nightingale.BuildConfig

/**
 * Crash and anonymous diagnostic reporting.
 *
 * The preference is stored in the same SharedPreferences file as AppSettings
 * under [PREF_KEY_ENABLED], but is read directly here so Sentry can be
 * initialized (or skipped) before the rest of the application starts.
 *
 * Enabled by default for crash/diagnostic collection, but the user can turn it
 * off in settings. When disabled, Sentry is never initialized and any active
 * client is closed, which also turns off automatic session tracking.
 */
object DiagnosticReporting {
    const val PREF_KEY_ENABLED = "crash_reporting_enabled"
    private const val PREFS_NAME = "nightingale_settings"
    private const val DSN = "https://17088d5e6b7f94fffc8ca5ee6bb3a1d1@o4512642129330176.ingest.de.sentry.io/4512642141388880"

    @Volatile
    private var initialized = false

    private const val REPORT_COOLDOWN_MS = 5 * 60 * 1000L
    private const val MAX_REPORTS_PER_HOUR = 20
    private val reportLock = Any()
    private val lastReportAt = HashMap<String, Long>()
    private var hourStartedAt = 0L
    private var reportsThisHour = 0

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean {
        val store = prefs(context)
        val acceptedVersion = store.getInt(
            com.music.nightingale.data.settings.AppSettings.KEY_LEGAL_DISCLAIMER_VERSION,
            0,
        )
        if (acceptedVersion < com.music.nightingale.data.settings.AppSettings.LEGAL_DISCLAIMER_VERSION) {
            return false
        }
        return store.getBoolean(PREF_KEY_ENABLED, true)
    }

    fun isInitialized(): Boolean = initialized

    /**
     * The mechanism types on a Sentry event, or an empty list when the SDK
     * version in use exposes none.
     */
    private fun io.sentry.SentryEvent.mechanismTypes(): List<String?> =
        runCatching { exceptions.orEmpty().map { it.mechanism?.type } }.getOrDefault(emptyList())

    /**
     * Whether a Sentry event is the SDK's own report of a failed outbound HTTP
     * call rather than an app failure.
     *
     * Two independent signals are accepted so this keeps working across SDK
     * versions: the exception type the OkHttp interceptor throws, and the
     * mechanism type it stamps on the captured event. Both are checked over the
     * whole cause chain because callers sometimes wrap the transport exception.
     *
     * Kept free of Sentry types so it can be unit tested on the JVM.
     */
    internal fun isTransportNoiseEvent(
        throwable: Throwable?,
        mechanismTypes: Iterable<String?>,
        transportExceptionClass: String = SENTRY_HTTP_CLIENT_EXCEPTION,
    ): Boolean {
        var current = throwable
        var depth = 0
        while (current != null && depth < 8) {
            if (current.javaClass.name == transportExceptionClass) return true
            val next = current.cause
            if (next === current) break
            current = next
            depth++
        }
        return mechanismTypes.any { it == MECHANISM_OKHTTP_INTERCEPTOR || it == MECHANISM_OKHTTP_EVENT_LISTENER }
    }

    /**
     * Whether enabling diagnostics needs a second confirmation: collecting
     * crash data is opt-in, so turning it on from the off position always asks
     * first. Turning it off never does.
     */
    fun requiresConfirmation(currentlyEnabled: Boolean, requestedEnabled: Boolean): Boolean =
        requestedEnabled && !currentlyEnabled

    /**
     * The switch value after a toggle request. Null means "leave it unchanged"
     * — either nothing was requested, or enabling is still waiting for the
     * confirmation dialog (including when the user cancels it).
     */
    fun nextCrashReportingValue(
        currentlyEnabled: Boolean,
        requestedEnabled: Boolean,
        confirmed: Boolean = false,
    ): Boolean? = when {
        requestedEnabled == currentlyEnabled -> null
        !requestedEnabled -> false
        confirmed -> true
        else -> null
    }

    private const val SENTRY_HTTP_CLIENT_EXCEPTION = "io.sentry.exception.SentryHttpClientException"
    private const val MECHANISM_OKHTTP_INTERCEPTOR = "SentryOkHttpInterceptor"
    private const val MECHANISM_OKHTTP_EVENT_LISTENER = "SentryOkHttpEventListener"

    @Synchronized
    fun sync(context: Context) {
        val app = context.applicationContext
        if (isEnabled(app)) {
            if (!initialized) {
                runCatching {
                    SentryAndroid.init(app) { options ->
                        options.dsn = DSN
                        options.isDebug = BuildConfig.DEBUG
                        // Match the Sentry Android SDK/Gradle plugin default
                        // release id: package@versionName+versionCode.
                        options.release =
                            "${BuildConfig.APPLICATION_ID}@${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}"
                        options.environment = if (BuildConfig.DEBUG) "debug" else "production"
                        // Diagnostics are opt-in and should not carry personal
                        // identifiers or a periodic Germany-bound session ping.
                        options.isSendDefaultPii = false
                        options.isEnableAutoSessionTracking = false
                        // This build ships no NDK symbol upload; native crashes
                        // would only produce unusable frames.
                        options.isEnableNdk = false
                        options.isEnableUncaughtExceptionHandler = true
                        // Do not attach request URLs, user identifiers or
                        // breadcrumbs that could contain track/account data.
                        options.beforeSend = SentryOptions.BeforeSendCallback { event, _ ->
                            // The Sentry Android SDK's OkHttp integration reports
                            // every failed third-party request (a 530/567/500
                            // from a music source, for example) as an event.
                            // Those are HTTP responses, not app defects; they
                            // would otherwise be the noisiest issue in Sentry.
                            if (isTransportNoiseEvent(event.throwable, event.mechanismTypes())) {
                                null
                            } else {
                                event.request = null
                                event.user = null
                                event.breadcrumbs = emptyList()
                                event
                            }
                        }
                    }
                }.onSuccess { initialized = true }
            }
        } else if (initialized) {
            runCatching { Sentry.close() }
            initialized = false
        }
    }

    private fun shouldReport(key: String): Boolean {
        if (!initialized) return false
        val now = System.currentTimeMillis()
        synchronized(reportLock) {
            if (now - hourStartedAt >= 60 * 60 * 1000L) {
                hourStartedAt = now
                reportsThisHour = 0
            }
            if (reportsThisHour >= MAX_REPORTS_PER_HOUR) return false
            val last = lastReportAt[key] ?: 0L
            if (now - last < REPORT_COOLDOWN_MS) return false
            lastReportAt[key] = now
            reportsThisHour++
            return true
        }
    }

    /**
     * Captures a runtime failure when the user has enabled diagnostics.
     * Messages/tags must not contain song titles, account ids or credentials.
     */
    fun reportThrowable(
        throwable: Throwable,
        component: String,
        operation: String? = null,
        tags: Map<String, String> = emptyMap(),
    ) {
        val key = "$component:${operation ?: throwable.javaClass.name}"
        if (!shouldReport(key)) return
        runCatching {
            Sentry.withScope { scope ->
                scope.setTag("component", component)
                if (!operation.isNullOrBlank()) scope.setTag("operation", operation)
                tags.forEach { (k, v) -> scope.setTag(k, v) }
                scope.setLevel(SentryLevel.ERROR)
                scope.setFingerprint(listOf("nightingale", component, operation ?: throwable.javaClass.name))
                scope.clearBreadcrumbs()
                Sentry.captureException(throwable)
            }
        }
    }

    /** Captures a non-fatal business failure (for example a check-in failure). */
    fun reportMessage(
        message: String,
        component: String,
        operation: String? = null,
        level: SentryLevel = SentryLevel.WARNING,
        tags: Map<String, String> = emptyMap(),
    ) {
        val key = "$component:${operation ?: message}"
        if (!shouldReport(key)) return
        runCatching {
            Sentry.withScope { scope ->
                scope.setTag("component", component)
                if (!operation.isNullOrBlank()) scope.setTag("operation", operation)
                tags.forEach { (k, v) -> scope.setTag(k, v) }
                scope.setLevel(level)
                scope.setFingerprint(listOf("nightingale", component, operation ?: message))
                scope.clearBreadcrumbs()
                Sentry.captureMessage(message, level)
            }
        }
    }
}
