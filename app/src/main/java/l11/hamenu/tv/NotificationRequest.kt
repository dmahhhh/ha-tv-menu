package l11.hamenu.tv

import org.json.JSONObject

/** MQTT notification contract. Payload is data only; no command or HTML evaluation. */
data class NotificationRequest(
    val title: String, val message: String, val duration: Int,
    val position: String, val icon: String, val color: String,
    val imageUrl: String?, val sound: Boolean, val pause: Boolean,
) {
    companion object {
        fun parse(payload: String): NotificationRequest? = runCatching {
            if (payload.length > 12_000) return null
            val json = JSONObject(payload)
            val title = json.optString("title", "Home Assistant").take(100).trim().ifBlank { "Home Assistant" }
            val message = json.optString("message", "").take(700).trim()
            val position = json.optString("position", "top_right").lowercase().takeIf {
                it in setOf("top_right", "top_left", "bottom_right", "bottom_left", "center")
            } ?: "top_right"
            val image = json.optString("image_url", "").trim().takeIf {
                it.length in 1..2048 && (it.startsWith("http://") || it.startsWith("https://"))
            }
            NotificationRequest(title, message, json.optInt("duration", 10).coerceIn(2, 120),
                position, json.optString("icon", "bell").lowercase().take(40).removePrefix("mdi:"),
                json.optString("color", "#8DBDFF").takeIf { Regex("^#[0-9a-fA-F]{6}$").matches(it) } ?: "#8DBDFF",
                image, json.optBoolean("sound", false), json.optBoolean("pause", false))
        }.getOrNull()
    }
}
