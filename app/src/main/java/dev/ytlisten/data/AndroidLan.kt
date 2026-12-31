package dev.ytlisten.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address

internal fun identityDirectory(app: Context) = app.noBackupFilesDir

@Suppress("DEPRECATION")
internal fun availableSyncLinks(app: Context): List<LanLink> {
    val cm = app.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
    return cm.allNetworks.flatMap { network ->
        val local = cm.getNetworkCapabilities(network)?.run {
            (hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
        if (!local) return@flatMap emptyList()
        val link = cm.getLinkProperties(network) ?: return@flatMap emptyList()
        link.linkAddresses.mapNotNull { entry ->
            val address = entry.address as? Inet4Address ?: return@mapNotNull null
            if (entry.prefixLength !in 1..31 || address.isLoopbackAddress || address.isAnyLocalAddress) return@mapNotNull null
            LanLink(address, entry.prefixLength, link.interfaceName.orEmpty(), network::bindSocket)
        }
    }
}
