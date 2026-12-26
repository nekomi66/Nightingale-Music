package nya.nekomi.music.tv

import androidx.multidex.MultiDexApplication

class TvApp : MultiDexApplication() {
    override fun onCreate() {
        super.onCreate()
        runCatching { TvSessionStore.init(this) }
        runCatching { TvDiagnosticReporting.init(this) }
    }
}
