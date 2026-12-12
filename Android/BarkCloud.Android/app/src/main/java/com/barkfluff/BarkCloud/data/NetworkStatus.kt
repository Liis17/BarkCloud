package com.barkfluff.BarkCloud.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class NetworkStatus(context: Context) {
    private val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val online = MutableStateFlow(
        manager.activeNetwork?.let(manager::getNetworkCapabilities)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
    )
    val isOnline = online.asStateFlow()
    val hasNetwork: Boolean get() = manager.activeNetwork != null

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                online.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }

            override fun onLost(network: Network) {
                online.value = false
            }
        })
    }
}
