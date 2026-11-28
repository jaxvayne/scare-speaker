package com.scarespeaker

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** 스피커 1/2(Wi-Fi), 폰 스피커, 블루투스 재생. 음량 맞추고 원래대로 되돌리기 */
object Player {
    private val exec = Executors.newCachedThreadPool()
    private val generation = AtomicInteger(0)

    @Volatile var playing = false; private set
    @Volatile var playingTitle = ""; private set

    /** 마지막 실패 이유 (화면 안내용)와 바로 갈 설정 */
    @Volatile var lastError = ""
    @Volatile var lastFix = Fix.NONE

    private fun fail(msg: String, fix: Fix) { if (lastError.isEmpty()) { lastError = msg; lastFix = fix } }

    /** 재생 중인 Wi-Fi 기기 */
    private class Dev(val n: Int) {
        val slot: Prefs.Slot get() = Prefs.slot(n)
        /** 캐스트 기기면 재생용, DLNA TV면 음량 조절용 */
        @Volatile var cast: CastClient? = null
        @Volatile var dlna: DlnaClient.Desc? = null
        /** 음량 조절 방법: cast | lg | dlna | "" */
        @Volatile var volVia = ""
        fun close() { try { cast?.close() } catch (_: Exception) {}; cast = null }
    }

    private val active = arrayOfNulls<Dev>(3)
    /** 재생 전 원래 음량 % (연속 재생이면 처음 것을 유지) */
    private val saved = arrayOfNulls<Int>(3)
    /** 앱이 대기 상태에서 깨운 캐스트 기기 */
    private val woke = BooleanArray(3)
    /** 앱이 원격으로 켠 TV */
    private val wokeTv = BooleanArray(3)

    init {
        Dedup.onRemoteTakeover = { saved[1] = null; saved[2] = null }
    }

    fun slotsFor(t: Target): List<Int> = when (t) { Target.SPEAKER -> listOf(1); Target.STANBYME -> listOf(2); Target.BOTH -> listOf(1, 2) }
    private fun targets() = slotsFor(Prefs.target).filter { Prefs.slot(it).isSet }
    private fun label(n: Int): String { val s = Prefs.slot(n); return if (s.name.isNotEmpty()) "스피커 $n(${s.name})" else "스피커 $n" }

    // ================= 재생 =================

    /**
     * 재생 시작. 기기 연결까지 기다린 뒤 돌아온다. 끝나면 onFinished가 불린다.
     * @return 한 기기라도 재생을 시작했으면 true
     */
    fun start(ctx: Context, file: File, title: String, key: String, onFinished: () -> Unit): Boolean {
        lastError = ""; lastFix = Fix.NONE
        if (Prefs.output != Output.WIFI) return startLocal(ctx, file, title, key, onFinished, Prefs.output == Output.BT)
        SoundServer.ensure(Scenario.clipsDir(ctx))
        if (!atHome()) {
            AppLog.d("재생 안 함: $homeReason")
            fail(homeReason, Fix.forHome(ctx, homeReason))
            return false
        }
        val want = slotsFor(Prefs.target)
        val use = want.filter { Prefs.slot(it).isSet }
        if (use.isEmpty()) {
            fail("설정에서 ${want.joinToString(", ") { "스피커 $it" }}를 먼저 골라 주세요", Fix.WIFI_DEV)
            AppLog.d("재생 안 함: 기기가 선택되지 않음")
            return false
        }
        val url = SoundServer.urlFor(file) ?: run { AppLog.d("Wi-Fi 주소를 찾지 못함"); return false }
        val gen = generation.incrementAndGet()
        val durMs = (Wav.durationSec(file) * 1000).toLong()
        val remote = Dedup.remoteOriginal()
        // 양수: 스피커 2를 늦게, 음수: 스피커 1을 늦게
        val offset = if (use.size == 2) Prefs.s2Delay + (if (Prefs.autoSync) Prefs.autoSyncMs else 0) else 0
        AppLog.d("재생 시작: $title → ${use.joinToString(" + ") { label(it) }} ($url, ${durMs}ms${if (use.size == 2) ", 싱크 ${offset}ms" else ""})")

        // 1단계: 모든 기기가 소리를 받아 준비 → 2단계: 같은 순간에 재생 (싱크 맞추기)
        val ready = java.util.concurrent.CountDownLatch(use.size)
        val jobs: Map<Int, Future<Boolean>> = use.associateWith { n ->
            exec.submit<Boolean> {
                val ok = try {
                    prepare(ctx, n, url, title, remote?.let { if (n == 1) it.first else it.second }?.takeIf { it >= 0 })
                } catch (e: Exception) {
                    AppLog.d("${label(n)} 준비 실패: ${e.message}"); false
                } finally { ready.countDown() }
                if (!ok) return@submit false
                ready.await(20, TimeUnit.SECONDS)
                if (generation.get() != gen) return@submit false
                val wait = if (n == 1 && offset < 0) -offset else if (n == 2 && offset > 0) offset else 0
                if (wait > 0) Thread.sleep(wait.toLong())
                AppLog.d("${label(n)} ▶ 재생 명령")
                play(n)
            }
        }
        val results = jobs.mapValues { (n, f) ->
            try { f.get(70, TimeUnit.SECONDS) } catch (e: Exception) { AppLog.d("${label(n)} 재생 실패: ${e.cause?.message ?: e.message}"); false }
        }
        for ((n, ok) in results) AppLog.d("${label(n)}: ${if (ok) "재생됨" else "실패"}")
        if (results.values.none { it }) {
            if (generation.get() == gen) playing = false
            if (lastError.isEmpty()) fail("기기에서 재생하지 못했어요. 기기 전원과 Wi-Fi를 확인해 주세요", Fix.WIFI_DEV)
            return false
        }
        if (generation.get() != gen) return true

        playing = true
        playingTitle = title
        Dedup.announcePlay(key, durMs + 500, saved[1], saved[2])
        if (use.size == 2 && results.values.all { it } && Prefs.autoSync) exec.execute { measureSync(gen) }

        exec.execute {
            val end = System.currentTimeMillis() + durMs + 1200
            while (System.currentTimeMillis() < end && generation.get() == gen) Thread.sleep(100)
            if (generation.get() == gen) {
                finish(restore = true)
                onFinished()
            }
        }
        return true
    }

