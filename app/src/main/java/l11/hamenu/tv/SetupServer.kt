package l11.hamenu.tv

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Tiny HTTP server for the phone setup page. Runs only while the setup screen is open.
 * Everything lives under a random secret path (/s/<secret>/) that is only shown as QR code /
 * URL on the TV, so scanning the code is the authentication. Stored secrets are never sent back.
 */
class SetupServer(
    private val ctx: Context,
    private val discoveredUrl: () -> String?,
    private val settings: () -> Settings,
    private val onSaved: () -> Unit,
) {
    /** Random path secret, new for every start of the setup screen. */
    val secret: String = newSecret()
    val path get() = "/s/$secret/"
    @Volatile var port: Int = 0
        private set

    private val customizations = EntityCustomizationStore(ctx)
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    fun start() {
        if (server != null) return
        val s = ServerSocket()
        s.reuseAddress = true
        // fixed port is easier to remember; fall back to any free one
        port = runCatching { s.bind(InetSocketAddress(PORT)); PORT }
            .getOrElse { s.bind(InetSocketAddress(0)); s.localPort }
        server = s
        Thread({
            while (!s.isClosed) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                pool.execute { runCatching { handle(client) }.onFailure { Log.w(TAG, "setup request failed", it) } }
            }
        }, "setup-server").start()
        Log.i(TAG, "setup server on port $port")
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    // ---------------------------------------------------------------- HTTP

    private fun handle(socket: Socket) = socket.use { sock ->
        sock.soTimeout = 5000
        val input = BufferedInputStream(sock.getInputStream())
        val requestLine = readLine(input) ?: return
        val (method, path) = requestLine.split(' ').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "/") }
        var length = 0
        var languages = ""
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val lower = line.lowercase()
            if (lower.startsWith("content-length:")) length = line.substringAfter(':').trim().toIntOrNull() ?: 0
            if (lower.startsWith("accept-language:")) languages = lower.substringAfter(':')
        }
        val res = localized(languages)
        val body = if (length in 1..(if (path.endsWith("/editor/save")) 256 * 1024 else MAX_BODY)) ByteArray(length).also { readFully(input, it) } else ByteArray(0)

        val base = "/s/$secret"
        val sub = if (path == base || path.startsWith("$base/")) path.removePrefix(base).substringBefore('?') else null
        val (status, type, content) = when {
            sub == null -> Triple(403, "text/html; charset=utf-8", noAccess(res))
            method == "GET" && sub == "" -> Triple(302, "text/plain", "$base/")
            method == "GET" && sub == "/" -> Triple(200, "text/html; charset=utf-8", page(res))
            method == "GET" && sub == "/status" -> Triple(200, "application/json", status(res).toString())
            method == "GET" && sub == "/entities" -> entities(res)
            method == "GET" && sub == "/editor" -> Triple(200, "text/html; charset=utf-8",
                ctx.assets.open("editor.html").bufferedReader().use { it.readText() }
                    .replace("{{LANG}}", res.resources.configuration.locales[0].language))
            method == "GET" && sub == "/editor/entities" -> editorEntities(res)
            method == "POST" && sub == "/editor/save" -> editorSave(res, String(body, Charsets.UTF_8))
            method == "POST" && sub == "/save" -> save(res, String(body, Charsets.UTF_8))
            else -> Triple(404, "text/plain", "not found")
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        val out = sock.getOutputStream()
        val location = if (status == 302) "Location: $content\r\n" else ""
        out.write(("HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\n" + location +
            "Content-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString()
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 8192) return null
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
    }

    // ---------------------------------------------------------------- endpoints

    private fun save(res: Context, body: String): Triple<Int, String, String> {
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return err(400, res.getString(R.string.web_bad_request))
        val updates = mutableMapOf<String, String>()
        for (key in listOf("HA_URL", "HA_TOKEN", "MQTT_HOST", "MQTT_PORT", "MQTT_USER", "MQTT_PASSWORD")) {
            updates[key] = json.optString(key).trim()
        }
        updates["HA_URL"] = updates["HA_URL"].orEmpty().trimEnd('/')
        if (updates["HA_URL"].orEmpty().isNotEmpty() && !updates["HA_URL"]!!.startsWith("http")) {
            return err(400, res.getString(R.string.web_ha_url_http))
        }
        // doorbell settings: page is prefilled, so the submitted value is the intended one (empty clears)
        val bell = mutableMapOf<String, String>()
        for ((field, key) in BELL_FIELDS) {
            if (!json.has(field)) continue
            val v = json.optString(field).trim()
            when (key) {
                "frigate_url" -> if (v.isNotEmpty() && !v.startsWith("http")) return err(400, res.getString(R.string.web_frigate_http))
                "camera" -> {}
                else -> if (!Settings.isEntityId(v)) return err(400, res.getString(R.string.web_bad_entity, v))
            }
            bell[key] = v.trimEnd('/')
        }
        Config.save(ctx, updates)
        Log.i(TAG, "setup saved via web page")
        main.post {
            val s = settings()
            bell.forEach { (k, v) -> s.set(k, v) }
            onSaved()
        }
        return Triple(200, "application/json", """{"ok":true}""")
    }

    /** Entity suggestions from Home Assistant for the doorbell fields. */
    private fun entities(res: Context): Triple<Int, String, String> {
        val cfg = Config.load(ctx)
        if (cfg.haUrl.isBlank() || cfg.haToken.isBlank()) return err(409, res.getString(R.string.web_ha_not_setup))
        val states = runCatching {
            val req = okhttp3.Request.Builder().url(cfg.haUrl.trimEnd('/') + "/api/states")
                .header("Authorization", "Bearer ${cfg.haToken}").build()
            okhttp3.OkHttpClient().newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                org.json.JSONArray(r.body!!.string())
            }
        }.getOrElse { return err(502, res.getString(R.string.web_ha_unreachable)) }
        val bell = org.json.JSONArray(); val lock = org.json.JSONArray(); val cam = org.json.JSONArray()
        for (i in 0 until states.length()) {
            val id = states.getJSONObject(i).optString("entity_id")
            when (id.substringBefore('.')) {
                "switch", "binary_sensor", "input_boolean" -> bell.put(id)
                "lock" -> lock.put(id)
                "camera" -> cam.put(id.substringAfter('.'))
            }
        }
        return Triple(200, "application/json",
            JSONObject().put("ok", true).put("bell", bell).put("lock", lock).put("camera", cam).toString())
    }

    private fun editorEntities(res: Context): Triple<Int, String, String> {
        val cfg = Config.load(ctx)
        if (cfg.haUrl.isBlank() || cfg.haToken.isBlank()) return err(409, res.getString(R.string.web_ha_not_setup))
        val entities = runCatching {
            val template = HaEntity.ENTITY_TEMPLATE.replace("'__LABEL__'", JSONObject.quote(settings().haLabel))
            val req = okhttp3.Request.Builder().url(cfg.haUrl.trimEnd('/') + "/api/template")
                .header("Authorization", "Bearer ${cfg.haToken}")
                .post(JSONObject().put("template", template).toString().toRequestBody("application/json".toMediaType())).build()
            okhttp3.OkHttpClient().newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                HaEntity.parseList(r.body!!.string())
            }
        }.getOrElse { return err(502, res.getString(R.string.web_ha_unreachable)) }
        val data = customizations.snapshot()
        val rows = org.json.JSONArray()
        for (e in entities) rows.put(JSONObject().put("id", e.id).put("name", e.name).put("area", e.area)
            .put("favorite", e.favorite).put("custom", EntityCustomization.forId(data, e.id).json()))
        return Triple(200, "application/json", JSONObject().put("ok", true).put("entities", rows).put("favoriteLimit", customizations.favoriteLimit()).toString())
    }

    private fun editorSave(res: Context, body: String): Triple<Int, String, String> {
        val saved = runCatching { val json = JSONObject(body); customizations.save(json.getJSONObject("changes"), json.getInt("favoriteLimit")) }
            .getOrElse { return err(400, res.getString(R.string.web_bad_request)) }
        if (!saved) return err(500, res.getString(R.string.web_bad_request))
        return Triple(200, "application/json", """{"ok":true}""")
    }

    private fun err(code: Int, msg: String) =
        Triple(code, "application/json", JSONObject().put("ok", false).put("error", msg).toString())

    private fun status(res: Context): JSONObject = JSONObject()
        .put("ha", AppState.haStatus ?: res.getString(R.string.st_connected))
        .put("haOk", AppState.haStatus == null)
        .put("mqtt", AppState.mqttStatus ?: res.getString(R.string.st_connected))
        .put("mqttOk", AppState.mqttStatus == null)
        .put("service", AppState.serviceRunning)

    private fun page(res: Context): String {
        val cfg = Config.load(ctx)
        val s = settings()
        val haUrl = cfg.haUrl.ifBlank { discoveredUrl().orEmpty() }
        val mqttHost = cfg.mqttHost.ifBlank {
            haUrl.substringAfter("://").substringBefore('/').substringBefore(':')
        }
        val tokenHint = if (Config.has(ctx, "HA_TOKEN")) res.getString(R.string.web_saved_keep) else "eyJhbGciOi…"
        val passHint = if (Config.has(ctx, "MQTT_PASSWORD")) res.getString(R.string.web_saved_keep) else ""
        val tokenLink = if (haUrl.isNotBlank()) "<a href=\"${esc(haUrl)}/profile/security\" target=\"_blank\">${esc(res.getString(R.string.web_token_link))}</a>" else ""
        var html = ctx.assets.open("setup.html").bufferedReader().use { it.readText() }
        for ((key, id) in PAGE_TEXTS) html = html.replace("{{t:$key}}", esc(res.getString(id)))
        val js = JSONObject().apply { for ((key, id) in JS_TEXTS) put(key, res.getString(id)) }
        return html
            .replace("{{LANG}}", res.resources.configuration.locales[0].language)
            .replace("{{T_JSON}}", js.toString().replace("</", "<\\/"))
            .replace("{{HA_URL}}", esc(haUrl))
            .replace("{{TOKEN_HINT}}", esc(tokenHint))
            .replace("{{TOKEN_LINK}}", tokenLink)
            .replace("{{MQTT_HOST}}", esc(mqttHost))
            .replace("{{MQTT_PORT}}", cfg.mqttPort.toString())
            .replace("{{MQTT_USER}}", esc(cfg.mqttUser))
            .replace("{{PASS_HINT}}", esc(passHint))
            .replace("{{BELL_ENTITY}}", esc(s.doorbellEntity))
            .replace("{{LOCK_ENTITY}}", esc(s.lockEntity))
            .replace("{{FRIGATE_URL}}", esc(s.frigateUrl))
            .replace("{{CAMERA}}", esc(s.camera))
    }

    /** Context whose resources use the phone's language (Accept-Language), else the TV's. */
    private fun localized(acceptLanguage: String): Context {
        val lang = acceptLanguage.split(',')
            .map { it.substringBefore(';').trim().substringBefore('-') }
            .firstOrNull { it in LANGUAGES } ?: return ctx
        val conf = Configuration(ctx.resources.configuration).apply { setLocale(Locale(lang)) }
        return ctx.createConfigurationContext(conf)
    }

    private fun noAccess(res: Context) = "<!DOCTYPE html><html><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
        "<body style=\"font:18px system-ui;background:#0e0e12;color:#eee;padding:32px\">" +
        "<h2>HA TV Menu</h2><p>${esc(res.getString(R.string.web_no_access))}</p></body></html>"

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")

    companion object {
        private const val TAG = "HAMenu"
        const val PORT = 8765
        private const val MAX_BODY = 16 * 1024
        /** page field → Settings key */
        private val BELL_FIELDS = listOf(
            "DOORBELL_ENTITY" to "doorbell_entity",
            "DOORBELL_LOCK_ENTITY" to "lock_entity",
            "FRIGATE_URL" to "frigate_url",
            "DOORBELL_CAMERA" to "camera",
        )
        private val rnd = SecureRandom()
        private const val ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz" // no 0/o, 1/l/i
        private fun newSecret() = (1..10).map { ALPHABET[rnd.nextInt(ALPHABET.length)] }.joinToString("")
        private val LANGUAGES = setOf("en", "de", "fr", "pl", "es")
        /** {{t:key}} placeholders in setup.html (explicit ids so resource shrinking keeps them) */
        private val PAGE_TEXTS = listOf(
            "setup" to R.string.web_setup, "lead" to R.string.web_lead, "address" to R.string.web_address,
            "token" to R.string.web_token, "token_hint" to R.string.web_token_hint,
            "mqtt_legend" to R.string.web_mqtt_legend, "user" to R.string.web_user,
            "password" to R.string.web_password, "mqtt_hint" to R.string.web_mqtt_hint,
            "bell_legend" to R.string.web_bell_legend, "bell_entity" to R.string.web_bell_entity,
            "bell_entity_note" to R.string.web_bell_entity_note, "lock" to R.string.web_lock,
            "lock_note" to R.string.web_lock_note, "camera" to R.string.web_camera,
            "frigate" to R.string.web_frigate,
            "sugg_loading" to R.string.web_sugg_loading, "save" to R.string.web_save,
        )
        /** texts used by the page's script (window.T) */
        private val JS_TEXTS = listOf(
            "saving" to R.string.js_saving, "saved" to R.string.js_saved, "error" to R.string.js_error,
            "tv_unreachable" to R.string.js_tv_unreachable, "sugg_after" to R.string.js_sugg_after,
            "sugg_loaded" to R.string.js_sugg_loaded, "service" to R.string.js_service,
            "active" to R.string.js_active, "not_active" to R.string.js_not_active,
        )
    }
}
