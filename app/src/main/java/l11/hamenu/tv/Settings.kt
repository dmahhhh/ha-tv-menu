package l11.hamenu.tv

import android.content.Context
import android.graphics.Color

/**
 * User-adjustable settings, editable from Home Assistant via MQTT.
 * Values set via MQTT are persisted locally; unset keys fall back to the bootstrap [Config].
 */
class Settings(ctx: Context, private val boot: Config) {

    enum class Type { TEXT, NUMBER, SWITCH, COLOR }

    class Field(
        val key: String,
        val type: Type,
        val nameRes: Int,
        val icon: String,
        val min: Int = 0,
        val max: Int = 0,
        val step: Int = 1,
        val unit: String? = null,
        val def: String = "",
        val slider: Boolean = false,
        /** translated default text (overrides [def]) */
        val defRes: Int = 0,
    ) {
        val default: String get() = if (defRes != 0) tr(defRes) else def
    }

    companion object {
        const val DEFAULT_FAVORITE_LABEL = "tv_favorite"

        val FIELDS = listOf(
            Field("notifications_enabled", Type.SWITCH, R.string.f_notifications_enabled, "mdi:message-badge", def = "ON"),
            Field("doorbell_enabled", Type.SWITCH, R.string.f_doorbell_enabled, "mdi:doorbell-video"),
            Field("doorbell_entity", Type.TEXT, R.string.f_doorbell_entity, "mdi:doorbell"),
            Field("lock_entity", Type.TEXT, R.string.f_lock_entity, "mdi:lock"),
            Field("frigate_url", Type.TEXT, R.string.f_frigate_url, "mdi:web"),
            Field("camera", Type.TEXT, R.string.f_camera, "mdi:cctv"),
            Field("timeout_sec", Type.NUMBER, R.string.f_timeout_sec, "mdi:timer-outline", 5, 600, 5, "s"),
            Field("hold_ms", Type.NUMBER, R.string.f_hold_ms, "mdi:gesture-tap-hold", 0, 10_000, 250, "ms"),
            Field("ha_label", Type.TEXT, R.string.f_ha_label, "mdi:label"),
            Field("favorite_label", Type.TEXT, R.string.f_favorite_label, "mdi:star", def = DEFAULT_FAVORITE_LABEL),
            Field("trigger_key", Type.NUMBER, R.string.f_trigger_key, "mdi:remote", 0, 9999, 1,
                def = (if (IS_PHILIPS) PHILIPS_APP_GALLERY else 0).toString()),
            Field("trigger_long", Type.SWITCH, R.string.f_trigger_long, "mdi:gesture-tap-hold", def = "OFF"),

            // texts
            Field("menu_title", Type.TEXT, R.string.f_menu_title, "mdi:format-title", def = "Home Assistant"),
            Field("menu_hint", Type.TEXT, R.string.f_menu_hint, "mdi:format-text", defRes = R.string.def_menu_hint),
            Field("bell_title", Type.TEXT, R.string.f_bell_title, "mdi:format-title", defRes = R.string.def_bell_title),
            Field("bell_open", Type.TEXT, R.string.f_bell_open, "mdi:format-text", defRes = R.string.def_bell_open),
            Field("bell_opened", Type.TEXT, R.string.f_bell_opened, "mdi:format-text", defRes = R.string.def_bell_opened),
            Field("bell_close", Type.TEXT, R.string.f_bell_close, "mdi:format-text", defRes = R.string.def_bell_close),

            // colors (#RRGGBB)
            Field("menu_color", Type.COLOR, R.string.f_menu_color, "mdi:palette", def = "#0E0E12"),
            Field("accent_color", Type.COLOR, R.string.f_accent_color, "mdi:palette", def = "#FFC446"),
            Field("bell_color", Type.COLOR, R.string.f_bell_color, "mdi:palette", def = "#121218"),
            Field("open_color", Type.COLOR, R.string.f_open_color, "mdi:palette", def = "#2EA05A"),

            // opacity (%)
            Field("menu_opacity", Type.NUMBER, R.string.f_menu_opacity, "mdi:opacity", 0, 100, 5, "%", def = "100", slider = true),
            Field("bell_opacity", Type.NUMBER, R.string.f_bell_opacity, "mdi:opacity", 0, 100, 5, "%", def = "96", slider = true),
            Field("scrim_opacity", Type.NUMBER, R.string.f_scrim_opacity, "mdi:opacity", 0, 100, 5, "%", def = "60", slider = true),
        )

        /** Keys that only affect appearance; overlays restyle live when they change. */
        val STYLE_KEYS = setOf("menu_title", "menu_hint", "bell_title", "bell_open", "bell_opened", "bell_close",
            "menu_color", "accent_color", "bell_color", "open_color", "menu_opacity", "bell_opacity", "scrim_opacity")

        /** Philips "App Gallery" key (butterfly logo) – preset on Philips TVs only. */
        const val PHILIPS_APP_GALLERY = 326
        val IS_PHILIPS: Boolean
            get() = listOf(android.os.Build.BRAND, android.os.Build.MANUFACTURER, android.os.Build.MODEL)
                .any { it.contains("philips", ignoreCase = true) }
        /** Empty or a plausible entity id. */
        fun isEntityId(s: String) = s.isEmpty() || Regex("^[a-z0-9_]+\\.[a-z0-9_]+$").matches(s)

        private val HEX = Regex("^#?([0-9A-Fa-f]{6})$")
    }

    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val listeners = mutableListOf<(String) -> Unit>()