    private fun play(n: Int): Boolean {
        val d = active[n] ?: return false
        return if (d.slot.kind == "cast") d.cast?.play() ?: false
        else { DlnaClient.start(d.dlna ?: return false); true }
    }

    /** 바로 멈춤 */
    fun stop(restore: Boolean) {
        generation.incrementAndGet()
        if (localPlayer != null) { localFinish(restore); return }
        stopDevices()
        finish(restore)
    }

    /** 1초 동안 소리를 줄이며 멈춤 (오지 마세요/안녕히 가세요 앞에서 사용) */
    fun fadeOutAndStop() {
        generation.incrementAndGet()
        localPlayer?.let { mp ->
            for (i in 1..5) { try { val k = localGain * (1f - i / 5f); mp.setVolume(k, k) } catch (_: Exception) {}; Thread.sleep(200) }
            localFinish(restore = false)
            return
        }
        val devs = active.filterNotNull()
        for (i in 1..5) {
            val k = 1.0 - i / 5.0
            for (d in devs) try { setVol(d, Math.round(d.slot.vol * k).toInt()) } catch (_: Exception) {}
            Thread.sleep(200)
        }
        stopDevices()
        // 다음 대사를 위해 음량은 되돌리지 않음 (원래 음량은 계속 기억)
        for (n in 1..2) { active[n]?.close(); active[n] = null }
        playing = false
    }

    private fun stopDevices() {
        for (n in targets()) {
            val s = Prefs.slot(n)
            val d = active[n]
            try {
                if (s.kind == "cast") {
                    val c = d?.cast
                    if (c != null && !c.isClosed) c.stopApp()
                    else if (s.host.isNotEmpty()) CastClient.connect(s.host, s.port, 3000).let { it.stopApp(); it.close() }
                } else {
                    val desc = d?.dlna ?: (if (s.loc.isNotEmpty()) DlnaClient.describe(s.loc) else null)
                    desc?.let { try { DlnaClient.stop(it) } catch (_: Exception) {} }
                    val c = d?.cast
                    if (c != null && !c.isClosed) c.stopApp()
                }
            } catch (e: Exception) { AppLog.d("${label(n)} 정지 실패: ${e.message}") }
        }
    }

