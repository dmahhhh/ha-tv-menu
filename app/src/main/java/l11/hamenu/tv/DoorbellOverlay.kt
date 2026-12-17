package l11.hamenu.tv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Doorbell popup: pauses playback, shows the Frigate live view and offers
 * "hold to open" for the door lock. Closes on Back, "Schließen" or after a timeout.
 */
class DoorbellOverlay(private val ctx: Context, private val ha: HaConnection, private val cfg: Settings) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private var root: View? = null
    private var web: WebView? = null
    private var countdown: TextView? = null
    private var lockText: TextView? = null
    private var openBtn: TextView? = null
    private var closeBtn: TextView? = null
    private var titleView: TextView? = null
    private var cardView: View? = null
    private var scrimView: View? = null
    private var openFill: GradientDrawable? = null
    private var lockSub: HaConnection.Subscription? = null
    private var holdAnim: ValueAnimator? = null
    private var pausedByUs = false
    private var remaining = 0
    private var busy = false

    val isShown get() = root != null

    init {
        cfg.addListener { key -> if (isShown && key in Settings.STYLE_KEYS) applyStyle() }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    // ---------------------------------------------------------------- show / hide

    fun show() {
        if (isShown) { resetTimeout(); return }
        pauseMedia()

        val view = buildView()
        val params = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(view, params)
        root = view
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(200).start()
        openBtn?.post { openBtn?.requestFocus() }

        if (cfg.lockEntity.isNotEmpty()) {
            lockSub = ha.subscribe(HaConnection.subscribeEntities(cfg.lockEntity)) { ev ->
                HaConnection.stateFrom(ev, cfg.lockEntity)?.let { showLockState(it) }
            }
        }
        resetTimeout()
    }

    fun hide() {
        val view = root ?: return
        root = null
        main.removeCallbacks(tick)
        holdAnim?.cancel(); holdAnim = null
        ha.unsubscribe(lockSub); lockSub = null
        busy = false
        val w = web
        web = null; countdown = null; lockText = null; openBtn = null
        closeBtn = null; titleView = null; cardView = null; scrimView = null; openFill = null
        view.animate().alpha(0f).setDuration(150).withEndAction {
            runCatching { wm.removeView(view) }
            w?.destroy()
        }.start()
        resumeMedia()
    }

    // ---------------------------------------------------------------- timeout

    private val tick = object : Runnable {
        override fun run() {
            remaining--
            if (remaining <= 0) { hide(); return }
            countdown?.text = "${remaining}s"
            main.postDelayed(this, 1000)
        }
    }

    private fun resetTimeout() {
        main.removeCallbacks(tick)
        remaining = cfg.timeoutSec
        countdown?.text = "${remaining}s"
        main.postDelayed(tick, 1000)
    }

    // ---------------------------------------------------------------- media

    private fun pauseMedia() {
        pausedByUs = audio.isMusicActive
        if (pausedByUs) sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
    }

    private fun resumeMedia() {
        if (pausedByUs) sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        pausedByUs = false
    }

    private fun sendMediaKey(code: Int) {
        Log.i(TAG, "media key $code")
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    // ---------------------------------------------------------------- lock

    private fun showLockState(state: String) {
        lockText?.text = when (state) {
            "locked" -> tr(R.string.lock_locked)
            "unlocked" -> tr(R.string.lock_unlocked)
            "open" -> tr(R.string.lock_open)
            "opening" -> tr(R.string.lock_opening)
            "locking" -> tr(R.string.lock_locking)
            "unlocking" -> tr(R.string.lock_unlocking)
            "jammed" -> tr(R.string.lock_jammed)
            "unavailable", "unknown" -> tr(R.string.lock_unreachable)
            else -> state
        }
    }

    private fun startHold() {
        val btn = openBtn ?: return
        if (busy || holdAnim != null) return
        btn.text = tr(R.string.bell_hold)
        holdAnim = ValueAnimator.ofInt(0, 10_000).apply {
            duration = cfg.holdMs.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { btn.background.level = it.animatedValue as Int }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    holdAnim = null
                    if (!cancelled) openDoor()
                }
            })
            start()
        }
    }

    private fun cancelHold() {
        val anim = holdAnim ?: return
        anim.cancel()
        openBtn?.apply { background.level = 0; text = cfg.bellOpen }
    }

    private fun openDoor() {
        val btn = openBtn ?: return
        busy = true
        btn.text = tr(R.string.bell_opening)
        Log.i(TAG, "opening ${cfg.lockEntity}")
        ha.callService("lock", "open", cfg.lockEntity) { ok, err ->
            val b = openBtn ?: return@callService
            if (ok) {
                b.text = cfg.bellOpened
                main.removeCallbacks(tick)
                remaining = 6
                main.postDelayed(tick, 1000)
            } else {
                busy = false
                b.background.level = 0
                b.text = tr(R.string.menu_error, err ?: tr(R.string.unknown))
            }
        }
    }

    // ---------------------------------------------------------------- layout

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildView(): View {
        val dm = ctx.resources.displayMetrics
        val cardW = (dm.widthPixels * 0.62f).toInt()
        val videoH = cardW * 9 / 16

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(20))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat() }
            elevation = dp(16).toFloat()
        }

        // header: title + countdown
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(12))
        }
        titleView = text("", 24f, Color.WHITE, bold = true)
        header.addView(titleView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        lockText = text("", 16f, Color.argb(200, 255, 255, 255)).apply { setPadding(0, 0, dp(20), 0) }
        header.addView(lockText)
        countdown = text("", 16f, Color.argb(140, 255, 255, 255))
        header.addView(countdown)
        card.addView(header)

        // live view
        web = WebView(ctx).apply {
            isFocusable = false
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.domStorageEnabled = true
            webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                    Log.i(TAG, "player: ${m.message()}")
                    return true
                }
            }
            val base = cfg.frigateUrl.trimEnd('/')
            val cam = cfg.camera
            val wsUrl = if (base.isEmpty() || cam.isEmpty()) "" else
                base.replaceFirst(Regex("^http"), "ws") + "/live/mse/api/ws?src=$cam"
            val snapUrl = "$base/api/$cam/latest.jpg?h=720"
            val html = ctx.assets.open("player.html").bufferedReader().use { it.readText() }
                .replace("__WS__", wsUrl).replace("__SNAP__", snapUrl)
            loadDataWithBaseURL("$base/", html, "text/html", "utf-8", null)
        }
        val videoFrame = FrameLayout(ctx).apply {
            clipToOutline = true
            background = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = dp(12).toFloat() }
            addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        card.addView(videoFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, videoH))

        // buttons
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        if (cfg.lockEntity.isNotEmpty()) {
            openBtn = button("", fill = cfg.color("open_color")).apply {
                setOnKeyListener { _, keyCode, ev ->
                    if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER)
                        return@setOnKeyListener false
                    when (ev.action) {
                        KeyEvent.ACTION_DOWN -> if (ev.repeatCount == 0) startHold()
                        KeyEvent.ACTION_UP -> cancelHold()
                    }
                    true
                }
            }
            buttons.addView(openBtn, LinearLayout.LayoutParams(0, dp(64), 1.4f).apply { marginEnd = dp(14) })
        }
        closeBtn = button("", fill = null).apply { setOnClickListener { hide() } }
        buttons.addView(closeBtn, LinearLayout.LayoutParams(0, dp(64), 1f))
        card.addView(buttons)

        // full-screen scrim; any key press restarts the timeout
        return object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && !busy) resetTimeout()
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            addView(card, FrameLayout.LayoutParams(cardW + dp(40), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            scrimView = this
            cardView = card
            applyStyle()
        }
    }

    /** Applies texts, colors and opacity from [Settings]; called on build and on live changes. */
    private fun applyStyle() {
        scrimView?.setBackgroundColor(Color.argb(cfg.percent("scrim_opacity") * 255 / 100, 0, 0, 0))
        (cardView?.background as? GradientDrawable)?.setColor(cfg.color("bell_color", cfg.percent("bell_opacity")))
        titleView?.text = cfg.bellTitle
        closeBtn?.text = cfg.bellClose
        openFill?.setColor(cfg.color("open_color"))
        if (!busy && holdAnim == null) openBtn?.text = cfg.bellOpen
    }

    /** Button with focus ring; [fill] != null adds a left-to-right progress fill (level 0..10000). */
    private fun button(label: String, fill: Int?) = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        typeface = Typeface.DEFAULT_BOLD
        val radius = dp(14).toFloat()
        val frame = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                setColor(Color.argb(60, 255, 255, 255)); cornerRadius = radius
                setStroke(dp(3), Color.WHITE)
            })
            addState(intArrayOf(), GradientDrawable().apply {
                setColor(Color.argb(30, 255, 255, 255)); cornerRadius = radius
            })
        }
        background = if (fill == null) frame else LayerDrawable(arrayOf(
            ClipDrawable(GradientDrawable().apply { setColor(fill); cornerRadius = radius }.also { openFill = it },
                Gravity.START, ClipDrawable.HORIZONTAL),
            frame,
        )).apply { level = 0 }
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    companion object {
        private const val TAG = "HAMenu"
    }
}
