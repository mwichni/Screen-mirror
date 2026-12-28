package com.mirror.screen

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    /**
     * Zwraca czytelny opis wszystkich aktywnych adresów IPv4 (Wi-Fi, Hotspot, USB).
     */
    fun getLocalIpSummary(): String {
        val result = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "Brak sieci"
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        val label = when {
                            intf.name.contains("usb") || intf.name.contains("rndis") || intf.name.contains("eth") -> "Kabel USB"
                            intf.name.contains("p2p") -> "Wi-Fi Direct"
                            intf.name.contains("ap") -> "Hotspot"
                            else -> "Wi-Fi (${intf.name})"
                        }
                        result.add("$label: $ip")
                    }
                }
            }
        } catch (_: Exception) {}
        return if (result.isEmpty()) "Brak aktywnego IP" else result.joinToString("\n")
    }

    /**
     * Szuka adresu IP na interfejsie kabla USB (rndis0 / usb0 / eth0).
     */
    fun getUsbInterfaceIp(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                if (intf.name.contains("usb") || intf.name.contains("rndis") || intf.name.contains("eth")) {
                    for (addr in intf.inetAddresses) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            return addr.hostAddress
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }
}
