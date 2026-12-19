package l11.hamenu.tv

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class KeyInterceptService : AccessibilityService() {

    companion object {
        const val TAG = "HAMenu"
        /** Test hook: `adb shell am broadcast -a l11.hamenu.tv.TEST_RING` (shell/system only). */
        const val ACTION_TEST_RING = "l11.hamenu.tv.TEST_RING"
        /** Re-read config.env: `adb shell am broadcast -a l11.hamenu.tv.RELOAD_CONFIG` (shell/system only). */
        const val ACTION_RELOAD = "l11.hamenu.tv.RELOAD_CONFIG"
        /** Test hook: toggles the side menu like the trigger key (shell/system only). */
        const val ACTION_TEST_MENU = "l11.hamenu.tv.TEST_MENU"
        private const val LONG_PRESS_MS = 600L

        /** The running service (same process as the setup screen). */
        @Volatile var instance: KeyInterceptService? = null
            private set
    }

    private var runtime: TvRuntime? = null
    private val settings get() = runtime?.settings
    private val menu get() = runtime?.menu
    private val doorbell get() = runtime?.doorbell
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val main = Handler(Looper.getMainLooper())
    private var swallowUpOf = -1
    private var longFired = false
    private val longPress = Runnable { longFired = true; runtime?.toggleMenu() }

    override fun onServiceConnected() {
        Log.i(TAG, "Accessibility connected")
        instance = this
        activate()
    }
    fun activate() {
        if (RuntimeMode.compatibility(this)) { deactivate(); return }
        if (runtime != null && TvRuntime.instance === runtime) return
        runtime = TvRuntime(this, false).also { it.start() }
    }
    fun deactivate() {
        main.removeCallbacks(longPress)
        runtime?.stop()
        runtime = null
    }
    fun reload() { runtime?.reload() }
    fun currentSettings(): Settings? = runtime?.currentSettings()
    fun toggleMenu() { runtime?.toggleMenu() }
    fun ring() { runtime?.ring() }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (RuntimeMode.compatibility(this) || runtime == null) return false
        Log.d(TAG, "onKeyEvent code=${event.keyCode} scan=${event.scanCode} action=${event.action}")
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP

        // finish swallowing a key whose DOWN we consumed (learning)
        if (code == swallowUpOf) {
            if (up) swallowUpOf = -1
            return true
        }
        // "press the key you want to use" from the setup screen
        if (down && event.repeatCount == 0 && KeyLearning.offer(code)) {
            swallowUpOf = code
            return true
        }

        val menu = menu ?: return false
        val trigger = settings?.triggerKey?.takeIf { it > 0 } ?: -1

        val bell = doorbell
        if (bell != null && bell.isShown) {
            if (code == KeyEvent.KEYCODE_BACK || code == trigger) {
                if (up) bell.hide()
                return true
            }
            return false
        }
        if (menu.hasSubPage && code == KeyEvent.KEYCODE_BACK) {
            if (up) menu.back()
            return true
        }
        if (code == trigger) return onTrigger(event)
        if (menu.isShown && code == KeyEvent.KEYCODE_BACK) {
            if (up) menu.back()
            return true
        }
        return false
    }

    /** Trigger key: short press toggles, or (long mode) long press toggles and short press keeps its function. */
    private fun onTrigger(event: KeyEvent): Boolean {
        val m = menu ?: return false
        if (settings?.triggerLong != true) {
            if (event.action == KeyEvent.ACTION_UP) m.toggle()
            return true
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                longFired = false
                main.postDelayed(longPress, LONG_PRESS_MS)
            }
            KeyEvent.ACTION_UP -> {
                main.removeCallbacks(longPress)
                if (!longFired) {
                    if (m.isShown) m.hide() else replayShortPress(event.keyCode)
                }
            }
        }
        return true
    }

    /** Re-creates the original short-press action where Android allows it. */
    private fun replayShortPress(code: Int) {
        when (code) {
            KeyEvent.KEYCODE_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            KeyEvent.KEYCODE_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            }
            else -> Log.i(TAG, "short press of key $code cannot be replayed")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        deactivate()
        if (instance === this) instance = null
        super.onDestroy()
    }
}