    fun addListener(l: (String) -> Unit) { listeners += l }

    private fun default(key: String): String = when (key) {
        "doorbell_enabled" -> "ON"
        "doorbell_entity" -> boot.doorbellEntity
        "lock_entity" -> boot.lockEntity
        "frigate_url" -> boot.frigateUrl
        "camera" -> boot.camera
        "timeout_sec" -> boot.timeoutSec.toString()
        "hold_ms" -> boot.holdMs.toString()
        "ha_label" -> boot.haLabel
        else -> FIELDS.firstOrNull { it.key == key }?.default ?: ""
    }

    /** Current value as the string published to MQTT. */
    fun raw(key: String): String = prefs.getString(key, null) ?: default(key)

    /** Validates and stores [value]; returns false if it was rejected. */
    fun set(key: String, value: String): Boolean {
        val f = FIELDS.firstOrNull { it.key == key } ?: return false
        val v = when (f.type) {
            Type.TEXT -> value.trim()
            Type.NUMBER -> value.trim().toDoubleOrNull()?.toInt()?.coerceIn(f.min, f.max)?.toString() ?: return false
            Type.SWITCH -> when (value.trim().uppercase()) { "ON" -> "ON"; "OFF" -> "OFF"; else -> return false }
            Type.COLOR -> HEX.find(value.trim())?.groupValues?.get(1)?.let { "#" + it.uppercase() } ?: return false
        }
        val changed = v != raw(key)
        prefs.edit().putString(key, v).apply() // persist even if equal to the fallback default
        if (changed) listeners.forEach { it(key) }
        return true
    }

    val notificationsEnabled get() = raw("notifications_enabled") == "ON"
    val doorbellEnabled get() = raw("doorbell_enabled") == "ON"
    val doorbellEntity get() = raw("doorbell_entity")
    val lockEntity get() = raw("lock_entity")
    val frigateUrl get() = raw("frigate_url")
    val camera get() = raw("camera")
    val timeoutSec get() = raw("timeout_sec").toIntOrNull() ?: boot.timeoutSec
    val holdMs get() = raw("hold_ms").toIntOrNull() ?: boot.holdMs
    val haLabel get() = raw("ha_label").ifEmpty { "tv_menu" }
    val favoriteLabel get() = raw("favorite_label").ifEmpty { DEFAULT_FAVORITE_LABEL }

    /** 0 = no trigger key configured. */
    val triggerKey get() = raw("trigger_key").toIntOrNull() ?: 0
    val triggerLong get() = raw("trigger_long") == "ON"

    val menuTitle get() = raw("menu_title")
    val menuHint get() = raw("menu_hint")
    val bellTitle get() = raw("bell_title")
    val bellOpen get() = raw("bell_open")
    val bellOpened get() = raw("bell_opened")
    val bellClose get() = raw("bell_close")

    /** Color setting with the given opacity (0..100 %) applied. */
    fun color(key: String, opacityPct: Int = 100): Int {
        val rgb = runCatching { Color.parseColor(raw(key)) }
            .getOrElse { Color.parseColor(FIELDS.first { it.key == key }.def) }
        val a = (opacityPct.coerceIn(0, 100) * 255 + 50) / 100
        return Color.argb(a, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
    }

    fun percent(key: String) = raw(key).toIntOrNull()?.coerceIn(0, 100) ?: 100
}
