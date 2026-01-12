package com.example.app_android.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.LinkProperties
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address

object NetworkInfoHelper {

    /**
     * Best-effort network info.
     * - Works even when VPN is ON (reads current active network)
     * - Some fields (SSID) can be "-" if Android blocks access without runtime permissions.
     */
    fun getNetworkInfo(ctx: Context): Map<String, String> {
        var type = "-"
        var ssid = "-"
        var ip = "-"
        var gateway = "-"
        var dns = "-"
        var signal = "-"
        var linkSpeed = "-"

        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork
            val caps = cm.getNetworkCapabilities(active)
            val lp: LinkProperties? = cm.getLinkProperties(active)

            if (caps != null) {
                type = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "MOBILE"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                    else -> "OTHER"
                }
            }

            // IP, Gateway, DNS from LinkProperties (most reliable without extra permissions)
            if (lp != null) {
                // IP
                val ipv4 = lp.linkAddresses
                    .mapNotNull { it.address }
                    .firstOrNull { it is Inet4Address }
                if (ipv4 != null) ip = ipv4.hostAddress ?: "-"

                // Gateway (default route)
                val gw = lp.routes
                    .firstOrNull { it.isDefaultRoute && it.hasGateway() }
                    ?.gateway
                if (gw != null) gateway = gw.hostAddress ?: "-"

                // DNS list
                val dnsList = lp.dnsServers.mapNotNull { it.hostAddress }.filter { it.isNotBlank() }
                if (dnsList.isNotEmpty()) dns = dnsList.joinToString(", ")
            }

            // WiFi extras (SSID / RSSI / linkSpeed)
            if (type == "WIFI") {
                val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val wi = wm.connectionInfo
                if (wi != null && wi.networkId != -1) {
                    // SSID can be "<unknown ssid>" on newer Android without permission/location on
                    val rawSsid = (wi.ssid ?: "-").replace("\"", "")
                    if (rawSsid.isNotBlank() && rawSsid.lowercase() != "<unknown ssid>") {
                        ssid = rawSsid
                    }
                    signal = "${wi.rssi} dBm"
                    linkSpeed = "${wi.linkSpeed} Mbps"
                    // If IP not found from LinkProperties, fallback to WifiManager ipAddress
                    if (ip == "-" && wi.ipAddress != 0) {
                        val ipInt = wi.ipAddress
                        ip = "${ipInt and 0xFF}.${(ipInt shr 8) and 0xFF}.${(ipInt shr 16) and 0xFF}.${(ipInt shr 24) and 0xFF}"
                    }
                }
            }
        } catch (_: SecurityException) {
            // Missing permissions => keep "-"
        } catch (_: Exception) {
            // Any device-specific failures => keep "-"
        }

        return mapOf(
            "type" to type,
            "ssid" to ssid,
            "ip" to ip,
            "gateway" to gateway,
            "dns" to dns,
            "signal" to signal,
            "linkSpeed" to linkSpeed
        )
    }
}
