package com.barkfluff.BarkCloud.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** Есть ли активная сеть. Доступен ли через неё сервер, определяет [ServerConnection]. */
internal class NetworkStatus(context: Context) {
    private val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    val hasNetwork: Boolean get() = manager.activeNetwork != null

    /** Вызывается при каждой смене сети по умолчанию, в том числе с одной сети на другую. */
    fun observeChanges(onChanged: (hasNetwork: Boolean) -> Unit) {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onChanged(true)

            override fun onLost(network: Network) = onChanged(false)
        })
    }
}