    private fun finish(restore: Boolean) {
        if (restore && Prefs.restoreVolume) {
            for (n in 1..2) {
                val v = saved[n] ?: continue
                if (v <= 0) continue
                try {
                    val d = active[n] ?: Dev(n).also { reconnectVolume(App.instance, it) }
                    setVol(d, v)
                    if (active[n] == null) d.close()
                    AppLog.d("${label(n)} 음량 되돌림 → $v%")
                } catch (e: Exception) { AppLog.d("${label(n)} 음량 되돌리기 실패: ${e.message}") }
            }
        }
        if (restore) { saved[1] = null; saved[2] = null }
        for (n in 1..2) { active[n]?.close(); active[n] = null }
        playing = false
        playingTitle = ""
    }

    // ================= 기기 준비 =================

    /** 연결, 음량 맞추고, 일시정지 상태로 소리를 받아 둠 */
    private fun prepare(ctx: Context, n: Int, url: String, title: String, remoteOrig: Int?): Boolean {
        val s = Prefs.slot(n)
        val d = Dev(n)
        active[n]?.close()
        active[n] = d
        if (s.kind == "cast") {
            var c = connectCast(ctx, s, 4)
            if (c == null && s.mac.isNotEmpty()) c = wakeAndConnectCast(ctx, n)
            if (c == null) {
                fail("${label(n)}에 연결하지 못했어요. 전원과 Wi-Fi를 확인하거나 설정에서 다시 골라 주세요", Fix.WIFI_DEV)
                return false
            }
            d.cast = c; d.volVia = "cast"
            AppLog.d("${label(n)} 연결됨 (${s.host})")
            try {
                val st = c.getState()
                if (st != null && st.standby == true && !st.appRunning) { woke[n] = true; AppLog.d("${label(n)}가 대기 상태라 깨워서 재생") }
            } catch (_: Exception) {}
            val v = c.getVolume()
            AppLog.d("${label(n)} 음량 읽기: ${v?.let { "${Math.round(it.level * 100)}%" } ?: "응답 없음"}")
            if (v != null && saved[n] == null) saved[n] = remoteOrig ?: Math.round(v.level * 100).toInt()
            c.setVolume(s.vol / 100.0)
            if (!c.load(url, title, autoplay = false)) return false
            Thread.sleep(300) // 버퍼링 여유
            AppLog.d("${label(n)} 준비 완료")
            return true
        }
        // DLNA (TV)
        var desc = dlnaDesc(ctx, s)
        if (desc == null && s.mac.isNotEmpty()) desc = wakeTvDlna(ctx, n)
        if (desc == null) {
            fail("${label(n)}(TV)를 찾지 못했어요. TV가 켜져 있는지 확인해 주세요" +
                if (s.mac.isEmpty()) " (TV 고유 주소를 넣으면 꺼져 있어도 켤 수 있어요)" else "", Fix.WIFI_DEV)
            return false
        }
        d.dlna = desc
        try {
            val v = readVolume(ctx, d)
            AppLog.d("${label(n)} 음량 읽기(${d.volVia.ifEmpty { "-" }}): ${v?.let { "$it%" } ?: "응답 없음"}")
            if (v != null) {
                if (saved[n] == null) saved[n] = remoteOrig ?: v
                setVol(d, s.vol)
            }
        } catch (e: Exception) { AppLog.d("${label(n)} 음량 조절 실패: ${e.message}") }
        for (attempt in 1..2) {
            val dd = d.dlna ?: dlnaDesc(ctx, s) ?: return false
            d.dlna = dd
            try {
                DlnaClient.prepare(dd, url, title)
                AppLog.d("${label(n)} 준비 완료")
                return true
            } catch (e: java.io.IOException) {
                // 공유기를 껐다 켜서 TV 주소가 바뀐 경우: 다시 찾기
                AppLog.d("${label(n)} 연결 실패(${e.message}), 주소 다시 찾는 중")
                DlnaClient.forget(s.loc); s.loc = ""; d.dlna = null
            } catch (e: Exception) {
                AppLog.d("${label(n)} 준비 실패: ${e.message}")
                return false
            }
        }
        return false
    }

    // ================= 음량 =================

    /** 지금 음량 % 읽기 (방법도 정함) */
    private fun readVolume(ctx: Context, d: Dev): Int? {
        val s = d.slot
        if (s.kind == "cast") return d.cast?.getVolume()?.let { Math.round(it.level * 100).toInt() }
        // 1) 크롬캐스트 내장 TV (스탠바이미 등)
        connectCompanion(ctx, s)?.let { c ->
            val v = c.getVolume()
            if (v != null) { d.cast = c; d.volVia = "cast"; return Math.round(v.level * 100).toInt() }
            c.close()
        }
        // 2) LG TV (연결 승인했을 때)
        if (s.brand == "lg" && s.tvKey.isNotEmpty()) TvCtl.lgGetVolume(s)?.let { d.volVia = "lg"; return it }
        // 3) 표준 DLNA 음량
        d.dlna?.let { desc -> try { DlnaClient.getVolume(desc)?.let { d.volVia = "dlna"; return it } } catch (_: Exception) {} }
        return null
    }

