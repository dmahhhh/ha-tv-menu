package l11.hamenu.tv

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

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
    val options: List<String> = emptyList(),
    val hvacModes: List<String> = emptyList(),
    val temperature: Double? = null,
    val currentTemperature: Double? = null,
    val targetLow: Double? = null,
    val targetHigh: Double? = null,
    val minValue: Double? = null,
    val maxValue: Double? = null,
    val step: Double? = null,
    val features: Int = 0,
    val favorite: Boolean = false,
    val menuIcon: String = "",
    val favoriteRank: Int = 0,
    val frigateCamera: String = "",

) {
    val domain: String get() = id.substringBefore('.')
    val unavailable get() = state == "unavailable" || state == "unknown"
    val isOn get() = state in setOf("on", "open", "opening", "playing", "home")

    enum class Kind { TOGGLE, LIGHT, TRIGGER, COVER, SELECT, CLIMATE, NUMBER, CAMERA, READONLY }

    val kind: Kind
        get() = when (domain) {
            "light" -> Kind.LIGHT
            "switch", "input_boolean", "fan", "automation", "media_player" -> Kind.TOGGLE
            "scene", "script", "button", "input_button" -> Kind.TRIGGER
            "cover" -> Kind.COVER
            "camera" -> Kind.CAMERA
            "select", "input_select" -> Kind.SELECT
            "climate" -> Kind.CLIMATE
            "number", "input_number" -> Kind.NUMBER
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
            Kind.SELECT -> state
            Kind.NUMBER -> listOf(formatNumber(state.toDoubleOrNull()) ?: state, unit).filter { it.isNotBlank() }.joinToString(" ")
            Kind.CLIMATE -> {
                val target = if (usesRange) {
                    if (targetLow != null && targetHigh != null) "${formatNumber(targetLow)}–${formatNumber(targetHigh)}°" else null
                } else temperature?.let { "${formatNumber(it)}°" }
                val actual = currentTemperature?.let { "${formatNumber(it)}°" }
                val temps = listOfNotNull(target, actual?.let { "($it)" }).joinToString(" ")
                listOf(temps, modeLabel(state)).filter { it.isNotBlank() }.joinToString("\n")
            }
            Kind.CAMERA -> tr(R.string.ent_camera_view) + " ›"
            Kind.READONLY -> when {
                domain == "binary_sensor" -> binaryText()
                unit.isNotEmpty() -> "$state $unit"
                else -> state
            }
        }
    }

    val usesRange: Boolean get() = features and 2 != 0 && (state == "heat_cool" || temperature == null)
    val canSetTemperature: Boolean get() = if (usesRange) targetLow != null && targetHigh != null
        else features and 1 != 0 && temperature != null

    /** Values are limited to the bounds reported by HA. No implicit HVAC mode change. */
    fun adjusted(direction: Int): HaEntity? {
        if (unavailable || direction !in listOf(-1, 1)) return null
        return when (kind) {
            Kind.NUMBER -> {
                val value = state.toDoubleOrNull() ?: return null
                val next = stepped(value, direction, minValue, maxValue, step) ?: return null
                if (next == value) null else copy(state = formatNumber(next) ?: return null)
            }
            Kind.SELECT -> {
                if (options.isEmpty()) return null
                val index = options.indexOf(state)
                val next = if (index < 0) { if (direction > 0) 0 else options.lastIndex }
                    else (index + direction + options.size) % options.size
                if (options[next] == state) null else copy(state = options[next])
            }
            Kind.CLIMATE -> {
                if (!canSetTemperature) return null
                if (usesRange) {
                    val low = targetLow ?: return null
                    val high = targetHigh ?: return null
                    if (high < low) return null
                    val delta = (step?.takeIf { it.isFinite() && it > 0 } ?: 0.5) * direction
                    val min = minValue ?: return null; val max = maxValue ?: return null
                    if (min > max || low < min || high > max) return null
                    val shift = delta.coerceIn(min - low, max - high)
                    if (shift == 0.0) null else copy(targetLow = rounded(low + shift), targetHigh = rounded(high + shift))
                } else {
                    val current = temperature ?: return null
                    val next = stepped(current, direction, minValue, maxValue, step ?: 0.5) ?: return null
                    if (next == current) null else copy(temperature = next)
                }
            }
            else -> null
        }
    }

    fun modeLabel(mode: String): String = when (mode) {
        "off" -> tr(R.string.ent_off)
        "heat" -> tr(R.string.ent_hvac_heat)
        "cool" -> tr(R.string.ent_hvac_cool)
        "heat_cool" -> tr(R.string.ent_hvac_heat_cool)
        "auto" -> tr(R.string.ent_hvac_auto)
        "dry" -> tr(R.string.ent_hvac_dry)
        "fan_only" -> tr(R.string.ent_hvac_fan)
        else -> mode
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
        /** Template listing everything labelled [menuLabel]; [favoriteLabel] marks the favorites. */
        fun template(menuLabel: String, favoriteLabel: String): String = ENTITY_TEMPLATE
            .replace("'__LABEL__'", JSONObject.quote(menuLabel))
            .replace("'__FAVORITE_LABEL__'", JSONObject.quote(favoriteLabel))

        /** Renders all labelled entities as a JSON list. */
        private const val ENTITY_TEMPLATE = """
{%- set ns = namespace(items=[]) -%}
{%- set favorites = label_entities('__FAVORITE_LABEL__') -%}
{%- for e in label_entities('__LABEL__') -%}
  {%- set s = states[e] -%}
  {%- if s is not none -%}
  {%- set ns.items = ns.items + [{
      'id': e,
      'favorite': e in favorites,
      'name': s.name,
      'area': area_name(e) or '',
      'state': s.state,
      'unit': s.attributes.get('unit_of_measurement') or '',
      'device_class': s.attributes.get('device_class') or '',
      'brightness': s.attributes.get('brightness'),
      'position': s.attributes.get('current_position'),
      'modes': s.attributes.get('supported_color_modes') or [],
      'features': s.attributes.get('supported_features') or 0,
      'options': s.attributes.get('options') or [],
      'hvac_modes': s.attributes.get('hvac_modes') or [],
      'temperature': s.attributes.get('temperature'),
      'current_temperature': s.attributes.get('current_temperature'),
      'target_low': s.attributes.get('target_temp_low'),
      'target_high': s.attributes.get('target_temp_high'),
      'min': s.attributes.get('min_temp') if e.startswith('climate.') else s.attributes.get('min'),
      'max': s.attributes.get('max_temp') if e.startswith('climate.') else s.attributes.get('max'),
      'step': s.attributes.get('target_temp_step') if e.startswith('climate.') else s.attributes.get('step')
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
                options = o.strings("options"),
                hvacModes = o.strings("hvac_modes"),
                temperature = o.finiteDouble("temperature"),
                currentTemperature = o.finiteDouble("current_temperature"),
                targetLow = o.finiteDouble("target_low"),
                targetHigh = o.finiteDouble("target_high"),
                minValue = o.finiteDouble("min"),
                maxValue = o.finiteDouble("max"),
                step = o.finiteDouble("step"),
                features = features,
                favorite = o.optBoolean("favorite", false),
            )
        }

        private fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { a ->
            (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.distinct()
        } ?: emptyList()

        private fun JSONObject.finiteDouble(key: String): Double? = if (isNull(key)) null else
            optDouble(key).takeIf { it.isFinite() }

        private fun formatNumber(value: Double?): String? = value?.takeIf { it.isFinite() }?.let {
            BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()
        }

        private fun rounded(value: Double): Double = BigDecimal.valueOf(value).setScale(9, RoundingMode.HALF_UP).stripTrailingZeros().toDouble()

        private fun stepped(current: Double, direction: Int, minimum: Double?, maximum: Double?, step: Double?): Double? {
            if (!current.isFinite() || minimum == null || maximum == null || minimum > maximum || step == null || !step.isFinite() || step <= 0) return null
            return rounded((current + direction * step).coerceIn(minimum, maximum))
        }

        private fun JSONObject.optIntOrNull(key: String): Int? =
            if (isNull(key)) null else (opt(key) as? Number)?.toInt()
                ?: optString(key).toIntOrNull()
    }
}
