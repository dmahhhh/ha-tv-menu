package l11.hamenu.tv

import android.content.Context
import org.json.JSONObject

data class EntityCustomization(val alias: String = "", val icon: String = "", val rank: Int = 0, val camera: String = "") {
    fun json() = JSONObject().put("alias", alias).put("icon", icon).put("rank", rank).put("camera", camera)
    fun applyTo(e: HaEntity) = e.copy(name = alias.ifBlank { e.name }, menuIcon = icon, favoriteRank = rank, frigateCamera = camera)
    companion object {
        val icons = listOf("", "light", "thermometer", "power", "blinds", "sparkles", "sliders",
            "washer", "camera", "door", "bell", "fan", "tv", "plug", "lock")
        fun parse(o: JSONObject): EntityCustomization {
            val alias = o.getString("alias").trim()
            val icon = o.getString("icon")
            val rank = o.getInt("rank")
            val camera = o.optString("camera", "").trim()
            require(camera.length <= 128 && (camera.isEmpty() || camera.matches(Regex("[A-Za-z0-9_-]+"))))
            require(alias.length <= 64 && alias.none { it.isISOControl() })
            require(icon in icons && rank in 0..20)
            return EntityCustomization(alias, icon, rank, camera)
        }
        fun merged(previous: JSONObject, changes: JSONObject): JSONObject {
            require(changes.length() <= 500)
            val result = JSONObject(previous.toString())
            for (id in changes.keys()) {
                require(id.length <= 255 && id.matches(Regex("[a-z0-9_]+\\.[a-z0-9_]+")))
                val item = parse(changes.getJSONObject(id))
                if (item == EntityCustomization()) result.remove(id) else result.put(id, item.json())
            }
            require(result.length() <= 500)
            return result
        }
        fun forId(data: JSONObject, id: String) = runCatching { parse(data.getJSONObject(id)) }.getOrDefault(EntityCustomization())
    }
}

class EntityCustomizationStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("entity_customizations", Context.MODE_PRIVATE)
    fun snapshot(): JSONObject = runCatching { JSONObject(prefs.getString("entries", "{}") ?: "{}") }.getOrElse { JSONObject() }
    fun favoriteLimit(): Int = prefs.getInt("favorite_limit", 3).coerceIn(1, 20)
    fun save(changes: JSONObject, limit: Int): Boolean = synchronized(lock) {
        require(limit in 1..20)
        prefs.edit().putString("entries", EntityCustomization.merged(snapshot(), changes).toString()).putInt("favorite_limit", limit).commit()
    }
    fun applyTo(entities: List<HaEntity>): List<HaEntity> {
        val data = snapshot()
        return entities.map { EntityCustomization.forId(data, it.id).applyTo(it) }
            .sortedWith(compareBy({ it.area.ifEmpty { "\uFFFF" } }, { it.name.lowercase() }, { it.id }))
    }
    companion object { private val lock = Any() }
}
