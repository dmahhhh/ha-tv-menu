package l11.hamenu.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log

class TvRuntime(private val ctx: Context, val compatibility: Boolean) {

    companion object {
        const val TAG = "HAMenu"
        /** Test hook: `adb shell am broadcast -a l11.hamenu.tv.TEST_RING` (shell/system only). */
        const val ACTION_TEST_RING = "l11.hamenu.tv.TEST_RING"
        /** Re-read config.env: `adb shell am broadcast -a l11.hamenu.tv.RELOAD_CONFIG` (shell/system only). */
        const val ACTION_RELOAD = "l11.hamenu.tv.RELOAD_CONFIG"
        /** Test hook: toggles the side menu like the trigger key (shell/system only). */
        const val ACTION_TEST_MENU = "l11.hamenu.tv.TEST_MENU"


        /** The running service (same process as the setup screen). */
        @Volatile var instance: TvRuntime? = null
            private set
    }

    private var ha: HaConnection? = null
    private var mqtt: MqttBridge? = null
    var settings: Settings? = null
        private set
    private var bellSub: HaConnection.Subscription? = null
    var menu: SideMenuOverlay? = null
        private set
    var doorbell: DoorbellOverlay? = null
        private set
    private var notification: NotificationOverlay? = null
    private val power by lazy { ctx.getSystemService(PowerManager::class.java) }
    private val main = Handler(Looper.getMainLooper())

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
                ctx.packageName + ".TEST_RING" -> ring()
                ctx.packageName + ".RELOAD_CONFIG" -> reload()
                ctx.packageName + ".TEST_MENU" -> toggleMenu()
            }
        }
    }

    fun start() {
        if (instance === this) return
        instance?.stop()
        Log.i(TAG, "Runtime connected, compatibility=$compatibility")
        instance = this
        AppState.setService(true)
        reload()
        Updater.addListener(updateListener)
        main.post(updateCheck)

        ctx.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        val testFilter = IntentFilter().apply {
            addAction(ctx.packageName + ".TEST_RING")
            addAction(ctx.packageName + ".RELOAD_CONFIG")
            addAction(ctx.packageName + ".TEST_MENU")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, testFilter, "android.permission.DUMP", null, Context.RECEIVER_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, testFilter, "android.permission.DUMP", null)
        }
    }

    // ---------------------------------------------------------------- public API (setup screen)

    /** (Re)creates connection and overlays from the current config file. */
    fun reload() {
        if (instance !== this) return
        menu?.hide(animate = false)
        notification?.hide()
        doorbell?.hide()
        ha?.stop()
        mqtt?.stop()

        val cfg = Config.load(ctx)
        val s = Settings(ctx, cfg)
        val conn = HaConnection(cfg.haUrl, cfg.haToken)
        conn.addStatusListener { if (instance === this && ha === conn) AppState.setHa(it) }
        settings = s
        ha = conn
        bellSub = null
        menu = SideMenuOverlay(ctx, conn, s, windowType = windowType) { entity ->
            if (power.isInteractive && doorbell?.isShown != true && overlayAllowed()) {
                menu?.hide(animate = false)
                notification?.hide()
                runCatching { doorbell?.showCamera(entity, cfg.haUrl, cfg.haToken) }.onFailure { Log.w(TAG, "Camera overlay failed", it) }
            }
        }
        doorbell = DoorbellOverlay(ctx, conn, s, windowType)
        notification = NotificationOverlay(ctx, windowType)
        mqtt = MqttBridge(ctx, cfg, s, mapOf(
            "test_ring" to { ring() },
            "test_notification" to { notifyTv(NotificationRequest(tr(R.string.mqtt_btn_test_notification), tr(R.string.notification_test_message), 10, "top_right", "check", "#8DBDFF", null, false, false)) },
            "open_menu" to { openMenu() },
            "update" to { Updater.install(ctx) },
        ), onStatus = { if (instance === this) AppState.setMqtt(it) }, onNotification = { notifyTv(it) }).also {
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

    private val windowType get() = if (!compatibility) android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        else if (Build.VERSION.SDK_INT >= 26) android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else android.view.WindowManager.LayoutParams.TYPE_PHONE

    private fun overlayAllowed(): Boolean {
        if (!compatibility || android.provider.Settings.canDrawOverlays(ctx)) return true
        Log.w(TAG, "Compatibility overlay permission missing; HA and MQTT remain active")
        return false
    }

    fun openMenu() {
        if (doorbell?.isShown == true || !overlayAllowed()) return
        runCatching { menu?.show() }.onFailure { Log.w(TAG, "Menu overlay failed", it) }
    }

    fun toggleMenu() {
        if (menu?.isShown == true) menu?.hide() else openMenu()
    }

    fun ring() {
        if (!power.isInteractive) { Log.i(TAG, "ring ignored, screen off"); return }
        if (settings?.doorbellEnabled == false) { Log.i(TAG, "ring ignored, popup disabled"); return }
        if (!overlayAllowed()) return
        Log.i(TAG, "ring!")
        menu?.hide(animate = false)
        val paused = notification?.hide(resume = false) ?: false
        runCatching { doorbell?.show(alreadyPaused = paused) }.onFailure { Log.w(TAG, "Doorbell overlay failed", it) }
    }

    private fun notifyTv(request: NotificationRequest) {
        if (!power.isInteractive || settings?.notificationsEnabled != true || doorbell?.isShown == true) return
        if (overlayAllowed()) notification?.show(request)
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

    private val updateListener: () -> Unit = { mqtt?.publishUpdate() }

    /** Looks for a new release on GitHub twice a day (result goes to the MQTT update entity). */
    private val updateCheck = object : Runnable {
        override fun run() {
            Updater.checkAsync()
            main.postDelayed(this, 12 * 60 * 60 * 1000L)
        }
    }

    fun stop() {
        if (instance !== this) return
        Updater.removeListener(updateListener)
        main.removeCallbacks(updateCheck)
        instance = null
        AppState.setService(false)
        AppState.setHa(tr(R.string.st_not_configured))
        AppState.setMqtt(tr(R.string.st_not_configured))
        runCatching { ctx.unregisterReceiver(receiver) }
        menu?.hide(animate = false)
        notification?.hide()
        doorbell?.hide()
        ha?.stop()
        mqtt?.stop()
    }
}
