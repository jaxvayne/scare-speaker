package com.scarespeaker

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * TV 켜기/끄기.
 * - 켜기: 표준 Wake-on-LAN (TV 고유 주소 MAC 필요)
 * - 화면 끄기/대기: LG(webOS)·삼성만 (처음 한 번 TV에서 허용)
 */
object TvCtl {

    // ---------------- 공통 ----------------

    fun brandOf(name: String, maker: String = ""): String {
        val s = "$name $maker".lowercase()
        return when {
            "webos" in s || "lg" in s -> "lg"
            "samsung" in s || "삼성" in s || "tizen" in s -> "samsung"
            else -> ""
        }
    }

    /** 이 TV를 깨우는 신호 (Wake-on-LAN) */
    fun wake(mac: String): Boolean {
        val bytes = mac.split(':', '-').mapNotNull { it.toIntOrNull(16)?.toByte() }
        if (bytes.size != 6) { AppLog.d("TV 고유 주소(MAC) 형식이 올바르지 않음: $mac"); return false }
        val pkt = ByteArray(6) { 0xFF.toByte() } + (0 until 16).flatMap { bytes }.toByteArray()
        return try {
            DatagramSocket().use { s ->
                s.broadcast = true
                val targets = mutableListOf(InetAddress.getByName("255.255.255.255"))
                for (ni in NetworkInterface.getNetworkInterfaces()) for (ia in ni.interfaceAddresses) ia.broadcast?.let { targets += it }
                repeat(3) { for (t in targets.distinct()) for (port in listOf(9, 7)) s.send(DatagramPacket(pkt, pkt.size, t, port)) }
            }
            AppLog.d("TV 깨우기 신호 보냄 ($mac)")
            true
        } catch (e: Exception) { AppLog.d("TV 깨우기 실패: ${e.message}"); false }
    }

    /** TV 고유 주소(MAC) 자동으로 알아내기 (LG·삼성·크롬캐스트 내장 TV) */
    fun findMac(slot: Prefs.Slot): String? {
        val host = slot.host.ifEmpty { return null }
        // 삼성
        httpJson("http://$host:8001/api/v2/")?.optJSONObject("device")?.optString("wifiMac")?.takeIf { it.length >= 17 }?.let { return it.uppercase() }
        // 크롬캐스트 내장
        httpJson("http://$host:8008/setup/eureka_info?params=net,device_info")?.let { j ->
            (j.optString("mac_address").ifEmpty { j.optJSONObject("net")?.optString("mac_address") ?: "" })
                .takeIf { it.length >= 17 }?.let { return it.uppercase() }
        }
        // LG (연결 승인 후)
        if (slot.brand == "lg" && slot.tvKey.isNotEmpty()) {
            val r = lgRequest(slot, "ssap://com.webos.service.connectionmanager/getinfo")
            val m = r?.optJSONObject("wiredInfo")?.optString("macAddress")?.takeIf { it.isNotBlank() }
                ?: r?.optJSONObject("wifiInfo")?.optString("macAddress")?.takeIf { it.isNotBlank() }
            if (m != null) return m.uppercase()
        }
        return null
    }

