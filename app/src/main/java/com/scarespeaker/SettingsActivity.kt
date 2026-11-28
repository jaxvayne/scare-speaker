package com.scarespeaker

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    companion object {
        fun intent(ctx: Context, page: String, out: Output?): Intent =
            Intent(ctx, SettingsActivity::class.java).putExtra("page", page).apply { out?.let { putExtra("out", it.name) } }
    }

    private lateinit var wifiCard: LinearLayout
    private lateinit var btCard: LinearLayout
    private lateinit var btStatus: TextView
    private lateinit var btVolBox: LinearLayout
    private lateinit var phoneCard: LinearLayout
    private lateinit var phoneStatus: TextView
    private lateinit var wifiStatus: TextView
    private lateinit var homeLabel: TextView
    private lateinit var slotBox: LinearLayout
    private lateinit var tipBox: LinearLayout
    private lateinit var outTabs: LinearLayout

    private val askLoc = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[android.Manifest.permission.ACCESS_FINE_LOCATION] == true) pickHomeWifi() else toast("위치 권한이 있어야 Wi-Fi 이름을 확인할 수 있어요")
    }
    private val askBt = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pickBt() else toast("블루투스 권한이 필요해요")
    }
    private val cdm = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            @Suppress("DEPRECATION")
            val d = r.data?.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.companion.CompanionDeviceManager.EXTRA_DEVICE)
            if (d != null) {
                try { @Suppress("MissingPermission") d.createBond() } catch (_: Exception) {}
                toast("페어링 중이에요. 완료되면 '연결하기'를 눌러 주세요")
            }
        }
    }

    private val pages = LinkedHashMap<String, LinearLayout>()
    private lateinit var pageTabs: LinearLayout
    private var page = "out"
    private val pageLabels = linkedMapOf(
        "out" to "🔊 재생 기기", "voice" to "🎙 음성 인식", "basic" to "👨‍👩‍👧 이름·호칭", "lines" to "💬 대사", "etc" to "⚙ 기타")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        intent.getStringExtra("out")?.let { try { Prefs.output = Output.valueOf(it) } catch (_: Exception) {} }
        page = savedInstanceState?.getString("page") ?: intent.getStringExtra("page")?.takeIf { it in pageLabels } ?: "out"

        val outer = Ui.column(c, 16)
        outer.addView(Ui.backBar(c, "설정"))
        pageTabs = Ui.tabBar(c, pageLabels.entries.map { it.key to it.value }, { page }, textSp = 13f) { page = it; showPage() }
        outer.addView(pageTabs)
        val holder = Ui.column(c)
        outer.addView(holder)

        pages["out"] = buildOut()
        pages["voice"] = buildVoice()
        pages["basic"] = buildBasic()
        pages["lines"] = buildLines()
        pages["etc"] = buildEtc()

        for (pg in pages.values) holder.addView(pg)
        showPage()
        drawOutput()
        setContentView(ScrollView(c).apply { setBackgroundColor(Ui.BG); addView(outer) })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page)
    }

    private fun showPage() {
        for ((id, v) in pages) v.visibility = if (id == page) View.VISIBLE else View.GONE
    }

    private fun note(s: String) = Ui.text(this, s, 12f)
    private fun pct(v: Int) = "$v%"

    // =====================================================================
    // 🔊 재생 기기
    // =====================================================================

    private fun buildOut(): LinearLayout {
        val c = this
        val out = Ui.column(c)
        out.addView(note("하나만 골라 써요. 탭을 누르면 그 방식으로 바뀌어요.").apply { setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 6)) })
        outTabs = Ui.row(c)
        out.addView(outTabs)
        out.addView(Ui.spacer(c, 8))
        phoneCard = Ui.card(c); btCard = Ui.card(c); wifiCard = Ui.card(c)

        // ① 폰 스피커
        phoneStatus = Ui.text(c, "", 13f)
        phoneCard.addView(phoneStatus)
        phoneCard.addView(Ui.stepper(c, "폰 음량", { pct(Prefs.phoneVolume) },
            { Prefs.phoneVolume -= 1; Player.applyLiveBtVolume() },
            { Prefs.phoneVolume += 1; Player.applyLiveBtVolume() }))
        phoneCard.addView(note("1% 단위로 조절돼요."))
        phoneCard.addView(testButton())
        out.addView(phoneCard)

        // ② 블루투스
        btStatus = Ui.text(c, "", 13f)
        btCard.addView(btStatus)
        val br = Ui.row(c).apply { setPadding(0, Ui.dp(c, 8), 0, 0) }
        br.addView(Ui.smallButton(c, "연결하기") { pickBt() }, LinearLayout.LayoutParams(0, Ui.dp(c, 46), 1f).apply { rightMargin = Ui.dp(c, 6) })
        br.addView(Ui.smallButton(c, "새 스피커 추가") { addBt() }, LinearLayout.LayoutParams(0, Ui.dp(c, 46), 1f))
        btCard.addView(br)
        btVolBox = Ui.column(c)
        btCard.addView(btVolBox)
        btCard.addView(note("연결이 안 되어 있으면 폰 스피커로 새지 않게 재생하지 않아요."))
        btCard.addView(testButton())
        out.addView(btCard)

        // ③ Wi-Fi 기기
        wifiStatus = Ui.text(c, "", 13f)
        wifiCard.addView(wifiStatus)
        homeLabel = Ui.text(c, "", 14f, Ui.TEXT)
        val homeRow = Ui.row(c).apply { setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 4)) }
        homeRow.addView(homeLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        homeRow.addView(Ui.smallButton(c, "집 Wi-Fi 선택") { pickHomeWifi() })
        wifiCard.addView(homeRow)
        wifiCard.addView(note("집 Wi-Fi에서만 재생해요 (회사·공공장소 Wi-Fi에서 실수로 나가지 않게)"))
        wifiCard.addView(Ui.text(c, "재생할 기기", 13f).apply { setPadding(0, Ui.dp(c, 10), 0, 0) })
        wifiCard.addView(Ui.radio(c, Target.values().toList(), { it.label }, Prefs.target) { Prefs.target = it })
        slotBox = Ui.column(c)
        wifiCard.addView(slotBox)
        tipBox = Ui.column(c)
        wifiCard.addView(tipBox)
        wifiCard.addView(Ui.spacer(c, 6))
        wifiCard.addView(Ui.smallButton(c, "기기의 지금 음량 가져오기") { readVolumes() })
        wifiCard.addView(Ui.spacer(c, 6))
        wifiCard.addView(testButton())
        out.addView(wifiCard)

        out.addView(Ui.spacer(c, 8))
        out.addView(Ui.switch(c, "재생 끝나면 원래 음량으로 되돌리기", Prefs.restoreVolume) { Prefs.restoreVolume = it })
        out.addView(Ui.text(c, "테스트 소리", 13f).apply { setPadding(0, Ui.dp(c, 8), 0, 0) })
        out.addView(Ui.radio(c, TestSound.values().toList(), { it.label }, Prefs.testSound) { Prefs.testSound = it })
        return out
    }

    /** 지금 고른 출력으로 5초 테스트 */
    private fun testButton() = Ui.bigButton(this, "▶ 5초 테스트", Ui.GREEN, 52) {
        ScareService.sendTest(this, 5000)
    }

    private fun setOutput(o: Output) {
        Prefs.output = o
        drawOutput()
    }

    private fun drawOutput() {
        val o = Prefs.output
        outTabs.removeAllViews()
        for ((mode, icon) in listOf(Output.PHONE to R.drawable.ic_phone, Output.BT to R.drawable.ic_bluetooth, Output.WIFI to R.drawable.ic_wifi)) {
            val b = Ui.smallButton(this, " " + when (mode) { Output.PHONE -> "폰 스피커"; Output.BT -> "블루투스"; Output.WIFI -> "Wi-Fi 기기" },
                if (mode == o) Ui.RED else 0xFF3A3A46.toInt()) { setOutput(mode) }
            b.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
            b.textSize = 13f
            outTabs.addView(b, LinearLayout.LayoutParams(0, Ui.dp(this, 50), 1f).apply { rightMargin = Ui.dp(this@SettingsActivity, 6) })
        }
        phoneCard.visibility = if (o == Output.PHONE) View.VISIBLE else View.GONE
        btCard.visibility = if (o == Output.BT) View.VISIBLE else View.GONE
        wifiCard.visibility = if (o == Output.WIFI) View.VISIBLE else View.GONE
        phoneStatus.text = "✓ 사용 중 · 이 폰에서 소리가 나요"
        val n = Bt.connectedSpeaker(this)
        if (n != null && n != Prefs.btName) Prefs.btName = n
        btStatus.text = "✓ 사용 중 · " + (if (n != null) "$n 연결됨" else "연결 안 됨")
        wifiStatus.text = "✓ 사용 중 · 같은 Wi-Fi의 스피커·TV (구글 캐스트, LG·삼성 TV 등)"
        val homes = Prefs.homeSsids
        homeLabel.text = "집 Wi-Fi: " + (if (homes.isEmpty()) "선택 안 됨" else homes.joinToString(", "))
        drawBtVolume()
        drawSlots()
        drawFixedIpTip()
    }

    // ---------- 블루투스 음량 (같은 기기면 함께) ----------

    private fun drawBtVolume() {
        val c = this
        btVolBox.removeAllViews()
        val linked = Player.btLinkedSlot()
        if (linked > 0) {
            val s = Prefs.slot(linked)
            btVolBox.addView(Ui.text(c, "🔗 Wi-Fi 스피커 $linked(${s.name})와 같은 기기라 음량을 함께 써요", 13f, Ui.TEXT).apply { setPadding(0, Ui.dp(c, 10), 0, 0) })
            val result = note("")
            fun upd() { result.text = "→ 블루투스로 재생할 때: ${Player.btPercent()}%" }
            btVolBox.addView(Ui.stepper(c, "음량 (스피커 $linked)", { pct(s.vol) },
                { s.vol -= 1; Player.applyLiveBtVolume(); upd() }, { s.vol += 1; Player.applyLiveBtVolume(); upd() }))
            btVolBox.addView(Ui.stepper(c, "블루투스 보정", { (if (Prefs.btOffset > 0) "+" else "") + "${Prefs.btOffset}%" },
                { Prefs.btOffset -= 1; Player.applyLiveBtVolume(); upd() }, { Prefs.btOffset += 1; Player.applyLiveBtVolume(); upd() }))
            upd()
            btVolBox.addView(result)
            btVolBox.addView(note("블루투스로 들으면 Wi-Fi보다 크거나 작게 들릴 수 있어요. 그만큼 보정으로 맞춰 주세요."))
        } else {
            btVolBox.addView(Ui.stepper(c, "블루투스 음량", { pct(Prefs.btVolume) },
                { Prefs.btVolume -= 1; Player.applyLiveBtVolume() }, { Prefs.btVolume += 1; Player.applyLiveBtVolume() }))
            btVolBox.addView(note("1% 단위로 조절돼요."))
        }
        btVolBox.addView(Ui.smallButton(c, "🔗 같은 기기 연결: " + when (Prefs.btLink) {
            0 -> "자동 (이름으로)"; -1 -> "따로 쓰기"; else -> "스피커 ${Prefs.btLink}"
        }) { pickBtLink() })
    }

    private fun pickBtLink() {
        val opts = listOf(0 to "자동 (이름이 같으면 같은 기기)", 1 to "스피커 1(${Prefs.slot1.name.ifEmpty { "선택 안 됨" }})와 같은 기기",
            2 to "스피커 2(${Prefs.slot2.name.ifEmpty { "선택 안 됨" }})와 같은 기기", -1 to "따로 쓰기 (음량 따로)")
        AlertDialog.Builder(this).setTitle("블루투스 스피커가 Wi-Fi 스피커와 같은 기기인가요?")
            .setItems(opts.map { it.second }.toTypedArray()) { _, i -> Prefs.btLink = opts[i].first; drawBtVolume() }
            .setNegativeButton("취소", null).show()
    }

    // ---------- 스피커 1 / 2 ----------

    private fun drawSlots() {
        val c = this
        slotBox.removeAllViews()
        for (n in 1..2) {
            val s = Prefs.slot(n)
            slotBox.addView(Ui.section(c, "${if (s.isTv) "📺" else "🔈"} 스피커 $n"))
            val label = Ui.text(c, if (s.isSet) "${s.name.ifEmpty { "이름 없음" }}${if (s.host.isNotEmpty()) "  (${s.host})" else ""}" +
                "\n${if (s.kind == "dlna") "TV (DLNA)" else "구글 캐스트"}" else "선택 안 됨 (찾기로 선택)", 14f, Ui.TEXT)
            val r = Ui.row(c)
            r.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(Ui.smallButton(c, "찾기") { pickDevice(n) })
            r.addView(Ui.smallButton(c, "IP") { enterIp(n) })
            slotBox.addView(r)
            if (!s.isSet) continue
            slotBox.addView(Ui.stepper(c, "음량", { pct(s.vol) }, { s.vol -= 1; Player.applyLiveVolume() }, { s.vol += 1; Player.applyLiveVolume() }))
            if (s.isTv) drawTvPower(n)
        }
        // 싱크
        slotBox.addView(Ui.section(c, "🔁 둘 다 재생할 때 싱크"))
        val auto = note("")
        fun updAuto() { auto.text = "자동 보정값: ${Prefs.autoSyncMs} ms (재생할 때마다 실제 시작 시각을 재서 맞춰요)" }
        slotBox.addView(Ui.switch(c, "싱크 자동 보정", Prefs.autoSync) { Prefs.autoSync = it; updAuto() })
        updAuto()
        slotBox.addView(auto)
        slotBox.addView(Ui.stepper(c, "스피커 2 지연", { "${Prefs.s2Delay} ms" }, { Prefs.s2Delay -= 10 }, { Prefs.s2Delay += 10 }))
        slotBox.addView(note("미세 조정: 스피커 2가 늦게 들리면 −, 빨리 들리면 + (자동 보정 위에 더해져요)"))
    }

    private fun drawTvPower(n: Int) {
        val c = this
        val s = Prefs.slot(n)
        val k = Ui.column(c).apply { setPadding(Ui.dp(c, 8), Ui.dp(c, 4), 0, Ui.dp(c, 4)) }
        k.addView(Ui.text(c, "TV 켜기·끄기", 13f, 0xFFE8665C.toInt()))
        val mr = Ui.row(c)
        mr.addView(Ui.text(c, "TV 고유 주소(MAC): " + s.mac.ifEmpty { "없음" }, 13f, Ui.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mr.addView(Ui.smallButton(c, "자동") { findMac(n) })
        mr.addView(Ui.smallButton(c, "입력") { enterMac(n) })
        k.addView(mr)
        k.addView(note(if (s.mac.isEmpty()) "넣어 두면 TV가 꺼져 있어도 재생할 때 원격으로 켜요."
            else "TV가 꺼져 있으면 재생할 때 원격으로 켜요. (TV 설정에서 'Wi-Fi로 켜기/모바일로 TV 켜기'가 켜져 있어야 해요)"))
        val brand = s.brand.ifEmpty { TvCtl.brandOf(s.name) }
        when (brand) {
            "lg", "samsung" -> {
                if (s.brand.isEmpty()) s.brand = brand
                val ar = Ui.row(c)
                ar.addView(Ui.text(c, "TV 연결 승인: " + if (s.tvKey.isNotEmpty()) "됨 ✓" else "안 됨", 13f, Ui.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                ar.addView(Ui.smallButton(c, if (s.tvKey.isNotEmpty()) "다시 승인" else "승인하기") { pairTv(n) })
                k.addView(ar)
                k.addView(note(if (brand == "lg") "승인하면 앱이 켠 TV는 화면을 끄고 소리만 내고, 끝나면 다시 꺼요. 'TV 화면에 뜬 창에서 허용'을 눌러 주세요."
                    else "앱이 켠 TV는 끝나면 다시 꺼요. 처음 한 번 TV 화면에서 '허용'을 눌러 주세요."))
            }
            else -> k.addView(note("이 TV는 끄기를 지원하지 않아요 (켜기만 돼요)."))
        }
        slotBox.addView(k)
    }

    private fun busy(msg: String): AlertDialog = AlertDialog.Builder(this).setMessage(msg).setCancelable(false).show()

    private data class Found(val kind: String, val name: String, val host: String, val port: Int, val loc: String)

    /** 같은 Wi-Fi의 기기 찾기 (구글 캐스트 + TV) */
    private fun pickDevice(n: Int) {
        val dlg = busy("기기 찾는 중… (몇 초 걸려요. TV는 켜져 있어야 보여요)")
        Thread {
            var cl: List<CastDevice> = emptyList()
            val castT = Thread { cl = try { Discovery.findCast(applicationContext) } catch (_: Exception) { emptyList() } }.apply { start() }
            val dl = try { Discovery.findDlna(applicationContext) } catch (_: Exception) { emptyList() }
            castT.join(15_000)
            val tvs = dl.map { d -> Found("dlna", d.name, try { java.net.URL(d.location).host } catch (_: Exception) { "" }, 0, d.location) }
            val tvHosts = tvs.map { it.host }.toSet()
            // TV가 캐스트도 되면 TV(DLNA) 쪽만 보여줌 (스탠바이미처럼 DLNA가 더 안정적)
            val casts = cl.filter { it.host !in tvHosts }.map { Found("cast", it.name, it.host, it.port, "") }
            val list = (casts + tvs).distinctBy { it.kind + it.host + it.name }
            runOnUiThread {
                dlg.dismiss()
                if (list.isEmpty()) { toast("찾지 못했어요. 같은 Wi-Fi인지, TV는 켜져 있는지 확인해 주세요"); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle("스피커 $n 고르기")
                    .setItems(list.map { "${if (it.kind == "dlna") "📺" else "🔈"} ${it.name}  (${it.host})" }.toTypedArray()) { _, i ->
                        setSlot(n, list[i])
                    }.show()
            }
        }.start()
    }

    private fun setSlot(n: Int, f: Found) {
        val s = Prefs.slot(n)
        val other = Prefs.slot(if (n == 1) 2 else 1)
        if (other.isSet && other.host == f.host && other.kind == f.kind) toast("스피커 ${if (n == 1) 2 else 1}과 같은 기기예요")
        val sameHost = s.host == f.host
        s.kind = f.kind; s.name = f.name; s.host = f.host
        if (f.kind == "cast") s.port = f.port else s.loc = f.loc
        s.cHost = ""
        if (!sameHost) { s.tvKey = ""; s.mac = "" }
        s.brand = TvCtl.brandOf(f.name)
        drawOutput()
        if (s.isTv) Thread {
            // 제조사 확인 + TV 고유 주소 자동으로
            if (f.kind == "dlna") DlnaClient.describe(f.loc)?.let { d -> TvCtl.brandOf(d.friendlyName, d.manufacturer).takeIf { it.isNotEmpty() }?.let { s.brand = it } }
            val mac = if (s.mac.isEmpty()) TvCtl.findMac(s) else null
            mac?.let { s.mac = it }
            runOnUiThread { drawOutput(); if (mac != null) toast("TV 고유 주소를 찾았어요") }
        }.start()
    }

    private fun enterIp(n: Int) {
        val s = Prefs.slot(n)
        val e = Ui.edit(this, s.host, "예: 192.168.1.50").apply { inputType = InputType.TYPE_CLASS_PHONE }
        AlertDialog.Builder(this).setTitle("스피커 $n IP 직접 입력")
            .setMessage("스피커는 Google Home 앱 > 기기 > 설정 > 기기 정보, TV는 TV 설정 > 네트워크에서 IP 주소를 확인할 수 있어요.")
            .setView(e)
            .setPositiveButton("연결 확인") { _, _ ->
                val ip = e.text.toString().trim()
                if (ip.isEmpty()) return@setPositiveButton
                val dlg = busy("연결 확인 중…")
                Thread {
                    val cast = try { CastClient.connect(ip, 8009, 3000).also { it.getVolume(); it.close() }; true }
                    catch (ex: Exception) { AppLog.d("IP 캐스트 연결 실패 $ip: ${ex.message}"); false }
                    val tv = if (cast) null else try { Discovery.findDlna(applicationContext).firstOrNull { d ->
                        try { java.net.URL(d.location).host == ip } catch (_: Exception) { false } } } catch (_: Exception) { null }
                    runOnUiThread {
                        dlg.dismiss()
                        when {
                            cast -> { setSlot(n, Found("cast", "직접 입력 $ip", ip, 8009, "")); toast("연결돼요. 저장했어요") }
                            tv != null -> { setSlot(n, Found("dlna", tv.name, ip, 0, tv.location)); toast("TV로 연결돼요. 저장했어요") }
                            else -> toast("연결하지 못했어요. IP와 기기 전원을 확인해 주세요")
                        }
                    }
                }.start()
            }
            .setNegativeButton("취소", null).show()
    }

    private fun findMac(n: Int) {
        val s = Prefs.slot(n)
        val dlg = busy("TV 고유 주소 찾는 중… (TV가 켜져 있어야 해요)")
        Thread {
            val mac = try { TvCtl.findMac(s) } catch (_: Exception) { null }
            runOnUiThread {
                dlg.dismiss()
                if (mac != null) { s.mac = mac; toast("찾았어요: $mac"); drawOutput() }
                else AlertDialog.Builder(this).setTitle("자동으로 찾지 못했어요")
                    .setMessage("LG TV는 먼저 'TV 연결 승인'을 하면 찾을 수 있어요.\n아니면 TV 설정 > 네트워크 > Wi-Fi(또는 유선) > 고급 설정에서 MAC 주소를 확인해 '입력'으로 넣어 주세요.\n공유기(UniFi 등) 앱의 기기 목록에서도 볼 수 있어요.")
                    .setPositiveButton("확인", null).show()
            }
        }.start()
    }

    private fun enterMac(n: Int) {
        val s = Prefs.slot(n)
        val e = Ui.edit(this, s.mac, "예: A8:23:FE:12:34:56")
        AlertDialog.Builder(this).setTitle("TV 고유 주소(MAC) 입력")
            .setMessage("TV 설정 > 네트워크 > 고급 설정, 또는 공유기 앱의 기기 목록에서 확인할 수 있어요. (TV가 Wi-Fi로 연결돼 있으면 Wi-Fi MAC)")
            .setView(e)
            .setPositiveButton("저장") { _, _ ->
                val v = e.text.toString().trim().uppercase().replace('-', ':')
                if (v.isNotEmpty() && !Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}").matches(v)) { toast("형식이 달라요 (예: A8:23:FE:12:34:56)"); return@setPositiveButton }
                s.mac = v; drawOutput()
            }
            .setNegativeButton("취소", null).show()
    }

    private fun pairTv(n: Int) {
        val s = Prefs.slot(n)
        if (s.host.isEmpty()) { toast("먼저 TV를 찾아 주세요"); return }
        val dlg = busy("TV 화면에 뜬 창에서 '허용'을 눌러 주세요… (최대 1분)")
        Thread {
            val ok = try { TvCtl.pair(s) } catch (_: Exception) { false }
            if (ok && s.mac.isEmpty()) TvCtl.findMac(s)?.let { s.mac = it }
            runOnUiThread {
                dlg.dismiss()
                toast(if (ok) "TV 연결 승인 완료" else "승인하지 못했어요. TV가 켜져 있는지 확인하고 다시 눌러 주세요")
                drawOutput()
            }
        }.start()
    }

    private fun readVolumes() {
        val dlg = busy("기기 음량 읽는 중…")
        Thread {
            val v1 = Player.readSlotVolume(applicationContext, 1)
            val v2 = Player.readSlotVolume(applicationContext, 2)
            runOnUiThread {
                dlg.dismiss()
                v1?.let { Prefs.slot1.vol = it }
                v2?.let { Prefs.slot2.vol = it }
                drawOutput()
                toast("스피커 1: ${v1?.let { "$it%" } ?: "실패"}, 스피커 2: ${v2?.let { "$it%" } ?: "실패"}")
            }
        }.start()
    }

    // ---------- 고정 IP 안내 (주소가 자주 바뀌는 집만) ----------

    private fun drawFixedIpTip() {
        val c = this
        tipBox.removeAllViews()
        if (Prefs.rediscoverCount < 3 || Prefs.hideFixedIpTip) return
        val k = Ui.card(c).apply { background = Ui.rounded(0xFF2D2A1E.toInt(), 14, c) }
        k.addView(Ui.text(c, "💡 고정 IP를 설정하면 빨라져요", 15f, 0xFFFFD54F.toInt()))
        val devs = (1..2).map { Prefs.slot(it) }.filter { it.isSet && it.host.isNotEmpty() }
            .joinToString("\n") { "• ${it.label} ${it.name}: 지금 ${it.host}" }
        k.addView(Ui.text(c, "공유기가 기기 주소(IP)를 자주 바꿔서 기기를 ${Prefs.rediscoverCount}번 다시 찾았어요. 다시 찾을 때마다 몇 초 늦어져요.\n\n$devs\n\n" +
            "공유기 앱에서 이 기기들에 지금 주소를 고정해 두세요.\n" +
            "UniFi: UniFi 앱 → 클라이언트(기기) → 기기 선택 → 설정 → '고정 IP(Fixed IP)' 켜기 → 지금 주소 그대로 저장\n" +
            "다른 공유기: 관리 화면 → DHCP → '주소 예약/고정 할당'", 13f, Ui.TEXT).apply { setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 6)) })
        val r = Ui.row(c)
        r.addView(Ui.smallButton(c, "고정했어요") { Prefs.rediscoverCount = 0; drawFixedIpTip() }, LinearLayout.LayoutParams(0, Ui.dp(c, 44), 1f).apply { rightMargin = Ui.dp(c, 6) })
        r.addView(Ui.smallButton(c, "다시 보지 않기") { Prefs.hideFixedIpTip = true; drawFixedIpTip() }, LinearLayout.LayoutParams(0, Ui.dp(c, 44), 1f))
        k.addView(r)
        tipBox.addView(Ui.spacer(c, 10))
        tipBox.addView(k)
    }

    // ---------- 집 Wi-Fi ----------

    /** 주변 Wi-Fi 중 집 Wi-Fi 고르기 (여러 개 가능: 2.4G/5G 등) */
    private fun pickHomeWifi() {
        if (!HomeNet.hasLocationPermission(this)) {
            AlertDialog.Builder(this).setTitle("위치 권한이 필요해요")
                .setMessage("안드로이드는 Wi-Fi 이름을 위치 정보로 취급해요. 집 Wi-Fi인지 확인하는 데만 쓰고, 위치는 사용하지 않아요.")
                .setPositiveButton("허용하기") { _, _ ->
                    askLoc.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                }.setNegativeButton("취소", null).show()
            return
        }
        if (!HomeNet.isLocationOn(this)) {
            AlertDialog.Builder(this).setTitle("위치를 켜 주세요")
                .setMessage("폰의 위치가 꺼져 있으면 Wi-Fi 이름을 확인할 수 없어요.")
                .setPositiveButton(Fix.LOCATION.button) { _, _ -> Fix.LOCATION.open(this) }
                .setNegativeButton("취소", null).show()
            return
        }
        val cur = HomeNet.currentSsid(this)
        val list = (HomeNet.nearbySsids(this) + Prefs.homeSsids).distinct()
        if (list.isEmpty()) { toast("주변 Wi-Fi를 찾지 못했어요. 잠시 뒤 다시 눌러 주세요"); return }
        val checked = BooleanArray(list.size) { list[it] in Prefs.homeSsids }
        AlertDialog.Builder(this).setTitle("집 Wi-Fi를 골라 주세요")
            .setMultiChoiceItems(list.map { if (it == cur) "$it  (지금 연결됨)" else it }.toTypedArray(), checked) { _, i, b -> checked[i] = b }
            .setPositiveButton("저장") { _, _ ->
                Prefs.homeSsids = list.filterIndexed { i, _ -> checked[i] }.toSet()
                HomeNet.rememberIfHome(this)
                drawOutput()
                toast(if (Prefs.homeSsids.isEmpty()) "집 Wi-Fi를 고르지 않았어요" else "집 Wi-Fi를 저장했어요")
            }
            .setNegativeButton("취소", null).show()
    }

    // ---------- 블루투스 ----------

    private fun pickBt() {
        if (!Bt.hasPermission(this)) { askBt.launch(android.Manifest.permission.BLUETOOTH_CONNECT); return }
        if (!Bt.isOn(this)) { toast("블루투스를 켜 주세요"); Bt.openSettings(this); return }
        val list = Bt.pairedAudio(this)
        if (list.isEmpty()) { toast("페어링된 스피커가 없어요. '새 스피커 추가'를 눌러 주세요"); return }
        val now = Bt.connectedSpeaker(this)
        AlertDialog.Builder(this).setTitle("블루투스 스피커 연결")
            .setItems(list.map { val nm = Bt.nameOf(it); if (nm == now) "$nm (연결됨)" else nm }.toTypedArray()) { _, i ->
                val d = list[i]
                Prefs.btName = Bt.nameOf(d)
                toast("${Bt.nameOf(d)} 연결 중…")
                Bt.connect(this, d) { ok ->
                    runOnUiThread {
                        if (ok) {
                            setOutput(Output.BT)
                            btStatus.postDelayed({ drawOutput() }, 3000)
                        } else {
                            AlertDialog.Builder(this).setTitle("폰 설정에서 연결해 주세요")
                                .setMessage("이 폰은 앱에서 바로 연결하는 걸 막아 두었어요. 블루투스 설정에서 '${Bt.nameOf(d)}'를 눌러 연결한 뒤 돌아와 주세요.")
                                .setPositiveButton("블루투스 설정 열기") { _, _ -> setOutput(Output.BT); Bt.openSettings(this) }
                                .setNegativeButton("취소", null).show()
                        }
                    }
                }
            }.show()
    }

    /** 새 스피커 찾기 + 페어링 (안드로이드 기기 선택 창) */
    private fun addBt() {
        try {
            val mgr = getSystemService(android.companion.CompanionDeviceManager::class.java)
            val req = android.companion.AssociationRequest.Builder()
                .addDeviceFilter(android.companion.BluetoothDeviceFilter.Builder().build())
                .setSingleDevice(false).build()
            @Suppress("DEPRECATION")
            mgr.associate(req, object : android.companion.CompanionDeviceManager.Callback() {
                override fun onDeviceFound(chooserLauncher: android.content.IntentSender) {
                    cdm.launch(androidx.activity.result.IntentSenderRequest.Builder(chooserLauncher).build())
                }
                override fun onFailure(error: CharSequence?) { runOnUiThread { toast("기기를 찾지 못했어요. 스피커를 페어링 모드로 켜 주세요") } }
            }, null)
        } catch (e: Exception) {
            AppLog.d("새 스피커 추가 실패: ${e.message}")
            Bt.openSettings(this)
        }
    }

    // =====================================================================
    // 🎙 음성 인식
    // =====================================================================

    private fun buildVoice(): LinearLayout {
        val c = this
        val voice = Ui.column(c)
        voice.addView(Ui.section(c, "켜기 · 빅스비"))
        voice.addView(Ui.switch(c, "앱을 열면 음성 인식 자동 켜기", Prefs.autoListenOnOpen) { Prefs.autoListenOnOpen = it })
        voice.addView(note("빅스비: \"하이 빅스비, 이놈아저씨 열어줘\" → 앱이 열리며 음성 인식이 켜져요. 빅스비 빠른 명령어에 \"이놈아저씨 켜줘\" = \"이놈아저씨 열어줘\"로 등록하면 더 짧게 부를 수 있어요."))
        voice.addView(note("음성 인식은 ${Prefs.autoOffMin}분 동안 명령이 없으면 자동으로 꺼져요."))
        voice.addView(Ui.switch(c, "음성 인식 켤 때 기기 자동 준비", Prefs.autoPrepare) { Prefs.autoPrepare = it })
        voice.addView(Ui.section(c, "👑 대표 폰"))
        voice.addView(Ui.switch(c, "대표 폰 (Wi-Fi 없을 때 이 폰만 음성에 반응)", Prefs.leaderPhone) { Prefs.leaderPhone = it })
        voice.addView(note("차 안처럼 Wi-Fi가 없으면 폰끼리 신호를 못 주고받아 겹쳐 재생될 수 있어요. 가족 중 한 사람만 켜 주세요. 화면 버튼은 누구나 쓸 수 있어요."))
        voice.addView(Ui.section(c, "예약"))
        voice.addView(Ui.switch(c, "예약 알림 켜기", Prefs.scheduleOn) { Prefs.scheduleOn = it; Schedule.apply(c) })
        val timeBtn = Ui.smallButton(c, "") {}
        fun timeText() = "알림 시각: %02d:%02d".format(Prefs.scheduleMinute / 60, Prefs.scheduleMinute % 60)
        timeBtn.text = timeText()
        timeBtn.setOnClickListener {
            android.app.TimePickerDialog(c, { _, h, m ->
                Prefs.scheduleMinute = h * 60 + m; timeBtn.text = timeText(); Schedule.apply(c)
            }, Prefs.scheduleMinute / 60, Prefs.scheduleMinute % 60, false).show()
        }
        voice.addView(timeBtn)
        val days = Ui.row(c).apply { setPadding(0, Ui.dp(c, 6), 0, 0) }
        val dayNames = listOf("월", "화", "수", "목", "금", "토", "일")
        fun drawDays() {
            days.removeAllViews()
            dayNames.forEachIndexed { i, d ->
                val bit = 1 shl i
                val on = Prefs.scheduleDays and bit != 0
                days.addView(Ui.smallButton(c, d, if (on) Ui.RED else 0xFF3A3A46.toInt()) {
                    Prefs.scheduleDays = Prefs.scheduleDays xor bit; drawDays(); Schedule.apply(c)
                }, LinearLayout.LayoutParams(0, Ui.dp(c, 44), 1f).apply { rightMargin = Ui.dp(c, 4) })
            }
        }
        drawDays()
        voice.addView(days)
        voice.addView(note("정한 시각에 알림이 와요. 알림의 [켜기]를 누르면 음성 인식이 켜져요."))
        voice.addView(Ui.section(c, "인식 방식"))
        voice.addView(Ui.switch(c, "음성 인식 시작음 끄기 (폰 미디어 소리 음소거)", Prefs.muteBeep) { Prefs.muteBeep = it })
        voice.addView(note("유튜브 등 다른 소리가 나오고 있으면 음소거하지 않아요."))
        voice.addView(Ui.switch(c, "기기 안 음성 인식 (유튜브 멈춤 줄이기)", Prefs.onDeviceStt) { Prefs.onDeviceStt = it })
        return voice
    }

    // =====================================================================
    // 👨‍👩‍👧 이름·호칭
    // =====================================================================

    private fun buildBasic(): LinearLayout {
        val c = this
        val basic = Ui.column(c)
        basic.addView(Ui.section(c, "사용자 (대사 속 호칭)"))
        val roleNote = note("")
        fun updRole() { roleNote.text = "지금 호칭: \"${Prefs.role.call}\"  (예: \"누가 ${Prefs.role.call} 말 안 듣니\")" }
        val group = Ui.radio(c, Role.values().toList(), { if (it == Role.CUSTOM && Prefs.customCall.isNotEmpty()) "직접 입력 (${Prefs.customCall})" else it.label },
            Prefs.role, horizontal = false) { r ->
            if (r == Role.CUSTOM) {
                MainActivity.askCustomCall(this) { Prefs.role = Role.CUSTOM; recreate() }
            } else { Prefs.role = r; updRole() }
        }
        basic.addView(group)
        updRole()
        basic.addView(roleNote)
        if (Prefs.role == Role.CUSTOM) basic.addView(Ui.smallButton(c, "호칭 바꾸기") { MainActivity.askCustomCall(this) { recreate() } })

        basic.addView(Ui.section(c, "아이 이름"))
        val n1 = Ui.edit(c, Prefs.name1, "이름 1 (예: 철수)")
        val a1 = Ui.edit(c, Prefs.name1Alias, "비슷하게 들리는 말 (예: 철스, 철우)")
        val n2 = Ui.edit(c, Prefs.name2, "이름 2 (예: 영희)")
        val a2 = Ui.edit(c, Prefs.name2Alias, "비슷하게 들리는 말 (예: 영이, 영키)")
        basic.addView(n1); basic.addView(a1); basic.addView(n2); basic.addView(a2)
        basic.addView(Ui.text(c,
            "음성 인식이 이름을 다르게 적을 때가 있어요. 예를 들어 \"철수\"를 \"철스\"나 \"철우\"로 적는 경우예요.\n" +
            "이렇게 잘못 적히는 말을 쉼표(,)로 구분해서 여러 개 넣으면 이름으로 알아들어요.\n" +
            "입력 예: 철스, 철우, 철쑤\n" +
            "띄어쓰기는 상관없어요. \"철스,철우\"나 \"철스, 철우\" 모두 똑같아요.\n" +
            "이름이 어떻게 적히는지 모르겠다면: 음성 인식을 켜고 이름을 말한 뒤, 설정 → ⚙ 기타 → 진단 기록 보기에서 \"들림:\"으로 시작하는 줄을 확인해 보세요. 거기 적힌 말을 그대로 넣으면 돼요.",
            12f).apply { setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 6)) })
        basic.addView(Ui.smallButton(c, "이름 저장 (음성 다시 만들기)") {
            Prefs.name1 = n1.text.toString().trim(); Prefs.name2 = n2.text.toString().trim()
            Prefs.name1Alias = a1.text.toString(); Prefs.name2Alias = a2.text.toString()
            Toast.makeText(c, "저장했어요. 메인 화면에서 음성을 다시 만들어요", Toast.LENGTH_SHORT).show()
            finish()
        })
        return basic
    }

    // =====================================================================
    // 💬 대사
    // =====================================================================

    private var linesTab = ""

    private fun buildLines(): LinearLayout {
        val c = this
        val lines = Ui.column(c)
        lines.addView(Ui.spacer(c, 8))
        lines.addView(Ui.smallButton(c, "🔊 목소리 고르기 · 대사 미리듣기") {
            startActivity(Intent(c, PreviewActivity::class.java))
        })
        lines.addView(Ui.switch(c, "효과음 (뚜벅뚜벅 발소리)", Prefs.effects) { Prefs.effects = it })
        lines.addView(note("바꾸면 메인 화면에서 음성을 다시 만들어요"))
        lines.addView(Ui.section(c, "대사 켜기/끄기"))
        lines.addView(note("꺼진 대사는 버튼을 눌러도, 말해도 재생되지 않아요."))
        val items = Scenario.tabs.map { it.id to it.label } + ("end" to "🚪 마무리")
        linesTab = items.first().first
        val list = Ui.column(c)
        fun draw() {
            list.removeAllViews()
            for (cmd in Scenario.commands.filter { it.category == linesTab }) {
                list.addView(Ui.switch(c, cmd.label.replace("[이름]", "○○").replace("[누가]가 [누구]", "○○가 ○○"), Prefs.isEnabled(cmd.id)) { on -> Prefs.setEnabled(cmd.id, on) }
                    .apply { textSize = 14f })
            }
            val all = Ui.row(c).apply { setPadding(0, Ui.dp(c, 6), 0, 0) }
            all.addView(Ui.smallButton(c, "이 탭 모두 켜기") { Scenario.commands.filter { it.category == linesTab }.forEach { Prefs.setEnabled(it.id, true) }; draw() },
                LinearLayout.LayoutParams(0, Ui.dp(c, 42), 1f).apply { rightMargin = Ui.dp(c, 6) })
            all.addView(Ui.smallButton(c, "이 탭 모두 끄기") { Scenario.commands.filter { it.category == linesTab }.forEach { Prefs.setEnabled(it.id, false) }; draw() },
                LinearLayout.LayoutParams(0, Ui.dp(c, 42), 1f))
            list.addView(all)
        }
        lines.addView(Ui.spacer(c, 6))
        lines.addView(Ui.tabBar(c, items, { linesTab }, textSp = 13f) { linesTab = it; draw() })
        lines.addView(list)
        draw()
        return lines
    }

    // =====================================================================
    // ⚙ 기타
    // =====================================================================

    private fun buildEtc(): LinearLayout {
        val c = this
        val etc = Ui.column(c)
        etc.addView(Ui.section(c, "여러 폰에서 겹쳐 재생 막기"))
        etc.addView(Ui.radio(c, DedupMode.values().toList(), { it.label }, Prefs.dedupMode, horizontal = false) { Prefs.dedupMode = it })
        etc.addView(note("막는 시간은 재생 중인 소리 길이만큼이에요. '오지 마세요/안녕히 가세요'는 막지 않아요."))
        etc.addView(Ui.section(c, "설정 공유 (가족끼리 같은 설정 쓰기)"))
        etc.addView(Ui.smallButton(c, "📤 내 설정 공유하기") { shareSettings() })
        etc.addView(Ui.spacer(c, 6))
        etc.addView(Ui.smallButton(c, "📥 설정 코드 붙여넣기") { pasteSettings() })
        etc.addView(Ui.spacer(c, 6))
        etc.addView(Ui.smallButton(c, "⭐ 기본 설정으로 되돌리기") { resetRecommended() })
        etc.addView(note("사용자(호칭)와 대표 폰은 공유되지 않아요. 각자 고르세요."))
        etc.addView(Ui.section(c, "🧪 실험 기능"))
        etc.addView(Ui.switch(c, "실험 기능: 사운드바 완전히 끄기", Prefs.expSoundbarOff) { Prefs.expSoundbarOff = it })
        etc.addView(note("앱이 깨운 사운드바만, 음성 인식 자동 꺼짐(${Prefs.autoOffMin}분)이나 🔌 기기 준비를 끌 때 완전히 꺼요. 모델에 따라 안 될 수 있어요 (결과는 진단 기록에 남아요)."))
        etc.addView(Ui.section(c, "기타"))
        etc.addView(Ui.smallButton(c, "📝 업데이트 내역") { showChangelog() })
        etc.addView(Ui.spacer(c, 8))
        etc.addView(Ui.smallButton(c, "진단 기록 보기") { showLog() })
        etc.addView(Ui.spacer(c, 8))
        etc.addView(Ui.smallButton(c, "음성 다시 만들기") {
            Prefs.clipsSignature = ""
            Toast.makeText(c, "메인 화면에서 음성을 다시 만들어요", Toast.LENGTH_SHORT).show()
            finish()
        })
        etc.addView(Ui.text(c, "\n버전 ${packageManager.getPackageInfo(packageName, 0).versionName}", 12f))
        return etc
    }

    private fun showLog() {
        val log = AppLog.dump().ifEmpty { "(기록 없음)" }
        val tv = Ui.text(this, log, 11f, Ui.TEXT).apply { setTextIsSelectable(true); setPadding(24, 24, 24, 24) }
        AlertDialog.Builder(this).setTitle("진단 기록")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("복사") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("log", log))
                toast("복사했어요")
            }
            .setNegativeButton("닫기", null).show()
    }

    private fun shareSettings() {
        val code = Prefs.exportCode()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("settings", code))
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "이놈아저씨 앱 설정 코드예요. 앱 설정 > ⚙ 기타 > 설정 코드 붙여넣기에 넣어 주세요.\n\n$code")
        }
        toast("설정 코드를 복사했어요")
        startActivity(Intent.createChooser(send, "설정 보내기"))
    }

    private fun pasteSettings() {
        val clip = try {
            getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null } ?: ""
        val e = Ui.edit(this, if (clip.contains("이놈아저씨설정:")) clip.substring(clip.indexOf("이놈아저씨설정:")) else "", "설정 코드")
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        AlertDialog.Builder(this).setTitle("설정 코드 붙여넣기")
            .setMessage("가족에게 받은 설정 코드를 넣어 주세요.")
            .setView(e)
            .setPositiveButton("적용") { _, _ ->
                if (Prefs.importCode(e.text.toString())) {
                    Schedule.apply(this)
                    toast("적용했어요. 메인 화면에서 필요하면 음성을 다시 만들어요")
                    recreate()
                } else toast("코드를 읽지 못했어요")
            }
            .setNegativeButton("취소", null).show()
    }

    private fun resetRecommended() {
        AlertDialog.Builder(this).setTitle("기본 설정으로 되돌릴까요?")
            .setMessage("음량·기기·목소리·대사 켜기/끄기 등이 기본(추천) 설정으로 돌아가요. (사용자는 그대로)")
            .setPositiveButton("맞추기") { _, _ ->
                Prefs.resetToRecommended()
                Schedule.apply(this)
                toast("기본 설정으로 되돌렸어요")
                recreate()
            }
            .setNegativeButton("취소", null).show()
    }

    private fun showChangelog() {
        val text = Changelog.all(this).joinToString("\n\n") { e -> "■ ${e.name}  (${e.date})\n" + e.items.joinToString("\n") { "• $it" } }
        val tv = Ui.text(this, text, 14f, Ui.TEXT).apply { setPadding(48, 24, 48, 24) }
        AlertDialog.Builder(this).setTitle("📝 업데이트 내역")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("닫기", null).show()
    }

    override fun onResume() {
        super.onResume()
        HomeNet.rememberIfHome(this)
        if (::btStatus.isInitialized) drawOutput()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
