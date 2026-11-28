package com.scarespeaker

import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 실험 기능: LG 사운드바 완전히 끄기 (LG 스피커 앱이 쓰는 9741 포트 방식).
 * 모델에 따라 안 될 수 있어 결과를 진단 기록에 남김.
 */
object Soundbar {
    private val IV = "'%^Ur7gy\$~t+f)%@".toByteArray(Charsets.ISO_8859_1)
    private val KEY = "T^&*J%^7tr~4^%^&I(o%^!jIJ__+a0 k".toByteArray(Charsets.ISO_8859_1)

    private fun cipher(mode: Int) = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
        init(mode, SecretKeySpec(KEY, "AES"), IvParameterSpec(IV))
    }

    private fun send(s: Socket, j: JSONObject) {
        val enc = cipher(Cipher.ENCRYPT_MODE).doFinal(j.toString().toByteArray(Charsets.UTF_8))
        val n = enc.size
        s.getOutputStream().apply {
            write(byteArrayOf(0x10, (n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
            write(enc); flush()
        }
    }

    /** 응답 하나 읽기 (없으면 null) */
    private fun read(s: Socket): JSONObject? = try {
        val inp = DataInputStream(s.getInputStream())
        var b: Int
        do { b = inp.read() } while (b != -1 && b != 0x10)
        if (b == -1) null else {
            val len = inp.readInt()
            if (len <= 0 || len > 65536 || len % 16 != 0) null else {
                val buf = ByteArray(len); inp.readFully(buf)
                JSONObject(String(cipher(Cipher.DECRYPT_MODE).doFinal(buf), Charsets.UTF_8))
            }
        }
    } catch (_: Exception) { null }

    private fun ask(host: String, req: JSONObject, wantMsg: String, timeoutMs: Int = 3000): JSONObject? =
        Socket().use { s ->
            s.connect(InetSocketAddress(host, 9741), 2500)
            s.soTimeout = timeoutMs
            send(s, req)
            val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end) {
                val r = read(s) ?: return@use null
                if (r.optString("msg") == wantMsg) return@use r
            }
            null
        }

    /** 켜져 있는지 (알 수 없으면 null) */
    fun isOn(host: String): Boolean? = try {
        val r = ask(host, JSONObject().put("cmd", "get").put("msg", "SPK_LIST_VIEW_INFO"), "SPK_LIST_VIEW_INFO")
        r?.optJSONObject("data")?.let { d -> if (d.has("b_powerstatus")) d.optBoolean("b_powerstatus") else null }
    } catch (e: Exception) { null }

    /** 완전히 끄기 시도. 결과를 기록에 남김 */
    fun powerOff(host: String): Boolean {
        if (host.isEmpty()) return false
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, 9741), 2500)
                s.soTimeout = 2500
                send(s, JSONObject().put("cmd", "set").put("data", JSONObject().put("b_powerkey", false)).put("msg", "SPK_LIST_VIEW_INFO"))
                read(s)
            }
            Thread.sleep(1500)
            val on = isOn(host)
            AppLog.d("실험: 사운드바 완전히 끄기 → ${when (on) { false -> "꺼짐 확인"; true -> "아직 켜짐 (이 모델은 지원 안 할 수 있음)"; null -> "명령 보냄 (상태는 알 수 없음)" }}")
            on != true
        } catch (e: Exception) {
            AppLog.d("실험: 사운드바 완전히 끄기 실패 (${e.message?.take(60)}) — 이 모델은 지원하지 않을 수 있어요")
            false
        }
    }
}
