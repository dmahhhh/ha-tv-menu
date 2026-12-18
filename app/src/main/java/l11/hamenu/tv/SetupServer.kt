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
            method == "GET" && sub == "/editor" -> Triple(200, "text/html; charset=utf-8", editorPage(res))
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

    /** All entities with their HA labels, for choosing what appears in the menu. */
    private fun editorEntities(res: Context): Triple<Int, String, String> {
        val cfg = Config.load(ctx)
        if (cfg.haUrl.isBlank() || cfg.haToken.isBlank()) return err(409, res.getString(R.string.web_ha_not_setup))
        return runCatching {
            val req = okhttp3.Request.Builder().url(cfg.haUrl.trimEnd('/') + "/api/template")
                .header("Authorization", "Bearer ${cfg.haToken}")
                .post(JSONObject().put("template", HaLabels.NAMES_TEMPLATE).toString().toRequestBody("application/json".toMediaType())).build()
            val names = okhttp3.OkHttpClient().newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                org.json.JSONArray(r.body!!.string())
            }
            HaLabels(cfg.haUrl, cfg.haToken).use { ha ->
                val labels = ha.labels()
                val registry = ha.registry()
                val menu = settings().haLabel.let { HaLabels.find(labels, it)?.id ?: it }
                val favorite = settings().favoriteLabel.let { HaLabels.find(labels, it)?.id ?: it }
                val custom = customizations.snapshot()
                val rows = org.json.JSONArray()
                for (i in 0 until names.length()) {
                    val (id, name, area) = names.getJSONArray(i).let { Triple(it.getString(0), it.getString(1), it.getString(2)) }
                    val entry = registry[id]
                    val own = HaLabels.strings(entry?.optJSONArray("lb"))
                    if (entry?.optBoolean("hb") == true && menu !in own && favorite !in own) continue // hidden in HA
                    rows.put(JSONObject().put("id", id).put("name", name).put("area", area)
                        .put("labels", org.json.JSONArray(own.toList())).put("registered", entry != null)
                        .put("minor", entry?.has("ec") == true)
                        .apply { if (custom.has(id)) put("custom", EntityCustomization.forId(custom, id).json()) })
                }
                val list = org.json.JSONArray().apply { labels.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } }
                Triple(200, "application/json", JSONObject().put("ok", true).put("isAdmin", ha.isAdmin()).put("labels", list)
                    .put("menuLabel", menu).put("favoriteLabel", favorite).put("entities", rows)
                    .put("favoriteLimit", customizations.favoriteLimit()).toString())
            }
        }.getOrElse { Log.w(TAG, "editor: loading failed", it); err(502, res.getString(R.string.web_ha_unreachable)) }
    }

    private class EditorChanges(json: JSONObject) {
        val changes: JSONObject = json.getJSONObject("changes")
        val limit = json.getInt("favoriteLimit")
        val menuLabel = label(json, "menuLabel")
        val favoriteLabel = label(json, "favoriteLabel")
        val menu = ticks(json.getJSONObject("menu"))
        val favorites = ticks(json.getJSONObject("favorites"))

        init { EntityCustomization.merged(JSONObject(), changes); require(limit in 1..20) }

        private fun label(json: JSONObject, key: String) = json.getString(key).trim()
            .also { l -> require(l.length in 1..255 && l.none { it.isISOControl() }) }
        private fun ticks(o: JSONObject): Map<String, Boolean> = o.keys().asSequence().toList()
            .onEach { require(Settings.isEntityId(it) && it.isNotEmpty()) }.associateWith { o.getBoolean(it) }
    }

    /** Labels in HA first: if that fails nothing changes on the TV, and saving again simply continues. */
    private fun editorSave(res: Context, body: String): Triple<Int, String, String> {
        val c = runCatching { EditorChanges(JSONObject(body)) }.getOrElse { return err(400, res.getString(R.string.web_bad_request)) }
        val cfg = Config.load(ctx)
        val (menu, favorite) = runCatching {
            HaLabels(cfg.haUrl, cfg.haToken).use { ha ->
                val labels = ha.labels()
                fun resolve(wanted: String, current: String, ticks: Map<String, Boolean>): String =
                    HaLabels.find(labels, wanted)?.id
                        ?: if (wanted != current || ticks.containsValue(true)) ha.create(wanted).id else wanted
                fun known(l: String) = HaLabels.find(labels, l)?.id ?: l
                if (known(c.menuLabel).equals(known(c.favoriteLabel), ignoreCase = true)) return err(400, res.getString(R.string.ed_same))
                val m = resolve(c.menuLabel, settings().haLabel, c.menu)
                val f = resolve(c.favoriteLabel, settings().favoriteLabel, c.favorites)
                for (id in c.menu.keys + c.favorites.keys) {
                    val wanted = mutableMapOf<String, Boolean>()
                    c.menu[id]?.let { wanted[m] = it }
                    c.favorites[id]?.let { wanted[f] = it }
                    ha.update(id, wanted)
                }
                m to f
            }
        }.getOrElse {
            Log.w(TAG, "editor: labelling failed", it)
            return when {
                it is HaCommandException && it.code == "unauthorized" -> err(403, res.getString(R.string.ed_no_admin))
                it is HaCommandException -> err(502, res.getString(R.string.web_label_failed, it.message))
                else -> err(502, res.getString(R.string.web_ha_unreachable))
            }
        }
        val saved = runCatching {
            // Settings listeners expect the main thread; wait so a following reload sees the new labels.
            val task = java.util.concurrent.FutureTask {
                if (menu != settings().haLabel) settings().set("ha_label", menu)
                if (favorite != settings().favoriteLabel) settings().set("favorite_label", favorite)
            }
            main.post(task)
            task.get(3, java.util.concurrent.TimeUnit.SECONDS)
            customizations.save(c.changes, c.limit)
        }.getOrDefault(false)
        if (!saved) return err(500, res.getString(R.string.web_bad_request))
        return Triple(200, "application/json", """{"ok":true}""")
    }

    private fun editorPage(res: Context): String {
        val js = JSONObject().apply { for ((key, id) in EDITOR_TEXTS) put(key, res.getString(id)) }
        return ctx.assets.open("editor.html").bufferedReader().use { it.readText() }
            .replace("{{LANG}}", res.resources.configuration.locales[0].language)
            .replace("{{T_JSON}}", js.toString().replace("</", "<\\/"))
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
            "sugg_loading" to R.string.web_sugg_loading, "save" to R.string.web_save, "edit_entities" to R.string.web_edit_entities,
        )
        /** texts of editor.html */
        private val EDITOR_TEXTS = listOf(
            "back" to R.string.ed_back, "title" to R.string.ed_title, "lead" to R.string.ed_lead,
            "no_admin" to R.string.ed_no_admin, "menu_label" to R.string.ed_menu_label, "fav_label" to R.string.ed_fav_label,
            "label_hint" to R.string.ed_label_hint, "new_label" to R.string.ed_new_label, "new_name" to R.string.ed_new_name,
            "not_yet" to R.string.ed_not_yet, "name_missing" to R.string.ed_name_missing, "exists" to R.string.ed_exists,
            "same" to R.string.ed_same, "limit" to R.string.ed_limit, "search" to R.string.ed_search, "view" to R.string.ed_view,
            "in_menu" to R.string.ed_in_menu, "all" to R.string.ed_all, "favorites" to R.string.cat_favorites,
            "cat_lights" to R.string.cat_lights, "cat_climate" to R.string.cat_climate, "cat_switches" to R.string.cat_switches,
            "cat_covers" to R.string.cat_covers, "cat_scenes" to R.string.cat_scenes, "cat_cameras" to R.string.cat_cameras,
            "cat_other" to R.string.cat_other, "favorite" to R.string.ed_favorite, "customize" to R.string.ed_customize,
            "no_registry" to R.string.ed_no_registry, "alias" to R.string.ed_alias, "icon" to R.string.ed_icon,
            "icons" to R.string.ed_icons, "rank" to R.string.ed_rank, "auto" to R.string.ed_auto,
            "camera" to R.string.ed_camera, "camera_hint" to R.string.ed_camera_hint, "more" to R.string.ed_more,
            "empty" to R.string.ed_empty, "none_selected" to R.string.ed_none_selected, "loading" to R.string.ed_loading,
            "unsaved" to R.string.ed_unsaved, "saved" to R.string.ed_saved, "save" to R.string.web_save,
            "saving" to R.string.js_saving, "error" to R.string.js_error, "tv_unreachable" to R.string.js_tv_unreachable,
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
