package com.cairnapp.cairnreader.services

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the device has a network, for the UI and for [Sync]. Follows the default network for the
 * life of the app.
 */
class Connectivity(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    // The callback says nothing when the app starts without a network, so ask first.
    private val _isOnline = MutableStateFlow(manager.activeNetwork != null)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                _isOnline.value = isOnline(networkCapabilities)
            }

            override fun onLost(network: Network) {
                _isOnline.value = false
            }
        })
    }

    companion object {
        /**
         * Whether a network with [capabilities] counts as online. Not whether it was validated: a
         * server on a local network is reachable without the internet.
         */
        fun isOnline(capabilities: NetworkCapabilities): Boolean =
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
