package nya.nekomi.music.tv

import android.content.Context
import io.sentry.Sentry

/** Sentry crash reporting for the TV build, sharing the phone app's opt-out key. */
object TvDiagnosticReporting {
    private const val DSN = "https://17088d5e6b7f94fffc8ca5ee6bb3a1d1@o4512642129330176.ingest.de.sentry.io/4512642141388880"
    private const val PREFS = "nightingale_settings"
    private const val KEY_ENABLED = "crash_reporting_enabled"

    fun init(context: Context) {
        val enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
        if (!enabled) return
        Sentry.init { options ->
            options.dsn = DSN
            options.release =
                "${BuildConfig.APPLICATION_ID}@${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}"
            options.environment = if (BuildConfig.DEBUG) "debug" else "production"
        }
    }
}
