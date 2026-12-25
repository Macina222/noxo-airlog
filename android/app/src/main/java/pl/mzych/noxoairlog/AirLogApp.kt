package pl.mzych.noxoairlog

import android.app.Application
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.Demo

/** Loads the saved settings before anything runs: a screen, a widget or the widgets' background refresh. */
class AirLogApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSettings.init(this)
        Demo.init(this)
    }
}
