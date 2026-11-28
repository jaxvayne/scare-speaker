package com.scarespeaker

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        try { nm.deleteNotificationChannel("scare_status") } catch (_: Exception) {}
        nm.createNotificationChannel(
            // 기본 중요도(소리·진동 없음): 잠금화면과 AOD에 아이콘이 보이도록
            NotificationChannel(CHANNEL, "이놈아저씨 작동 상태", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
        Dedup.start(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                if (started++ == 0) opened = true
            }
            override fun onActivityStopped(a: android.app.Activity) { started-- }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
    }

    companion object {
        private var started = 0
        private var opened = false

        /** 앱이 (백그라운드에서) 새로 열렸으면 true, 한 번만 */
        fun consumeOpened(): Boolean { val o = opened; opened = false; return o }

        const val CHANNEL = "scare_status_v2"
        lateinit var instance: App
            private set
    }
}

/** 진단용 기록. 설정 화면의 '진단 기록'에서 볼 수 있다. */
object AppLog {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.KOREA)

    @Synchronized
    fun d(msg: String) {
        android.util.Log.d("ScareSpeaker", msg)
        lines.addLast("${fmt.format(Date())} $msg")
        while (lines.size > 300) lines.removeFirst()
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n")
}

/** label: 앱에 보이는 이름, call: 대사 속 호칭 */
enum class Role(val label: String, private val fixedCall: String) {
    DAD("아빠", "아빠"), MOM("엄마", "엄마"), GRANDMA("할머니", "할머니"), OTHER("다른 사람", "어른"), CUSTOM("직접 입력", "");
    /** 대사 속 호칭 */
    val call: String get() = if (this == CUSTOM) Prefs.customCall.ifBlank { "어른" } else fixedCall
    /** 화면 표시용 */
    val shown: String get() = if (this == CUSTOM) "직접 입력: $call" else label
}
enum class Target(val label: String) { SPEAKER("스피커 1"), STANBYME("스피커 2"), BOTH("둘 다") }
/** 출력 방식: 폰 스피커 / 블루투스 스피커 / Wi-Fi 기기 (하나만 사용) */
enum class Output(val label: String) { PHONE("폰 스피커"), BT("블루투스 스피커"), WIFI("Wi-Fi 기기") }
enum class DedupMode(val label: String) { ANY("어떤 소리든 막기"), SAME("같은 소리만 막기") }
enum class TestSound(val label: String) { COUNT("숫자 세기"), MUSIC("잔잔한 음악") }

/**
 * 앱 설정. 기본값은 여기서 정하고, 테스트로 정한 값은 다음 업데이트에서 기본값으로 바꾼다.
 */
object Prefs {
    lateinit var sp: SharedPreferences
        private set

