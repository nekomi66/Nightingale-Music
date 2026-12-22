package io.github.nekomi66.nightingale.desktop

import io.sentry.Sentry
import java.io.File

/** Sentry crash reporting for the desktop build, with an opt-out switch. */
object DesktopDiagnosticReporting {
    private const val DSN = "https://17088d5e6b7f94fffc8ca5ee6bb3a1d1@o4512642129330176.ingest.de.sentry.io/4512642141388880"

    fun init() {
        if (System.getenv("NIGHTINGALE_CRASH_REPORTING") == "false") return
        val optOut = File(System.getProperty("user.home"), ".nightingale-no-crash-reporting")
        if (optOut.exists()) return
        Sentry.init { options ->
            options.dsn = DSN
            options.release = "nightingale-desktop@${System.getProperty("nightingale.version", "1.10.1")}"
            options.environment = System.getenv("NIGHTINGALE_ENV") ?: "production"
        }
    }
}
