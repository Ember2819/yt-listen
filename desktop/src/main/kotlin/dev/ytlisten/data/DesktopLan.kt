package dev.ytlisten.data

import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

internal fun identityDirectory(app: File) = File(app, "identity")

/** Include wired LANs. Ignore virtual point-to-point devices and local container bridges. */
internal fun availableSyncLinks(@Suppress("UNUSED_PARAMETER") app: File): List<LanLink> =
    NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty().filter { network ->
        runCatching {
            network.isUp && !network.isLoopback && !network.isPointToPoint && !network.isVirtual &&
                !network.name.startsWith("docker") && !network.name.startsWith("veth") &&
                !network.name.startsWith("br-") && !network.name.startsWith("virbr")
        }.getOrDefault(false)
    }.flatMap { network ->
        network.interfaceAddresses.mapNotNull { entry ->
            val address = entry.address as? Inet4Address ?: return@mapNotNull null
            val prefix = entry.networkPrefixLength.toInt()
            if (prefix !in 1..31 || address.isLoopbackAddress || address.isAnyLocalAddress ||
                address.isMulticastAddress || address.isLinkLocalAddress
            ) return@mapNotNull null
            LanLink(address, prefix, network.displayName ?: network.name)
        }
    }.distinctBy { it.address }.sortedByDescending { it.address.isSiteLocalAddress }.toList()
