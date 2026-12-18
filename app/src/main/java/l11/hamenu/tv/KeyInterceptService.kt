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

    private var ha: HaConnection? = null
    private var mqtt: MqttBridge? = null
    private var settings: Settings? = null
    private var bellSub: HaConnection.Subscription? = null
    private var menu: SideMenuOverlay? = null
    private var doorbell: DoorbellOverlay? = null
    private var notification: NotificationOverlay? = null
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val main = Handler(Looper.getMainLooper())

    // key handling state
    private var swallowUpOf = -1
    private var longFired = false
    private val longPress = Runnable { longFired = true; toggleMenu() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> {
                    ha?.start()
                    mqtt?.publishScreen(true)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    menu?.hide(animate = false)
                    notification?.hide(resume = false)
                    doorbell?.hide()
                    ha?.stop()
                    mqtt?.publishScreen(false)
                }
                ACTION_TEST_RING -> ring()
                ACTION_RELOAD -> reload()
                ACTION_TEST_MENU -> toggleMenu()
            }
        }
    }

    override fun onServiceConnected() {
        Log.i(TAG, "Service connected")
        instance = this
        AppState.setService(true)
        reload()
        Updater.addListener(updateListener)
        main.post(updateCheck)

        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        val testFilter = IntentFilter().apply {
            addAction(ACTION_TEST_RING)
            addAction(ACTION_RELOAD)
            addAction(ACTION_TEST_MENU)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, testFilter, "android.permission.DUMP", null, RECEIVER_EXPORTED)
        } else {
            registerReceiver(receiver, testFilter, "android.permission.DUMP", null)
        }
    }

    // ---------------------------------------------------------------- public API (setup screen)

    /** (Re)creates connection and overlays from the current config file. */
    fun reload() {
        menu?.hide(animate = false)
        notification?.hide()
        doorbell?.hide()
        ha?.stop()
        mqtt?.stop()

        val cfg = Config.load(this)
        val s = Settings(this, cfg)
        val conn = HaConnection(cfg.haUrl, cfg.haToken)
        conn.addStatusListener { AppState.setHa(it) }
        settings = s
        ha = conn
        bellSub = null
        menu = SideMenuOverlay(this, conn, s) { entity ->
            if (power.isInteractive && doorbell?.isShown != true) {
                menu?.hide(animate = false)
                notification?.hide()
                doorbell?.showCamera(entity, cfg.haUrl, cfg.haToken)
            }
        }
        doorbell = DoorbellOverlay(this, conn, s)
        notification = NotificationOverlay(this)
        mqtt = MqttBridge(this, cfg, s, mapOf(
            "test_ring" to { ring() },
            "test_notification" to { notifyTv(NotificationRequest(tr(R.string.mqtt_btn_test_notification), tr(R.string.notification_test_message), 10, "top_right", "check", "#8DBDFF", null, false, false)) },
            "open_menu" to { if (doorbell?.isShown != true) menu?.show() },
            "update" to { Updater.install(this) },
        ), onStatus = { AppState.setMqtt(it) }, onNotification = { notifyTv(it) }).also {
            it.publishScreen(power.isInteractive)
            it.start()
        }
        s.addListener { key ->
            if (key == "doorbell_entity") subscribeBell()
            if (key == "notifications_enabled" && !s.notificationsEnabled) notification?.hide()
            mqtt?.publishSetting(key)
        }

        subscribeBell()
        if (power.isInteractive) conn.start() else AppState.setHa(tr(R.string.st_screen_off))
        Log.i(TAG, "setup done: label=${s.haLabel} bell=${s.doorbellEntity} lock=${s.lockEntity} " +
            "cam=${s.camera} trigger=${s.triggerKey}${if (s.triggerLong) " (lang)" else ""}")
    }

    fun currentSettings(): Settings? = settings

    fun toggleMenu() {
        if (doorbell?.isShown == true) return
        menu?.toggle()
    }

    fun ring() {
        if (!power.isInteractive) { Log.i(TAG, "ring ignored, screen off"); return }
        if (settings?.doorbellEnabled == false) { Log.i(TAG, "ring ignored, popup disabled"); return }
        Log.i(TAG, "ring!")
        menu?.hide(animate = false)
        val paused = notification?.hide(resume = false) ?: false
        doorbell?.show(alreadyPaused = paused)
    }

    private fun notifyTv(request: NotificationRequest) {
        if (!power.isInteractive || settings?.notificationsEnabled != true || doorbell?.isShown == true) return
        notification?.show(request)
    }

    // ---------------------------------------------------------------- internals

    private fun subscribeBell() {
        val conn = ha ?: return
        conn.unsubscribe(bellSub)
        bellSub = null
        val bell = settings?.doorbellEntity.orEmpty()
        if (bell.isEmpty()) return
        bellSub = conn.subscribe(HaConnection.subscribeEntities(bell)) { ev ->
            if (!HaConnection.isInitial(ev) && HaConnection.stateFrom(ev, bell) == "on") ring()
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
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

    private val updateListener: () -> Unit = { mqtt?.publishUpdate() }

    /** Looks for a new release on GitHub twice a day (result goes to the MQTT update entity). */
    private val updateCheck = object : Runnable {
        override fun run() {
            Updater.checkAsync()
            main.postDelayed(this, 12 * 60 * 60 * 1000L)
        }
    }

    override fun onDestroy() {
        Updater.removeListener(updateListener)
        main.removeCallbacks(updateCheck)
        instance = null
        AppState.setService(false)
        runCatching { unregisterReceiver(receiver) }
        main.removeCallbacks(longPress)
        menu?.hide(animate = false)
        notification?.hide()
        doorbell?.hide()
        ha?.stop()
        mqtt?.stop()
        super.onDestroy()
    }
}
