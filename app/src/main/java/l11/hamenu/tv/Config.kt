package l11.hamenu.tv

import android.content.Context
import android.util.Log
import java.io.File
import java.util.Properties

/**
 * Bootstrap configuration (connection credentials + initial defaults). Values come from
 * /sdcard/Android/data/l11.hamenu.tv/files/config.env (same format as the project's .env,
 * pushed with push-config.sh); anything missing falls back to the values baked in at build time.
 */
data class Config(
    val haUrl: String,
    val haToken: String,
    val haLabel: String,
    val doorbellEntity: String,
    val lockEntity: String,
    val frigateUrl: String,
    val camera: String,
    val timeoutSec: Int,
    val holdMs: Int,
    val mqttHost: String,
    val mqttPort: Int,
    val mqttUser: String,
    val mqttPassword: String,
) {
    companion object {
        private const val TAG = "HAMenu"
        const val FILE_NAME = "config.env"

        /** config.env location; adb (push-config.sh) and the setup page both write here. */
        fun file(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, FILE_NAME)

        private fun readProps(ctx: Context): Properties = Properties().apply {
            val f = file(ctx)
            if (f.canRead()) runCatching { f.reader().use { load(it) } }
        }

        /** Merges [updates] into config.env; blank values leave the stored value untouched. */
        fun save(ctx: Context, updates: Map<String, String>) {
            val p = readProps(ctx)
            updates.forEach { (k, v) -> if (v.isNotBlank()) p.setProperty(k, v.trim()) }
            val f = file(ctx)
            f.parentFile?.mkdirs()
            f.writer().use { p.store(it, "HA TV Menu – written by the setup page") }
        }

        /** True if a secret is stored (without revealing it). */
        fun has(ctx: Context, key: String) = !readProps(ctx).getProperty(key).isNullOrBlank() ||
            (key == "HA_TOKEN" && BuildConfig.HA_TOKEN.isNotBlank()) ||
            (key == "MQTT_PASSWORD" && BuildConfig.MQTT_PASSWORD.isNotBlank())

        fun load(ctx: Context): Config {
            val p = Properties()
            val file = file(ctx)
            if (file.canRead()) {
                runCatching { file.reader().use { p.load(it) } }
                    .onSuccess { Log.i(TAG, "config loaded from $file") }
                    .onFailure { Log.w(TAG, "config file unreadable: $file", it) }
            } else {
                Log.i(TAG, "no config file at $file, using build defaults")
            }
            fun str(key: String, def: String) = p.getProperty(key)?.trim()?.trim('"') ?: def
            fun int(key: String, def: Int) = p.getProperty(key)?.trim()?.toIntOrNull() ?: def
            return Config(
                haUrl = str("HA_URL", BuildConfig.HA_URL),
                haToken = str("HA_TOKEN", BuildConfig.HA_TOKEN),
                haLabel = str("HA_LABEL", BuildConfig.HA_LABEL),
                doorbellEntity = str("DOORBELL_ENTITY", BuildConfig.DOORBELL_ENTITY),
                lockEntity = str("DOORBELL_LOCK_ENTITY", BuildConfig.DOORBELL_LOCK_ENTITY),
                frigateUrl = str("FRIGATE_URL", BuildConfig.FRIGATE_URL),
                camera = str("DOORBELL_CAMERA", BuildConfig.DOORBELL_CAMERA),
                timeoutSec = int("DOORBELL_TIMEOUT_SEC", BuildConfig.DOORBELL_TIMEOUT_SEC).coerceAtLeast(5),
                holdMs = int("DOORBELL_HOLD_MS", BuildConfig.DOORBELL_HOLD_MS).coerceAtLeast(0),
                mqttHost = str("MQTT_HOST", BuildConfig.MQTT_HOST),
                mqttPort = int("MQTT_PORT", BuildConfig.MQTT_PORT),
                mqttUser = str("MQTT_USER", BuildConfig.MQTT_USER),
                mqttPassword = p.getProperty("MQTT_PASSWORD")?.trim()
                    ?: p.getProperty("MQTT_PASS")?.trim() ?: BuildConfig.MQTT_PASSWORD,
            )
        }
    }
}
