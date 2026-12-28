// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.Inet4Address
import java.net.Socket

data class Device(val id: String, val name: String, val model: String, val host: String, val port: Int)

/** Looks for TVs on the Wi-Fi network while the cast list is open. */
class Finder(private val context: Context) {
    var devices by mutableStateOf<List<Device>>(emptyList()); private set
    var searching by mutableStateOf(false); private set
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    // Some phones filter the answers of the TVs unless this is held.
    private val lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock("zplayer")?.apply { setReferenceCounted(false) }

    fun start() {
        if (listener != null) return
        searching = true
        runCatching { lock?.acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { handler.post { if (listener === this) { listener = null; searching = false } } }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            override fun onServiceFound(s: NsdServiceInfo) { handler.post { if (listener === this) { queue.addLast(s); resolve() } } }
            override fun onServiceLost(s: NsdServiceInfo) { handler.post { devices = devices.filter { it.id != s.serviceName } } }
        }
        listener = l
        runCatching { nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { listener = null; searching = false }
        handler.postDelayed({ if (listener === l) searching = false }, 12_000)
    }

    fun stop() {
        listener?.let { l -> runCatching { nsd.stopServiceDiscovery(l) } }
        listener = null
        queue.clear()
        searching = false
        runCatching { lock?.release() }
    }

    fun again() { stop(); devices = emptyList(); handler.postDelayed({ start() }, 300) }

    /** Android resolves one service at a time and fails the others. */
    @Suppress("DEPRECATION")
    private fun resolve(tries: Int = 0, next: NsdServiceInfo? = null) {
        if (next == null && resolving) return
        val s = next ?: queue.removeFirstOrNull() ?: return
        resolving = true
        runCatching {
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) { handler.postDelayed({ if (tries < 4 && listener != null) resolve(tries + 1, s) else { resolving = false; resolve() } }, 400) }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    handler.post {
                        resolving = false
                        val address = i.host
                        fun txt(k: String) = i.attributes[k]?.let { String(it) }.orEmpty()
                        if (address is Inet4Address) {
                            val d = Device(s.serviceName, txt("fn").ifEmpty { s.serviceName.substringBefore('-') }, txt("md"), address.hostAddress.orEmpty(), i.port)
                            devices = (devices.filter { it.id != d.id && (it.host != d.host || it.port != d.port) } + d).sortedBy { it.name.lowercase() }
                        }
                        resolve()
                    }
                }
            })
        }.onFailure { resolving = false }
    }

    companion object {
        /** Mobile data is Android's default route when the Wi-Fi has no internet, but the TV is always on the Wi-Fi. */
        fun route(c: Context): (Socket) -> Unit = { s ->
            val cm = c.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { n -> cm.getNetworkCapabilities(n)?.let { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) } == true }?.bindSocket(s)
        }
    }
}
