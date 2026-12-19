package l11.hamenu.tv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Self-update from GitHub Releases: looks up the latest release, downloads its APK and hands it
 * to the system installer (the user confirms once on the TV – Android requires that).
 */
object Updater {
    private const val TAG = "HAMenu"
    const val REPO = "kamilkosek/ha-tv-menu"
    private const val ACTION_STATUS = "l11.hamenu.tv.UPDATE_STATUS"

    data class Release(val version: String, val apkUrl: String, val pageUrl: String, val notes: String)

    @Volatile var latest: Release? = null
        private set
    /** Progress / error text of the last install attempt, null when idle. */
    @Volatile var status: String? = null
        private set
    /** True while downloading / waiting for the installer. */
    @Volatile var busy = false
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyListeners() = main.post { listeners.forEach { it() } }
    private fun setStatus(s: String?, running: Boolean = false) { status = s; busy = running; notifyListeners() }
    private fun fail(reason: String) = setStatus(tr(R.string.upd_failed, reason))

    val current: String get() = BuildConfig.VERSION_NAME
    val updateAvailable: Boolean get() = latest?.let { isNewer(it.version, current) } == true

    /** "0.10.1" > "0.9" – numeric, missing parts count as 0. */
    fun isNewer(candidate: String, installed: String): Boolean {
        val a = candidate.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val b = installed.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** Asynchronous; listeners fire when done. */
    fun checkAsync() = Thread { check() }.start()

    /** Blocking. */
    fun check(): Release? = runCatching {
        if (BuildConfig.DEBUG) return null
        val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val json = JSONObject(resp.body!!.string())
            val assets = json.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk") } ?: error("no apk asset")
            Release(
                version = json.getString("tag_name").removePrefix("v"),
                apkUrl = apk.getString("browser_download_url"),
                pageUrl = json.optString("html_url"),
                notes = json.optString("body").take(240),
            )
        }
    }.onSuccess {
        latest = it
        Log.i(TAG, "latest release ${it.version} (installed $current)")
        notifyListeners()
    }.onFailure { Log.w(TAG, "update check failed: $it") }.getOrNull()

    /** Downloads the latest APK and opens the system install dialog. */
    fun install(ctx: Context) {
        if (BuildConfig.DEBUG) return
        if (busy) return
        val app = ctx.applicationContext
        Thread {
            try {
                val rel = check() ?: latest ?: error(tr(R.string.upd_no_info)) // always re-check, cache may be old
                if (!isNewer(rel.version, current)) { setStatus(null); return@Thread }
                if (!app.packageManager.canRequestPackageInstalls()) askInstallPermission(app)
                setStatus(tr(R.string.upd_downloading, rel.version), running = true)
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .apply { setAppPackageName(app.packageName) }
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    http.newCall(Request.Builder().url(rel.apkUrl).build()).execute().use { resp ->
                        if (!resp.isSuccessful) error("Download: HTTP ${resp.code}")
                        val body = resp.body!!
                        session.openWrite("update.apk", 0, body.contentLength()).use { out ->
                            body.byteStream().copyTo(out)
                            session.fsync(out)
                        }
                    }
                    setStatus(tr(R.string.upd_confirm), running = true)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val pi = PendingIntent.getBroadcast(app, id,
                        Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS), flags)
                    session.commit(pi.intentSender)
                }
            } catch (e: Exception) {
                Log.w(TAG, "update failed", e)
                fail(e.message ?: e.javaClass.simpleName)
            }
        }.start()
    }

    private fun askInstallPermission(ctx: Context) {
        // Android 8+: "install unknown apps" for this app. The installer dialog asks too, if this is missing.
        runCatching {
            ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    internal fun onInstallStatus(ctx: Context, intent: Intent) {
        when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { fail(tr(R.string.upd_installer_failed)) }
            }
            PackageInstaller.STATUS_SUCCESS -> setStatus(null) // the process is replaced anyway
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.w(TAG, "install status $st: $msg")
                if (st == PackageInstaller.STATUS_FAILURE_ABORTED) setStatus(null) else fail(msg ?: "Status $st")
            }
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = Updater.onInstallStatus(ctx, intent)
}