    private fun httpJson(url: String): JSONObject? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 2000; c.readTimeout = 2000
        if (c.responseCode == 200) JSONObject(c.inputStream.bufferedReader().readText()) else null
    } catch (_: Exception) { null }

    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
        override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
    private val client: OkHttpClient by lazy {
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustAll), SecureRandom()) }
        OkHttpClient.Builder()
            .sslSocketFactory(ctx.socketFactory, trustAll)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    /** 웹소켓 한 번 열어 메시지 주고받기. onMsg가 true를 돌려주면 끝 */
    private fun ws(url: String, first: String?, timeoutSec: Long, onMsg: (WebSocket, JSONObject) -> Boolean): Boolean {
        val done = CountDownLatch(1)
        var ok = false
        val sock = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { first?.let { webSocket.send(it) } }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val j = try { JSONObject(text) } catch (_: Exception) { return }
                if (onMsg(webSocket, j)) { ok = true; done.countDown() }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                AppLog.d("TV 연결 실패 ($url): ${t.message}"); done.countDown()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.countDown() }
        })
        done.await(timeoutSec, TimeUnit.SECONDS)
        sock.close(1000, null)
        return ok
    }

    // ---------------- LG webOS ----------------

    private val LG_PERMS = listOf(
        "LAUNCH", "CONTROL_AUDIO", "CONTROL_POWER", "READ_POWER_STATE", "READ_NETWORK_STATE",
        "CONTROL_DISPLAY", "READ_INSTALLED_APPS", "CONTROL_INPUT_MEDIA_PLAYBACK", "READ_CURRENT_CHANNEL",
        "READ_RUNNING_APPS", "WRITE_NOTIFICATION_TOAST", "CONTROL_TV_SCREEN",
    )

    private fun lgRegister(key: String): String {
        val manifest = JSONObject()
            .put("manifestVersion", 1).put("appVersion", "1.1")
            .put("permissions", org.json.JSONArray(LG_PERMS))
        val payload = JSONObject().put("forcePairing", false).put("pairingType", "PROMPT").put("manifest", manifest)
        if (key.isNotEmpty()) payload.put("client-key", key)
        return JSONObject().put("type", "register").put("id", "reg0").put("payload", payload).toString()
    }

    private fun lgUrls(host: String) = listOf("wss://$host:3001", "ws://$host:3000")

    /** LG TV 연결 승인. TV 화면에 뜬 창에서 "허용"을 누르면 키를 돌려줌 */
    fun lgPair(slot: Prefs.Slot): Boolean {
        for (url in lgUrls(slot.host)) {
            var key = ""
            val ok = ws(url, lgRegister(slot.tvKey), 60) { _, j ->
                AppLog.d("LG TV 응답: ${j.optString("type")}")
                if (j.optString("type") == "registered") { key = j.optJSONObject("payload")?.optString("client-key") ?: ""; true }
                else j.optString("type") == "error"
            }
            if (ok && key.isNotEmpty()) { slot.tvKey = key; slot.brand = "lg"; AppLog.d("LG TV 연결 승인 완료"); return true }
        }
        return false
    }

    /** 승인된 연결로 명령 하나 보내기 */
    fun lgRequest(slot: Prefs.Slot, uri: String, payload: JSONObject? = null): JSONObject? {
        if (slot.tvKey.isEmpty()) return null
        for (url in lgUrls(slot.host)) {
            var result: JSONObject? = null
            var registered = false
            val ok = ws(url, lgRegister(slot.tvKey), 8) { w, j ->
                when {
                    j.optString("type") == "registered" && !registered -> {
                        registered = true
                        val req = JSONObject().put("type", "request").put("id", "req1").put("uri", uri)
                        payload?.let { req.put("payload", it) }
                        w.send(req.toString()); false
                    }
                    j.optString("id") == "req1" -> { result = j.optJSONObject("payload") ?: JSONObject(); true }
                    j.optString("type") == "error" -> { AppLog.d("LG TV 오류: ${j.optString("error")}"); true }
                    else -> false
                }
            }
            if (ok) { AppLog.d("LG TV $uri → ${result?.toString()?.take(120)}"); return result }
        }
        return null
    }

    fun lgScreenOff(slot: Prefs.Slot): Boolean {
        val r = lgRequest(slot, "ssap://com.webos.service.tvpower/power/turnOffScreen", JSONObject().put("standbyMode", "active"))
            ?: lgRequest(slot, "ssap://com.webos.service.tv.power/turnOffScreen")
        return r?.optBoolean("returnValue", false) == true
    }

    fun lgTurnOff(slot: Prefs.Slot): Boolean = lgRequest(slot, "ssap://system/turnOff")?.optBoolean("returnValue", false) == true

    fun lgGetVolume(slot: Prefs.Slot): Int? =
        lgRequest(slot, "ssap://audio/getVolume")?.let { j ->
            if (j.has("volume")) j.optInt("volume") else j.optJSONObject("volumeStatus")?.optInt("volume")
        }

    fun lgSetVolume(slot: Prefs.Slot, v: Int): Boolean =
        lgRequest(slot, "ssap://audio/setVolume", JSONObject().put("volume", v))?.optBoolean("returnValue", false) == true

    // ---------------- 삼성 ----------------

    private fun samsungUrls(host: String, token: String): List<String> {
        val name = android.util.Base64.encodeToString("이놈아저씨".toByteArray(), android.util.Base64.NO_WRAP)
        val t = if (token.isNotEmpty()) "&token=$token" else ""
        return listOf("wss://$host:8002/api/v2/channels/samsung.remote.control?name=$name$t",
            "ws://$host:8001/api/v2/channels/samsung.remote.control?name=$name")
    }

    /** 삼성 TV 연결 승인 (TV에서 허용) */
    fun samsungPair(slot: Prefs.Slot): Boolean {
        for (url in samsungUrls(slot.host, slot.tvKey)) {
            var token = ""
            var allowed = false
            ws(url, null, 60) { _, j ->
                when (j.optString("event")) {
                    "ms.channel.connect" -> { token = j.optJSONObject("data")?.optString("token") ?: ""; allowed = true; true }
                    "ms.channel.unauthorized" -> { AppLog.d("삼성 TV에서 거부됨"); true }
                    else -> false
                }
            }
            if (allowed) { if (token.isNotEmpty()) slot.tvKey = token; slot.brand = "samsung"; AppLog.d("삼성 TV 연결 승인 완료"); return true }
        }
        return false
    }

    private fun samsungKey(slot: Prefs.Slot, key: String): Boolean {
        val msg = JSONObject().put("method", "ms.remote.control").put("params", JSONObject()
            .put("Cmd", "Click").put("DataOfCmd", key).put("Option", "false").put("TypeOfRemote", "SendRemoteKey")).toString()
        for (url in samsungUrls(slot.host, slot.tvKey)) {
            val ok = ws(url, null, 6) { w, j ->
                if (j.optString("event") == "ms.channel.connect") { w.send(msg); Thread.sleep(300); true } else false
            }
            if (ok) { AppLog.d("삼성 TV 키 보냄: $key"); return true }
        }
        return false
    }

    fun samsungTurnOff(slot: Prefs.Slot) = samsungKey(slot, "KEY_POWER")

    // ---------------- 공통 동작 ----------------

    fun pair(slot: Prefs.Slot): Boolean = when (slot.brand) {
        "lg" -> lgPair(slot)
        "samsung" -> samsungPair(slot)
        else -> false
    }

    fun screenOff(slot: Prefs.Slot): Boolean = slot.brand == "lg" && slot.tvKey.isNotEmpty() && lgScreenOff(slot)

    fun turnOff(slot: Prefs.Slot): Boolean = when (slot.brand) {
        "lg" -> slot.tvKey.isNotEmpty() && lgTurnOff(slot)
        "samsung" -> samsungTurnOff(slot)
        else -> false
    }

    fun canPower(slot: Prefs.Slot) = slot.brand == "lg" || slot.brand == "samsung"
}
