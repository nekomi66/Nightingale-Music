package nya.nekomi.music.tv

import android.content.Context
import android.os.Build
import android.util.Log
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.PrintWriter
import java.io.StringWriter
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Zero-dependency, API-19-safe Sentry envelope crash reporter for Nightingale TV.
 *
 * Replaces `io.sentry:sentry` (JVM SDK) which pulled JVM-only classes
 * (`java.lang.management.*`, `java.nio.file.*`) and reflection code stripped by R8,
 * causing immediate startup crashes on Android TV boxes.
 */
object TvDiagnosticReporting {
    private const val TAG = "TvDiagnostics"
    private const val PREFS = "nightingale_settings"
    private const val KEY_ENABLED = "crash_reporting_enabled"
    private const val SENTRY_ENVELOPE_URL =
        "https://o4512642129330176.ingest.de.sentry.io/api/4512642141388880/envelope/"
    private const val SENTRY_KEY = "17088d5e6b7f94fffc8ca5ee6bb3a1d1"

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile
    private var installed = false
    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        runCatching {
            val app = context.applicationContext
            appContext = app
            if (installed) return
            installed = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    Log.e(TAG, "Uncaught exception on ${thread.name}", throwable)
                    if (isEnabled(app)) {
                        val worker = Thread {
                            runCatching { reportCrashSync(throwable, thread.name) }
                        }.apply {
                            isDaemon = true
                            name = "tv-crash-report"
                        }
                        worker.start()
                        runCatching { worker.join(1_500L) }
                    }
                }
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun isEnabled(context: Context): Boolean = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
    }.getOrDefault(false)

    fun reportNonFatal(throwable: Throwable, contextTag: String) {
        val app = appContext ?: return
        if (!isEnabled(app)) return
        executor.execute {
            runCatching { reportCrashSync(throwable, contextTag) }
        }
    }

    private fun reportCrashSync(throwable: Throwable, threadName: String) {
        val eventId = UUID.randomUUID().toString().replace("-", "")
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val stackText = sw.toString().take(4000)

        val envelopeHeader = JSONObject()
            .put("event_id", eventId)
            .put("dsn", "https://$SENTRY_KEY@o4512642129330176.ingest.de.sentry.io/4512642141388880")
        val itemHeader = JSONObject().put("type", "event")
        val payload = JSONObject()
            .put("event_id", eventId)
            .put("platform", "java")
            .put("level", "error")
            .put("release", "${BuildConfig.APPLICATION_ID}@${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}")
            .put("environment", if (BuildConfig.DEBUG) "debug" else "production")
            .put("logger", "nightingale.tv")
            .put(
                "tags",
                JSONObject()
                    .put("platform_form", "tv")
                    .put("android_sdk", Build.VERSION.SDK_INT.toString())
                    .put("thread", threadName),
            )
            .put(
                "exception",
                JSONObject().put(
                    "values",
                    JSONArray().put(
                        JSONObject()
                            .put("type", throwable.javaClass.name)
                            .put("value", "${throwable.message.orEmpty()}\n$stackText".take(4096)),
                    ),
                ),
            )

        val bodyText = "$envelopeHeader\n$itemHeader\n$payload\n"
        val req = Request.Builder()
            .url(SENTRY_ENVELOPE_URL)
            .header("X-Sentry-Auth", "Sentry sentry_version=7, sentry_key=$SENTRY_KEY, sentry_client=nightingale-tv/1.0")
            .post(RequestBody.create(MediaType.parse("application/x-sentry-envelope"), bodyText))
            .build()
        TvHttp.client.newCall(req).execute().close()
    }
}