    private fun setVol(d: Dev, v: Int) {
        when (d.volVia) {
            "cast" -> d.cast?.setVolume(v / 100.0)
            "lg" -> TvCtl.lgSetVolume(d.slot, v)
            "dlna" -> d.dlna?.let { DlnaClient.setVolume(it, v) }
        }
    }

    /** 재생 끝난 뒤 음량을 되돌리려고 다시 연결 */
    private fun reconnectVolume(ctx: Context, d: Dev) {
        val s = d.slot
        if (s.kind == "cast") {
            if (s.host.isNotEmpty()) { d.cast = CastClient.connect(s.host, s.port, 3000); d.volVia = "cast" }
        } else {
            d.dlna = if (s.loc.isNotEmpty()) DlnaClient.describe(s.loc) else null
            readVolume(ctx, d)
        }
    }

    /** 재생 중이면 바뀐 음량을 바로 적용 */
    fun applyLiveVolume() {
        if (!playing) return
        exec.execute { for (d in active.filterNotNull()) try { setVol(d, d.slot.vol) } catch (_: Exception) {} }
    }

    /** 기기의 지금 음량 읽기 (설정 화면) */
    fun readSlotVolume(ctx: Context, n: Int): Int? {
        val s = Prefs.slot(n)
        if (!s.isSet) return null
        val d = Dev(n)
        return try {
            if (s.kind == "cast") { d.cast = connectCast(ctx, s, 1); d.volVia = "cast" }
            else d.dlna = dlnaDesc(ctx, s)
            readVolume(ctx, d)
        } catch (_: Exception) { null } finally { d.close() }
    }

    // ================= 연결 =================

    @Volatile var homeReason = ""
    /** Wi-Fi 기기 모드: 집 Wi-Fi일 때만 true. 아니면 homeReason에 이유 */
    fun atHome(): Boolean {
        val (ok, why) = HomeNet.check(App.instance)
        homeReason = why
        return ok
    }

    private fun noteMoved(n: Int, old: String, new: String) {
        if (old.isNotEmpty() && old != new) {
            Prefs.rediscoverCount = Prefs.rediscoverCount + 1
            AppLog.d("스피커 $n 주소가 바뀌어 다시 찾음: $old → $new (누적 ${Prefs.rediscoverCount}번)")
        }
    }

    private fun slotNum(s: Prefs.Slot) = if (s === Prefs.slot1) 1 else 2

    fun connectCast(ctx: Context, s: Prefs.Slot, tries: Int): CastClient? {
        if (s.host.isNotEmpty()) {
            // 사운드바는 재생이 끝난 직후 잠깐(20~30초) 응답하지 않을 때가 있어 몇 번 다시 시도
            for (attempt in 1..tries) {
                try {
                    val c = CastClient.connect(s.host, s.port, 3000)
                    if (attempt > 1) AppLog.d("${s.label} 재시도 $attempt 번째에 연결됨")
                    return c
                } catch (e: Exception) {
                    AppLog.d("${s.label} 연결 실패 ($attempt/$tries): ${e.message?.take(60)}")
                    if (attempt < tries) Thread.sleep(2000)
                }
            }
            AppLog.d("${s.label} 저장된 주소로 연결 안 됨, 다시 찾는 중")
        }
        if (s.name.isEmpty() || s.name.startsWith("직접 입력")) return null
        // 등록한 이름의 기기만 사용 (다른 곳의 크롬캐스트로 잘못 나가지 않게)
        val list = Discovery.findCast(ctx)
        val pick = list.firstOrNull { it.name == s.name } ?: run {
            AppLog.d("등록한 ${s.label} '${s.name}'를 찾지 못함 (찾은 기기: ${list.joinToString { it.name }.ifEmpty { "없음" }})")
            fail("등록한 ${s.label} '${s.name}'를 찾지 못했어요. 전원을 확인하거나 설정에서 다시 골라 주세요", Fix.WIFI_DEV)
            return null
        }
        noteMoved(slotNum(s), s.host, pick.host)
        s.host = pick.host; s.port = pick.port
        return try { CastClient.connect(pick.host, pick.port) } catch (e: Exception) { AppLog.d("${s.label} 연결 실패: ${e.message}"); null }
    }

