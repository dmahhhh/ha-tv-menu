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
class SideMenuOverlay(private val ctx: Context, private val ha: HaConnection, private val cfg: Settings, private val windowType: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, private val onCamera: (HaEntity) -> Unit = {}) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val panelWidth = dp(420)

    private var root: View? = null
    private var list: LinearLayout? = null
    private var status: TextView? = null
    private var panelView: View? = null
    private var titleView: TextView? = null
    private var hintView: TextView? = null
    private var sub: HaConnection.Subscription? = null
    private var picker: View? = null
    private var pickerEntityId: String? = null
    private val rows = mutableMapOf<String, Row>()
    private var shownIds: List<String> = emptyList()
    private var category: MenuCategory? = null
    private val customizations = EntityCustomizationStore(ctx)
    private var allEntities: List<HaEntity> = emptyList()
    private val tiles = mutableMapOf<MenuCategory, View>()
    private val compact: Boolean get() = ctx.resources.displayMetrics.heightPixels / ctx.resources.displayMetrics.density < 570f

    val isShown get() = root != null
    private val statusListener: (String?) -> Unit = { setStatus(it) }

    init {
        cfg.addListener { key -> if (isShown && key in Settings.STYLE_KEYS) applyStyle() }
    }

    private class Row(val view: View, val value: TextView, val dot: View, var entity: HaEntity) {
        var confirmed = entity
        var pending = false
        var armed = false
    }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun toggle() = if (isShown) hide() else show()

    fun show() {
        if (isShown) return
        val panel = buildPanel()
        val params = WindowManager.LayoutParams(
            panelWidth, ViewGroup.LayoutParams.MATCH_PARENT,
            windowType,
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
            .put("template", HaEntity.template(cfg.haLabel, cfg.favoriteLabel))
            .put("report_errors", true)) { ev ->
            when {
                ev.has("error") -> setStatus(tr(R.string.menu_error, ev.optString("error")))
                else -> runCatching { HaEntity.parseList(ev.opt("result")) }
                    .onSuccess { setStatus(null); render(customizations.applyTo(it)) }
                    .onFailure { setStatus(tr(R.string.menu_unreadable)) }
            }
        }
    }

    fun hide(animate: Boolean = true) {
        val panel = root ?: return
        picker = null; pickerEntityId = null
        root = null; list = null; status = null
        panelView = null; titleView = null; hintView = null
        rows.clear(); tiles.clear(); shownIds = emptyList(); allEntities = emptyList(); category = null
        ha.unsubscribe(sub); sub = null
        ha.removeStatusListener(statusListener)
        if (!animate) { runCatching { wm.removeView(panel) }; return }
        panel.animate().translationX(-panelWidth.toFloat()).setDuration(180)
            .withEndAction { runCatching { wm.removeView(panel) } }.start()
    }

    /** Back closes the selection list first, then the menu. */
    fun back() {
        if (picker != null) { closePicker(); return }
        val previous = category
        if (previous != null) { category = null; shownIds = emptyList(); render(allEntities, previous); return }
        hide()
    }
    val hasSubPage get() = picker != null || category != null
    val isShowingPicker get() = picker != null

    // ---------------------------------------------------------------- layout

    private fun buildPanel(): View {
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(if (compact) 22 else 32), dp(24), dp(if (compact) 12 else 20))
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

        return object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (windowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) this@SideMenuOverlay.back()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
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
        titleView?.text = category?.let { tr(it.title) } ?: cfg.menuTitle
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

    private fun render(entities: List<HaEntity>, focusCategory: MenuCategory? = null) {
        allEntities = entities
        val container = list ?: return
        val current = category
        val visibleCategories = MenuCategory.visible(entities)
        val favorites = MenuCategory.favorites(entities, customizations.favoriteLimit())
        val displayed = if (current == null) favorites else entities.filter { MenuCategory.forEntity(it) == current }
        val ids = listOf(current?.name ?: "HOME") + displayed.map { "${it.id}|${it.area}|${it.name}|${it.menuIcon}" } +
            (if (current == null) visibleCategories.map { "cat:${it.name}" } else emptyList())
        if (pickerEntityId != null && displayed.none { it.id == pickerEntityId }) closePicker()
        if (ids == shownIds) {
            displayed.forEach { e -> rows[e.id]?.let { row -> row.confirmed = e; if (!row.pending) bind(row, e) } }
            return
        }
        val focusedId = rows.entries.firstOrNull { it.value.view.hasFocus() }?.key
        val focusedCat = focusCategory ?: tiles.entries.firstOrNull { it.value.hasFocus() }?.key
        container.removeAllViews(); rows.clear(); tiles.clear(); shownIds = ids
        titleView?.text = current?.let { tr(it.title) } ?: cfg.menuTitle
        if (entities.isEmpty()) { setStatus(tr(R.string.menu_empty, cfg.haLabel)); return }
        if (current == null) {
            if (favorites.isNotEmpty()) {
                container.addView(section(tr(R.string.cat_favorites)))
                favorites.forEach { e -> val row = buildRow(e, true); rows[e.id] = row; container.addView(row.view) }
            }
            container.addView(section(tr(R.string.cat_categories)).apply { setPadding(dp(4), dp(if (favorites.isEmpty()) 6 else 12), 0, dp(7)) })
            visibleCategories.chunked(3).forEach { group ->
                val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                group.forEach { cat ->
                    val tile = buildTile(cat); tiles[cat] = tile
                    line.addView(tile, LinearLayout.LayoutParams(0, dp(if (compact) 68 else 84), 1f).apply { marginEnd = dp(5); bottomMargin = dp(5) })
                }
                repeat(3 - group.size) { line.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = dp(5) }) }
                container.addView(line)
            }
            val target = tiles[focusedCat] ?: rows[focusedId]?.view ?: rows.values.firstOrNull()?.view ?: tiles.values.firstOrNull()
            if (picker == null) target?.post { target.requestFocus() }
        } else {
            if (displayed.isEmpty()) { category = null; shownIds = emptyList(); render(entities, current); return }
            var lastArea: String? = null
            displayed.forEach { e ->
                if (e.area != lastArea) { container.addView(section(e.area.ifEmpty { tr(R.string.menu_no_area) })); lastArea = e.area }
                val row = buildRow(e); rows[e.id] = row; container.addView(row.view)
            }
            val target = rows[focusedId]?.view ?: rows.values.firstOrNull()?.view
            if (picker == null) target?.post { target.requestFocus() }
        }
        container.post { if (focusedId == null && focusCategory == null) (container.parent as? ScrollView)?.scrollTo(0, 0) }
    }

    private fun section(title: String) = text(title, 13f, Color.argb(175, 255, 255, 255), true).apply {
        setPadding(dp(4), dp(8), 0, dp(6)); isAllCaps = true; letterSpacing = 0.06f
    }

    private fun buildTile(cat: MenuCategory): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isFocusable = true
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                setColor(Color.argb(70, 255, 255, 255)); cornerRadius = dp(10).toFloat(); setStroke(dp(2), Color.WHITE)
            })
            addState(intArrayOf(), GradientDrawable().apply { setColor(Color.argb(28,255,255,255)); cornerRadius = dp(10).toFloat() })
        }
        addView(UiIcon(ctx, cat.icon, cat.tint), LinearLayout.LayoutParams(dp(if (compact) 26 else 32), dp(if (compact) 26 else 32)))
        addView(text(tr(cat.title), 13f, Color.WHITE, true).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(3), dp(5), dp(3), 0) })
        setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                category = cat; shownIds = emptyList(); render(allEntities)
            }
            true
        }
    }

    private fun buildRow(e: HaEntity, favorite: Boolean = false): Row {
        val icon = e.menuIcon.ifEmpty { if (e.kind == HaEntity.Kind.CAMERA) "camera" else "" }
        val dot = if (icon.isNotEmpty()) UiIcon(ctx, icon, Color.WHITE) else View(ctx)
        val name = text(e.name, 18f, Color.WHITE).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val value = text("", 16f, Color.argb(200, 255, 255, 255)).apply {
            gravity = Gravity.END
            maxWidth = dp(170)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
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
            addView(dot, LinearLayout.LayoutParams(dp(if (dot is UiIcon) 20 else 10), dp(if (dot is UiIcon) 20 else 10)).apply { marginEnd = dp(if (dot is UiIcon) 10 else 14) })
            addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(value, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(12)
            })
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(if (favorite && compact) 48 else 60)).apply { bottomMargin = dp(4) }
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
            e.kind in setOf(HaEntity.Kind.SELECT, HaEntity.Kind.CLIMATE, HaEntity.Kind.NUMBER, HaEntity.Kind.CAMERA) -> cfg.color("accent_color")
            e.kind == HaEntity.Kind.READONLY || e.kind == HaEntity.Kind.TRIGGER ->
                Color.argb(110, 255, 255, 255)
            e.isOn -> cfg.color("accent_color")
            else -> Color.argb(60, 255, 255, 255)
        }
        if (row.dot is UiIcon) row.dot.setTint(color) else row.dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(color)
        }
    }

    // ---------------------------------------------------------------- actions

    private fun onRowKey(row: Row, keyCode: Int, ev: KeyEvent): Boolean {
        val isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
        val isLeft = keyCode == KeyEvent.KEYCODE_DPAD_LEFT
        val isRight = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        if (!isOk && !isLeft && !isRight) return false
        // Open a camera on release so the same key cannot activate the popup's Close button.
        if (row.entity.kind == HaEntity.Kind.CAMERA) {
            // The press must have started here: the release of the OK that opened the category lands on this row too.
            if (isOk && ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) row.armed = true
            if (isOk && ev.action == KeyEvent.ACTION_UP && row.armed) {
                row.armed = false
                if (!row.entity.unavailable) onCamera(row.entity)
            }
            return true
        }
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
            HaEntity.Kind.SELECT -> if (isOk) showPicker(row, e.options) else if (ev.repeatCount == 0) {
                e.adjusted(if (isRight) 1 else -1)?.let { selectOption(row, it.state) }
            }
            HaEntity.Kind.CLIMATE -> if (isOk) showPicker(row, e.hvacModes) else {
                e.adjusted(if (isRight) 1 else -1)?.let { next ->
                    val payload = if (next.usesRange) JSONObject().put("target_temp_low", next.targetLow).put("target_temp_high", next.targetHigh)
                        else JSONObject().put("temperature", next.temperature)
                    change(row, next, "set_temperature", payload)
                }
            }
            HaEntity.Kind.NUMBER -> if (!isOk) {
                e.adjusted(if (isRight) 1 else -1)?.let { next ->
                    change(row, next, "set_value", JSONObject().put("value", next.state.toDouble()))
                }
            }
            HaEntity.Kind.CAMERA, HaEntity.Kind.READONLY -> {}
        }
        return true
    }

    /** One pending write per entity; optimistic feedback, restored on HA errors. */
    private fun change(row: Row, next: HaEntity, service: String, data: JSONObject) {
        if (row.pending || row.entity.unavailable) return
        row.pending = true
        val before = row.confirmed
        bind(row, next)
        ha.callService(next.domain, service, next.id, data) { ok, error ->
            row.pending = false
            if (rows[next.id] !== row) return@callService
            if (!ok) {
                bind(row, row.confirmed)
                setStatus(tr(R.string.menu_error, error ?: tr(R.string.unknown)))
            } else if (row.confirmed != before) {
                // Prefer a state update received during the service call.
                bind(row, row.confirmed)
            }
        }
    }

    private fun selectOption(row: Row, option: String) {
        val e = row.entity
        if (option !in e.options || option == e.state) return
        change(row, e.copy(state = option), "select_option", JSONObject().put("option", option))
    }

    private fun selectMode(row: Row, mode: String) {
        val e = row.entity
        if (mode !in e.hvacModes || mode == e.state) return
        change(row, e.copy(state = mode), "set_hvac_mode", JSONObject().put("hvac_mode", mode))
    }

    /** In-panel, remote-focusable option list; no extra activity or window needed. */
    private fun showPicker(row: Row, options: List<String>) {
        if (picker != null || row.pending || options.isEmpty()) return
        val parent = root as? FrameLayout ?: return
        val e = row.entity
        val optionsColumn = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(36), dp(28), dp(20))
            background = GradientDrawable().apply { setColor(cfg.color("menu_color", 100)) }
        }
        content.addView(text(e.name, 24f, Color.WHITE, true).apply { maxLines = 2 })
        content.addView(text(tr(if (e.kind == HaEntity.Kind.CLIMATE) R.string.ent_pick_mode else R.string.ent_pick_option),
            15f, Color.argb(190, 255, 255, 255)).apply { setPadding(0, dp(8), 0, dp(16)) })
        content.addView(ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(optionsColumn)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        var selected: View? = null
        for (option in options) {
            val label = (if (option == e.state) "✓  " else "    ") +
                (if (e.kind == HaEntity.Kind.CLIMATE) e.modeLabel(option) else option)
            val item = text(label, 18f, Color.WHITE, option == e.state).apply {
                isFocusable = true
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                minHeight = dp(52)
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                        setColor(Color.argb(65, 255, 255, 255)); cornerRadius = dp(10).toFloat()
                        setStroke(dp(2), Color.WHITE)
                    })
                    addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
                }
                setOnKeyListener { _, key, event ->
                    if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        val current = rows[e.id]
                        closePicker()
                        if (current != null) {
                            if (e.kind == HaEntity.Kind.CLIMATE) selectMode(current, option) else selectOption(current, option)
                        }
                    }
                    true
                }
            }
            optionsColumn.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (option == e.state || selected == null) selected = item
        }
        content.addView(text(tr(R.string.ent_pick_hint), 13f, Color.argb(170, 255, 255, 255)).apply { setPadding(0, dp(12), 0, 0) })
        parent.getChildAt(0).visibility = View.INVISIBLE
        picker = content; pickerEntityId = e.id
        parent.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        selected?.post { selected?.requestFocus() }
    }

    private fun closePicker() {
        val parent = root as? FrameLayout ?: return
        val choice = picker ?: return
        val id = pickerEntityId
        picker = null; pickerEntityId = null
        parent.removeView(choice)
        parent.getChildAt(0).visibility = View.VISIBLE
        val target = rows[id]?.view ?: rows.values.firstOrNull()?.view
        target?.post { target.requestFocus() }
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
}
