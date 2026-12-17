package l11.hamenu.tv

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Shared Home Assistant WebSocket connection with automatic reconnect.
 * Subscriptions survive reconnects (they are re-sent after each auth_ok).
 * Every callback runs on the main thread.
 */
class HaConnection(baseUrl: String, private val token: String) {

    class Subscription internal constructor(
        internal val request: JSONObject,
        internal val onEvent: (JSONObject) -> Unit,
    ) { internal var id = -1 }

    private val wsUrl = baseUrl.trim().trimEnd('/').replaceFirst(Regex("^http"), "ws") + "/api/websocket"
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val main = Handler(Looper.getMainLooper())

    private var ws: WebSocket? = null
    private var authed = false
    private var wanted = false
    private var nextId = 1
    private var backoffMs = INITIAL_BACKOFF
    private val subs = mutableListOf<Subscription>()
    private val pending = mutableMapOf<Int, (Boolean, String?) -> Unit>()

    var status: String? = tr(R.string.st_not_connected)
        private set
    private val statusListeners = mutableListOf<(String?) -> Unit>()

    fun addStatusListener(l: (String?) -> Unit) { statusListeners += l }
    fun removeStatusListener(l: (String?) -> Unit) { statusListeners -= l }

    private fun setStatus(s: String?) {
        status = s
        statusListeners.toList().forEach { it(s) }
    }

    fun start() {
        if (wanted) return
        wanted = true
        open()
    }

    fun stop() {
        wanted = false
        main.removeCallbacks(reconnect)
        val old = ws
        ws = null
        old?.close(1000, null)
        reset()
        setStatus(tr(R.string.st_not_connected))
    }

    fun subscribe(request: JSONObject, onEvent: (JSONObject) -> Unit): Subscription {
        val s = Subscription(request, onEvent)
        subs += s
        if (authed) sendSub(s)
        return s
    }

    fun unsubscribe(s: Subscription?) {
        if (s == null) return
        subs -= s
        if (authed && s.id > 0) {
            send(JSONObject().put("type", "unsubscribe_events").put("subscription", s.id))
        }
        s.id = -1
    }

    fun callService(
        domain: String, service: String, entityId: String,
        data: JSONObject = JSONObject(),
        onResult: ((ok: Boolean, error: String?) -> Unit)? = null,
    ) {
        if (!authed) { onResult?.invoke(false, tr(R.string.st_no_ha)); return }
        val id = send(JSONObject()
            .put("type", "call_service")
            .put("domain", domain)
            .put("service", service)
            .put("target", JSONObject().put("entity_id", entityId))
            .put("service_data", data))
        if (onResult != null) pending[id] = onResult
    }

    // ---------------------------------------------------------------- internals

    private val reconnect = Runnable { if (wanted && ws == null) open() }

    private fun open() {
        if (ws != null) return
        if (!wsUrl.startsWith("ws")) { setStatus(tr(R.string.st_not_configured)); return }
        if (token.isBlank()) { setStatus(tr(R.string.st_token_missing)); return }
        val request = runCatching { Request.Builder().url(wsUrl).build() }
            .getOrElse { setStatus(tr(R.string.st_invalid_address)); return }
        setStatus(tr(R.string.st_connecting))
        ws = http.newWebSocket(request, Listener())
    }

    private fun reset() {
        authed = false
        subs.forEach { it.id = -1 }
        pending.values.forEach { it(false, tr(R.string.st_connection_lost)) }
        pending.clear()
    }

    private fun sendSub(s: Subscription) {
        s.id = send(JSONObject(s.request.toString()))
    }

    private fun send(msg: JSONObject): Int {
        val id = nextId++
        msg.put("id", id)
        ws?.send(msg.toString())
        return id
    }

    private fun handle(socket: WebSocket, text: String) {
        if (socket !== ws) return
        val msg = JSONObject(text)
        when (msg.optString("type")) {
            "auth_required" -> socket.send(
                JSONObject().put("type", "auth").put("access_token", token).toString())
            "auth_ok" -> {
                authed = true
                backoffMs = INITIAL_BACKOFF
                setStatus(null)
                subs.toList().forEach(::sendSub)
            }
            "auth_invalid" -> {
                wanted = false
                ws = null
                socket.close(1000, null)
                reset()
                setStatus(tr(R.string.st_token_invalid))
                return
            }
            "event" -> {
                val id = msg.optInt("id")
                subs.firstOrNull { it.id == id }?.onEvent?.invoke(msg.getJSONObject("event"))
            }
            "result" -> {
                val id = msg.optInt("id")
                val ok = msg.optBoolean("success", true)
                val err = msg.optJSONObject("error")?.optString("message")
                if (!ok) {
                    Log.w(TAG, "HA error: $text")
                    subs.firstOrNull { it.id == id }?.onEvent
                        ?.invoke(JSONObject().put("error", err ?: tr(R.string.js_error)))
                }
                pending.remove(id)?.invoke(ok, err)
            }
        }
    }

    private fun dropped(socket: WebSocket, reason: String) {
        if (socket !== ws) return
        Log.w(TAG, "HA connection dropped: $reason")
        ws = null
        reset()
        if (wanted) {
            setStatus(tr(R.string.st_no_ha))
            main.postDelayed(reconnect, backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF)
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            main.post { handle(webSocket, text) }
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            main.post { dropped(webSocket, "closed $code") }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            main.post { dropped(webSocket, t.toString()) }
        }
    }

    companion object {
        private const val TAG = "HAMenu"
        private const val INITIAL_BACKOFF = 2_000L
        private const val MAX_BACKOFF = 60_000L

        /** Request for HA's compressed state stream of the given entities. */
        fun subscribeEntities(vararg entityIds: String): JSONObject = JSONObject()
            .put("type", "subscribe_entities")
            .put("entity_ids", JSONArray(entityIds.toList()))

        /**
         * Extracts the new state string for [entityId] from a subscribe_entities event,
         * either from the initial snapshot ("a") or a change ("c"). Null if not present.
         */
        fun stateFrom(event: JSONObject, entityId: String): String? {
            event.optJSONObject("a")?.optJSONObject(entityId)?.let { return it.optString("s") }
            return event.optJSONObject("c")?.optJSONObject(entityId)
                ?.optJSONObject("+")?.takeIf { it.has("s") }?.optString("s")
        }

        fun isInitial(event: JSONObject) = event.has("a")
    }
}
