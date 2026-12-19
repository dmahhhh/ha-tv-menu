package l11.hamenu.tv

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings.Global
import android.provider.Settings.Secure
import android.util.Log
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exposes this TV as a Home Assistant device via MQTT discovery:
 * settings as text/number/switch entities, test buttons and a screen-state sensor.
 */
class MqttBridge(
    private val ctx: Context,
    private val cfg: Config,
    private val settings: Settings,
    private val buttons: Map<String, () -> Unit>,
    private val onStatus: (String?) -> Unit = {},
    private val onNotification: (NotificationRequest) -> Unit = {},
) {
    private class Button(val key: String, val nameRes: Int, val icon: String)

    private val buttonDefs = listOf(
        Button("test_ring", R.string.mqtt_btn_test_ring, "mdi:bell-ring"),
        Button("open_menu", R.string.mqtt_btn_open_menu, "mdi:menu"),
        Button("test_notification", R.string.mqtt_btn_test_notification, "mdi:message-badge"),
    )

    @SuppressLint("HardwareIds")
    private val nodeId = (if (BuildConfig.DEBUG) "hamenu_compat_test_" else "hamenu_") + (Secure.getString(ctx.contentResolver, Secure.ANDROID_ID) ?: "tv").take(8)
    private val deviceName = Global.getString(ctx.contentResolver, "device_name")?.takeIf { it.isNotBlank() }
        ?: Build.MODEL.replace('_', ' ')
    private val base = "hamenu/$nodeId"
    private val availability = "$base/status"
    private val main = Handler(Looper.getMainLooper())

    private var client: MqttAsyncClient? = null
    private var screenOn = true

    fun start() {
        if (cfg.mqttHost.isBlank()) { onStatus(tr(R.string.mqtt_not_configured)); return }
        onStatus(tr(R.string.st_connecting))
        val c = MqttAsyncClient("tcp://${cfg.mqttHost}:${cfg.mqttPort}", nodeId, MemoryPersistence())
        client = c
        c.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String) {
                Log.i(TAG, "MQTT connected (reconnect=$reconnect) as $nodeId")
                main.post { if (client === c) onStatus(null) }
                main.post { onConnected(c) }
            }
            override fun connectionLost(cause: Throwable?) {
                Log.w(TAG, "MQTT connection lost", cause)
                main.post { if (client === c) onStatus(tr(R.string.mqtt_reconnecting)) }
            }
            override fun messageArrived(topic: String, message: MqttMessage) {
                val payload = String(message.payload, Charsets.UTF_8)
                val retained = message.isRetained
                main.post { if (client === c) onMessage(topic, payload, retained) }
            }
            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        })
        val opts = MqttConnectOptions().apply {
            isAutomaticReconnect = true
            isCleanSession = true
            keepAliveInterval = 60
            maxInflight = 100
            connectionTimeout = 10
            if (cfg.mqttUser.isNotEmpty()) userName = cfg.mqttUser
            if (cfg.mqttPassword.isNotEmpty()) password = cfg.mqttPassword.toCharArray()
            setWill(availability, "offline".toByteArray(), 1, true)
        }
        runCatching {
            c.connect(opts, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {}
                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    Log.w(TAG, "MQTT connect failed", exception)
                    val code = (exception as? org.eclipse.paho.client.mqttv3.MqttException)?.reasonCode
                    val msg = when (code) {
                        4, 5 -> tr(R.string.mqtt_login_rejected)
                        else -> tr(R.string.mqtt_unreachable)
                    }
                    main.post { if (client === c) onStatus(msg) }
                    // automatic reconnect only kicks in after a first successful connect
                    main.postDelayed({ if (client === c && !c.isConnected) runCatching { c.reconnect() } }, 30_000)
                }
            })
        }.onFailure { Log.w(TAG, "MQTT start failed", it); onStatus(tr(R.string.mqtt_invalid_address)) }
    }

    fun stop() {
        val c = client ?: return
        client = null
        shutdown(c, sayOffline = true)
    }

    private fun shutdown(c: MqttAsyncClient, sayOffline: Boolean) {
        runCatching {
            if (sayOffline && c.isConnected) publish(c, availability, "offline")
            c.disconnectForcibly(500, 1000)
        }
        runCatching { c.close(true) }
    }

    fun publishScreen(on: Boolean) {
        screenOn = on
        client?.takeIf { it.isConnected }?.let { publish(it, "$base/screen/state", if (on) "ON" else "OFF") }
    }

    /** Re-publishes the state of one setting (after it changed). */
    fun publishSetting(key: String) {
        client?.takeIf { it.isConnected }?.let { publish(it, "$base/$key/state", settings.raw(key)) }
    }

    /** State of the HA update entity (installed vs. latest GitHub release, install progress). */
    fun publishUpdate() {
        val c = client?.takeIf { it.isConnected } ?: return
        val rel = Updater.latest
        val o = JSONObject()
            .put("installed_version", Updater.current)
            .put("latest_version", rel?.version ?: Updater.current)
            .put("title", "HA TV Menu")
            .put("in_progress", Updater.busy)
        rel?.let { o.put("release_url", it.pageUrl).put("release_summary", it.notes) }
        publish(c, "$base/update/state", o.toString())
    }

    // ---------------------------------------------------------------- internals

    private fun onConnected(c: MqttAsyncClient) {
        if (client !== c) { shutdown(c, sayOffline = false); return } // stale client from an earlier setup()
        runCatching {
            c.subscribe(arrayOf("$base/+/set", "$base/+/press", "$base/notify", "hamenu/notify"), intArrayOf(1, 1, 1, 1))
            publishDiscovery(c)
            Settings.FIELDS.forEach { publish(c, "$base/${it.key}/state", settings.raw(it.key)) }
            publish(c, "$base/screen/state", if (screenOn) "ON" else "OFF")
            publish(c, "$base/notification_topic/state", "$base/notify")
            publish(c, availability, "online")
            publishUpdate()
        }.onFailure { Log.w(TAG, "MQTT setup failed", it) }
    }

    private fun onMessage(topic: String, payload: String, retained: Boolean) {
        if (topic == "$base/notify" || topic == "hamenu/notify") {
            if (!retained) NotificationRequest.parse(payload)?.let(onNotification)
            return
        }
        if (!topic.startsWith("$base/")) return
        val parts = topic.removePrefix("$base/").split('/')
        if (parts.size != 2) return
        val (key, verb) = parts
        Log.i(TAG, "MQTT $key/$verb = $payload")
        when (verb) {
            "set" -> {
                if (!settings.set(key, payload)) Log.w(TAG, "rejected $key=$payload")
                publishSetting(key) // echo the effective value (also corrects rejected input)
            }
            "press" -> buttons[key]?.invoke()
        }
    }

    private fun device() = JSONObject()
        .put("identifiers", JSONArray().put(nodeId))
        .put("name", tr(R.string.mqtt_device, deviceName) + if (BuildConfig.DEBUG) " (compat test)" else "")
        .put("manufacturer", "HA TV Menu")
        .put("model", Build.MODEL.replace('_', ' '))
        .put("sw_version", BuildConfig.VERSION_NAME)

    private fun common(key: String, name: String, icon: String) = JSONObject()
        .put("name", name)
        .put("unique_id", "${nodeId}_$key")
        .put("object_id", "${nodeId}_$key")
        .put("icon", icon)
        .put("availability_topic", availability)
        .put("device", device())

    private fun publishDiscovery(c: MqttAsyncClient) {
        for (f in Settings.FIELDS) {
            val o = common(f.key, tr(f.nameRes), f.icon)
                .put("state_topic", "$base/${f.key}/state")
                .put("command_topic", "$base/${f.key}/set")
            val component = when (f.type) {
                Settings.Type.TEXT -> { o.put("entity_category", "config").put("max", 255); "text" }
                Settings.Type.COLOR -> {
                    o.put("entity_category", "config").put("min", 6).put("max", 7)
                        .put("pattern", "^#?[0-9A-Fa-f]{6}$")
                    "text"
                }
                Settings.Type.NUMBER -> {
                    o.put("entity_category", "config").put("min", f.min).put("max", f.max)
                        .put("step", f.step).put("mode", if (f.slider) "slider" else "box")
                    f.unit?.let { o.put("unit_of_measurement", it) }
                    "number"
                }
                Settings.Type.SWITCH -> {
                    if (f.key !in setOf("doorbell_enabled", "notifications_enabled")) o.put("entity_category", "config")
                    "switch"
                }
            }
            publish(c, "homeassistant/$component/$nodeId/${f.key}/config", o.toString())
        }
        for (b in buttonDefs) {
            val o = common(b.key, tr(b.nameRes), b.icon).put("command_topic", "$base/${b.key}/press")
            publish(c, "homeassistant/button/$nodeId/${b.key}/config", o.toString())
        }
        val update = common("update", tr(R.string.mqtt_update), "mdi:update")
            .put("state_topic", "$base/update/state")
            .put("command_topic", "$base/update/press")
            .put("payload_install", "install")
            .put("entity_category", "config")
        publish(c, "homeassistant/update/$nodeId/update/config", update.toString())

        val topicSensor = common("notification_topic", tr(R.string.mqtt_notification_topic), "mdi:message-text-outline")
            .put("state_topic", "$base/notification_topic/state")
            .put("entity_category", "diagnostic")
        publish(c, "homeassistant/sensor/$nodeId/notification_topic/config", topicSensor.toString())

        val screen = common("screen", tr(R.string.mqtt_screen), "mdi:television")
            .put("state_topic", "$base/screen/state")
            .put("device_class", "power")
        publish(c, "homeassistant/binary_sensor/$nodeId/screen/config", screen.toString())
    }

    private fun publish(c: MqttAsyncClient, topic: String, payload: String) {
        runCatching { c.publish(topic, payload.toByteArray(), 1, true) }
            .onFailure { Log.w(TAG, "publish $topic failed", it) }
    }

    companion object { private const val TAG = "HAMenu" }
}