    fun dlnaDesc(ctx: Context, s: Prefs.Slot, discoverMs: Int = 3500): DlnaClient.Desc? {
        if (s.loc.isNotEmpty()) DlnaClient.describe(s.loc)?.let { return it }
        if (s.name.isEmpty()) return null
        // 등록한 이름의 TV만 사용
        val list = Discovery.findDlna(ctx, discoverMs)
        val pick = list.firstOrNull { it.name == s.name } ?: run {
            AppLog.d("등록한 ${s.label} '${s.name}'를 찾지 못함 (TV가 켜져 있는지 확인)")
            return null
        }
        val host = try { java.net.URL(pick.location).host } catch (_: Exception) { "" }
        noteMoved(slotNum(s), s.host, host)
        s.loc = pick.location; s.host = host
        return DlnaClient.describe(pick.location)
    }

    /** DLNA TV의 음량 조절용 캐스트 연결 (없으면 null, 한 번 못 찾으면 기억) */
    private fun connectCompanion(ctx: Context, s: Prefs.Slot): CastClient? {
        if (s.cHost == "-") return null
        if (s.cHost.isNotEmpty()) {
            try { return CastClient.connect(s.cHost, s.cPort, 3000) } catch (e: Exception) {
                AppLog.d("${s.label} 음량 조절 연결 실패, 다시 찾는 중: ${e.message?.take(50)}")
            }
        }
        val list = Discovery.findCast(ctx, 4000)
        val pick = list.firstOrNull { it.name == s.name || (s.host.isNotEmpty() && it.host == s.host) } ?: run {
            if (list.isNotEmpty()) s.cHost = "-"  // 이 TV는 캐스트가 없음 → 다른 방법으로 음량 조절
            return null
        }
        s.cHost = pick.host; s.cPort = pick.port
        return try { CastClient.connect(pick.host, pick.port, 3000) } catch (_: Exception) { null }
    }

    // ================= TV 원격 켜기 =================

    private fun afterTvWake(n: Int) {
        val s = Prefs.slot(n)
        wokeTv[n] = true
        AppLog.d("${label(n)} TV를 원격으로 켬")
        if (s.brand == "lg" && s.tvKey.isNotEmpty()) {
            Thread.sleep(1500)
            AppLog.d(if (TvCtl.screenOff(s)) "${label(n)} 화면 끄고 소리만" else "${label(n)} 화면 끄기 실패")
        }
    }

