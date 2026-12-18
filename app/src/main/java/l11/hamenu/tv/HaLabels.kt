package l11.hamenu.tv

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

data class HaLabel(val id: String, val name: String)

/** Error answer from Home Assistant, [code] as delivered by the WebSocket API (e.g. "unauthorized"). */
class HaCommandException(val code: String, message: String) : IOException(message)

/**
 * Short-lived, blocking WebSocket session for the registry commands that have no REST endpoint.
 * Used by the entity editor only, never on the main thread.
 */
class HaLabels(baseUrl: String, private val token: String) : Closeable {
    private val inbox = LinkedBlockingQueue<Any>()
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build()
    private var nextId = 1
    private val ws: WebSocket = http.newWebSocket(
        Request.Builder().url(baseUrl.trim().trimEnd('/').replaceFirst(Regex("^http"), "ws") + "/api/websocket").build(),
        object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { inbox.put(text) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox.put(IOException(t)) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { inbox.put(IOException("closed $code")) }
        })

    init {
        try {
            while (true) {
                val msg = next()
                when (msg.optString("type")) {
                    "auth_required" -> ws.send(JSONObject().put("type", "auth").put("access_token", token).toString())
                    "auth_ok" -> break
                    "auth_invalid" -> throw IOException("auth_invalid")
                }
            }
        } catch (e: Exception) { close(); throw e }
    }

    private fun next(): JSONObject = when (val m = inbox.poll(10, TimeUnit.SECONDS)) {
        null -> throw IOException("timeout")
        is IOException -> throw m
        else -> JSONObject(m as String)
    }

    private fun call(type: String, args: JSONObject = JSONObject()): Any? {
        val id = nextId++
        ws.send(args.put("id", id).put("type", type).toString())
        while (true) {
            val msg = next()
            if (msg.optString("type") != "result" || msg.optInt("id") != id) continue
            if (msg.optBoolean("success")) return msg.opt("result")
            val err = msg.optJSONObject("error")
            throw HaCommandException(err?.optString("code").orEmpty(), err?.optString("message").orEmpty())
        }
    }

    fun isAdmin(): Boolean = (call("auth/current_user") as JSONObject).optBoolean("is_admin")

    fun labels(): List<HaLabel> = (call("config/label_registry/list") as JSONArray).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { HaLabel(it.getString("label_id"), it.getString("name")) }
    }

    fun create(name: String): HaLabel = (call("config/label_registry/create", JSONObject().put("name", name)) as JSONObject)
        .let { HaLabel(it.getString("label_id"), it.getString("name")) }

    /** Registered entities in HA's compact form: ei = entity id, lb = labels, hb = hidden, ec = category. */
    fun registry(): Map<String, JSONObject> =
        (call("config/entity_registry/list_for_display") as JSONObject).getJSONArray("entities").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.associateBy { it.getString("ei") }
        }

    /** Adds/removes the given labels on one entity; all its other labels stay as they are right now in HA. */
    fun update(entityId: String, wanted: Map<String, Boolean>) {
        val entry = call("config/entity_registry/get", JSONObject().put("entity_id", entityId)) as JSONObject
        val before = strings(entry.optJSONArray("labels"))
        val after = merged(before, wanted)
        if (after == before) return
        call("config/entity_registry/update", JSONObject().put("entity_id", entityId).put("labels", JSONArray(after.toList())))
    }

    override fun close() {
        ws.close(1000, null)
        http.dispatcher.executorService.shutdown()
    }

    companion object {
        fun strings(a: JSONArray?): Set<String> = if (a == null) emptySet() else (0 until a.length()).mapTo(linkedSetOf()) { a.getString(it) }

        fun merged(before: Set<String>, wanted: Map<String, Boolean>): Set<String> =
            before.filterTo(linkedSetOf()) { wanted[it] != false } + wanted.filterValues { it }.keys

        /** Finds a label by id or (like HA's label_entities) by name. */
        fun find(labels: List<HaLabel>, idOrName: String): HaLabel? = labels.firstOrNull { it.id == idOrName }
            ?: labels.firstOrNull { it.name.trim().equals(idOrName.trim(), ignoreCase = true) }

        /** All entities as [id, name, area]; rendered by HA because names and areas depend on device inheritance. */
        const val NAMES_TEMPLATE = "[{% for s in states %}{{ [s.entity_id, s.name, area_name(s.entity_id) or ''] | to_json }}" +
            "{% if not loop.last %},{% endif %}{% endfor %}]"
    }
}
