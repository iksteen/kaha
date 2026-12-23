package org.thegraveyard.kaha.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The Wi-Fi networks in use: null where Android will not say the name. */
class Names<N> {
    private val held = HashMap<N, String?>()

    /**
     * A name once told is kept until the network goes. Android stops telling
     * as soon as the app leaves the screen, and repeats the network without
     * its name whenever the signal changes, but it is the same network.
     */
    fun seen(network: N, name: String?) { held[network] = name ?: held[network] }
    fun lost(network: N) { held.remove(network) }
    fun clear() = held.clear()
    val known: Set<String> get() = held.values.filterNotNullTo(mutableSetOf())
    val any get() = held.isNotEmpty()

    companion object {
        /** Android quotes a name, gives hex digits for one that is not text, and has a phrase for a secret. */
        fun plain(ssid: String?): String? = ssid
            ?.takeIf { it != "<unknown ssid>" }
            ?.let { if (it.length >= 2 && it.first() == '"' && it.last() == '"') it.substring(1, it.length - 1) else it }
            ?.ifEmpty { null }
    }
}

/**
 * Which Wi-Fi this is, to know when the hub is at its address at home. That
 * takes precise location and location switched on, and the app on screen when
 * the network is joined. Failing any, the phone counts as away, and the
 * address that works anywhere is used.
 */
class Wifi(private val context: Context) {
    data class Status(val connected: Boolean = false, val names: Set<String> = emptySet())

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val names = Names<Network>()
    private var watching: ConnectivityManager.NetworkCallback? = null
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    val allowed get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val locationOn get() = LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))

    /** Ask again. Only a new callback is told about a network that is already there. */
    @Synchronized fun watch() {
        watching?.let(connectivity::unregisterNetworkCallback)
        names.clear()
        publish()
        val next = if (Build.VERSION.SDK_INT >= 31) Telling() else Asking()
        watching = next
        connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), next)
    }

    /** Learn the name of a network joined out of sight. For when the app is on screen. */
    suspend fun look() {
        if (status.value.names.isNotEmpty() || !allowed || !locationOn) return
        watch()
        withTimeoutOrNull(1000) { status.first { it.names.isNotEmpty() } }
    }

    private fun publish() { _status.value = Status(names.any, names.known) }

    /** A callback replaced by [watch] can have one more thing to say. */
    @Synchronized private fun hear(from: ConnectivityManager.NetworkCallback, change: Names<Network>.() -> Unit) {
        if (from !== watching) return
        names.change()
        publish()
    }

    @RequiresApi(31)
    private inner class Telling : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) =
            hear(this) { seen(n, Names.plain((c.transportInfo as? WifiInfo)?.ssid)) }
        override fun onLost(n: Network) = hear(this) { lost(n) }
    }

    private inner class Asking : ConnectivityManager.NetworkCallback() {
        @Suppress("DEPRECATION")
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) =
            hear(this) { seen(n, Names.plain(context.getSystemService(WifiManager::class.java).connectionInfo?.ssid)) }
        override fun onLost(n: Network) = hear(this) { lost(n) }
    }
}
