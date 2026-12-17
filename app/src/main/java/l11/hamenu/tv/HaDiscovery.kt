package l11.hamenu.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log

/** Finds Home Assistant on the LAN via mDNS (_home-assistant._tcp). */
class HaDiscovery(ctx: Context, private val onFound: (url: String) -> Unit) {

    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val main = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    @Volatile var found: String? = null
        private set
    private var resolving = false

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS discovery failed: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (found != null || resolving) return
                resolving = true
                @Suppress("DEPRECATION")
                nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { resolving = false }
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val attrs = info.attributes
                        fun attr(k: String) = attrs[k]?.toString(Charsets.UTF_8)?.takeIf { it.startsWith("http") }
                        val host = info.host?.hostAddress
                        val url = attr("internal_url") ?: attr("base_url")
                            ?: host?.let { "http://$it:${info.port}" }
                        if (url != null) {
                            found = url.trimEnd('/')
                            Log.i(TAG, "found Home Assistant at $found")
                            main.post { onFound(found!!) }
                        }
                        resolving = false
                    }
                })
            }
        }
        listener = l
        runCatching { nsd.discoverServices("_home-assistant._tcp", NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { Log.w(TAG, "mDNS discovery not possible", it); listener = null }
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
    }

    companion object { private const val TAG = "HAMenu" }
}
