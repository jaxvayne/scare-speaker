package com.scarespeaker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address

/**
 * 집 Wi-Fi 확인.
 * - Wi-Fi 이름(SSID)을 읽으려면 위치 권한 + 위치 켜기가 필요 (안드로이드 정책)
 * - 화면이 꺼져 있는 등 이름을 못 읽을 때는, 집 Wi-Fi에서 기록해 둔 네트워크 특징(공유기 주소 등)으로 판단
 */
object HomeNet {

    fun hasLocationPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isLocationOn(ctx: Context): Boolean = try {
        val lm = ctx.getSystemService(LocationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) || lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
    } catch (_: Exception) { false }

    fun isOnWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /** 지금 연결된 Wi-Fi 이름 (못 읽으면 null) */
    @Suppress("DEPRECATION")
    fun currentSsid(ctx: Context): String? {
        if (!hasLocationPermission(ctx) || !isOnWifi(ctx)) return null
        return try {
            val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
            val s = wm.connectionInfo?.ssid?.trim('"') ?: return null
            if (s.isBlank() || s == "<unknown ssid>") null else s
        } catch (_: Exception) { null }
    }

    /** 주변 Wi-Fi 이름 목록 (지금 연결된 것이 맨 앞) */
    @Suppress("DEPRECATION")
    fun nearbySsids(ctx: Context): List<String> {
        val cur = currentSsid(ctx)
        val list = try {
            val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
            try { wm.startScan() } catch (_: Exception) {}
            wm.scanResults.mapNotNull { it.SSID?.trim()?.ifBlank { null } }.distinct()
        } catch (_: Exception) { emptyList() }
        return (listOfNotNull(cur) + list.sorted()).distinct()
    }

    /** 이 네트워크의 특징: 공유기 주소 + 주소대 + DNS (권한 없이 읽을 수 있음) */
    fun fingerprint(ctx: Context): String? {
        if (!isOnWifi(ctx)) return null
        return try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
            val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress ?: ""
            val net = lp.linkAddresses.firstOrNull { it.address is Inet4Address }?.let {
                val b = it.address.address
                val p = it.prefixLength
                val mask = if (p == 0) 0 else -1 shl (32 - p)
                val ip = ((b[0].toInt() and 255) shl 24) or ((b[1].toInt() and 255) shl 16) or ((b[2].toInt() and 255) shl 8) or (b[3].toInt() and 255)
                val n = ip and mask
                "${(n ushr 24) and 255}.${(n ushr 16) and 255}.${(n ushr 8) and 255}.${n and 255}/$p"
            } ?: ""
            val dns = lp.dnsServers.mapNotNull { it.hostAddress }.sorted().joinToString(",")
            if (gw.isEmpty() && net.isEmpty()) null else "$gw|$net|$dns"
        } catch (_: Exception) { null }
    }

    /** 지금 집 Wi-Fi라면 네트워크 특징을 기억해 둠 (앱 화면을 열 때 호출) */
    fun rememberIfHome(ctx: Context) {
        val ssid = currentSsid(ctx) ?: return
        if (ssid !in Prefs.homeSsids) return
        val fp = fingerprint(ctx) ?: return
        if (fp !in Prefs.homeFingerprints) Prefs.homeFingerprints = Prefs.homeFingerprints + fp
    }

    /** (집 Wi-Fi인지, 아니면 그 이유) */
    fun check(ctx: Context): Pair<Boolean, String> {
        if (!isOnWifi(ctx)) return false to "Wi-Fi에 연결되어 있지 않아 재생하지 않았어요"
        if (Prefs.homeSsids.isEmpty()) return false to "설정에서 집 Wi-Fi를 먼저 선택해 주세요"
        val ssid = currentSsid(ctx)
        if (ssid != null) {
            return if (ssid in Prefs.homeSsids) {
                fingerprint(ctx)?.let { if (it !in Prefs.homeFingerprints) Prefs.homeFingerprints = Prefs.homeFingerprints + it }
                true to ""
            } else false to "지금 Wi-Fi($ssid)는 집 Wi-Fi가 아니라 재생하지 않았어요"
        }
        val fp = fingerprint(ctx)
        if (fp != null && fp in Prefs.homeFingerprints) return true to ""
        return false to if (!hasLocationPermission(ctx) || !isLocationOn(ctx))
            "위치가 꺼져 있어 집 Wi-Fi인지 확인할 수 없어요. 위치를 켜 주세요"
        else "집 Wi-Fi인지 확인할 수 없어 재생하지 않았어요"
    }
}
