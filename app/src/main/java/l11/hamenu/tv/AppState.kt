package l11.hamenu.tv

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** Process-wide status shared between the service, the setup screen and the setup web page. */
object AppState {
    /** null = connected, otherwise a human-readable problem. */
    @Volatile var haStatus: String? = tr(R.string.st_not_configured)
        private set
    @Volatile var mqttStatus: String? = tr(R.string.st_not_configured)
        private set
    @Volatile var serviceRunning = false
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun setHa(s: String?) { haStatus = s; notifyAll() }
    fun setMqtt(s: String?) { mqttStatus = s; notifyAll() }
    fun setService(running: Boolean) { serviceRunning = running; notifyAll() }

    private fun notifyAll() = main.post { listeners.forEach { it() } }
}

/**
 * "Press the key you want to use" – the accessibility service sees keys first (including
 * vendor keys the activity would never get), so it delivers the learned key code here.
 */
object KeyLearning {
    @Volatile var pending: ((Int) -> Unit)? = null

    /** Keys that stay usable for navigation while learning. */
    fun isNavigation(code: Int) = code in setOf(
        android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN,
        android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
        android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER,
        android.view.KeyEvent.KEYCODE_BACK,
    )

    /** Returns true if the key was taken as the learned key. */
    fun offer(code: Int): Boolean {
        val cb = pending ?: return false
        if (isNavigation(code)) return false
        pending = null
        Handler(Looper.getMainLooper()).post { cb(code) }
        return true
    }
}
