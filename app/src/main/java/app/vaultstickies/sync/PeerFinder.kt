package app.vaultstickies.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

/**
 * Finds the paired computer again on the local network when its address
 * changed: the desktop app announces `_vaultstickies._tcp` with mDNS, under
 * its id as the instance name.
 */
object PeerFinder {
    private const val TYPE = "_vaultstickies._tcp."

    /** `host:port` of the computer with [id], or null when it isn't found within [timeoutMs]. */
    suspend fun find(c: Context, id: String, timeoutMs: Long = 5_000): String? {
        if (id.isEmpty()) return null
        val nsd = c.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val found = withTimeoutOrNull(timeoutMs) { discover(nsd, id) } ?: return null
        return withTimeoutOrNull(timeoutMs) { resolve(nsd, found) }
    }

    private suspend fun discover(nsd: NsdManager, id: String): NsdServiceInfo = suspendCancellableCoroutine { cont ->
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceName == id && cont.isActive) {
                    runCatching { nsd.stopServiceDiscovery(this) }
                    cont.resume(info)
                }
            }
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
        cont.invokeOnCancellation { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION") // resolveService: its replacement needs API 34
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): String? = suspendCancellableCoroutine { cont ->
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                if (cont.isActive) cont.resume(null)
            }
            override fun onServiceResolved(r: NsdServiceInfo) {
                val host = if (Build.VERSION.SDK_INT >= 34) r.hostAddresses.firstOrNull { it is Inet4Address } ?: r.host else r.host
                if (cont.isActive) cont.resume(host?.hostAddress?.let { "$it:${r.port}" })
            }
        })
    }
}
