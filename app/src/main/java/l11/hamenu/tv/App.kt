package l11.hamenu.tv

import android.app.Application

/** Holds the application context so classes without a Context can look up translated strings. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: App
            private set
    }
}

/** Translated string in the device language (res/values-xx/strings.xml). */
fun tr(id: Int, vararg args: Any): String = App.instance.getString(id, *args)
