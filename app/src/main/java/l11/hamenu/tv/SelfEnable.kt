package l11.hamenu.tv

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings as AndroidSettings
import android.util.Log

/**
 * Fire OS has no UI for third-party accessibility services. There the user grants
 * WRITE_SECURE_SETTINGS once from a PC (`adb shell pm grant …`) and the app switches its
 * service on by itself – also again after reboots or updates. Other enabled services are kept.
 */
object SelfEnable {
    private const val TAG = "HAMenu"

    fun component(ctx: Context) = ComponentName(ctx, KeyInterceptService::class.java)

    fun grantCommand(ctx: Context) =
        "adb shell pm grant ${ctx.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"

    fun canWriteSecure(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun enabledList(ctx: Context): List<String> =
        AndroidSettings.Secure.getString(ctx.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').filter { it.isNotBlank() }

    fun isEnabled(ctx: Context): Boolean {
        val me = component(ctx)
        return enabledList(ctx).any { ComponentName.unflattenFromString(it) == me }
    }

    /** Enables the service if the permission was granted via ADB. Returns true if it changed something. */
    fun heal(ctx: Context): Boolean {
        if (RuntimeMode.compatibility(ctx) || !canWriteSecure(ctx) || isEnabled(ctx)) return false
        return runCatching {
            val cr = ctx.contentResolver
            AndroidSettings.Secure.putString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                (enabledList(ctx) + component(ctx).flattenToString()).joinToString(":"))
            AndroidSettings.Secure.putInt(cr, AndroidSettings.Secure.ACCESSIBILITY_ENABLED, 1)
            Log.i(TAG, "accessibility service enabled by app")
            true
        }.getOrElse { Log.w(TAG, "enable failed: $it"); false }
    }
}

/** Re-enables the service after reboot or app update (only if the permission was granted). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (RuntimeMode.compatibility(ctx)) CompatibilityService.ensureStarted(ctx) else SelfEnable.heal(ctx)
    }
}
