package l11.hamenu.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface

/** Launcher screen: shows setup status, QR code for the phone page, and key learning. */
class SetupActivity : Activity() {

    private lateinit var server: SetupServer
    private lateinit var discovery: HaDiscovery

    private lateinit var haRow: StepRow
    private lateinit var mqttRow: StepRow
    private lateinit var serviceRow: StepRow
    private lateinit var keyRow: StepRow
    private lateinit var bellRow: StepRow
    private lateinit var qrView: ImageView
    private lateinit var urlView: TextView
    private lateinit var learnBtn: TextView
    private lateinit var modeBtn: TextView
    private lateinit var a11yBtn: TextView
    private lateinit var runtimeBtn: TextView
    private lateinit var overlayBtn: TextView
    private fun words(de: String, en: String) = if (resources.configuration.locales[0].language == "de") de else en
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val grantPoll = object : Runnable {
        // Fire TV: notice the permission granted from the PC and switch the service on right away
        override fun run() {
            if (!RuntimeMode.compatibility(this@SetupActivity) && SelfEnable.heal(this@SetupActivity)) refresh()
            if (!AppState.serviceRunning) handler.postDelayed(this, 3000)
        }
    }
    private lateinit var testRow: View
    private lateinit var updateBtn: TextView
    private lateinit var updateInfo: TextView
    private val updateListener: () -> Unit = { refreshUpdate() }

    private val stateListener: () -> Unit = { refresh() }
    private val isFireTv = Build.MANUFACTURER.equals("Amazon", ignoreCase = true)

