package com.havi.musiclink.core.library

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred

/**
 * Joins the display's own Wi-Fi (the updater's hotspot) for as long as [use]'s block runs, with
 * Android's "connect to a device" request (Android 10+): the system asks the user once, the phone
 * keeps its mobile data for the internet, and only connections made through the returned
 * [Network] go to the display. Leaving the block disconnects.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class DeviceHotspot(context: Context) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** The network went away while the block was running (the display restarted, or out of range). */
    @Volatile
    var lost: Boolean = false
        private set

    /**
     * Runs [block] while joined to [ssid]. Returns null if the network couldn't be joined within
     * [timeoutMs] (not found, wrong password, or the user said no).
     */
    suspend fun <T> use(ssid: String, password: String, timeoutMs: Int, block: suspend (Network) -> T): T? {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(password)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val available = CompletableDeferred<Network?>()
        lost = false
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                available.complete(network)
            }

            override fun onUnavailable() {
                available.complete(null)
            }

            override fun onLost(network: Network) {
                lost = true
            }
        }
        try {
            connectivity.requestNetwork(request, callback, Handler(Looper.getMainLooper()), timeoutMs)
        } catch (e: RuntimeException) { // SecurityException without the permission, or too many requests
            return null
        }
        try {
            val network = available.await() ?: return null
            return block(network)
        } finally {
            runCatching { connectivity.unregisterNetworkCallback(callback) }
        }
    }
}