    private fun wakeTvDlna(ctx: Context, n: Int): DlnaClient.Desc? {
        val s = Prefs.slot(n)
        AppLog.d("${label(n)}가 꺼져 있어 켜는 중")
        TvCtl.wake(s.mac)
        val end = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(2500)
            if (s.loc.isNotEmpty()) DlnaClient.forget(s.loc)
            val d = dlnaDesc(ctx, s, 2500)
            if (d != null) { afterTvWake(n); return d }
            TvCtl.wake(s.mac)
        }
        AppLog.d("${label(n)} 켜기 실패 (TV 설정에서 'Wi-Fi로 켜기/모바일로 TV 켜기'가 켜져 있어야 해요)")
        return null
    }

    private fun wakeAndConnectCast(ctx: Context, n: Int): CastClient? {
        val s = Prefs.slot(n)
        AppLog.d("${label(n)}가 응답하지 않아 켜는 중")
        TvCtl.wake(s.mac)
        val end = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(2500)
            val c = connectCast(ctx, s, 1)
            if (c != null) { afterTvWake(n); return c }
            TvCtl.wake(s.mac)
        }
        return null
    }

    // ================= 싱크 자동 보정 =================

    /** 실제 재생이 시작된 시각 추정 (ms, 기기 시계가 아닌 폰 시계) */
    private fun startedAt(d: Dev, gen: Int): Long? {
        val end = System.currentTimeMillis() + 4500
        if (d.slot.kind == "cast") {
            val c = d.cast ?: return null
            while (System.currentTimeMillis() < end && generation.get() == gen) {
                val t0 = System.currentTimeMillis()
                val t = try { c.mediaTime() } catch (_: Exception) { null }
                val t1 = System.currentTimeMillis()
                if (t != null && t > 0.05) return (t0 + t1) / 2 - (t * 1000).toLong()
                Thread.sleep(80)
            }
            return null
        }
        val desc = d.dlna ?: return null
        var prev: Int? = null
        var prevAt = 0L
        while (System.currentTimeMillis() < end && generation.get() == gen) {
            val t0 = System.currentTimeMillis()
            val p = DlnaClient.positionSec(desc)
            val t1 = System.currentTimeMillis()
            if (p != null && prev != null && p == prev + 1) {
                // 초가 바뀐 순간 ≈ 직전 조회와 지금 조회 사이
                val boundary = (prevAt + (t0 + t1) / 2) / 2
                return boundary - p * 1000L
            }
            if (p != null) { prev = p; prevAt = (t0 + t1) / 2 }
            Thread.sleep(60)
        }
        return null
    }

    private fun measureSync(gen: Int) {
        val d1 = active[1] ?: return
        val d2 = active[2] ?: return
        val f1 = exec.submit<Long?> { startedAt(d1, gen) }
        val f2 = exec.submit<Long?> { startedAt(d2, gen) }
        val a = try { f1.get(6, TimeUnit.SECONDS) } catch (_: Exception) { null }
        val b = try { f2.get(6, TimeUnit.SECONDS) } catch (_: Exception) { null }
        if (a == null || b == null) { AppLog.d("싱크 측정 못 함 (기기가 재생 위치를 알려주지 않음)"); return }
        val diff = (b - a).toInt() // +: 스피커 2가 늦게 시작
        if (abs(diff) > 2500) { AppLog.d("싱크 측정값이 이상해서 무시: ${diff}ms"); return }
        val step = (-diff / 2).coerceIn(-300, 300)
        val before = Prefs.autoSyncMs
        if (abs(diff) >= 40) Prefs.autoSyncMs = before + step
        AppLog.d("싱크 자동 보정: 시작 차이 ${diff}ms (스피커 2 기준) → 보정값 $before → ${Prefs.autoSyncMs}ms")
    }

    // ================= 기기 준비 / 상태 / 정리 =================

    @Volatile var prepared = false; private set
    @Volatile var deviceStatus = ""; private set

    /** 재생할 수 있게 미리 깨우기. 사용 중인 기기는 건드리지 않음 */
    fun prepareDevices(ctx: Context) {
        if (Prefs.output != Output.WIFI || !atHome()) { checkDevices(ctx); return }
        for (n in targets()) {
            val s = Prefs.slot(n)
            try {
                if (s.kind == "cast") {
                    var c = connectCast(ctx, s, 2)
                    if (c == null && s.mac.isNotEmpty()) c = wakeAndConnectCast(ctx, n)
                    c?.let {
                        try {
                            val st = it.getState()
                            if (st != null && st.standby == true && !st.appRunning && it.launchOnly()) {
                                woke[n] = true
                                AppLog.d("기기 준비: 대기 중인 ${label(n)}를 깨움")
                            }
                        } finally { it.close() }
                    }
                } else if (dlnaDesc(ctx, s) == null && s.mac.isNotEmpty()) {
                    wakeTvDlna(ctx, n)
                }
            } catch (e: Exception) { AppLog.d("${label(n)} 준비 실패: ${e.message}") }
        }
        prepared = true
        checkDevices(ctx)
    }

    /** 지금 시점의 기기 상태 확인 (깨우지는 않음) */
    fun checkDevices(ctx: Context) {
        val tm = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date())
        if (Prefs.output == Output.BT) {
            val n = Bt.connectedSpeaker(ctx)
            deviceStatus = (if (n != null) "블루투스: $n 연결됨 ✓" else "블루투스: 연결 안 됨 (설정에서 연결)") + "\n($tm 기준 · 출력: 블루투스)"
            AppLog.d("기기 상태: " + deviceStatus.replace("\n", " / "))
            return
        }
        if (Prefs.output == Output.PHONE) {
            deviceStatus = "폰 스피커로 재생해요\n($tm 기준 · 출력: 폰 스피커)"
            return
        }
        if (!atHome()) {
            deviceStatus = "🏠 $homeReason"
            AppLog.d("기기 상태: $homeReason")
            return
        }
        val lines = mutableListOf<String>()
        for (n in slotsFor(Prefs.target)) {
            val s = Prefs.slot(n)
            val icon = if (s.isTv) "📺" else "🔈"
            if (!s.isSet) { lines += "$icon 스피커 $n: 선택 안 됨 (설정에서 고르기)"; continue }
            lines += "$icon ${label(n)}: " + try {
                if (s.kind == "cast") {
                    val c = connectCast(ctx, s, 1)
                    if (c == null) "연결 안 됨 (꺼짐 또는 Wi-Fi 확인)"
                    else try {
                        val st = c.getState()
                        when {
                            st == null -> "응답 없음"
                            wokeTv[n] -> "켜짐 (앱이 켬, 화면 꺼짐) ✓"
                            woke[n] -> "켜짐 (앱이 깨움) ✓"
                            st.standby == true -> "대기 중 (재생하면 깨움)"
                            else -> "켜짐 ✓"
                        }
                    } finally { c.close() }
                } else {
                    val ok = try {
                        if (s.loc.isEmpty()) dlnaDesc(ctx, s) != null
                        else {
                            val h = java.net.URL(s.loc).openConnection() as java.net.HttpURLConnection
                            h.connectTimeout = 2500; h.readTimeout = 2500
                            val code = h.responseCode; h.disconnect()
                            code < 400
                        }
                    } catch (_: Exception) {
                        DlnaClient.forget(s.loc); s.loc = ""
                        try { dlnaDesc(ctx, s) != null } catch (_: Exception) { false }
                    }
                    when {
                        ok && wokeTv[n] -> "켜짐 (앱이 켬) ✓"
                        ok -> "켜짐 ✓"
                        s.mac.isNotEmpty() -> "꺼짐 (재생하면 켜요)"
                        else -> "꺼짐 (TV 고유 주소를 넣으면 원격으로 켤 수 있어요)"
                    }
                }
            } catch (_: Exception) { "확인 실패" }
        }
        lines += "($tm 기준 · 재생 기기: ${Prefs.target.label})"
        deviceStatus = lines.joinToString("\n")
        AppLog.d("기기 상태: " + deviceStatus.replace("\n", " / "))
    }

    /** 준비 끄기 / 자동 꺼짐: 앱이 깨우거나 켠 기기만 정리 */
    fun releaseDevices() {
        if (!playing) for (n in 1..2) {
            val s = Prefs.slot(n)
            if (woke[n]) {
                try {
                    CastClient.connect(s.host, s.port, 3000).let { it.stopApp(); it.close() }
                    AppLog.d("앱이 깨운 ${label(n)} 정리 (대기로 돌아감)")
                } catch (e: Exception) { AppLog.d("${label(n)} 정리 실패: ${e.message}") }
                if (Prefs.expSoundbarOff && !s.isTv && !wokeTv[n]) Soundbar.powerOff(s.host)
            }
            if (wokeTv[n]) {
                val ok = try { TvCtl.turnOff(s) } catch (_: Exception) { false }
                AppLog.d(when {
                    ok -> "앱이 켠 ${label(n)} TV를 끔"
                    !TvCtl.canPower(s) -> "${label(n)}: 이 TV는 끄기를 지원하지 않아요"
                    else -> "${label(n)} TV 끄기 실패 (설정에서 TV 연결 승인을 확인해 주세요)"
                })
            }
        }
        woke.fill(false); wokeTv.fill(false)
        prepared = false
    }

    // ================= 폰 스피커 / 블루투스 =================

    @Volatile private var localPlayer: android.media.MediaPlayer? = null
    @Volatile private var localSavedVol: Int? = null
    @Volatile private var localGain = 1f
    @Volatile private var localBt = false

    /** 블루투스와 같은 기기인 스피커 번호 (없으면 0) */
    fun btLinkedSlot(): Int {
        if (Prefs.btLink > 0) return Prefs.btLink.takeIf { Prefs.slot(it).isSet } ?: 0
        if (Prefs.btLink < 0) return 0
        val bt = Prefs.btName.lowercase().filterNot { it.isWhitespace() || it == '_' }
        if (bt.isEmpty()) return 0
        for (n in 1..2) {
            val s = Prefs.slot(n)
            if (!s.isSet || s.name.isEmpty()) continue
            val nm = s.name.lowercase().filterNot { it.isWhitespace() || it == '_' }
            if (nm == bt || (nm.length >= 2 && bt.contains(nm)) || (bt.length >= 2 && nm.contains(bt))) return n
        }
        return 0
    }

    /** 블루투스로 재생할 음량 % (같은 기기면 스피커 음량 + 보정) */
    fun btPercent(): Int {
        val n = btLinkedSlot()
        return if (n > 0) (Prefs.slot(n).vol + Prefs.btOffset).coerceIn(0, 100) else Prefs.btVolume
    }

    /** % → (폰 미디어 음량 단계, 소리 크기 배율). 1% 단위로 맞추려고 한 단계 올린 뒤 배율로 낮춤 */
    fun stepAndGain(pct: Int, max: Int = btMaxVolume()): Pair<Int, Float> {
        if (pct <= 0) return 0 to 0f
        val exact = pct / 100.0 * max
        val step = Math.ceil(exact - 1e-9).toInt().coerceIn(1, max)
        return step to (exact / step).toFloat().coerceIn(0f, 1f)
    }

    private fun startLocal(ctx: Context, file: File, title: String, key: String, onFinished: () -> Unit, bt: Boolean): Boolean {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val dev = if (bt) outs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        else outs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        if (bt && dev == null) {
            // 안전장치: 폰 스피커로 소리가 나가지 않게 재생하지 않음
            fail("블루투스 스피커가 연결되어 있지 않아요", Fix.BT)
            AppLog.d("블루투스 스피커가 연결되어 있지 않아 재생하지 않음")
            return false
        }
        if (bt && dev != null) dev.productName?.toString()?.takeIf { it.isNotBlank() }?.let { if (it != Prefs.btName) Prefs.btName = it }
        val gen = generation.incrementAndGet()
        localPlayer?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
        localPlayer = null
        localBt = bt
        try { am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        if (localSavedVol == null) localSavedVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val pct = if (bt) btPercent() else Prefs.phoneVolume
        val (step, gain) = stepAndGain(pct, max)
        localGain = gain
        try { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, step, 0) } catch (_: Exception) {}
        val mp = android.media.MediaPlayer()
        return try {
            mp.setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(file.absolutePath)
            mp.prepare()
            // 블루투스 모드는 블루투스로, 폰 스피커 모드는 폰 스피커로만
            if (dev != null && android.os.Build.VERSION.SDK_INT >= 28) mp.setPreferredDevice(dev)
            mp.setVolume(gain, gain)
            mp.setOnCompletionListener {
                exec.execute {
                    Thread.sleep(300)
                    if (generation.get() == gen) { localFinish(restore = true); onFinished() }
                }
            }
            localPlayer = mp
            mp.start()
            playing = true
            playingTitle = title
            val where = if (bt) (dev?.productName?.toString() ?: "블루투스") else "폰 스피커"
            AppLog.d("재생: $title → $where (음량 $pct% = 단계 $step/$max × ${"%.2f".format(gain)})")
            Dedup.announcePlay(key, (Wav.durationSec(file) * 1000).toLong() + 500, null, null)
            true
        } catch (e: Exception) {
            AppLog.d("재생 실패: ${e.message}")
            fail("재생에 실패했어요", Fix.NONE)
            try { mp.release() } catch (_: Exception) {}
            localPlayer = null
            false
        }
    }

    private fun localFinish(restore: Boolean) {
        localPlayer?.let { try { it.stop() } catch (_: Exception) {}; try { it.release() } catch (_: Exception) {} }
        localPlayer = null
        if (restore) {
            val am = App.instance.getSystemService(android.media.AudioManager::class.java)
            if (Prefs.restoreVolume) localSavedVol?.let { v ->
                try {
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0)
                    AppLog.d("폰 미디어 음량 되돌림 → $v (지금 ${am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)})")
                } catch (e: Exception) { AppLog.d("음량 되돌리기 실패: ${e.message}") }
            }
            localSavedVol = null
            ScareService.running?.remuteIfListening()
        }
        playing = false
        playingTitle = ""
    }

    /** 재생 중이면 바뀐 폰/블루투스 음량을 바로 적용 */
    fun applyLiveBtVolume() {
        val mp = localPlayer ?: return
        val am = App.instance.getSystemService(android.media.AudioManager::class.java)
        val (step, gain) = stepAndGain(if (localBt) btPercent() else Prefs.phoneVolume)
        localGain = gain
        try { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, step, 0) } catch (_: Exception) {}
        try { mp.setVolume(gain, gain) } catch (_: Exception) {}
    }

    fun btMaxVolume(): Int = App.instance.getSystemService(android.media.AudioManager::class.java)
        .getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
}
