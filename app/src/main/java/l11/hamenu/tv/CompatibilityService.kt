package l11.hamenu.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log

/** User-selected connection mode. No accessibility permission is needed in compatibility mode. */
object RuntimeMode {
    private const val PREFS = "runtime_mode"
    fun compatibility(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("compatibility", false)
    fun set(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("compatibility", enabled).apply()
        sync(ctx)
    }
    fun sync(ctx: Context) {
        if (compatibility(ctx)) {
            KeyInterceptService.instance?.deactivate()
            CompatibilityService.ensureStarted(ctx)
        } else {
            CompatibilityService.stopRuntime(ctx)
            KeyInterceptService.instance?.activate()
            SelfEnable.heal(ctx)
        }
    }
}

/** Persistent foreground service for Fire TVs where accessibility cannot bind. */
class CompatibilityService : Service() {
    private var runtime: TvRuntime? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val channel = "hamenu_runtime"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(channel, "HA TV Menu connection", NotificationManager.IMPORTANCE_LOW))
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
        val pending = PendingIntent.getActivity(this, 0, Intent(this, SetupActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(17, builder.setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("HA TV Menu · Compatibility")
            .setContentText("Home Assistant / MQTT")
            .setOngoing(true).setContentIntent(pending).build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!RuntimeMode.compatibility(this)) { stopSelf(); return START_NOT_STICKY }
        if (runtime == null || TvRuntime.instance !== runtime) {
            KeyInterceptService.instance?.deactivate()
            runtime = TvRuntime(this, true).also { it.start() }
        }
        return START_STICKY
    }

    private fun releaseRuntime() {
        runtime?.stop()
        runtime = null
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        releaseRuntime()
        if (instance === this) instance = null
        stopForeground(true)
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: CompatibilityService? = null
        fun ensureStarted(ctx: Context) {
            if (instance != null && TvRuntime.instance?.compatibility == true) return
            val intent = Intent(ctx, CompatibilityService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
            }.onFailure { Log.w("HAMenu", "Compatibility start failed; open setup again", it) }
        }
        fun stopRuntime(ctx: Context) {
            instance?.releaseRuntime()
            ctx.stopService(Intent(ctx, CompatibilityService::class.java))
        }
    }
}
