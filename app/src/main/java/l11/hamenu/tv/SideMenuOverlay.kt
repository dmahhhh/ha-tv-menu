package l11.hamenu.tv

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/** Left-hand slide-in panel (Ambilight-menu style), drawn as an accessibility overlay. */
class SideMenuOverlay(private val ctx: Context, private val ha: HaConnection, private val cfg: Settings) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val panelWidth = dp(420)

    private var root: View? = null
    private var list: LinearLayout? = null
    private var status: TextView? = null
    private var panelView: View? = null
    private var titleView: TextView? = null
    private var hintView: TextView? = null
    private var sub: HaConnection.Subscription? = null
    private val rows = mutableMapOf<String, Row>()
    private var shownIds: List<String> = emptyList()

    val isShown get() = root != null
    private val statusListener: (String?) -> Unit = { setStatus(it) }

    init {
        cfg.addListener { key -> if (isShown && key in Settings.STYLE_KEYS) applyStyle() }
    }

    private class Row(val view: View, val value: TextView, val dot: View, var entity: HaEntity)

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun toggle() = if (isShown) hide() else show()

    fun show() {
        if (isShown) return
        val panel = buildPanel()
        val params = WindowManager.LayoutParams(
            panelWidth, ViewGroup.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.START or Gravity.TOP }

        wm.addView(panel, params)
        root = panel
        panel.translationX = -panelWidth.toFloat()
        panel.animate().translationX(0f).setDuration(220).start()

        setStatus(ha.status)
        ha.addStatusListener(statusListener)
        sub = ha.subscribe(JSONObject()
            .put("type", "render_template")
            .put("template", HaEntity.ENTITY_TEMPLATE.replace("__LABEL__", cfg.haLabel))
            .put("report_errors", true)) { ev ->
            when {
                ev.has("error") -> setStatus(tr(R.string.menu_error, ev.optString("error")))
                else -> runCatching { HaEntity.parseList(ev.opt("result")) }
                    .onSuccess { setStatus(null); render(it) }
                    .onFailure { setStatus(tr(R.string.menu_unreadable)) }
            }
        }
    }

    fun hide(animate: Boolean = true) {
        val panel = root ?: return
        root = null; list = null; status = null
        panelView = null; titleView = null; hintView = null
        rows.clear(); shownIds = emptyList()
        ha.unsubscribe(sub); sub = null
        ha.removeStatusListener(statusListener)
        if (!animate) { runCatching { wm.removeView(panel) }; return }
        panel.animate().translationX(-panelWidth.toFloat()).setDuration(180)
            .withEndAction { runCatching { wm.removeView(panel) } }.start()
    }

    // ---------------------------------------------------------------- layout

    private fun buildPanel(): View {
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(36), dp(28), dp(20))
        }
        titleView = text("", 24f, Color.WHITE, bold = true)
        content.addView(titleView!!.apply {
            setPadding(dp(4), 0, 0, dp(4))
        })
        status = text("", 14f, Color.argb(170, 255, 255, 255)).apply {
            setPadding(dp(4), 0, 0, dp(12))
        }
        content.addView(status)

        list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        content.addView(ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            addView(list)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        hintView = text("", 12f, Color.argb(130, 255, 255, 255)).apply { setPadding(dp(4), dp(12), 0, 0) }
        content.addView(hintView)

        return FrameLayout(ctx).apply {
            panelView = this
            addView(content)
            applyStyle()
        }
    }

    /** Applies texts, colors and opacity from [Settings]; called on build and on live changes. */
    private fun applyStyle() {
        val pct = cfg.percent("menu_opacity")
        panelView?.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(cfg.color("menu_color", pct), cfg.color("menu_color", pct), cfg.color("menu_color", pct),
                cfg.color("menu_color", pct), cfg.color("menu_color", pct * 4 / 5))
        )
        titleView?.text = cfg.menuTitle
        hintView?.text = cfg.menuHint
        hintView?.visibility = if (cfg.menuHint.isBlank()) View.GONE else View.VISIBLE
        rows.values.forEach { bind(it, it.entity) }
    }

    private fun setStatus(msg: String?) {
        val s = status ?: return
        s.text = msg ?: ""
        s.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------- data → views

    private fun render(entities: List<HaEntity>) {
        val container = list ?: return
        val ids = entities.map { it.id }

        if (ids == shownIds) {               // same entities: update in place, keep focus
            entities.forEach { e -> rows[e.id]?.let { bind(it, e) } }
            return
        }

        val focusedId = rows.entries.firstOrNull { it.value.view.hasFocus() }?.key
        container.removeAllViews(); rows.clear(); shownIds = ids

        if (entities.isEmpty()) {
            setStatus(tr(R.string.menu_empty, cfg.haLabel))
            return
        }
        var lastArea: String? = null
        for (e in entities) {
            if (e.area != lastArea) {
                container.addView(text(e.area.ifEmpty { tr(R.string.menu_no_area) }, 13f,
                    Color.argb(150, 255, 255, 255), bold = true).apply {
                    setPadding(dp(4), dp(if (lastArea == null) 0 else 14), 0, dp(6))
                    isAllCaps = true
                    letterSpacing = 0.08f
                })
                lastArea = e.area
            }
            val row = buildRow(e)
            rows[e.id] = row
            container.addView(row.view)
        }
        val target = rows[focusedId]?.view ?: rows[ids.first()]?.view
        target?.post { target.requestFocus() }
    }

    private fun buildRow(e: HaEntity): Row {
        val dot = View(ctx)
        val name = text(e.name, 18f, Color.WHITE).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val value = text("", 16f, Color.argb(200, 255, 255, 255)).apply {
            gravity = Gravity.END
        }
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            isFocusable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(Color.argb(70, 255, 255, 255)); cornerRadius = dp(12).toFloat()
                    setStroke(dp(2), Color.argb(200, 255, 255, 255))
                })
                addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
            }
            addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(14) })
            addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(value, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(12)
            })
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60)).apply { bottomMargin = dp(4) }
        }
        val row = Row(view, value, dot, e)
        view.setOnKeyListener { _, keyCode, ev -> onRowKey(row, keyCode, ev) }
        bind(row, e)
        return row
    }

    private fun bind(row: Row, e: HaEntity) {
        row.entity = e
        row.value.text = e.displayValue()
        val color = when {
            e.unavailable -> Color.argb(90, 255, 80, 80)
            e.kind == HaEntity.Kind.READONLY || e.kind == HaEntity.Kind.TRIGGER ->
                Color.argb(110, 255, 255, 255)
            e.isOn -> cfg.color("accent_color")
            else -> Color.argb(60, 255, 255, 255)
        }
        row.dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(color)
        }
    }

    // ---------------------------------------------------------------- actions

    private fun onRowKey(row: Row, keyCode: Int, ev: KeyEvent): Boolean {
        val isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
        val isLeft = keyCode == KeyEvent.KEYCODE_DPAD_LEFT
        val isRight = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        if (!isOk && !isLeft && !isRight) return false
        // Act on DOWN (repeats allowed for dimming), swallow UP.
        if (ev.action != KeyEvent.ACTION_DOWN) return true
        if (isOk && ev.repeatCount > 0) return true

        val e = row.entity
        val c = ha
        if (e.unavailable) return true
        when (e.kind) {
            HaEntity.Kind.TOGGLE -> if (isOk) c.callService("homeassistant", "toggle", e.id)
            HaEntity.Kind.TRIGGER -> if (isOk) when (e.domain) {
                "button", "input_button" -> c.callService(e.domain, "press", e.id)
                else -> c.callService(e.domain, "turn_on", e.id)
            }
            HaEntity.Kind.LIGHT -> when {
                isOk -> c.callService("light", "toggle", e.id)
                e.dimmable -> c.callService("light", "turn_on", e.id,
                    JSONObject().put("brightness_step_pct", if (isRight) 10 else -10))
            }
            HaEntity.Kind.COVER -> when {
                isOk -> c.callService("cover", when (e.state) {
                    "opening", "closing" -> "stop_cover"
                    "open" -> "close_cover"
                    else -> "open_cover"
                }, e.id)
                e.supportsPosition -> {
                    val pos = ((e.position ?: 0) + if (isRight) 10 else -10).coerceIn(0, 100)
                    row.entity = e.copy(position = pos) // so key repeats keep stepping
                    c.callService("cover", "set_cover_position", e.id,
                        JSONObject().put("position", pos))
                }
                else -> c.callService("cover", if (isRight) "open_cover" else "close_cover", e.id)
            }
            HaEntity.Kind.READONLY -> {}
        }
        return true
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
}