    fun init(c: Context) {
        sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!sp.contains("deviceId")) sp.edit().putString("deviceId", UUID.randomUUID().toString()).apply()
        migrateSlots()
    }

    val deviceId: String get() = sp.getString("deviceId", "")!!

    /** 1.0.21 이전 설정(LG 스피커/스탠바이미)을 스피커 1/2로 옮김 */
    private fun migrateSlots() {
        if (sp.getBoolean("slotsMigrated", false)) return
        val e = sp.edit()
        if (sp.contains("castName") || sp.contains("castHost")) {
            e.putString("s1Kind", "cast")
            sp.getString("castName", null)?.let { e.putString("s1Name", it) }
            sp.getString("castHost", null)?.let { e.putString("s1Host", it) }
            if (sp.contains("castPort")) e.putInt("s1Port", sp.getInt("castPort", 8009))
        }
        if (sp.contains("castVolume")) e.putInt("s1Vol", Math.round(sp.getFloat("castVolume", 0.13f) * 100))
        if (sp.contains("dlnaName") || sp.contains("dlnaLocation")) {
            e.putString("s2Kind", "dlna")
            sp.getString("dlnaName", null)?.let { e.putString("s2Name", it) }
            sp.getString("dlnaLocation", null)?.let { loc ->
                e.putString("s2Loc", loc)
                try { e.putString("s2Host", java.net.URL(loc).host) } catch (_: Exception) {}
            }
        }
        if (sp.contains("dlnaVolume")) e.putInt("s2Vol", sp.getInt("dlnaVolume", 13))
        sp.getString("tvCastHost", null)?.takeIf { it.isNotEmpty() }?.let { e.putString("s2CHost", it); e.putInt("s2CPort", sp.getInt("tvCastPort", 8009)) }
        // 예전 수동 지연은 자동 보정의 시작값으로 (수동 값은 미세 조정용 0부터)
        if (sp.contains("dlnaDelayMs")) { e.putInt("autoSyncMs", sp.getInt("dlnaDelayMs", 0)); e.putInt("s2Delay", 0) }
        e.putBoolean("slotsMigrated", true).apply()
    }

    /** 스피커 1/2 (같은 Wi-Fi의 아무 기기: 구글 캐스트 또는 DLNA TV) */
    class Slot(val n: Int) {
        private fun k(x: String) = "s$n$x"
        private val sp get() = Prefs.sp
        /** cast | dlna | "" (선택 안 됨) */
        var kind: String
            get() = sp.getString(k("Kind"), Rec.s(k("Kind"), ""))!!
            set(v) = sp.edit().putString(k("Kind"), v).apply()
        var name: String
            get() = sp.getString(k("Name"), Rec.s(k("Name"), ""))!!
            set(v) = sp.edit().putString(k("Name"), v).apply()
        /** 기기 IP */
        var host: String
            get() = sp.getString(k("Host"), "")!!
            set(v) = sp.edit().putString(k("Host"), v).apply()
        /** 캐스트 포트 */
        var port: Int
            get() = sp.getInt(k("Port"), 8009)
            set(v) = sp.edit().putInt(k("Port"), v).apply()
        /** DLNA 기기 설명 주소 */
        var loc: String
            get() = sp.getString(k("Loc"), "")!!
            set(v) = sp.edit().putString(k("Loc"), v).apply()
        /** 재생 음량 % (0~100) */
        var vol: Int
            get() = sp.getInt(k("Vol"), Rec.i(k("Vol"), 13))
            set(v) = sp.edit().putInt(k("Vol"), v.coerceIn(0, 100)).apply()
        /** TV 고유 주소 (원격 켜기용) */
        var mac: String
            get() = sp.getString(k("Mac"), "")!!
            set(v) = sp.edit().putString(k("Mac"), v.trim().uppercase()).apply()
        /** lg | samsung | "" */
        var brand: String
            get() = sp.getString(k("Brand"), "")!!
            set(v) = sp.edit().putString(k("Brand"), v).apply()
        /** LG TV 연결 승인 키 / 삼성 토큰 */
        var tvKey: String
            get() = sp.getString(k("TvKey"), "")!!
            set(v) = sp.edit().putString(k("TvKey"), v).apply()
        /** DLNA TV의 음량 조절용 캐스트 주소 (스탠바이미처럼 크롬캐스트 내장 TV) */
        var cHost: String
            get() = sp.getString(k("CHost"), "")!!
            set(v) = sp.edit().putString(k("CHost"), v).apply()
        var cPort: Int
            get() = sp.getInt(k("CPort"), 8009)
            set(v) = sp.edit().putInt(k("CPort"), v).apply()
        val label: String get() = "스피커 $n"
        val isTv: Boolean get() = kind == "dlna" || name.contains("TV", true) || name.contains("webOS", true)
        val isSet: Boolean get() = kind.isNotEmpty() && (name.isNotEmpty() || host.isNotEmpty())
    }
    val slot1 = Slot(1)
    val slot2 = Slot(2)
    fun slot(n: Int) = if (n == 1) slot1 else slot2

    /** 둘 다 재생할 때 스피커 2를 늦게(+)/일찍(-) 시작 (수동 미세 조정) */
    var s2Delay: Int
        get() = sp.getInt("s2Delay", Rec.i("s2Delay", 0))
        set(v) = sp.edit().putInt("s2Delay", v.coerceIn(-3000, 3000)).apply()
    /** 싱크 자동 보정 */
    var autoSync: Boolean
        get() = sp.getBoolean("autoSync", Rec.b("autoSync", true))
        set(v) = sp.edit().putBoolean("autoSync", v).apply()
    /** 자동 보정으로 배운 값 (ms) */
    var autoSyncMs: Int
        get() = sp.getInt("autoSyncMs", Rec.i("autoSyncMs", 0))
        set(v) = sp.edit().putInt("autoSyncMs", v.coerceIn(-2500, 2500)).apply()
    /** 블루투스 기기와 같은 기기인 스피커 번호 (0: 자동으로 이름 비교) */
    var btLink: Int
        get() = sp.getInt("btLink", 0)
        set(v) = sp.edit().putInt("btLink", v).apply()
    /** 블루투스 보정 % (같은 기기 음량 공유 때) */
    var btOffset: Int
        get() = sp.getInt("btOffset", 0)
        set(v) = sp.edit().putInt("btOffset", v.coerceIn(-50, 50)).apply()
    /** 직접 입력 호칭 */
    var customCall: String
        get() = sp.getString("customCall", "")!!
        set(v) = sp.edit().putString("customCall", v.trim()).apply()
    /** 실험 기능: 앱이 깨운 사운드바를 끝날 때 완전히 끄기 */
    var expSoundbarOff: Boolean
        get() = sp.getBoolean("expSoundbarOff", true)
        set(v) = sp.edit().putBoolean("expSoundbarOff", v).apply()
    /** 기기를 다시 찾은 횟수 (고정 IP 안내용) */
    var rediscoverCount: Int
        get() = sp.getInt("rediscoverCount", 0)
        set(v) = sp.edit().putInt("rediscoverCount", v).apply()
    var hideFixedIpTip: Boolean
        get() = sp.getBoolean("hideFixedIpTip", false)
        set(v) = sp.edit().putBoolean("hideFixedIpTip", v).apply()

    var roleChosen: Boolean
        get() = sp.getBoolean("roleChosen", false)
        set(v) = sp.edit().putBoolean("roleChosen", v).apply()

    var role: Role
        get() = try { Role.valueOf(sp.getString("role", Role.DAD.name)!!) } catch (_: Exception) { Role.DAD }
        set(v) = sp.edit().putString("role", v.name).apply()

    var name1: String
        get() = sp.getString("name1", Rec.s("name1", "연우"))!!
        set(v) = sp.edit().putString("name1", v.trim()).apply()

    var name2: String
        get() = sp.getString("name2", Rec.s("name2", "건우"))!!
        set(v) = sp.edit().putString("name2", v.trim()).apply()

    /** 음성 인식이 이름을 다르게 적을 때 쓰는 말 (쉼표로) */
    var name1Alias: String
        get() = sp.getString("name1Alias", Rec.s("name1Alias", ""))!!
        set(v) = sp.edit().putString("name1Alias", v.trim()).apply()
    var name2Alias: String
        get() = sp.getString("name2Alias", Rec.s("name2Alias", ""))!!
        set(v) = sp.edit().putString("name2Alias", v.trim()).apply()

    /** 대표 폰: Wi-Fi가 없을 때 이 폰만 음성에 반응 (각자 설정, 공유 안 함) */
    var leaderPhone: Boolean
        get() = sp.getBoolean("leaderPhone", false)
        set(v) = sp.edit().putBoolean("leaderPhone", v).apply()

    var target: Target
        get() = Target.valueOf(sp.getString("target", Rec.s("target", Target.SPEAKER.name))!!)
        set(v) = sp.edit().putString("target", v.name).apply()

    var restoreVolume: Boolean
        get() = sp.getBoolean("restoreVolume", Rec.b("restoreVolume", true))
        set(v) = sp.edit().putBoolean("restoreVolume", v).apply()

    var effects: Boolean
        get() = sp.getBoolean("effects", Rec.b("effects", true))
        set(v) = sp.edit().putBoolean("effects", v).apply()

    var dedupMode: DedupMode
        get() = DedupMode.valueOf(sp.getString("dedupMode", Rec.s("dedupMode", DedupMode.ANY.name))!!)
        set(v) = sp.edit().putString("dedupMode", v.name).apply()

    var testMode: Boolean
        get() = sp.getBoolean("testMode", false)
        set(v) = sp.edit().putBoolean("testMode", v).apply()

    var testSound: TestSound
        get() = TestSound.valueOf(sp.getString("testSound", Rec.s("testSound", TestSound.COUNT.name))!!)
        set(v) = sp.edit().putString("testSound", v.name).apply()

    // ----- 대사별 켜기/끄기 (기본: 모두 켜짐) -----
    var disabledCmds: Set<String>
        get() = sp.getString("disabledCmds", Rec.s("disabledCmds", ""))!!.split(',').filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit().putString("disabledCmds", v.joinToString(",")).apply()
    fun isEnabled(id: String): Boolean = id !in disabledCmds
    fun setEnabled(id: String, on: Boolean) { disabledCmds = if (on) disabledCmds - id else disabledCmds + id }

    // ----- 출력 방식 (동시 사용 안 함) -----
    var output: Output
        get() {
            val v = sp.getString("outputMode", null)
            if (v != null) return try { Output.valueOf(v) } catch (_: Exception) { Output.WIFI }
            // 이전 버전 설정 이어받기
            if (sp.getBoolean("outputBt", false)) return Output.BT
            return try { Output.valueOf(Rec.s("outputMode", Output.WIFI.name)) } catch (_: Exception) { Output.WIFI }
        }
        set(v) = sp.edit().putString("outputMode", v.name).apply()
    val outputBt: Boolean get() = output == Output.BT

    /** 폰 스피커 재생 음량 % (0~100) */
    var phoneVolume: Int
        get() = sp.getInt("phonePct", Rec.i("phonePct", if (sp.contains("phoneVolume")) sp.getInt("phoneVolume", 6) * 100 / 15 else 40))
        set(v) = sp.edit().putInt("phonePct", v.coerceIn(0, 100)).apply()

    /** 집 Wi-Fi 이름들 (이 Wi-Fi에서만 Wi-Fi 기기로 재생) */
    var homeSsids: Set<String>
        get() = sp.getString("homeSsids", "")!!.split('\n').filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit().putString("homeSsids", v.joinToString("\n")).apply()
    /** 집 Wi-Fi의 네트워크 특징 (위치를 못 읽을 때 집인지 판단용) */
    var homeFingerprints: Set<String>
        get() = sp.getString("homeFps", "")!!.split('\n').filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit().putString("homeFps", v.toList().takeLast(6).joinToString("\n")).apply()
    /** 블루투스 재생 음량 % (0~100) */
    var btVolume: Int
        get() = sp.getInt("btPct", Rec.i("btPct", if (sp.contains("btVolume")) sp.getInt("btVolume", 3) * 100 / 15 else 20))
        set(v) = sp.edit().putInt("btPct", v.coerceIn(0, 100)).apply()
    var btName: String
        get() = sp.getString("btName", "")!!
        set(v) = sp.edit().putString("btName", v).apply()

    // ----- 업데이트 안내 -----
    var lastSeenVersion: Int
        get() = sp.getInt("lastSeenVersion", 0)
        set(v) = sp.edit().putInt("lastSeenVersion", v).apply()
    var hideWhatsNew: Boolean
        get() = sp.getBoolean("hideWhatsNew", false)
        set(v) = sp.edit().putBoolean("hideWhatsNew", v).apply()

    /** 기기 안 음성 인식 사용 (유튜브 멈춤 줄이기) */
    var onDeviceStt: Boolean
        get() = sp.getBoolean("onDeviceStt", Rec.b("onDeviceStt", true))
        set(v) = sp.edit().putBoolean("onDeviceStt", v).apply()

    var muteBeep: Boolean
        get() = sp.getBoolean("muteBeep", Rec.b("muteBeep", true))
        set(v) = sp.edit().putBoolean("muteBeep", v).apply()

    /** 마지막으로 음성 파일을 만든 설정. 바뀌면 다시 만든다. */
    var clipsSignature: String
        get() = sp.getString("clipsSig", "")!!
        set(v) = sp.edit().putString("clipsSig", v).apply()

    var style: Style
        get() = try { Style.valueOf(sp.getString("style", Rec.s("style", Style.GIANT.name))!!) } catch (_: Exception) { Style.GIANT }
        set(v) = sp.edit().putString("style", v.name).apply()
    var ttsEngine: String
        get() = sp.getString("ttsEngine", Rec.s("ttsEngine", ""))!!
        set(v) = sp.edit().putString("ttsEngine", v).apply()
    var ttsVoice: String
        get() = sp.getString("ttsVoice", Rec.s("ttsVoice", ""))!!
        set(v) = sp.edit().putString("ttsVoice", v).apply()

    /** 앱을 열면 음성 인식 자동 켜기 (빅스비 "이놈아저씨 열어줘"로 켜기) */
    var autoListenOnOpen: Boolean
        get() = sp.getBoolean("autoListenOnOpen", Rec.b("autoListenOnOpen", true))
        set(v) = sp.edit().putBoolean("autoListenOnOpen", v).apply()

    /** 음성 인식 켤 때 기기 자동 준비 (끄면 '기기 준비' 버튼으로만) */
    var autoPrepare: Boolean
        get() = sp.getBoolean("autoPrepare", Rec.b("autoPrepare", true))
        set(v) = sp.edit().putBoolean("autoPrepare", v).apply()

    /** 명령이 없으면 음성 인식 자동 꺼짐 (분) */
    var autoOffMin: Int
        get() = sp.getInt("autoOffMin", 15)
        set(v) = sp.edit().putInt("autoOffMin", v).apply()

    // ----- 예약 -----
    var scheduleOn: Boolean
        get() = sp.getBoolean("scheduleOn", Rec.b("scheduleOn", false))
        set(v) = sp.edit().putBoolean("scheduleOn", v).apply()
    var scheduleMinute: Int // 하루 중 분 (21:00 = 1260)
        get() = sp.getInt("scheduleMinute", Rec.i("scheduleMinute", 21 * 60))
        set(v) = sp.edit().putInt("scheduleMinute", v).apply()
    /** 요일 비트 (월=1, 화=2, ... 일=64) */
    var scheduleDays: Int
        get() = sp.getInt("scheduleDays", Rec.i("scheduleDays", 127))
        set(v) = sp.edit().putInt("scheduleDays", v).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("lastUpdateCheck", 0)
        set(v) = sp.edit().putLong("lastUpdateCheck", v).apply()

    fun currentSignature(): String = "v${Scenario.version}|$customCall|$name1|$name2|$effects|${style.name}|$ttsEngine|$ttsVoice"

    // ---------------- 설정 공유 ----------------

    /** 가족끼리 공유하는 설정 (사용자·대표 폰은 제외) */
    val SHARED_KEYS: List<String> = listOf(
        "name1", "name2", "name1Alias", "name2Alias", "target",
        "s2Delay", "autoSync", "autoSyncMs", "restoreVolume", "effects", "dedupMode", "testSound", "muteBeep",
        "style", "ttsEngine", "ttsVoice", "autoListenOnOpen", "scheduleOn", "scheduleMinute", "scheduleDays",
        "autoPrepare", "disabledCmds", "outputMode", "btPct", "phonePct", "homeSsids", "homeFps",
        "btLink", "btOffset", "expSoundbarOff", "onDeviceStt",
    ) + listOf(1, 2).flatMap { n -> listOf("Kind", "Name", "Host", "Port", "Loc", "Vol", "Mac", "Brand", "TvKey").map { "s$n$it" } }

    private val LEGACY_KEYS = listOf("castName", "castHost", "castPort", "dlnaName", "dlnaLocation", "dlnaVolume", "dlnaDelayMs", "tvCastHost", "tvCastPort")

    fun exportJson(): org.json.JSONObject {
        val j = org.json.JSONObject()
        val all = sp.all
        for (k in SHARED_KEYS) all[k]?.let { j.put(k, it) }
        // 아직 바꾸지 않은 값은 지금 쓰는 값으로
        j.put("name1", name1).put("name2", name2).put("target", target.name).put("outputMode", output.name)
            .put("style", style.name).put("ttsVoice", ttsVoice)
        for (n in 1..2) { val sl = slot(n); j.put("s${n}Kind", sl.kind).put("s${n}Name", sl.name).put("s${n}Vol", sl.vol) }
        return j
    }

    private const val CODE_PREFIX = "이놈아저씨설정:"

    fun exportCode(): String = CODE_PREFIX + android.util.Base64.encodeToString(
        exportJson().toString().toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)

    /** 공유받은 설정 코드 적용. 성공하면 true */
    fun importCode(code: String): Boolean {
        val raw = code.trim().substringAfter(CODE_PREFIX).trim().filterNot { it.isWhitespace() }
        val j = try {
            org.json.JSONObject(String(android.util.Base64.decode(raw, android.util.Base64.DEFAULT), Charsets.UTF_8))
        } catch (_: Exception) { return false }
        applyJson(j)
        return true
    }

    fun applyJson(j: org.json.JSONObject) {
        val e = sp.edit()
        fun put(k: String, v: Any?) {
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putInt(k, v.toInt())
                is Double -> if (k == "castVolume") e.putFloat(k, v.toFloat()) else e.putInt(k, Math.round(v).toInt())
                is String -> e.putString(k, v)
            }
        }
        for (k in SHARED_KEYS) if (j.has(k)) put(k, j.get(k))
        // 예전 버전 코드 (LG 스피커/스탠바이미)
        val legacy = !j.has("s1Kind") && !j.has("s2Kind") && LEGACY_KEYS.any { j.has(it) }
        if (legacy) {
            for (k in LEGACY_KEYS + "castVolume") if (j.has(k)) put(k, j.get(k))
            if (j.has("outputBt") && j.optBoolean("outputBt")) e.putString("outputMode", "BT")
            if (j.has("btVolume")) e.putInt("btPct", j.optInt("btVolume") * 100 / 15)
            if (j.has("phoneVolume")) e.putInt("phonePct", j.optInt("phoneVolume") * 100 / 15)
            e.putBoolean("slotsMigrated", false)
        }
        e.apply()
        if (legacy) migrateSlots()
    }

    /** 추천 설정으로 맞추기: 공유 설정을 지워서 앱에 들어 있는 추천값을 쓰게 함 */
    fun resetToRecommended() {
        val e = sp.edit()
        for (k in SHARED_KEYS) e.remove(k)
        e.apply()
    }
}

/** 앱에 들어 있는 추천 설정 (assets/recommended.json). 업데이트로 바뀜 */
object Rec {
    private val j: org.json.JSONObject by lazy {
        try { org.json.JSONObject(App.instance.assets.open("recommended.json").bufferedReader().readText()) }
        catch (_: Exception) { org.json.JSONObject() }
    }
    fun s(k: String, d: String): String = if (j.has(k)) j.optString(k, d) else d
    fun i(k: String, d: Int): Int = if (j.has(k)) j.optInt(k, d) else d
    fun f(k: String, d: Float): Float = if (j.has(k)) j.optDouble(k, d.toDouble()).toFloat() else d
    fun b(k: String, d: Boolean): Boolean = if (j.has(k)) j.optBoolean(k, d) else d
}
