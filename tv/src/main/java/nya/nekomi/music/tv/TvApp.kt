package nya.nekomi.music.tv

import androidx.multidex.MultiDexApplication

class TvApp : MultiDexApplication() {
    override fun onCreate() {
        super.onCreate()
        TvDiagnosticReporting.init(this)
        TvSessionStore.init(this)
    }
}
