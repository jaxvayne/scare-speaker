package com.scarespeaker

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    private lateinit var castLabel: TextView
    private lateinit var wifiCard: LinearLayout
    private lateinit var btCard: LinearLayout
    private lateinit var btStatus: TextView
    private lateinit var phoneCard: LinearLayout
    private lateinit var phoneStatus: TextView
    private lateinit var wifiStatus: TextView
    private lateinit var homeLabel: TextView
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
    private lateinit var dlnaLabel: TextView
    private val steppers = mutableListOf<LinearLayout>()

    private lateinit var outTabs: LinearLayout
    private val pages = LinkedHashMap<String, LinearLayout>()
    private lateinit var pageTabs: LinearLayout
    private var page = "basic"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val outer = Ui.column(c, 16)
        outer.addView(Ui.backBar(c, "설정"))
        pageTabs = Ui.column(c)
        outer.addView(pageTabs)
        val holder = Ui.column(c)
        outer.addView(holder)

        // ---------- 👤 기본 ----------
        val basic = Ui.column(c)
        basic.addView(Ui.section(c, "사용자"))
        basic.addView(Ui.radio(c, Role.values().toList(), { it.label }, Prefs.role, horizontal = false) { Prefs.role = it })
        basic.addView(Ui.text(c, "대사 속 호칭이 바뀌어요 (예: \"누가 엄마 말씀 안 듣니\")", 12f))
        basic.addView(Ui.section(c, "아이 이름"))
        val n1 = edit(Prefs.name1, "이름 1")
        val a1 = edit(Prefs.name1Alias, "비슷하게 들리는 말 (쉼표로, 예: 연어,연욱)")
        val n2 = edit(Prefs.name2, "이름 2")
        val a2 = edit(Prefs.name2Alias, "비슷하게 들리는 말 (쉼표로)")
        basic.addView(n1); basic.addView(a1); basic.addView(n2); basic.addView(a2)
        basic.addView(Ui.text(c, "음성 인식이 이름을 다르게 적을 때(예: 연우→연어) 여기에 넣으면 이름으로 알아들어요.", 12f))
        basic.addView(Ui.smallButton(c, "이름 저장 (음성 다시 만들기)") {
            Prefs.name1 = n1.text.toString(); Prefs.name2 = n2.text.toString()
            Prefs.name1Alias = a1.text.toString(); Prefs.name2Alias = a2.text.toString()
            Toast.makeText(c, "저장했어요. 메인 화면에서 음성을 다시 만들어요", Toast.LENGTH_SHORT).show()
            finish()
        })
        pages["basic"] = basic

        // ---------- 🔊 출력 ----------
        val out = Ui.column(c)
        out.addView(Ui.text(c, "하나만 골라 써요. 탭을 누르면 그 방식으로 바뀌어요.", 12f).apply { setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 6)) })
        outTabs = Ui.row(c)
        out.addView(outTabs)
        out.addView(Ui.spacer(c, 8))
        phoneCard = Ui.card(c); btCard = Ui.card(c); wifiCard = Ui.card(c)

        // ① 폰 스피커
        phoneStatus = Ui.text(c, "", 13f)
        phoneCard.addView(phoneStatus)
        phoneCard.addView(Ui.stepper(c, "폰 음량", { "${Prefs.phoneVolume} / ${Player.btMaxVolume()}" },
            { Prefs.phoneVolume = Prefs.phoneVolume - 1; Player.applyLiveBtVolume() },
            { Prefs.phoneVolume = (Prefs.phoneVolume + 1).coerceAtMost(Player.btMaxVolume()); Player.applyLiveBtVolume() }))
        phoneCard.addView(testButton())
        out.addView(phoneCard)

        // ② 블루투스
        btStatus = Ui.text(c, "", 13f)
        btCard.addView(btStatus)
        val br = Ui.row(c).apply { setPadding(0, Ui.dp(c, 8), 0, 0) }
        br.addView(Ui.smallButton(c, "연결하기") { pickBt() }, LinearLayout.LayoutParams(0, Ui.dp(c, 46), 1f).apply { rightMargin = Ui.dp(c, 6) })
        br.addView(Ui.smallButton(c, "새 스피커 추가") { addBt() }, LinearLayout.LayoutParams(0, Ui.dp(c, 46), 1f))
        btCard.addView(br)
        btCard.addView(Ui.stepper(c, "블루투스 음량", { "${Prefs.btVolume} / ${Player.btMaxVolume()}" },
            { Prefs.btVolume = Prefs.btVolume - 1; Player.applyLiveBtVolume() },
            { Prefs.btVolume = (Prefs.btVolume + 1).coerceAtMost(Player.btMaxVolume()); Player.applyLiveBtVolume() }))
        btCard.addView(Ui.text(c, "연결이 안 되어 있으면 폰 스피커로 새지 않게 재생하지 않아요.", 12f))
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
        wifiCard.addView(Ui.text(c, "집 Wi-Fi에서만 재생해요 (회사·공공장소 Wi-Fi에서 실수로 나가지 않게)", 12f))
        wifiCard.addView(Ui.radio(c, Target.values().toList(), { it.label }, Prefs.target) { Prefs.target = it })
        castLabel = Ui.text(c, "", 14f, Ui.TEXT)
        dlnaLabel = Ui.text(c, "", 14f, Ui.TEXT)
        val castRow = Ui.row(c)
        castRow.addView(castLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        castRow.addView(Ui.smallButton(c, "찾기") { pickCast() })
        castRow.addView(Ui.smallButton(c, "IP") { enterCastIp() })
        val dlnaRow = Ui.row(c)
        dlnaRow.addView(dlnaLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dlnaRow.addView(Ui.smallButton(c, "찾기") { pickDlna() })
        wifiCard.addView(castRow)
        wifiCard.addView(Ui.spacer(c, 6))
        wifiCard.addView(dlnaRow)
        updateDeviceLabels()
        steppers += Ui.stepper(c, "LG 스피커 음량", Ui::castVolumeText, Ui::castMinus, Ui::castPlus)
        steppers += Ui.stepper(c, "스탠바이미 음량", { "${Prefs.dlnaVolume}" }, Ui::dlnaMinus, Ui::dlnaPlus)
        steppers += Ui.stepper(c, "스탠바이미 지연", Ui::delayText, { Prefs.dlnaDelayMs -= 10 }, { Prefs.dlnaDelayMs += 10 })
        steppers.forEach { wifiCard.addView(it) }
        wifiCard.addView(Ui.text(c, "지연: 둘 다 재생할 때 스탠바이미가 늦게 들리면 −, 빨리 들리면 +", 12f))
        wifiCard.addView(Ui.smallButton(c, "기기의 지금 음량 가져오기") { readVolumes() })
        wifiCard.addView(testButton())
        out.addView(wifiCard)

        out.addView(Ui.spacer(c, 8))
        out.addView(Ui.switch(c, "재생 끝나면 원래 음량으로 되돌리기", Prefs.restoreVolume) { Prefs.restoreVolume = it })
        out.addView(Ui.text(c, "테스트 소리", 13f).apply { setPadding(0, Ui.dp(c, 8), 0, 0) })
        out.addView(Ui.radio(c, TestSound.values().toList(), { it.label }, Prefs.testSound) { Prefs.testSound = it })
        pages["out"] = out

        // ---------- 🎙 음성 인식 ----------
        val voice = Ui.column(c)
        voice.addView(Ui.section(c, "켜기 · 빅스비"))
        voice.addView(Ui.switch(c, "앱을 열면 음성 인식 자동 켜기", Prefs.autoListenOnOpen) { Prefs.autoListenOnOpen = it })
        voice.addView(Ui.text(c, "빅스비: \"하이 빅스비, 이놈아저씨 열어줘\" → 앱이 열리며 음성 인식이 켜져요. 빅스비 빠른 명령어에 \"이놈아저씨 켜줘\" = \"이놈아저씨 열어줘\"로 등록하면 더 짧게 부를 수 있어요.", 12f))
        voice.addView(Ui.text(c, "음성 인식은 ${Prefs.autoOffMin}분 동안 명령이 없으면 자동으로 꺼져요.", 12f))
        voice.addView(Ui.switch(c, "음성 인식 켤 때 기기 자동 준비", Prefs.autoPrepare) { Prefs.autoPrepare = it })
        voice.addView(Ui.section(c, "👑 대표 폰"))
        voice.addView(Ui.switch(c, "대표 폰 (Wi-Fi 없을 때 이 폰만 음성에 반응)", Prefs.leaderPhone) { Prefs.leaderPhone = it })
        voice.addView(Ui.text(c, "차 안처럼 Wi-Fi가 없으면 폰끼리 신호를 못 주고받아 겹쳐 재생될 수 있어요. 가족 중 한 사람만 켜 주세요. 화면 버튼은 누구나 쓸 수 있어요.", 12f))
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
        voice.addView(Ui.text(c, "정한 시각에 알림이 와요. 알림의 [켜기]를 누르면 음성 인식이 켜져요.", 12f))
        voice.addView(Ui.section(c, "인식 방식"))
        voice.addView(Ui.switch(c, "음성 인식 시작음 끄기 (폰 미디어 소리 음소거)", Prefs.muteBeep) { Prefs.muteBeep = it })
        voice.addView(Ui.text(c, "유튜브 등 다른 소리가 나오고 있으면 음소거하지 않아요.", 12f))
        voice.addView(Ui.switch(c, "기기 안 음성 인식 (유튜브 멈춤 줄이기)", Prefs.onDeviceStt) { Prefs.onDeviceStt = it })
        pages["voice"] = voice

        // ---------- 💬 대사 ----------
        val lines = Ui.column(c)
        lines.addView(Ui.spacer(c, 8))
        lines.addView(Ui.smallButton(c, "🔊 목소리 고르기 · 대사 미리듣기") {
            startActivity(android.content.Intent(c, PreviewActivity::class.java))
        })
        lines.addView(Ui.switch(c, "효과음 (뚜벅뚜벅 발소리)", Prefs.effects) { Prefs.effects = it })
        lines.addView(Ui.text(c, "바꾸면 메인 화면에서 음성을 다시 만들어요", 12f))
        lines.addView(Ui.section(c, "대사 켜기/끄기"))
        lines.addView(Ui.text(c, "꺼진 대사는 버튼을 눌러도, 말해도 재생되지 않아요.", 12f))
        for (cat in Scenario.tabs.map { it.id } + "end") {
            lines.addView(Ui.text(c, Scenario.categoryLabel(cat), 14f, Ui.TEXT).apply { setPadding(0, Ui.dp(c, 10), 0, 0) })
            for (cmd in Scenario.commands.filter { it.category == cat }) {
                lines.addView(Ui.switch(c, cmd.label.replace("[이름]", "○○").replace("[누가]가 [누구]", "○○가 ○○"), Prefs.isEnabled(cmd.id)) { on -> Prefs.setEnabled(cmd.id, on) }
                    .apply { textSize = 14f })
            }
        }
        pages["lines"] = lines

        // ---------- ⚙ 기타 ----------
        val etc = Ui.column(c)
        etc.addView(Ui.section(c, "여러 폰에서 겹쳐 재생 막기"))
        etc.addView(Ui.radio(c, DedupMode.values().toList(), { it.label }, Prefs.dedupMode, horizontal = false) { Prefs.dedupMode = it })
        etc.addView(Ui.text(c, "막는 시간은 재생 중인 소리 길이만큼이에요. '오지 마세요/안녕히 가세요'는 막지 않아요.", 12f))
        etc.addView(Ui.section(c, "설정 공유 (가족끼리 같은 설정 쓰기)"))
        etc.addView(Ui.smallButton(c, "📤 내 설정 공유하기") { shareSettings() })
        etc.addView(Ui.spacer(c, 6))
        etc.addView(Ui.smallButton(c, "📥 설정 코드 붙여넣기") { pasteSettings() })
        etc.addView(Ui.spacer(c, 6))
        etc.addView(Ui.smallButton(c, "⭐ 기본 설정으로 되돌리기") { resetRecommended() })
        etc.addView(Ui.text(c, "사용자(아빠/엄마/할머니)와 대표 폰은 공유되지 않아요. 각자 고르세요.", 12f))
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
        pages["etc"] = etc

        for (pg in pages.values) holder.addView(pg)
        page = savedInstanceState?.getString("page") ?: page
        drawPages()
        drawOutput()
        setContentView(ScrollView(c).apply { setBackgroundColor(Ui.BG); addView(outer) })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page)
    }

    private fun drawPages() {
        val labels = linkedMapOf("basic" to "👤 기본", "out" to "🔊 출력", "voice" to "🎙 음성 인식", "lines" to "💬 대사", "etc" to "⚙ 기타")
        pageTabs.removeAllViews()
        for (chunk in labels.entries.toList().chunked(3)) {
            val r = Ui.row(this)
            for ((id, label) in chunk) {
                r.addView(Ui.smallButton(this, label, if (id == page) Ui.RED else 0xFF3A3A46.toInt()) { page = id; drawPages() },
                    LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f).apply {
                        rightMargin = Ui.dp(this@SettingsActivity, 6); bottomMargin = Ui.dp(this@SettingsActivity, 6)
                    })
            }
            repeat(3 - chunk.size) { r.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
            pageTabs.addView(r)
        }
        for ((id, v) in pages) v.visibility = if (id == page) android.view.View.VISIBLE else android.view.View.GONE
    }

    /** 지금 고른 출력으로 5초 테스트 */
    private fun testButton() = Ui.bigButton(this, "▶ 5초 테스트", Ui.GREEN, 52) {
        ScareService.sendTest(this, 5000)
    }

    private fun edit(value: String, hint: String) = EditText(this).apply {
        setText(value); this.hint = hint; inputType = InputType.TYPE_CLASS_TEXT
        setTextColor(Ui.TEXT); setHintTextColor(Ui.SUB)
    }

    private fun updateDeviceLabels() {
        castLabel.text = "스피커: " + Prefs.castName.ifEmpty { "선택 안 됨 (찾기로 선택)" }
        dlnaLabel.text = "스탠바이미: " + Prefs.dlnaName.ifEmpty { "선택 안 됨 (찾기로 선택)" }
    }

    private fun refreshSteppers() = steppers.forEach { (it.tag as? Runnable)?.run() }

    private fun busy(msg: String): AlertDialog =
        AlertDialog.Builder(this).setMessage(msg).setCancelable(false).show()

    private fun pickCast() {
        val dlg = busy("스피커 찾는 중… (몇 초 걸려요)")
        Thread {
            val list = try { Discovery.findCast(applicationContext) } catch (e: Exception) { emptyList() }
            runOnUiThread {
                dlg.dismiss()
                if (list.isEmpty()) { toast("찾지 못했어요. 같은 Wi-Fi인지 확인해 주세요"); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle("스피커 고르기")
                    .setItems(list.map { "${it.name} (${it.host})" }.toTypedArray()) { _, i ->
                        val d = list[i]
                        Prefs.castName = d.name; Prefs.castHost = d.host; Prefs.castPort = d.port
                        updateDeviceLabels()
                    }.show()
            }
        }.start()
    }

    private fun enterCastIp() {
        val e = edit(Prefs.castHost, "예: 192.168.1.50").apply { inputType = InputType.TYPE_CLASS_PHONE }
        AlertDialog.Builder(this).setTitle("스피커 IP 직접 입력")
            .setMessage("Google Home 앱 > 스피커 > 설정 > 기기 정보에서 IP 주소를 확인할 수 있어요.")
            .setView(e)
            .setPositiveButton("연결 확인") { _, _ ->
                val ip = e.text.toString().trim()
                if (ip.isEmpty()) return@setPositiveButton
                if (Player.isTvHost(ip)) { toast("$ip 는 스탠바이미 주소예요. 사운드바 IP를 넣어 주세요"); return@setPositiveButton }
                val dlg = busy("연결 확인 중…")
                Thread {
                    val ok = try { CastClient.connect(ip, 8009).also { it.getVolume(); it.close() }; true }
                    catch (ex: Exception) { AppLog.d("IP 연결 실패 $ip: ${ex.message}"); false }
                    runOnUiThread {
                        dlg.dismiss()
                        if (ok) {
                            Prefs.castHost = ip; Prefs.castPort = 8009; Prefs.castName = "직접 입력 $ip"
                            updateDeviceLabels(); toast("연결돼요. 저장했어요")
                        } else toast("연결하지 못했어요. IP와 스피커 전원을 확인해 주세요")
                    }
                }.start()
            }
            .setNegativeButton("취소", null).show()
    }

    private fun pickDlna() {
        val dlg = busy("스탠바이미 찾는 중… (TV가 켜져 있어야 해요)")
        Thread {
            val list = try { Discovery.findDlna(applicationContext) } catch (e: Exception) { emptyList() }
            runOnUiThread {
                dlg.dismiss()
                if (list.isEmpty()) { toast("찾지 못했어요. TV를 켜고 같은 Wi-Fi인지 확인해 주세요"); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle("TV 고르기")
                    .setItems(list.map { it.name }.toTypedArray()) { _, i ->
                        Prefs.dlnaName = list[i].name; Prefs.dlnaLocation = list[i].location
                        updateDeviceLabels()
                    }.show()
            }
        }.start()
    }

    private fun readVolumes() {
        val dlg = busy("기기 음량 읽는 중…")
        Thread {
            val (cv, dv) = Player.readDeviceVolumes(applicationContext)
            runOnUiThread {
                dlg.dismiss()
                cv?.let { Prefs.castVolume = it.level }
                dv?.let { Prefs.dlnaVolume = it }
                refreshSteppers()
                updateDeviceLabels()
                toast("스피커: ${if (cv != null) "가져옴" else "실패"}, 스탠바이미: ${if (dv != null) "가져옴" else "실패"}")
            }
        }.start()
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
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, "이놈아저씨 앱 설정 코드예요. 앱 설정 > 설정 코드 붙여넣기에 넣어 주세요.\n\n$code")
        }
        toast("설정 코드를 복사했어요")
        startActivity(android.content.Intent.createChooser(send, "설정 보내기"))
    }

    private fun pasteSettings() {
        val clip = try {
            getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null } ?: ""
        val e = edit(if (clip.contains("이놈아저씨설정:")) clip.substring(clip.indexOf("이놈아저씨설정:")) else "", "설정 코드")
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

    override fun onResume() {
        super.onResume()
        HomeNet.rememberIfHome(this)
        if (::btStatus.isInitialized) drawOutput()
    }

    // ---------------- 출력 방식 ----------------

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
        phoneCard.visibility = if (o == Output.PHONE) android.view.View.VISIBLE else android.view.View.GONE
        btCard.visibility = if (o == Output.BT) android.view.View.VISIBLE else android.view.View.GONE
        wifiCard.visibility = if (o == Output.WIFI) android.view.View.VISIBLE else android.view.View.GONE
        phoneStatus.text = "✓ 사용 중 · 이 폰에서 소리가 나요"
        val n = Bt.connectedSpeaker(this)
        btStatus.text = "✓ 사용 중 · " + (if (n != null) "$n 연결됨" else "연결 안 됨")
        wifiStatus.text = "✓ 사용 중 · 같은 Wi-Fi의 LG 스피커/스탠바이미"
        val homes = Prefs.homeSsids
        homeLabel.text = "집 Wi-Fi: " + (if (homes.isEmpty()) "선택 안 됨" else homes.joinToString(", "))
    }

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
                .setPositiveButton("위치 설정 열기") { _, _ -> startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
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

    private fun showChangelog() {
        val text = Changelog.all(this).joinToString("\n\n") { e -> "■ ${e.name}  (${e.date})\n" + e.items.joinToString("\n") { "• $it" } }
        val tv = Ui.text(this, text, 14f, Ui.TEXT).apply { setPadding(48, 24, 48, 24) }
        AlertDialog.Builder(this).setTitle("📝 업데이트 내역")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("닫기", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