    private class StepRow(val view: View, val icon: TextView, val detail: TextView)

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        discovery = HaDiscovery(this) { refresh() }
        server = SetupServer(this,
            discoveredUrl = { discovery.found },
            settings = { settings() },
            onSaved = {
                TvRuntime.instance?.reload()
                refresh()
            })
        setContentView(buildUi())
    }

    override fun onStart() {
        super.onStart()
        discovery.start()
        runCatching { server.start() }
        AppState.addListener(stateListener)
        Updater.addListener(updateListener)
        if (!BuildConfig.DEBUG) Updater.checkAsync()
        updateQr()
        refresh()
        refreshUpdate()
        window.decorView.post {
            (if (a11yBtn.visibility == View.VISIBLE) a11yBtn else learnBtn).requestFocus()
        }
    }

    override fun onPause() {
        handler.removeCallbacks(grantPoll)
        super.onPause()
    }

    override fun onStop() {
        AppState.removeListener(stateListener)
        Updater.removeListener(updateListener)
        KeyLearning.pending = null
        server.stop()
        discovery.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        RuntimeMode.sync(this)
        refresh() // returning from system settings
        handler.removeCallbacks(grantPoll)
        handler.post(grantPoll)
    }

    // ---------------------------------------------------------------- state → UI

    private fun settings(): Settings =
        TvRuntime.instance?.currentSettings() ?: Settings(this, Config.load(this))

    private fun refresh() {
        val cfg = Config.load(this)
        val running = AppState.serviceRunning

        when {
            cfg.haUrl.isBlank() -> haRow.set(false, getString(R.string.ha_not_setup) +
                (discovery.found?.let { "\n" + getString(R.string.ha_found, it) } ?: ""))
            !running -> haRow.set(null, getString(R.string.ha_waiting_service, cfg.haUrl))
            AppState.haStatus == null -> haRow.set(true, getString(R.string.ha_connected, cfg.haUrl))
            else -> haRow.set(false, "${AppState.haStatus}\n${cfg.haUrl}")
        }
        when {
            cfg.mqttHost.isBlank() -> mqttRow.set(null, getString(R.string.mqtt_recommended))
            !running -> mqttRow.set(null, "${cfg.mqttHost}:${cfg.mqttPort}")
            AppState.mqttStatus == null -> mqttRow.set(true, getString(R.string.mqtt_connected_hint))
            else -> mqttRow.set(false, AppState.mqttStatus!!)
        }
        refreshService(running)
        val compat = RuntimeMode.compatibility(this)
        learnBtn.isEnabled = !compat
        modeBtn.isEnabled = !compat

        val s = settings()
        if (KeyLearning.pending == null) {
            if (s.triggerKey <= 0) keyRow.set(null, getString(R.string.key_none))
            else keyRow.set(true, "${keyName(s.triggerKey)} · ${modeName(s.triggerLong)}")
            learnBtn.text = getString(R.string.btn_learn)
        }
        modeBtn.text = getString(R.string.btn_mode, modeName(s.triggerLong))

        if (s.doorbellEntity.isBlank()) {
            bellRow.set(null, getString(if (cfg.mqttHost.isNotBlank()) R.string.bell_optional_ha else R.string.bell_optional))
        } else {
            val parts = listOfNotNull(s.doorbellEntity,
                s.lockEntity.takeIf { it.isNotBlank() }?.let { getString(R.string.bell_lock, it) },
                s.camera.takeIf { it.isNotBlank() }?.let { getString(R.string.bell_camera, it) })
            bellRow.set(true, parts.joinToString(" · ") + if (s.doorbellEnabled) "" else " " + getString(R.string.bell_disabled))
        }
        testRow.visibility = if (running && (!compat || AndroidSettings.canDrawOverlays(this))) View.VISIBLE else View.GONE
    }

    private fun refreshUpdate() {
        val rel = Updater.latest
        val st = Updater.status
        val show = Updater.updateAvailable || st != null
        updateBtn.visibility = if (Updater.updateAvailable) View.VISIBLE else View.GONE
        updateBtn.text = getString(R.string.setup_update_install, rel?.version.orEmpty())
        updateInfo.visibility = if (show) View.VISIBLE else View.GONE
        updateInfo.text = st ?: getString(R.string.setup_update_available, rel?.version.orEmpty())
    }

    private fun refreshService(running: Boolean) {
        val compat = RuntimeMode.compatibility(this)
        runtimeBtn.text = if (compat) words("Betriebsmodus: Kompatibel", "Mode: Compatibility") else words("Betriebsmodus: Standard", "Mode: Standard")
        overlayBtn.visibility = if (compat && !AndroidSettings.canDrawOverlays(this)) View.VISIBLE else View.GONE
        when {
            compat && running -> serviceRow.set(true, words("HA/MQTT-Hintergrunddienst aktiv · keine globale Tastenerkennung", "HA/MQTT background service active · no global key capture"))
            compat -> serviceRow.set(null, words("Hintergrunddienst startet…", "Starting background service…"))
            running -> serviceRow.set(true, getString(R.string.svc_active))
            isFireTv -> serviceRow.set(null, getString(R.string.svc_firetv,
                localIp() ?: getString(R.string.svc_firetv_ip), SelfEnable.grantCommand(this)))
            else -> serviceRow.set(null, getString(R.string.svc_android))
        }
        a11yBtn.visibility = if (compat || running || isFireTv) View.GONE else View.VISIBLE
    }

    private fun updateQr() {
        val ip = localIp()
        val url = if (ip != null) "http://$ip:${server.port}${server.path}" else getString(R.string.no_network)
        urlView.text = url
        if (ip != null) qrView.setImageBitmap(qr(url, dp(220)))
    }

    // ---------------------------------------------------------------- actions

    private fun startLearning() {
        if (KeyLearning.pending != null) { cancelLearning(); return }
        learnBtn.text = getString(R.string.btn_cancel)
        keyRow.set(null, getString(R.string.key_press_now))
        KeyLearning.pending = { code ->
            settings().set("trigger_key", code.toString())
            TvRuntime.instance?.reload()
            refresh()
        }
    }

    private fun cancelLearning() {
        KeyLearning.pending = null
        refresh()
    }

    private fun toggleMode() {
        val s = settings()
        s.set("trigger_long", if (s.triggerLong) "OFF" else "ON")
        TvRuntime.instance?.reload()
        refresh()
    }

    private fun openAccessibilitySettings() {
        val ok = runCatching { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) }.isSuccess
        if (!ok) runCatching { startActivity(Intent(AndroidSettings.ACTION_SETTINGS)) }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // fallback learning while the accessibility service is not running yet
        if (KeyLearning.pending != null) {
            if (keyCode == KeyEvent.KEYCODE_BACK) { cancelLearning(); return true }
            if (KeyLearning.offer(keyCode)) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------------------------------------------------------------- layout

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(14, 14, 18))
            setPadding(dp(48), dp(32), dp(48), dp(28))
        }

        // left: steps
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(text("HA TV Menu", 28f, Color.WHITE, bold = true))
        left.addView(text(getString(R.string.setup_subtitle, BuildConfig.VERSION_NAME), 14f, Color.argb(150, 255, 255, 255)))
        updateInfo = text("", 14f, Color.rgb(255, 196, 70)).apply { visibility = View.GONE }
        left.addView(updateInfo)
        updateBtn = button("") { Updater.install(this) }.apply { visibility = View.GONE }
        left.addView(updateBtn, buttonParams())
        left.addView(View(this), LinearLayout.LayoutParams(1, dp(10)))

        haRow = stepRow(getString(R.string.step_ha)).also { left.addView(it.view) }
        mqttRow = stepRow(getString(R.string.step_mqtt)).also { left.addView(it.view) }
        serviceRow = stepRow(getString(R.string.step_service)).also { left.addView(it.view) }
        a11yBtn = button(getString(R.string.btn_open_a11y)) { openAccessibilitySettings() }
        left.addView(a11yBtn, buttonParams(start = dp(40)))
        runtimeBtn = button("") {
            cancelLearning()
            RuntimeMode.set(this, !RuntimeMode.compatibility(this))
            refresh()
        }
        left.addView(runtimeBtn, buttonParams(start = dp(40)))
        overlayBtn = button(words("Overlay-Berechtigung", "Overlay permission")) {
            val intent = Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName"))
            runCatching { startActivity(intent) }.onFailure {
                android.widget.Toast.makeText(this, words("Overlay-Einstellungen nicht verfügbar", "Overlay settings unavailable"), android.widget.Toast.LENGTH_LONG).show()
            }
        }
        left.addView(overlayBtn, buttonParams(start = dp(40)))

        keyRow = stepRow(getString(R.string.step_key)).also { left.addView(it.view) }
        val keyButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        learnBtn = button(getString(R.string.btn_learn)) { startLearning() }
        modeBtn = button("Modus") { toggleMode() }
        keyButtons.addView(learnBtn, buttonParams(start = dp(40)))
        keyButtons.addView(modeBtn, buttonParams(start = dp(12)))
        left.addView(keyButtons)
        left.addView(text(getString(R.string.long_mode_hint),
            12f, Color.argb(120, 255, 255, 255)).apply { setPadding(dp(40), dp(6), 0, 0) })

        bellRow = stepRow(getString(R.string.step_bell)).also { left.addView(it.view) }

        val tests = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(18), 0, 0)
        }
        tests.addView(button(getString(R.string.btn_test_menu)) { TvRuntime.instance?.toggleMenu() }, buttonParams())
        tests.addView(button(getString(R.string.btn_test_bell)) { TvRuntime.instance?.ring() }, buttonParams(start = dp(12)))
        testRow = tests
        left.addView(tests)

        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(left)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f))

        // right: phone setup card
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.rgb(24, 24, 31)); cornerRadius = dp(20).toFloat()
            }
        }
        card.addView(text(getString(R.string.phone_title), 20f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER })
        card.addView(text(getString(R.string.phone_sub), 13f,
            Color.argb(160, 255, 255, 255)).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(14)) })
        qrView = ImageView(this).apply {
            setBackgroundColor(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        card.addView(qrView, LinearLayout.LayoutParams(dp(236), dp(236)))
        urlView = text("", 16f, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, 0) }
        card.addView(urlView)

        root.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(40); gravity = Gravity.CENTER_VERTICAL
        })
        return root
    }

    private fun stepRow(title: String): StepRow {
        val icon = text("•", 22f, Color.GRAY, bold = true).apply { gravity = Gravity.CENTER }
        val titleView = text(title, 18f, Color.WHITE, bold = true)
        val detail = text("", 14f, Color.argb(180, 255, 255, 255))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView); addView(detail)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(4))
            addView(icon, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return StepRow(row, icon, detail)
    }

    /** ok: true = done, false = problem, null = pending/optional. */
    private fun StepRow.set(ok: Boolean?, text: String) {
        icon.text = when (ok) { true -> "✓"; false -> "✕"; null -> "•" }
        icon.setTextColor(when (ok) {
            true -> Color.rgb(111, 220, 140); false -> Color.rgb(255, 123, 123); null -> Color.GRAY
        })
        detail.text = text
    }

    private fun button(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(18), 0, dp(18), 0)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                setColor(Color.argb(70, 255, 255, 255)); cornerRadius = dp(10).toFloat()
                setStroke(dp(2), Color.WHITE)
            })
            addState(intArrayOf(), GradientDrawable().apply {
                setColor(Color.argb(30, 255, 255, 255)); cornerRadius = dp(10).toFloat()
            })
        }
        setOnClickListener { onClick() }
    }

    private fun buttonParams(start: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
            marginStart = start; topMargin = dp(6)
        }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    // ---------------------------------------------------------------- helpers

    private fun modeName(long: Boolean) = getString(if (long) R.string.mode_long else R.string.mode_short)

    private fun keyName(code: Int): String = when (code) {
        Settings.PHILIPS_APP_GALLERY -> getString(if (Settings.IS_PHILIPS) R.string.key_philips else R.string.key_generic, code)
        else -> {
            val n = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
            if (n == code.toString()) getString(R.string.key_generic, code) else getString(R.string.key_named, n, code)
        }
    }

    private fun qr(content: String, size: Int): Bitmap {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.MARGIN to 0))
        val pixels = IntArray(size * size) { i ->
            if (matrix.get(i % size, i / size)) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
    }

    /** First site-local IPv4 address (Wi-Fi or Ethernet). */
    private fun localIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("eth") || it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}
