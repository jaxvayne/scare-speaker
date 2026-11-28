package com.scarespeaker

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 구글 캐스트 프로토콜을 직접 구현한 작은 클라이언트.
 * 앱에서 기기를 매번 고르지 않아도 S95QR 같은 캐스트 스피커에 바로 재생할 수 있다.
 */
class CastClient private constructor(private val socket: SSLSocket) {

    private val out = DataOutputStream(socket.getOutputStream())
    private val input = DataInputStream(socket.getInputStream())
    private val reqId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Pair<CountDownLatch, Array<JSONObject?>>>()
    @Volatile private var closed = false
    @Volatile var lastReceiverStatus: JSONObject? = null
        private set
    private var transportId: String? = null
    var sessionId: String? = null
        private set

    data class Volume(val level: Double, val step: Double)

    init {
        Thread({ readLoop() }, "cast-read").apply { isDaemon = true }.start()
        Thread({ pingLoop() }, "cast-ping").apply { isDaemon = true }.start()
        send(NS_CONN, RECEIVER, JSONObject().put("type", "CONNECT").put("origin", JSONObject()))
    }

    // ---------- 공개 동작 ----------

    /** 기기 상태: 대기 중인지(isStandBy), 다른 앱/입력이 쓰는 중인지 */
    data class State(val standby: Boolean?, val activeInput: Boolean?, val appRunning: Boolean)

