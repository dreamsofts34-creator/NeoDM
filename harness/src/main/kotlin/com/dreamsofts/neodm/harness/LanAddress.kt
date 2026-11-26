package com.dreamsofts.neodm.harness

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * LAN address discovery (FR-001/FR-003): the first non-loopback IPv4
 * address + hostname, for the startup print and the TLS certificate SANs.
 */
object LanAddress {

    /** All non-loopback IPv4 addresses on up interfaces. */
    fun lanIpv4Addresses(): List<String> {
        val addresses = mutableListOf<String>()
        try {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                for (address in iface.inetAddresses) {
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        addresses.add(address.hostAddress)
                    }
                }
            }
        } catch (_: Exception) {
            // No LAN address: the harness still serves on localhost.
        }
        return addresses
    }

    /** First non-loopback IPv4 address, or null on a loopback-only machine. */
    fun firstLanIpv4(): String? = lanIpv4Addresses().firstOrNull()

    /** Machine hostname (best effort; falls back to `localhost`). */
    fun hostname(): String = try {
        InetAddress.getLocalHost().hostName ?: "localhost"
    } catch (_: Exception) {
        "localhost"
    }
}
