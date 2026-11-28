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
enum class Role(val label: String, val call: String) { DAD("아빠", "아빠"), MOM("엄마", "엄마"), GRANDMA("할머니", "할머니"), OTHER("다른 사람", "어른") }
enum class Target(val label: String) { SPEAKER("LG 스피커"), STANBYME("스탠바이미"), BOTH("둘 다") }
/** 출력 방식: 폰 스피커 / 블루투스 스피커 / Wi-Fi 기기 (하나만 사용) */
enum class Output(val label: String) { PHONE("폰 스피커"), BT("블루투스 스피커"), WIFI("Wi-Fi 기기") }
enum class DedupMode(val label: String) { ANY("어떤 소리든 막기"), SAME("같은 소리만 막기") }
enum class TestSound(val label: String) { COUNT("숫자 세기"), MUSIC("잔잔한 음악") }

/**
 * 앱 설정. 기본값은 여기서 정하고, 테스트로 정한 값은 다음 업데이트에서 기본값으로 바꾼다.
 */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!sp.contains("deviceId")) sp.edit().putString("deviceId", UUID.randomUUID().toString()).apply()
    }

    val deviceId: String get() = sp.getString("deviceId", "")!!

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

    // ----- 스피커(크롬캐스트) -----
    var castName: String
        get() = sp.getString("castName", Rec.s("castName", ""))!!
        set(v) = sp.edit().putString("castName", v).apply()
    var castHost: String
        get() = sp.getString("castHost", Rec.s("castHost", ""))!!
        set(v) = sp.edit().putString("castHost", v).apply()
    var castPort: Int
        get() = sp.getInt("castPort", Rec.i("castPort", 8009))
        set(v) = sp.edit().putInt("castPort", v).apply()
    /** 재생할 때 맞출 음량 (0.0~1.0) */
    var castVolume: Double
        get() = sp.getFloat("castVolume", Rec.f("castVolume", 0.12f)).toDouble()
        set(v) = sp.edit().putFloat("castVolume", v.coerceIn(0.0, 1.0).toFloat()).apply()
    /** 기기가 알려주는 최소 단위 */
    var castStep: Double
        get() = sp.getFloat("castStep", Rec.f("castStep", 0.02f)).toDouble()
        set(v) = sp.edit().putFloat("castStep", v.toFloat()).apply()

    // ----- 스탠바이미(DLNA) -----
    var dlnaName: String
        get() = sp.getString("dlnaName", Rec.s("dlnaName", ""))!!
        set(v) = sp.edit().putString("dlnaName", v).apply()
    var dlnaLocation: String
        get() = sp.getString("dlnaLocation", Rec.s("dlnaLocation", ""))!!
        set(v) = sp.edit().putString("dlnaLocation", v).apply()
    var tvCastHost: String
        get() = sp.getString("tvCastHost", Rec.s("tvCastHost", ""))!!
        set(v) = sp.edit().putString("tvCastHost", v).apply()
    var tvCastPort: Int
        get() = sp.getInt("tvCastPort", Rec.i("tvCastPort", 8009))
        set(v) = sp.edit().putInt("tvCastPort", v).apply()
    /** 재생할 때 맞출 음량 (0~100, 1단위) */
    var dlnaVolume: Int
        get() = sp.getInt("dlnaVolume", Rec.i("dlnaVolume", 12))
        set(v) = sp.edit().putInt("dlnaVolume", v.coerceIn(0, 100)).apply()
    /** 스탠바이미를 늦게(+) / 일찍(-) 시작하는 시간(ms) */
    var dlnaDelayMs: Int
        get() = sp.getInt("dlnaDelayMs", Rec.i("dlnaDelayMs", 0))
        set(v) = sp.edit().putInt("dlnaDelayMs", v.coerceIn(-3000, 3000)).apply()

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

    /** 폰 스피커 재생 음량 (폰 미디어 음량 단계) */
    var phoneVolume: Int
        get() = sp.getInt("phoneVolume", Rec.i("phoneVolume", 6))
        set(v) = sp.edit().putInt("phoneVolume", v.coerceAtLeast(0)).apply()

    /** 집 Wi-Fi 이름들 (이 Wi-Fi에서만 Wi-Fi 기기로 재생) */
    var homeSsids: Set<String>
        get() = sp.getString("homeSsids", "")!!.split('\n').filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit().putString("homeSsids", v.joinToString("\n")).apply()
    /** 집 Wi-Fi의 네트워크 특징 (위치를 못 읽을 때 집인지 판단용) */
    var homeFingerprints: Set<String>
        get() = sp.getString("homeFps", "")!!.split('\n').filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit().putString("homeFps", v.toList().takeLast(6).joinToString("\n")).apply()
    /** 블루투스 재생 음량 (폰 미디어 음량 단계) */
    var btVolume: Int
        get() = sp.getInt("btVolume", Rec.i("btVolume", 5))
        set(v) = sp.edit().putInt("btVolume", v.coerceAtLeast(0)).apply()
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

    fun currentSignature(): String = "v${Scenario.version}|$name1|$name2|$effects|${style.name}|$ttsEngine|$ttsVoice"

    // ---------------- 설정 공유 ----------------

    /** 가족끼리 공유하는 설정 (사용자 호칭은 제외) */
    val SHARED_KEYS = listOf(
        "name1", "name2", "target", "castName", "castHost", "castPort", "castVolume", "castStep",
        "dlnaName", "dlnaLocation", "tvCastHost", "tvCastPort", "dlnaVolume", "dlnaDelayMs",
        "restoreVolume", "effects", "dedupMode", "testSound", "muteBeep", "style", "ttsEngine", "ttsVoice",
        "autoListenOnOpen", "scheduleOn", "scheduleMinute", "scheduleDays", "autoPrepare",
        "name1Alias", "name2Alias", "disabledCmds", "outputMode", "outputBt", "btVolume", "phoneVolume", "homeSsids", "homeFps",
    )

    fun exportJson(): org.json.JSONObject = org.json.JSONObject()
        .put("name1", name1).put("name2", name2).put("target", target.name)
        .put("castName", castName).put("castHost", castHost).put("castPort", castPort)
        .put("castVolume", castVolume).put("castStep", castStep)
        .put("dlnaName", dlnaName).put("dlnaLocation", dlnaLocation)
        .put("tvCastHost", tvCastHost).put("tvCastPort", tvCastPort)
        .put("dlnaVolume", dlnaVolume).put("dlnaDelayMs", dlnaDelayMs)
        .put("restoreVolume", restoreVolume).put("effects", effects).put("dedupMode", dedupMode.name)
        .put("testSound", testSound.name).put("muteBeep", muteBeep).put("style", style.name)
        .put("ttsEngine", ttsEngine).put("ttsVoice", ttsVoice).put("autoListenOnOpen", autoListenOnOpen)
        .put("scheduleOn", scheduleOn).put("scheduleMinute", scheduleMinute).put("scheduleDays", scheduleDays)
        .put("autoPrepare", autoPrepare).put("name1Alias", name1Alias).put("name2Alias", name2Alias)
        .put("disabledCmds", disabledCmds.joinToString(",")).put("outputMode", output.name).put("btVolume", btVolume)
        .put("phoneVolume", phoneVolume).put("homeSsids", homeSsids.joinToString("\n"))
        .put("homeFps", homeFingerprints.joinToString("\n"))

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
        fun has(k: String) = j.has(k)
        if (has("name1")) name1 = j.getString("name1")
        if (has("name2")) name2 = j.getString("name2")
        if (has("target")) runCatching { target = Target.valueOf(j.getString("target")) }
        if (has("castName")) castName = j.getString("castName")
        if (has("castHost")) castHost = j.getString("castHost")
        if (has("castPort")) castPort = j.getInt("castPort")
        if (has("castVolume")) castVolume = j.getDouble("castVolume")
        if (has("castStep")) castStep = j.getDouble("castStep")
        if (has("dlnaName")) dlnaName = j.getString("dlnaName")
        if (has("dlnaLocation")) dlnaLocation = j.getString("dlnaLocation")
        if (has("tvCastHost")) tvCastHost = j.getString("tvCastHost")
        if (has("tvCastPort")) tvCastPort = j.getInt("tvCastPort")
        if (has("dlnaVolume")) dlnaVolume = j.getInt("dlnaVolume")
        if (has("dlnaDelayMs")) dlnaDelayMs = j.getInt("dlnaDelayMs")
        if (has("restoreVolume")) restoreVolume = j.getBoolean("restoreVolume")
        if (has("effects")) effects = j.getBoolean("effects")
        if (has("dedupMode")) runCatching { dedupMode = DedupMode.valueOf(j.getString("dedupMode")) }
        if (has("testSound")) runCatching { testSound = TestSound.valueOf(j.getString("testSound")) }
        if (has("muteBeep")) muteBeep = j.getBoolean("muteBeep")
        if (has("style")) runCatching { style = Style.valueOf(j.getString("style")) }
        if (has("ttsEngine")) ttsEngine = j.getString("ttsEngine")
        if (has("ttsVoice")) ttsVoice = j.getString("ttsVoice")
        if (has("autoListenOnOpen")) autoListenOnOpen = j.getBoolean("autoListenOnOpen")
        if (has("scheduleOn")) scheduleOn = j.getBoolean("scheduleOn")
        if (has("scheduleMinute")) scheduleMinute = j.getInt("scheduleMinute")
        if (has("scheduleDays")) scheduleDays = j.getInt("scheduleDays")
        if (has("autoPrepare")) autoPrepare = j.getBoolean("autoPrepare")
        if (has("name1Alias")) name1Alias = j.getString("name1Alias")
        if (has("name2Alias")) name2Alias = j.getString("name2Alias")
        if (has("disabledCmds")) disabledCmds = j.getString("disabledCmds").split(',').filter { it.isNotBlank() }.toSet()
        if (has("outputMode")) runCatching { output = Output.valueOf(j.getString("outputMode")) }
        else if (has("outputBt") && j.getBoolean("outputBt")) output = Output.BT
        if (has("phoneVolume")) phoneVolume = j.getInt("phoneVolume")
        if (has("homeSsids")) homeSsids = j.getString("homeSsids").split('\n').filter { it.isNotBlank() }.toSet()
        if (has("homeFps")) homeFingerprints = j.getString("homeFps").split('\n').filter { it.isNotBlank() }.toSet()
        if (has("btVolume")) btVolume = j.getInt("btVolume")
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