    fun getState(): State? {
        val r = request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "GET_STATUS"), 4) ?: return null
        val st = r.optJSONObject("status") ?: return null
        val apps = st.optJSONArray("applications")
        var running = false
        if (apps != null) for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            if (!a.optBoolean("isIdleScreen", false)) running = true
        }
        return State(
            if (st.has("isStandBy")) st.optBoolean("isStandBy") else null,
            if (st.has("isActiveInput")) st.optBoolean("isActiveInput") else null,
            running,
        )
    }

    /** 기본 미디어 수신기만 띄움 (사운드바 깨우기) */
    fun launchOnly(): Boolean {
        val r = request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "LAUNCH").put("appId", APP_ID), 8) ?: return false
        val apps = r.optJSONObject("status")?.optJSONArray("applications") ?: return false
        for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            if (a.optString("appId") == APP_ID) { transportId = a.optString("transportId"); sessionId = a.optString("sessionId") }
        }
        return sessionId != null
    }

    fun getVolume(): Volume? {
        val r = request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "GET_STATUS")) ?: return null
        val v = r.optJSONObject("status")?.optJSONObject("volume") ?: return null
        return Volume(v.optDouble("level", 0.0), v.optDouble("stepInterval", 0.0))
    }

    val isClosed: Boolean get() = closed

    fun setVolume(level: Double, timeoutSec: Long = 5) {
        request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "SET_VOLUME")
            .put("volume", JSONObject().put("level", level.coerceIn(0.0, 1.0))), timeoutSec)
    }

    /** 지금 재생 위치(초). 싱크 자동 보정용 */
    fun mediaTime(): Double? {
        val tid = transportId ?: return null
        val r = request(NS_MEDIA, tid, JSONObject().put("type", "GET_STATUS"), 2) ?: return null
        val st = r.optJSONArray("status")?.optJSONObject(0) ?: return null
        if (st.optString("playerState") != "PLAYING") return null
        return st.optDouble("currentTime", -1.0).takeIf { it >= 0 }
    }

    /** 준비(일시정지 상태로 LOAD)해 둔 소리를 재생 */
    fun play(): Boolean {
        val tid = transportId ?: return false
        if (mediaSessionId == 0) return false
        send(NS_MEDIA, tid, JSONObject().put("type", "PLAY").put("mediaSessionId", mediaSessionId)
            .put("requestId", reqId.incrementAndGet()))
        return true
    }

    /** 기본 미디어 수신기를 띄우고 음성 파일을 재생 */
    fun load(url: String, title: String, autoplay: Boolean = true): Boolean {
        val r = request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "LAUNCH").put("appId", APP_ID), 8)
        AppLog.d("캐스트 LAUNCH 응답: ${r?.toString()?.take(200) ?: "없음 (연결 끊김=${closed})"}")
        if (r == null) return false
        val apps = r.optJSONObject("status")?.optJSONArray("applications") ?: return false
        for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            if (a.optString("appId") == APP_ID) {
                transportId = a.optString("transportId")
                sessionId = a.optString("sessionId")
            }
        }
        val tid = transportId ?: return false
        send(NS_CONN, tid, JSONObject().put("type", "CONNECT").put("origin", JSONObject()))
        val media = JSONObject()
            .put("contentId", url)
            .put("streamType", "BUFFERED")
            .put("contentType", SoundServer.MIME)
            .put("metadata", JSONObject().put("metadataType", 0).put("title", title))
        val lr = request(NS_MEDIA, tid, JSONObject().put("type", "LOAD").put("media", media).put("autoplay", autoplay), 15)
        AppLog.d("캐스트 LOAD 응답: ${lr?.optString("type")}")
        lr?.optJSONArray("status")?.optJSONObject(0)?.optInt("mediaSessionId", 0)?.takeIf { it != 0 }?.let { mediaSessionId = it }
        return lr != null && lr.optString("type") != "LOAD_FAILED" && lr.optString("type") != "LOAD_CANCELLED"
    }

    @Volatile private var mediaSessionId = 0

    /** 이 기기에서 재생 중인 기본 미디어 수신기를 멈춤 (다른 폰이 틀었어도 멈춘다) */
    fun stopApp() {
        if (transportId == null || mediaSessionId == 0) {
            // 다른 폰이 틀었거나 새 연결이면: 재생 중인 미디어를 찾아서 멈춤
            try {
                val st = request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "GET_STATUS"), 3)
                val apps = st?.optJSONObject("status")?.optJSONArray("applications")
                if (apps != null) for (i in 0 until apps.length()) {
                    val a = apps.getJSONObject(i)
                    if (a.optString("appId") == APP_ID) { transportId = a.optString("transportId"); sessionId = a.optString("sessionId") }
                }
                transportId?.let { t ->
                    send(NS_CONN, t, JSONObject().put("type", "CONNECT").put("origin", JSONObject()))
                    val ms = request(NS_MEDIA, t, JSONObject().put("type", "GET_STATUS"), 3)
                    ms?.optJSONArray("status")?.optJSONObject(0)?.optInt("mediaSessionId", 0)?.takeIf { it != 0 }?.let { mediaSessionId = it }
                }
            } catch (e: Exception) { AppLog.d("캐스트 상태 확인 실패: ${e.message}") }
        }
        val tid = transportId
        if (tid != null && mediaSessionId != 0) {
            val r = request(NS_MEDIA, tid, JSONObject().put("type", "STOP").put("mediaSessionId", mediaSessionId), 3)
            AppLog.d("캐스트 미디어 정지 응답: ${r?.optString("type") ?: "없음"}")
            if (r != null) return
        }
        stopReceiverApp()
    }

    private fun stopReceiverApp() {
        val sid = sessionId ?: run {
            val r = request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "GET_STATUS"), 3)
            val apps = r?.optJSONObject("status")?.optJSONArray("applications")
            var found: String? = null
            if (apps != null) for (i in 0 until apps.length()) {
                val a = apps.getJSONObject(i)
                if (a.optString("appId") == APP_ID) found = a.optString("sessionId")
            }
            found
        } ?: return
        val r = request(NS_RECEIVER, RECEIVER, JSONObject().put("type", "STOP").put("sessionId", sid), 3)
        AppLog.d("캐스트 앱 정지 응답: ${r?.optString("type") ?: "없음"}")
    }

    fun close() {
        closed = true
        try { socket.close() } catch (_: Exception) {}
        pending.values.forEach { it.first.countDown() }
    }

    // ---------- 내부 ----------

    private fun request(ns: String, dest: String, payload: JSONObject, timeoutSec: Long = 8): JSONObject? {
        val id = reqId.incrementAndGet()
        payload.put("requestId", id)
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<JSONObject>(1)
        pending[id] = latch to holder
        send(ns, dest, payload)
        latch.await(timeoutSec, TimeUnit.SECONDS)
        pending.remove(id)
        return holder[0]
    }

    @Synchronized
    private fun send(ns: String, dest: String, payload: JSONObject) {
        if (closed) return
        val msg = encode(SENDER, dest, ns, payload.toString())
        out.writeInt(msg.size)
        out.write(msg)
        out.flush()
    }

    private fun readLoop() {
        try {
            while (!closed) {
                val len = input.readInt()
                if (len <= 0 || len > 1_000_000) break
                val buf = ByteArray(len)
                input.readFully(buf)
                val m = decode(buf)
                val payload = m["payload"] ?: continue
                val ns = m["namespace"] ?: ""
                val json = try { JSONObject(payload) } catch (_: Exception) { continue }
                if (ns == NS_HEARTBEAT && json.optString("type") == "PING") {
                    send(NS_HEARTBEAT, m["source"] ?: RECEIVER, JSONObject().put("type", "PONG"))
                    continue
                }
                if (json.optString("type") == "RECEIVER_STATUS") lastReceiverStatus = json
                val rid = json.optInt("requestId", 0)
                if (rid != 0) pending[rid]?.let { it.second[0] = json; it.first.countDown() }
            }
        } catch (_: Exception) {
        } finally {
            closed = true
            pending.values.forEach { it.first.countDown() }
        }
    }

    private fun pingLoop() {
        while (!closed) {
            try {
                Thread.sleep(5000)
                send(NS_HEARTBEAT, RECEIVER, JSONObject().put("type", "PING"))
            } catch (_: Exception) { break }
        }
    }

    companion object {
        const val APP_ID = "CC1AD845" // 기본 미디어 수신기
        private const val SENDER = "sender-0"
        private const val RECEIVER = "receiver-0"
        private const val NS_CONN = "urn:x-cast:com.google.cast.tp.connection"
        private const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
        private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"

        fun connect(host: String, port: Int, timeoutMs: Int = 4000): CastClient {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
                override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            })
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustAll, SecureRandom())
            val raw = java.net.Socket()
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            val s = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            s.soTimeout = 0
            s.startHandshake()
            return CastClient(s)
        }

        // CastMessage protobuf 직접 인코딩
        private fun encode(src: String, dst: String, ns: String, payload: String): ByteArray {
            val b = ByteArrayOutputStream()
            fun varint(v0: Long) {
                var v = v0
                while (true) {
                    if (v and 0x7F.inv().toLong() == 0L) { b.write(v.toInt()); return }
                    b.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7
                }
            }
            fun str(field: Int, s: String) {
                val bytes = s.toByteArray(Charsets.UTF_8)
                varint(((field shl 3) or 2).toLong()); varint(bytes.size.toLong()); b.write(bytes)
            }
            varint((1 shl 3).toLong()); varint(0) // protocol_version
            str(2, src); str(3, dst); str(4, ns)
            varint((5 shl 3).toLong()); varint(0) // payload_type STRING
            str(6, payload)
            return b.toByteArray()
        }

        private fun decode(buf: ByteArray): Map<String, String> {
            val r = HashMap<String, String>()
            var i = 0
            fun varint(): Long {
                var shift = 0; var res = 0L
                while (i < buf.size) {
                    val c = buf[i++].toInt() and 0xff
                    res = res or ((c and 0x7f).toLong() shl shift)
                    if (c and 0x80 == 0) break
                    shift += 7
                }
                return res
            }
            while (i < buf.size) {
                val tag = varint().toInt()
                val field = tag ushr 3
                when (tag and 7) {
                    0 -> varint()
                    2 -> {
                        val len = varint().toInt()
                        val s = String(buf, i, len, Charsets.UTF_8); i += len
                        when (field) {
                            2 -> r["source"] = s
                            3 -> r["dest"] = s
                            4 -> r["namespace"] = s
                            6 -> r["payload"] = s
                        }
                    }
                    else -> return r
                }
            }
            return r
        }
    }
}
