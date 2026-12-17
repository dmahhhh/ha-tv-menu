package l11.hamenu.tv

import org.json.JSONArray
import org.json.JSONObject

/** One Home Assistant entity as delivered by [ENTITY_TEMPLATE]. */
data class HaEntity(
    val id: String,
    val name: String,
    val area: String,
    val state: String,
    val unit: String,
    val deviceClass: String,
    val brightness: Int?,        // 0..255, lights only
    val position: Int?,          // 0..100, covers only
    val dimmable: Boolean,
    val supportsPosition: Boolean,
) {
    val domain: String get() = id.substringBefore('.')
    val unavailable get() = state == "unavailable" || state == "unknown"
    val isOn get() = state in setOf("on", "open", "opening", "playing", "home")

    enum class Kind { TOGGLE, LIGHT, TRIGGER, COVER, READONLY }

    val kind: Kind
        get() = when (domain) {
            "light" -> Kind.LIGHT
            "switch", "input_boolean", "fan", "automation", "media_player" -> Kind.TOGGLE
            "scene", "script", "button", "input_button" -> Kind.TRIGGER
            "cover" -> Kind.COVER
            else -> Kind.READONLY
        }

    /** Text shown on the right side of the row. */
    fun displayValue(): String {
        if (unavailable) return tr(R.string.ent_unavailable)
        return when (kind) {
            Kind.LIGHT -> if (state == "on") {
                brightness?.let { "${tr(R.string.ent_on)} · ${pct(it)} %" } ?: tr(R.string.ent_on)
            } else tr(R.string.ent_off)
            Kind.TOGGLE -> when (state) { "on" -> tr(R.string.ent_on); "off" -> tr(R.string.ent_off); else -> state }
            Kind.TRIGGER -> if (state == "on") tr(R.string.ent_running) else "▶"
            Kind.COVER -> {
                val s = when (state) {
                    "open" -> tr(R.string.ent_open); "closed" -> tr(R.string.ent_closed)
                    "opening" -> tr(R.string.ent_opening); "closing" -> tr(R.string.ent_closing)
                    else -> state
                }
                if (position != null && state in setOf("open", "closed")) "$s · $position %" else s
            }
            Kind.READONLY -> when {
                domain == "binary_sensor" -> binaryText()
                unit.isNotEmpty() -> "$state $unit"
                else -> state
            }
        }
    }

    private fun binaryText(): String {
        val on = state == "on"
        return when (deviceClass) {
            "door", "window", "opening", "garage_door" -> tr(if (on) R.string.ent_open else R.string.ent_closed)
            "motion", "occupancy", "presence" -> tr(if (on) R.string.ent_detected else R.string.ent_clear)
            "moisture" -> tr(if (on) R.string.ent_wet else R.string.ent_dry)
            else -> tr(if (on) R.string.ent_on else R.string.ent_off)
        }
    }

    companion object {
        /** Renders all labelled entities as a JSON list. */
        const val ENTITY_TEMPLATE = """
{%- set ns = namespace(items=[]) -%}
{%- for e in label_entities('__LABEL__') -%}
  {%- set s = states[e] -%}
  {%- if s is not none -%}
  {%- set ns.items = ns.items + [{
      'id': e,
      'name': s.name,
      'area': area_name(e) or '',
      'state': s.state,
      'unit': s.attributes.get('unit_of_measurement') or '',
      'device_class': s.attributes.get('device_class') or '',
      'brightness': s.attributes.get('brightness'),
      'position': s.attributes.get('current_position'),
      'modes': s.attributes.get('supported_color_modes') or [],
      'features': s.attributes.get('supported_features') or 0
  }] -%}
  {%- endif -%}
{%- endfor -%}
{{ ns.items | tojson }}"""

        fun pct(brightness: Int) = Math.round(brightness * 100f / 255f)

        /** The template result may arrive as a parsed JSON list or as a string. */
        fun parseList(result: Any?): List<HaEntity> {
            val arr = when (result) {
                is JSONArray -> result
                is String -> if (result.isBlank()) JSONArray() else JSONArray(result)
                else -> JSONArray()
            }
            return (0 until arr.length()).map { from(arr.getJSONObject(it)) }
                .sortedWith(compareBy({ it.area.ifEmpty { "\uFFFF" } }, { it.name.lowercase() }))
        }

        private fun from(o: JSONObject): HaEntity {
            val modes = o.optJSONArray("modes")
            val modeList = if (modes == null) emptyList() else (0 until modes.length()).map { modes.getString(it) }
            val features = o.optInt("features", 0)
            return HaEntity(
                id = o.getString("id"),
                name = o.optString("name").ifEmpty { o.getString("id") },
                area = o.optString("area"),
                state = o.optString("state"),
                unit = o.optString("unit"),
                deviceClass = o.optString("device_class"),
                brightness = o.optIntOrNull("brightness"),
                position = o.optIntOrNull("position"),
                dimmable = modeList.any { it != "onoff" },
                supportsPosition = features and 4 != 0, // CoverEntityFeature.SET_POSITION
            )
        }

        private fun JSONObject.optIntOrNull(key: String): Int? =
            if (isNull(key)) null else (opt(key) as? Number)?.toInt()
                ?: optString(key).toIntOrNull()
    }
}
