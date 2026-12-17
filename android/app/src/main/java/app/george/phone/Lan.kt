package app.george.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.george.phone.core.Finder
import app.george.phone.core.HostPolicy
import app.george.phone.core.PhoneClient
import app.george.phone.core.Spot
import java.net.Inet4Address
import javax.net.SocketFactory

/**
 * Finds George on the local network, where the Mac advertises itself. Android 17 asks apps
 * that target it for ACCESS_LOCAL_NETWORK, for this and for local connections alike; until
 * then INTERNET covers both.
 */
class LanFinder(context: Context) : Finder {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = context.mainExecutor

    // All on the main thread.
    private var listening: Listening? = null

    private inner class Listening(val found: (Spot) -> Unit) : NsdManager.DiscoveryListener {
        /** Android looks up the address of one service at a time. */
        private val waiting = ArrayDeque<NsdServiceInfo>()
        private var busy = false
        private var started = false
        private var seen = 0

        private val current get() = listening === this

        override fun onDiscoveryStarted(type: String) = main.execute {
            started = true
            // It was called off before it began.
            if (!current) end()
        }

        override fun onServiceFound(service: NsdServiceInfo) = main.execute {
            if (!current || seen++ >= MOST) return@execute
            waiting.add(service)
            resolve()
        }

        private fun resolve() {
            if (busy || !current) return
            val service = waiting.removeFirstOrNull() ?: return
            busy = true
            @Suppress("DEPRECATION")
            nsd.resolveService(service, object : NsdManager.ResolveListener {
                override fun onServiceResolved(info: NsdServiceInfo) = main.execute {
                    val address = info.host as? Inet4Address
                    if (current && address != null) address.hostAddress?.let { found(Spot(it, info.port)) }
                    free()
                }

                override fun onResolveFailed(info: NsdServiceInfo, code: Int) = main.execute(::free)
            })
        }

        private fun free() {
            busy = false
            resolve()
        }

        fun end() {
            if (!started) return
            started = false
            runCatching { nsd.stopServiceDiscovery(this) }
        }

        override fun onServiceLost(service: NsdServiceInfo) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) {}
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
    }

    override fun start(found: (Spot) -> Unit) = main.execute {
        listening?.end()
        val fresh = Listening(found)
        listening = fresh
        runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, fresh) }
    }

    override fun stop() = main.execute {
        listening.also { listening = null }?.end()
    }

    private companion object {
        const val SERVICE = "_george._tcp"
        const val MOST = 12
    }
}

/**
 * Which network an address is behind. The phone's own way isn't always right for the local
 * network: many VPNs take everything, the Wi-Fi's own addresses included, and a Wi-Fi without
 * internet, or slower than mobile data, isn't used at all. So unless plain Wi-Fi is what the
 * phone is on, the Wi-Fi itself is tried first and the usual way after it. A VPN may forbid
 * going around it, in which case only the usual way is left.
 */
class Routes(context: Context) {
    private val networks = context.getSystemService(ConnectivityManager::class.java)

    @Volatile
    private var local: Network? = null

    private fun isLocal(network: Network?) =
        networks.getNetworkCapabilities(network)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true

    /** The Wi-Fi or Ethernet itself. Looked for when asked: before pairing nothing is watched. */
    @Suppress("DEPRECATION")
    private fun wifi(): Network? = local ?: networks.allNetworks.firstOrNull {
        isLocal(it) && networks.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
    }

    /** Whether a VPN is what the phone is going through now. */
    fun vpnIsOn() = networks.getNetworkCapabilities(networks.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    /** Whether the phone is on a Wi-Fi or a cable at all. */
    fun lanIsOn() = wifi() != null

    fun waysTo(host: String): List<SocketFactory?> {
        if (HostPolicy.isTailnet(host) || (isLocal(networks.activeNetwork) && !vpnIsOn())) return listOf(null)
        val wifi = wifi() ?: return listOf(null)
        return listOf(wifi.socketFactory, null)
    }

    private class Watch(val available: (Network) -> Unit, val lost: (Network) -> Unit) : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = available(network)
        override fun onLost(network: Network) = lost(network)
    }

    private val watches = ArrayList<ConnectivityManager.NetworkCallback>()

    /** Tells the client as networks come and go. */
    fun watch(client: PhoneClient) {
        if (watches.isNotEmpty()) return
        Watch({ client.networkAvailable() }, {}).let {
            networks.registerDefaultNetworkCallback(it)
            watches.add(it)
        }
        // Also one that has no internet.
        val lan = NetworkRequest.Builder().clearCapabilities()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        val vpn = NetworkRequest.Builder().clearCapabilities().addTransportType(NetworkCapabilities.TRANSPORT_VPN).build()
        val onLan = Watch({
            local = it
            client.networkAvailable()
        }, {
            if (local == it) local = null
            client.networkLost(tailnet = false)
        })
        val onVpn = Watch({ client.networkAvailable() }, { client.networkLost(tailnet = true) })
        networks.registerNetworkCallback(lan, onLan)
        networks.registerNetworkCallback(vpn, onVpn)
        watches.add(onLan)
        watches.add(onVpn)
    }

    fun unwatch() {
        watches.forEach(networks::unregisterNetworkCallback)
        watches.clear()
        local = null
    }
}
