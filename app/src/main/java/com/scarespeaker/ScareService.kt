package com.scarespeaker

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.concurrent.Executors

/**
 * 음성 인식과 재생을 맡는 포그라운드 서비스.
 * 켜져 있는 동안 알림창/잠금화면에 상태와 정지 버튼이 보인다.
 */
class ScareService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var recognizer: SpeechRecognizer? = null
    private var handledThisRound = false
    @Volatile private var ignoreUntil = 0L
    private var lastTrigger = 0L
    private var wakeAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var mutedStreams = false
    private var onDeviceFailed = false
    private var usingOnDevice = false
    private var loggedEngine = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "scare:svc").apply { setReferenceCounted(false) }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "scare:wifi").apply { setReferenceCounted(false) }
        SoundServer.ensure(Scenario.clipsDir(this))
    }

    @Volatile private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopping = false
        when (intent?.action) {
            ACTION_LISTEN_ON -> {
                if (!listening) {
                    listening = true; goForeground(); startListening()
                    if (Prefs.autoPrepare) prepare() // 음성 인식 켤 때 기기 자동 준비
                }
                touchActivity()
            }
            ACTION_LISTEN_OFF -> { stopListening(); goForeground(); release(); stopIfIdle() }
            ACTION_PREPARE_ON -> { goForeground(); prepare() }
            ACTION_CHECK -> {
                goForeground()
                preparing = true; notifyChanged()
                worker.execute {
                    try { Player.checkDevices(this) } catch (e: Exception) { AppLog.d("상태 확인 오류: ${e.message}") }
                    preparing = false; notifyChanged()
                    main.post { stopIfIdle() }
                }
            }
            ACTION_PREPARE_OFF -> { goForeground(); release(); main.postDelayed({ stopIfIdle() }, 300) }
            ACTION_STOP -> {
                goForeground()
                worker.execute {
                    Player.stop(restore = true)
                    Dedup.announceStop()
                    ignoreUntil = 0
                    notifyChanged()
                    main.post { stopIfIdle() }
                }
            }
            ACTION_PLAY -> {
                goForeground()
                val cmd = intent.getStringExtra(EXTRA_CMD) ?: "COME"
                val actor = Who.valueOf(intent.getStringExtra(EXTRA_ACTOR) ?: Who.NONE.name)
                val target = Who.valueOf(intent.getStringExtra(EXTRA_TARGET) ?: Who.NONE.name)
                val limit = intent.getLongExtra(EXTRA_LIMIT, 0L)
                worker.execute {
                    runCommand(cmd, actor, target)
                    if (limit > 0) main.postDelayed({
                        if (currentTitle.startsWith("테스트")) send(this, ACTION_STOP)
                    }, limit)
                }
            }
            else -> goForeground()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopListening()
        stopping = true
        running = null
        cancelNoti()
        wakeLock?.release()
        wifiLock?.release()
        notifyChanged()
        super.onDestroy()
    }

    // ---------------- 명령 실행 ----------------

    private fun runCommand(cmdId: String, actor: Who, target: Who) {
        touchActivity()
        val role = Prefs.role
        val c = Scenario.byId(cmdId)
        val key = if (cmdId == Scenario.TEST) Scenario.testKey()
        else if (c != null) Scenario.clipKey(c, role, actor, target) else return
        val file = Scenario.clipFile(this, key)
        if (!file.exists()) {
            toast("음성 파일이 아직 없어요. 앱을 열어 음성 만들기를 해 주세요")
            return
        }
        if (c != null && !Prefs.isEnabled(c.id)) {
            toast("꺼진 대사예요 (설정 → 💬 대사에서 켤 수 있어요)")
            lastError = "'${c.display}'는 꺼진 대사예요. 설정 → 💬 대사에서 켤 수 있어요"
            lastFix = Fix.LINES
            notifyChanged()
            return
        }
        val stops = c?.stops == true
        val title = if (c == null) "테스트: ${Prefs.testSound.label}" else Scenario.title(c, actor, target)

        if (!stops) {
            if (Dedup.isLocked(key)) {
                AppLog.d("다른 폰에서 재생 중이라 건너뜀: $title")
                vibrate(longArrayOf(0, 60, 80, 60))
                toast("다른 폰에서 재생 중이에요")
                return
            }
            if (!Dedup.claim(key)) return
        }

        acquireLocks()
        devicesOn = true
        if (stops) {
            if (Player.playing || Dedup.remoteActive()) {
                // 1초 동안 소리를 줄이며 멈추고, 1초 쉰 뒤 대사
                Player.fadeOutAndStop()
                Dedup.announceStop()
                Thread.sleep(1000)
            }
        } else if (Player.playing) {
            Player.stop(restore = false)
        }

        currentTitle = title
        notifyChanged()
        val durMs = (Wav.durationSec(file) * 1000).toLong()
        ignoreUntil = System.currentTimeMillis() + 60_000
        val ok = Player.start(this, file, title, key) {
            currentTitle = ""
            ignoreUntil = System.currentTimeMillis() + 1500
            notifyChanged()
            main.post { stopIfIdle() }
        }
        if (ok) ignoreUntil = System.currentTimeMillis() + durMs + 1500
        if (!ok) {
            currentTitle = ""
            ignoreUntil = 0
            val why = Player.lastError.ifEmpty { "재생하지 못했어요. 설정 > 진단 기록을 확인해 주세요" }
            lastError = why
            lastFix = Player.lastFix
            toast(why)
            notifyChanged()
            main.post { stopIfIdle() }
        }
    }

    // ---------------- 음성 인식 ----------------

    // ---------------- 기기 준비 ----------------

    private fun prepare() {
        devicesOn = true
        preparing = true
        notifyChanged()
        worker.execute {
            try { Player.prepareDevices(this) } catch (e: Exception) { AppLog.d("기기 준비 오류: ${e.message}") }
            preparing = false
            notifyChanged()
            main.post { stopIfIdle() }
        }
    }

    private fun release() {
        if (!devicesOn) return
        devicesOn = false
        notifyChanged()
        worker.execute { try { Player.releaseDevices() } catch (_: Exception) {}; notifyChanged() }
    }

    // ---------------- 자동 꺼짐 ----------------

    @Volatile private var lastActivity = System.currentTimeMillis()
    private val autoOffCheck = object : Runnable {
        override fun run() {
            if (!listening) return
            val idleMs = System.currentTimeMillis() - lastActivity
            if (!Player.playing && idleMs > Prefs.autoOffMin * 60_000L) {
                AppLog.d("${Prefs.autoOffMin}분 동안 명령이 없어 음성 인식 자동 꺼짐")
                stopListening(); release(); notifyChanged(); stopIfIdle()
                return
            }
            main.postDelayed(this, 30_000)
        }
    }

    private fun touchActivity() {
        lastActivity = System.currentTimeMillis()
        if (listening) { main.removeCallbacks(autoOffCheck); main.postDelayed(autoOffCheck, 30_000) }
        notifyChanged()
    }

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("마이크 권한이 필요해요"); lastError = "마이크 권한이 꺼져 있어 음성 인식을 켤 수 없어요. 앱 권한에서 마이크를 허용해 주세요"; lastFix = Fix.APP_PERMS
            listening = false; notifyChanged(); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("이 폰에서 음성 인식을 쓸 수 없어요"); listening = false; notifyChanged(); return
        }
        if (Prefs.muteBeep && !mutedStreams && !getSystemService(AudioManager::class.java).isMusicActive) {
            val am = getSystemService(AudioManager::class.java)
            try {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                mutedStreams = true
            } catch (_: Exception) {}
        }
        acquireLocks()
        AppLog.d("음성 인식 켜짐 (${Prefs.autoOffMin}분 동안 명령 없으면 자동 꺼짐)")
        lastActivity = System.currentTimeMillis()
        main.removeCallbacks(autoOffCheck)
        main.postDelayed(autoOffCheck, 30_000)
        notifyChanged()
        listenRound()
    }

    private fun listenRound() {
        if (!listening) return
        if (recognizer == null) {
            // 기기 안 인식을 쓰면 유튜브 등 다른 앱 소리를 덜 멈춤
            val useOnDevice = Prefs.onDeviceStt && !onDeviceFailed && Build.VERSION.SDK_INT >= 31 &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
            recognizer = (if (useOnDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else SpeechRecognizer.createSpeechRecognizer(this)).apply { setRecognitionListener(listener) }
            if (!loggedEngine) { AppLog.d("음성 인식 방식: ${if (useOnDevice) "기기 안" else "기본"}"); loggedEngine = true }
            usingOnDevice = useOnDevice
        }
        handledThisRound = false
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // 말이 끊겨도 바로 끝내지 않게 (재시작 횟수 줄이기)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
        }
        try { recognizer?.startListening(i) } catch (e: Exception) {
            AppLog.d("인식 시작 오류: ${e.message}")
            restart(1000, recreate = true)
        }
    }

    private fun restart(delay: Long, recreate: Boolean = false) {
        main.removeCallbacksAndMessages(RESTART_TOKEN)
        if (recreate) { try { recognizer?.destroy() } catch (_: Exception) {}; recognizer = null }
        main.postAtTime({ listenRound() }, RESTART_TOKEN, android.os.SystemClock.uptimeMillis() + delay)
    }

    private fun stopListening() {
        val was = listening || recognizer != null
        listening = false
        main.removeCallbacks(autoOffCheck)
        main.removeCallbacksAndMessages(RESTART_TOKEN)
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        if (mutedStreams) {
            val am = getSystemService(AudioManager::class.java)
            try {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
            } catch (_: Exception) {}
            mutedStreams = false
        }
        if (was) AppLog.d("음성 인식 꺼짐")
    }

    private fun handleTexts(texts: List<String>?, final: Boolean) {
        if (texts.isNullOrEmpty() || handledThisRound) return
        if (final) AppLog.d("들림: ${texts.first()}")
        val now = System.currentTimeMillis()
        val testMode = Prefs.testMode
        // 대표 폰이 아니면 Wi-Fi 없는 곳(차 안 등)에서는 음성에 반응하지 않음
        if (!Prefs.leaderPhone && !HomeNet.isOnWifi(this)) {
            if (final && Scenario.match(texts.first(), testMode) != null) AppLog.d("대표 폰이 아니라 Wi-Fi 없는 곳에서는 음성 명령을 무시")
            return
        }
        // "이놈아저씨"만 먼저 들리고 이어서 명령이 나뉘어 들리면 합쳐서 판단
        val merged = if (now - wakeAt < 4000) texts.map { "이놈아저씨 $it" } else emptyList()
        if (final && texts.any { Scenario.isWakeOnly(it) }) wakeAt = now
        for (t in texts + merged) {
            val m = Scenario.match(t, testMode) ?: continue
            // 재생 중에는 스피커 소리를 다시 알아듣지 않도록 무시 (멈춤 명령은 예외)
            val stops = Scenario.byId(m.cmd)?.stops == true
            if (now < ignoreUntil && !stops) return
            if (now - lastTrigger < 2500) return
            handledThisRound = true
            lastTrigger = now
            wakeAt = 0
            AppLog.d("인식: \"$t\" → ${m.cmd} ${m.actor}→${m.target}")
            vibrate(longArrayOf(0, 90))
            worker.execute { runCommand(m.cmd, m.actor, m.target) }
            return
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) {
            handleTexts(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION), false)
        }
        override fun onResults(results: Bundle?) {
            handleTexts(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION), true)
            restart(150)
        }
        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restart(150)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> restart(800, recreate = true)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    toast("마이크 권한이 필요해요"); lastError = "마이크 권한이 꺼져 있어 음성 인식을 켤 수 없어요. 앱 권한에서 마이크를 허용해 주세요"; lastFix = Fix.APP_PERMS
                    stopListening(); notifyChanged(); stopIfIdle()
                }
                else -> {
                    if (usingOnDevice && (error == 12 || error == 13 || error == 14)) {
                        AppLog.d("기기 안 인식을 쓸 수 없어 기본 방식으로 바꿈 (오류 $error)")
                        onDeviceFailed = true; loggedEngine = false
                        restart(500, recreate = true)
                    } else { AppLog.d("인식 오류 $error"); restart(1500, recreate = true) }
                }
            }
        }
    }

    // ---------------- 알림 / 상태 ----------------

    private fun goForeground() {
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        if (listening && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            ServiceCompat.startForeground(this, NOTI_ID, buildNotification(), if (Build.VERSION.SDK_INT >= 29) type else 0)
        } catch (e: Exception) {
            AppLog.d("포그라운드 시작 실패: ${e.message}")
            if (listening) { listening = false; toast("앱을 연 상태에서 음성 인식을 켜 주세요") }
            try {
                ServiceCompat.startForeground(this, NOTI_ID, buildNotification(),
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
            } catch (_: Exception) {}
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val lines = mutableListOf<String>()
        if (listening) {
            val offAt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA)
                .format(java.util.Date(lastActivity + Prefs.autoOffMin * 60_000L))
            lines += "음성 인식 중" + (if (Prefs.testMode) " · 테스트 모드" else "") + " · $offAt 자동 꺼짐"
            if (!Prefs.leaderPhone && !HomeNet.isOnWifi(this)) lines += "대표 폰이 아니라 Wi-Fi 없는 곳에서는 음성에 반응하지 않아요"
        }
        if (currentTitle.isNotEmpty()) lines += "▶ 재생 중: $currentTitle"
        if (lines.isEmpty()) lines += "대기 중"
        val b = NotificationCompat.Builder(this, App.CHANNEL)
            .setSmallIcon(if (listening) R.drawable.ic_mic_stat else R.drawable.ic_stat)
            .setContentTitle(if (listening) "이놈아저씨 · 듣는 중" else "이놈아저씨")
            .setContentText(lines.joinToString("  "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
        b.addAction(0, "정지", pending(ACTION_STOP, 1))
        if (listening) b.addAction(0, "인식 끄기", pending(ACTION_LISTEN_OFF, 2))
        return b.build()
    }

    private fun pending(action: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, ScareService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notifyChanged() {
        main.post {
            if (running != null && !stopping) {
                try {
                    getSystemService(android.app.NotificationManager::class.java)
                        .notify(NOTI_ID, buildNotification())
                } catch (_: Exception) {}
            }
            stateListener?.invoke()
            ScareWidget.refresh(this)
        }
    }

    private fun stopIfIdle() {
        if (!listening && !Player.playing && currentTitle.isEmpty() && !preparing) {
            stopping = true
            wakeLock?.release(); wifiLock?.release()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            cancelNoti()
            stopSelf()
        }
    }

    /** 블루투스 재생이 끝나면, 음성 인식 중 꺼 두던 폰 미디어 소리를 다시 끔 */
    fun remuteIfListening() {
        if (listening && mutedStreams) {
            try {
                getSystemService(AudioManager::class.java).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            } catch (_: Exception) {}
        }
    }

    /** 남아 있는 '대기 중' 알림 지우기 */
    private fun cancelNoti() {
        try { getSystemService(android.app.NotificationManager::class.java).cancel(NOTI_ID) } catch (_: Exception) {}
        main.postDelayed({
            if (running == null || stopping) try {
                getSystemService(android.app.NotificationManager::class.java).cancel(NOTI_ID)
            } catch (_: Exception) {}
        }, 500)
    }

    private fun acquireLocks() {
        try { wakeLock?.acquire(3 * 60 * 60 * 1000L) } catch (_: Exception) {}
        try { wifiLock?.acquire() } catch (_: Exception) {}
    }

    private fun vibrate(pattern: LongArray) {
        try {
            val v = getSystemService(Vibrator::class.java)
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {}
    }

    private fun toast(msg: String) = main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }

    companion object {
        const val ACTION_PLAY = "play"
        const val ACTION_STOP = "stop"
        const val ACTION_LISTEN_ON = "listen_on"
        const val ACTION_LISTEN_OFF = "listen_off"
        const val ACTION_PREPARE_ON = "prepare_on"
        const val ACTION_PREPARE_OFF = "prepare_off"
        const val ACTION_CHECK = "check"
        @Volatile var devicesOn = false; private set
        @Volatile var preparing = false; private set
        const val EXTRA_CMD = "cmd"
        const val EXTRA_ACTOR = "actor"
        const val EXTRA_LIMIT = "limit"

        /** 지금 고른 출력으로 테스트 소리를 잠깐 재생 */
        fun sendTest(ctx: Context, limitMs: Long) {
            val i = Intent(ctx, ScareService::class.java).setAction(ACTION_PLAY)
                .putExtra(EXTRA_CMD, Scenario.TEST).putExtra(EXTRA_LIMIT, limitMs)
            ctx.startForegroundService(i)
        }
        const val EXTRA_TARGET = "target"
        private const val NOTI_ID = 7
        private val RESTART_TOKEN = Any()

        @Volatile var running: ScareService? = null; private set
        @Volatile var listening = false; private set
        @Volatile var currentTitle = ""; private set
        /** 화면에 안내창으로 띄울 실패 이유 (한 번 보여주면 비움) */
        @Volatile var lastError = ""
        @Volatile var lastFix = Fix.NONE
        /** 화면 갱신용 */
        var stateListener: (() -> Unit)? = null

        fun send(ctx: Context, action: String, cmd: String? = null, actor: Who = Who.NONE, target: Who = Who.NONE) {
            val i = Intent(ctx, ScareService::class.java).setAction(action)
            cmd?.let { i.putExtra(EXTRA_CMD, it) }
            i.putExtra(EXTRA_ACTOR, actor.name)
            i.putExtra(EXTRA_TARGET, target.name)
            ctx.startForegroundService(i)
        }
    }
}
