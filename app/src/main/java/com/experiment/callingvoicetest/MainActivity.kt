package com.experiment.callingvoicetest

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.experiment.callingvoicetest.VoiceSessionController.VoiceState
import com.experiment.callingvoicetest.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: DatabaseHelper
    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var phrase100Matcher: LocalPhrase100Matcher
    private lateinit var storeMenuDictionary: StoreMenuJsonDictionary
    private lateinit var voiceLogger: LocalVoiceLogger
    private lateinit var sessionController: VoiceSessionController

    // TTS & STT & 오디오 제어
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var toneGenerator: ToneGenerator? = null
    private var audioManager: AudioManager? = null
    private var isSleepStreamsMuted = false

    // 최우선 마스터 강제 정지 플래그 (0.1초 즉시 전면 차단)
    private val isForceStopped = AtomicBoolean(false)

    // 실시간 디버그 HUD 최근 5줄 로그 버퍼
    private val liveHudLines = ArrayDeque<String>(6)
    private val hudTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.KOREA)

    // 로컬 규칙 & 주문 컨텍스트
    private var localVoiceRules: List<LocalVoiceRule> = emptyList()
    private var pendingClarifyEntry: LocalPhraseEntry? = null
    private var pendingClarifyQty: Int = 1
    private var activeConfirmMatch: LocalPhraseMatch? = null

    data class OrderItem(val item: String, var qty: Int)
    private val currentOrders = mutableListOf<OrderItem>()
    private val lastSuccessfulOrders = mutableListOf<OrderItem>()
    private var lastRawSpeech: String = ""

    // 현재 ACTIVE_LISTENING 세션의 PCM 버퍼 (로컬 WAV 저장용)
    private val capturedAudioBuffer = ByteArrayOutputStream()

    // 메인 스레드 핸들러 및 개별 Runnable
    private val handler = Handler(Looper.getMainLooper())
    private var sleepRestartRunnable: Runnable? = null
    private var wakeSpeakRunnable: Runnable? = null
    private var postTtsMicRunnable: Runnable? = null
    private var busyRetryRunnable: Runnable? = null
    private var ttsWatchdogRunnable: Runnable? = null

    private var isTtsInitialized = false
    private var isTtsReady = false
    private var wasPaused = false

    // 3초 무음 자동 꺼짐 타이머
    private val silenceAutoSleepRunnable = Runnable {
        if (isForceStopped.get() || sessionController.isStopped) return@Runnable
        if (sessionController.isActiveListeningPhase) {
            Log.d(TAG, "3초 무음 감지 -> 즉시 주문 마이크 종료 및 SLEEP 자동 복귀")
            appendLiveLog("⏱️ 3초 무음 -> 자동 절전 대기(SLEEP)")
            enterSleepOnSilence()
        }
    }

    companion object {
        private const val TAG = "CallingVoice"
        private const val PREF_NAME = "CallingVoicePref"
        private const val KEY_TABLE_NO = "table_number"
        private const val KEY_PC_IP = "pc_ip"
        private const val KEY_PC_PORT = "pc_port"
        private const val PERMISSION_REQUEST_CODE = 1000

        // 자가 음성 유입 원천 차단: UtteranceProgressListener.onDone 이후 정확히 300ms 뒤 마이크 오픈
        private const val POST_TTS_MIC_DELAY_MS = 300L
        // 3초 무음 자동 꺼짐 기준
        private const val SILENCE_AUTO_SLEEP_MS = 3000L

        private const val UTTERANCE_WAKE_UP = "WAKE_UP_GUIDE"
        private const val UTTERANCE_CLARIFY = "CLARIFY_GUIDE"
        private const val UTTERANCE_CONFIRM = "CONFIRM_GUIDE"
        private const val UTTERANCE_COMPLETE = "COMPLETE_GUIDE"
        private const val UTTERANCE_CANCEL = "CANCEL_GUIDE"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = DatabaseHelper(this)
        sharedPreferences = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        phrase100Matcher = LocalPhrase100Matcher.loadFromAssets(this)
        storeMenuDictionary = StoreMenuJsonDictionary.loadFromAssets(this)
        voiceLogger = LocalVoiceLogger.forApp(this)

        val mergedWakeWords = (VoiceSessionController.DEFAULT_WAKE_WORDS + phrase100Matcher.wakeWords).distinct()
        sessionController = VoiceSessionController(
            wakeWords = mergedWakeWords,
            wakeUpReply = phrase100Matcher.wakeUpReply
        )
        reloadLocalVoiceRules()

        // 우측 하단 빌드 버전 표시
        binding.tvBuildVersion.text = "v${BuildConfig.VERSION_NAME}"

        // 초기 설정 로드
        val savedTableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        val savedPcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val savedPcPort = sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888"
        binding.tvTableNumber.text = "${savedTableNo}번"

        sharedPreferences.edit().apply {
            putString(KEY_TABLE_NO, savedTableNo)
            putString(KEY_PC_IP, savedPcIp)
            putString(KEY_PC_PORT, savedPcPort)
            apply()
        }

        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // [최우선 물리 스위치] 0.1초 즉시 강제 정지(OFF) <-> 대기 시작(ON)
        binding.btnForceStop.setOnClickListener {
            if (isForceStopped.get() || sessionController.isStopped) {
                resumeSystemFromForceStop()
            } else {
                forceStopAllImmediately()
            }
        }

        binding.btnCallVoice.setOnClickListener {
            if (isForceStopped.get() || sessionController.isStopped) {
                Toast.makeText(this, "강제 정지(OFF) 상태입니다. 상단 [대기 시작(ON)]을 눌러주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (checkMicrophonePermission()) {
                val decision = sessionController.onManualWake(SystemClock.elapsedRealtime())
                if (decision is VoiceSessionController.WakeDecision.SpeakWakeReply) {
                    appendLiveLog("👆 수동 버튼 호출 -> 네, 말씀하세요")
                    executeWakeUpSequence(decision.replySpeech)
                }
            } else {
                requestMicrophonePermission()
            }
        }

        binding.btnConfigTable.setOnClickListener { showTableConfigDialog() }
        binding.btnVoiceScripts.setOnClickListener { startActivity(Intent(this, VoiceScriptsActivity::class.java)) }
        binding.btnViewHistory.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }

        updateStateUi(VoiceState.SLEEP)
        updateMicHud(MicHudState.REBOOTING, "🟡 마이크 초기화 중...")
        appendLiveLog("시스템 시작 (v${BuildConfig.VERSION_NAME}, 호출어 ${mergedWakeWords.size}종)")

        initTextToSpeech()
        checkAndRequestPermissions()
    }

    private enum class MicHudState {
        OPEN_SLEEP,
        REBOOTING,
        ACTIVE_LISTENING,
        ERROR,
        STOPPED
    }

    private fun updateMicHud(hudState: MicHudState, text: String) {
        when (hudState) {
            MicHudState.OPEN_SLEEP -> {
                binding.tvMicHudState.setBackgroundColor(Color.parseColor("#1B5E20"))
                binding.tvMicHudState.setTextColor(Color.parseColor("#69F0AE"))
            }
            MicHudState.REBOOTING -> {
                binding.tvMicHudState.setBackgroundColor(Color.parseColor("#4A3500"))
                binding.tvMicHudState.setTextColor(Color.parseColor("#FFD54F"))
            }
            MicHudState.ACTIVE_LISTENING -> {
                binding.tvMicHudState.setBackgroundColor(Color.parseColor("#0D47A1"))
                binding.tvMicHudState.setTextColor(Color.parseColor("#82B1FF"))
            }
            MicHudState.ERROR -> {
                binding.tvMicHudState.setBackgroundColor(Color.parseColor("#7F0000"))
                binding.tvMicHudState.setTextColor(Color.parseColor("#FF8A80"))
            }
            MicHudState.STOPPED -> {
                binding.tvMicHudState.setBackgroundColor(Color.parseColor("#262626"))
                binding.tvMicHudState.setTextColor(Color.parseColor("#BDBDBD"))
            }
        }
        binding.tvMicHudState.text = text
    }

    private fun appendLiveLog(message: String) {
        val ts = hudTimeFormat.format(Date())
        val line = "[$ts] $message"
        if (liveHudLines.size >= 5) {
            liveHudLines.removeFirst()
        }
        liveHudLines.addLast(line)
        binding.tvLiveHearingLog.text = liveHudLines.joinToString("\n")
    }

    /**
     * [최우선 핵심 기능] 0.1초 내 즉시 전면 강제 종료 (OFF).
     */
    private fun forceStopAllImmediately() {
        Log.w(TAG, ">>> [강제 정지 (OFF)] 실행 <<<")
        isForceStopped.set(true)
        sessionController.forceStop()

        handler.removeCallbacksAndMessages(null)
        clearRunnableRefs()

        try { tts?.stop() } catch (_: Exception) {}
        try { toneGenerator?.stopTone() } catch (_: Exception) {}

        destroyRecognizerNow()
        setSleepStreamsMuted(false)

        pendingClarifyEntry = null
        activeConfirmMatch = null
        capturedAudioBuffer.reset()
        updateStateUi(VoiceState.STOPPED)
        updateMicHud(MicHudState.STOPPED, "⚫ 강제 정지됨 (OFF) — 마이크·TTS 완전 차단")
        appendLiveLog("🛑 강제 정지(OFF) 실행 완료")
    }

    private fun resumeSystemFromForceStop() {
        if (!checkMicrophonePermission()) {
            requestMicrophonePermission()
            return
        }
        isForceStopped.set(false)
        if (sessionController.resumeToSleepFromStop(SystemClock.elapsedRealtime())) {
            updateStateUi(VoiceState.SLEEP)
            updateMicHud(MicHudState.REBOOTING, "🟡 마이크 재부팅중 (대기 시작)")
            appendLiveLog("▶ 대기 시작(ON) -> SLEEP 진입")
            scheduleSleepListening(150L, recreateRecognizer = true)
        }
    }

    /**
     * 현재 진행 중인 STT만 중단 (인스턴스는 재사용 가능 상태로 유지하여 시스템 스로틀링 방지).
     */
    private fun cancelRecognizerKeepingInstance() {
        sessionController.invalidateRecognitionSession()
        val rec = speechRecognizer ?: return
        try { rec.stopListening() } catch (_: Exception) {}
        try { rec.cancel() } catch (_: Exception) {}
    }

    /**
     * SpeechRecognizer 완전 파괴 (강제 정지, 치명 오류 복구, onPause/onDestroy 시에만 호출).
     */
    private fun destroyRecognizerNow() {
        sessionController.invalidateRecognitionSession()
        val rec = speechRecognizer
        speechRecognizer = null
        if (rec != null) {
            try { rec.stopListening() } catch (_: Exception) {}
            try { rec.cancel() } catch (_: Exception) {}
            try { rec.destroy() } catch (_: Exception) {}
        }
    }

    /**
     * SLEEP 구간 진입 시 1회만 알림/시스템 스트림 음소거, 이탈 시 1회만 복구 (매 사이클 반복 토글 제거).
     */
    private fun setSleepStreamsMuted(mute: Boolean) {
        if (isSleepStreamsMuted == mute) return
        val am = audioManager ?: return
        val direction = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        try {
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, direction, 0)
            am.adjustStreamVolume(AudioManager.STREAM_RING, direction, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, direction, 0)
            isSleepStreamsMuted = mute
        } catch (_: Exception) {
        }
    }

    private fun clearRunnableRefs() {
        sleepRestartRunnable = null
        wakeSpeakRunnable = null
        postTtsMicRunnable = null
        busyRetryRunnable = null
        ttsWatchdogRunnable = null
    }

    private fun cancelActiveTimersOnly() {
        sleepRestartRunnable?.let { handler.removeCallbacks(it) }
        wakeSpeakRunnable?.let { handler.removeCallbacks(it) }
        postTtsMicRunnable?.let { handler.removeCallbacks(it) }
        busyRetryRunnable?.let { handler.removeCallbacks(it) }
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacks(silenceAutoSleepRunnable)
        clearRunnableRefs()
    }

    private fun checkAndRequestPermissions() {
        if (!checkMicrophonePermission()) {
            requestMicrophonePermission()
        }
    }

    private fun checkMicrophonePermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun requestMicrophonePermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.RECORD_AUDIO),
            PERMISSION_REQUEST_CODE
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                appendLiveLog("마이크 권한 승인됨")
                if (!isForceStopped.get() && sessionController.state == VoiceState.SLEEP) {
                    scheduleSleepListening(150L, recreateRecognizer = true)
                }
            } else {
                updateMicHud(MicHudState.ERROR, "🔴 에러: 마이크 권한 거부됨")
                binding.tvStatus.text = "마이크 권한이 필요합니다."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            }
        }
    }

    private fun initTextToSpeech(enginePackage: String? = null) {
        tts?.shutdown()
        val listener = TextToSpeech.OnInitListener { status ->
            handler.post {
                if (isFinishing || isDestroyed) return@post
                if (status == TextToSpeech.SUCCESS) {
                    var result = tts?.setLanguage(Locale.KOREA) ?: TextToSpeech.LANG_NOT_SUPPORTED
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        result = tts?.setLanguage(Locale.KOREAN) ?: TextToSpeech.LANG_NOT_SUPPORTED
                    }
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        if (enginePackage == null) {
                            initTextToSpeech("com.google.android.tts")
                        } else {
                            isTtsInitialized = true
                            isTtsReady = false
                            if (!isForceStopped.get() && checkMicrophonePermission() && sessionController.state == VoiceState.SLEEP) {
                                scheduleSleepListening(150L, recreateRecognizer = true)
                            }
                        }
                    } else {
                        isTtsInitialized = true
                        isTtsReady = true
                        setupTtsProgressListener()
                        if (!isForceStopped.get() && checkMicrophonePermission() && sessionController.state == VoiceState.SLEEP) {
                            scheduleSleepListening(150L, recreateRecognizer = true)
                        }
                    }
                } else {
                    if (enginePackage == null) {
                        initTextToSpeech("com.google.android.tts")
                    } else {
                        isTtsInitialized = true
                        isTtsReady = false
                        if (!isForceStopped.get() && checkMicrophonePermission() && sessionController.state == VoiceState.SLEEP) {
                            scheduleSleepListening(150L, recreateRecognizer = true)
                        }
                    }
                }
            }
        }
        tts = if (enginePackage != null) {
            TextToSpeech(this, listener, enginePackage)
        } else {
            TextToSpeech(this, listener)
        }
    }

    private fun setupTtsProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                Log.d(TAG, "TTS Start: $utteranceId")
            }

            override fun onDone(utteranceId: String?) {
                Log.d(TAG, "TTS onDone: $utteranceId")
                handler.post { handleTtsUtteranceDone(utteranceId) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handler.post { handleTtsUtteranceDone(utteranceId) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                handler.post { handleTtsUtteranceDone(utteranceId) }
            }
        })
    }

    /**
     * 자가 음성 유입 원천 차단: UtteranceProgressListener.onDone 이후 정확히 300ms 뒤 주문 마이크 오픈.
     */
    private fun handleTtsUtteranceDone(utteranceId: String?) {
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        ttsWatchdogRunnable = null

        if (isForceStopped.get() || sessionController.isStopped || isFinishing || isDestroyed) return

        when (utteranceId) {
            UTTERANCE_WAKE_UP -> {
                if (sessionController.onWakeReplyFinished()) {
                    updateStateUi(VoiceState.ACTIVE_LISTENING)
                    updateMicHud(MicHudState.REBOOTING, "🟡 주문 마이크 여는 중 (300ms 에코 차단)")
                    scheduleActiveMicOpen(POST_TTS_MIC_DELAY_MS)
                }
            }
            UTTERANCE_CLARIFY -> {
                if (sessionController.state == VoiceState.CLARIFYING_CHOICE) {
                    updateStateUi(VoiceState.CLARIFYING_CHOICE)
                    scheduleActiveMicOpen(POST_TTS_MIC_DELAY_MS)
                }
            }
            UTTERANCE_CONFIRM -> {
                if (sessionController.state == VoiceState.CONFIRMING_ORDER) {
                    updateStateUi(VoiceState.CONFIRMING_ORDER)
                    scheduleActiveMicOpen(POST_TTS_MIC_DELAY_MS)
                }
            }
            UTTERANCE_COMPLETE, UTTERANCE_CANCEL -> {
                returnToSleepAfterTts()
            }
        }
    }

    private fun enterSleepOnSilence() {
        if (isForceStopped.get() || sessionController.isStopped) return
        cancelActiveTimersOnly()
        cancelRecognizerKeepingInstance()
        pendingClarifyEntry = null
        activeConfirmMatch = null
        if (sessionController.onSilenceAutoSleep(SystemClock.elapsedRealtime())) {
            updateStateUi(VoiceState.SLEEP)
            updateMicHud(MicHudState.REBOOTING, "🟡 3초 무음 -> 대기 마이크 전환중")
            binding.tvStatus.text = "3초 무음으로 절전 대기 전환 — '사장님'을 부르면 바로 켜집니다."
            scheduleSleepListening(200L, recreateRecognizer = false)
        }
    }

    private fun returnToSleepAfterTts() {
        if (isForceStopped.get() || sessionController.isStopped) return
        cancelActiveTimersOnly()
        cancelRecognizerKeepingInstance()
        pendingClarifyEntry = null
        activeConfirmMatch = null
        sessionController.returnToSleepAfterTts(SystemClock.elapsedRealtime())
        updateStateUi(VoiceState.SLEEP)
        updateMicHud(MicHudState.REBOOTING, "🟡 완료 -> 대기 마이크 전환중")
        scheduleSleepListening(350L, recreateRecognizer = false)
    }

    private fun scheduleSleepListening(delayMs: Long, recreateRecognizer: Boolean) {
        if (isForceStopped.get() || sessionController.isStopped) return
        sleepRestartRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!isForceStopped.get() && !isFinishing && !isDestroyed && sessionController.state == VoiceState.SLEEP) {
                startSpeechRecognition(forceRecreate = recreateRecognizer)
            }
        }
        sleepRestartRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun scheduleActiveMicOpen(delayMs: Long) {
        if (isForceStopped.get() || sessionController.isStopped) return
        postTtsMicRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!isForceStopped.get() && !isFinishing && !isDestroyed && sessionController.isActiveListeningPhase) {
                startSpeechRecognition(forceRecreate = false)
            }
        }
        postTtsMicRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun updateStateUi(state: VoiceState) {
        when (state) {
            VoiceState.STOPPED -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#000000"))
                binding.btnForceStop.text = "▶ 대기 시작 (ON)"
                binding.btnForceStop.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2E7D32"))
                binding.btnCallVoice.alpha = 0.25f
                binding.btnCallVoice.text = "강제 정지\n(OFF)\n🔇 중단됨"
                binding.tvStatus.text = "🛑 강제 정지(OFF) — 상단 [대기 시작(ON)]을 누르면 다시 시작합니다."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            }
            VoiceState.SLEEP -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#050505"))
                binding.btnForceStop.text = "🛑 강제 정지 (OFF)"
                binding.btnForceStop.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D32F2F"))
                binding.btnCallVoice.alpha = 0.45f
                binding.btnCallVoice.text = "절전 대기\n(SLEEP)\n🎤 '사장님'"
                binding.tvStatus.text = "절전 대기 중: '사장님', '여기요', '저기요'로 호출해 주세요."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.light_gray))
            }
            VoiceState.WAKING_UP -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnForceStop.text = "🛑 강제 정지 (OFF)"
                binding.btnForceStop.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D32F2F"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "네, 말씀하세요\n🔊 안내 중"
                binding.tvStatus.text = "호출 감지됨: 네, 말씀하세요 (마이크 잠금)"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
            }
            VoiceState.ACTIVE_LISTENING -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "주문 듣는 중\n(ACTIVE)\n🎤 말씀하세요"
                binding.tvStatus.text = "🎤 주문을 말씀해 주세요 (3초 무음 시 자동 대기 전환)"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.PROCESSING -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "주문 분석 중\n⚙️ 로컬100"
                binding.tvStatus.text = "⚙️ 로컬 100가지 사전에서 주문 확인 중..."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.CLARIFYING_CHOICE -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "종류 선택\n🎤 말씀하세요"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.CONFIRMING_ORDER -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "주문 확인\n🎤 네/아니오"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.COMPLETING_ORDER -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "안내 중\n✅ 잠시만요"
            }
        }
    }

    private fun startSpeechRecognition(forceRecreate: Boolean) {
        if (isForceStopped.get() || sessionController.isStopped || isFinishing || isDestroyed) return
        if (!checkMicrophonePermission()) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateMicHud(MicHudState.ERROR, "🔴 에러: 음성 인식 서비스 불가 기기")
            return
        }

        val stateAtStart = sessionController.state
        if (stateAtStart != VoiceState.SLEEP && !sessionController.isActiveListeningPhase) {
            return
        }

        if (forceRecreate || speechRecognizer == null) {
            destroyRecognizerNow()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        } else {
            cancelRecognizerKeepingInstance()
        }

        val recognizer = speechRecognizer ?: return
        capturedAudioBuffer.reset()
        val sessionId = sessionController.nextRecognitionSession()

        // SLEEP일 때만 비프음 억제 음소거 유지, ACTIVE에서는 즉시 복구
        setSleepStreamsMuted(stateAtStart == VoiceState.SLEEP)

        // 재부팅/오픈 준비 상태 HUD 표시
        updateMicHud(
            MicHudState.REBOOTING,
            if (stateAtStart == VoiceState.SLEEP) "🟡 마이크 재부팅중 (빈틈)" else "🟡 주문 마이크 여는중..."
        )

        handler.removeCallbacks(silenceAutoSleepRunnable)
        if (sessionController.isActiveListeningPhase) {
            handler.postDelayed(silenceAutoSleepRunnable, SILENCE_AUTO_SLEEP_MS)
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // [v0.4 핵심] 실시간 부분 인식 활성화 -> "사장/사장님/차장님/여기" 감지 즉시 0.1초 전환!
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra("android.speech.extra.AUDIO_SOURCE", 6)

            if (stateAtStart == VoiceState.SLEEP) {
                // SLEEP에서 귀가 최대한 오래 열려 있도록 침묵 종료 시간을 넉넉히 늘려 재부팅 빈틈 최소화
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 4500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                sessionController.onMicReadySucceeded()
                val cur = sessionController.state
                if (cur == VoiceState.SLEEP) {
                    updateMicHud(MicHudState.OPEN_SLEEP, "🟢 귀 열림 (호출 대기중)")
                } else if (sessionController.isActiveListeningPhase) {
                    updateMicHud(MicHudState.ACTIVE_LISTENING, "🔵 주문 듣는중 (말씀해 주세요)")
                }
            }

            override fun onBeginningOfSpeech() {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                handler.removeCallbacks(silenceAutoSleepRunnable)
                if (sessionController.isActiveListeningPhase) {
                    binding.tvStatus.text = "🎙️ 손님 말씀을 듣고 있습니다..."
                }
            }

            override fun onRmsChanged(rmsdB: Float) {}

            override fun onBufferReceived(buffer: ByteArray?) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                if (buffer != null && buffer.isNotEmpty() && sessionController.isActiveListeningPhase) {
                    if (capturedAudioBuffer.size() < 1_024_000) {
                        capturedAudioBuffer.write(buffer)
                    }
                }
            }

            override fun onEndOfSpeech() {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                if (sessionController.state == VoiceState.SLEEP) {
                    updateMicHud(MicHudState.REBOOTING, "🟡 마이크 재부팅중 (발화 종료)")
                }
            }

            /**
             * [v0.4 핵심] 실시간 부분 인식(Partial Results):
             * SLEEP에서 호출어 및 유사 오인식 발음이 1글자라도 완성되는 순간 0.1초 내 즉시 낚아챔!
             */
            override fun onPartialResults(partialResults: Bundle?) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                val partials = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val partialText = partials?.firstOrNull()?.trim().orEmpty()
                if (partialText.isEmpty()) return

                val cur = sessionController.state
                if (cur == VoiceState.SLEEP) {
                    when (val decision = sessionController.onSleepPartialSpeech(partialText, SystemClock.elapsedRealtime())) {
                        is VoiceSessionController.PartialWakeDecision.InstantWake -> {
                            appendLiveLog("⚡[부분낚아챔:${decision.matchedKeyword}] \"$partialText\"")
                            cancelRecognizerKeepingInstance()
                            executeWakeUpSequence(decision.replySpeech)
                        }
                        VoiceSessionController.PartialWakeDecision.KeepListening -> {
                            appendLiveLog("[부분] \"$partialText\"")
                        }
                        VoiceSessionController.PartialWakeDecision.IgnoredStoppedOrLocked -> Unit
                    }
                } else if (sessionController.isActiveListeningPhase) {
                    handler.removeCallbacks(silenceAutoSleepRunnable)
                    binding.tvResult.text = partialText
                    appendLiveLog("[주문부분] \"$partialText\"")
                }
            }

            override fun onError(error: Int) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                handler.removeCallbacks(silenceAutoSleepRunnable)

                val currentState = sessionController.state
                val errorName = getErrorMessage(error)
                Log.d(TAG, "STT Error E$error($errorName) in state=$currentState")

                if (currentState == VoiceState.SLEEP) {
                    val recovery = sessionController.computeSleepErrorRecovery(error)
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        updateMicHud(MicHudState.REBOOTING, "🟡 마이크 재부팅중 (E$error:${recovery.label} · ${recovery.delayMs}ms)")
                    } else {
                        updateMicHud(MicHudState.ERROR, "🔴 에러 E$error: $errorName (${recovery.delayMs}ms 복구중)")
                        appendLiveLog("🔴 에러 E$error($errorName) -> ${recovery.delayMs}ms ${if (recovery.needRecreateRecognizer) "재생성" else "재시작"}")
                    }
                    scheduleSleepListening(recovery.delayMs, recreateRecognizer = recovery.needRecreateRecognizer)
                    return
                }

                // ACTIVE 중 리소스 경합(BUSY/CLIENT)은 1회 안전 복구
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                    updateMicHud(MicHudState.ERROR, "🔴 주문중 에러 E$error: $errorName")
                    appendLiveLog("🔴 주문중 E$error($errorName)")
                    when (val busy = sessionController.onRecognizerBusy()) {
                        is VoiceSessionController.BusyDecision.RetryAfterMs -> {
                            busyRetryRunnable?.let { handler.removeCallbacks(it) }
                            val r = Runnable {
                                if (!isForceStopped.get() && sessionController.state == currentState) {
                                    startSpeechRecognition(forceRecreate = true)
                                }
                            }
                            busyRetryRunnable = r
                            handler.postDelayed(r, busy.delayMs)
                        }
                        VoiceSessionController.BusyDecision.SleepNow -> enterSleepOnSilence()
                    }
                    return
                }

                // ACTIVE 중 무음/미매칭 -> 즉시 조용히 SLEEP 전환
                appendLiveLog("🔵 주문종료(E$error:$errorName) -> SLEEP 복귀")
                enterSleepOnSilence()
            }

            override fun onResults(results: Bundle?) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                handler.removeCallbacks(silenceAutoSleepRunnable)

                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()?.trim() ?: ""
                val capturedAudio = capturedAudioBuffer.toByteArray()
                capturedAudioBuffer.reset()

                val currentState = sessionController.state
                if (text.isEmpty()) {
                    if (currentState == VoiceState.SLEEP) {
                        updateMicHud(MicHudState.REBOOTING, "🟡 마이크 재부팅중 (빈 결과)")
                        scheduleSleepListening(180L, recreateRecognizer = false)
                    } else {
                        enterSleepOnSilence()
                    }
                    return
                }

                when (currentState) {
                    VoiceState.SLEEP -> handleSleepFinalResult(text, capturedAudio)
                    VoiceState.ACTIVE_LISTENING -> {
                        appendLiveLog("🔵[주문확정텍스트] \"$text\"")
                        if (sessionController.onActiveSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            updateMicHud(MicHudState.REBOOTING, "🟡 주문 분석 중...")
                            processActiveOrderSpeech(text, capturedAudio)
                        }
                    }
                    VoiceState.CLARIFYING_CHOICE -> {
                        appendLiveLog("🔵[선택응답] \"$text\"")
                        if (sessionController.onActiveSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processClarificationSpeech(text, capturedAudio)
                        }
                    }
                    VoiceState.CONFIRMING_ORDER -> {
                        appendLiveLog("🔵[확인응답] \"$text\"")
                        if (sessionController.onActiveSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processConfirmationSpeech(text, capturedAudio)
                        }
                    }
                    else -> Unit
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            e.printStackTrace()
            updateMicHud(MicHudState.ERROR, "🔴 에러: startListening 예외 (${e.javaClass.simpleName})")
            appendLiveLog("🔴 시작예외: ${e.message}")
            if (!isForceStopped.get()) {
                if (sessionController.state == VoiceState.SLEEP) {
                    scheduleSleepListening(900L, recreateRecognizer = true)
                } else {
                    enterSleepOnSilence()
                }
            }
        }
    }

    private fun handleSleepFinalResult(text: String, capturedAudio: ByteArray) {
        if (isForceStopped.get()) return
        when (val decision = sessionController.onSleepSpeechResult(text, SystemClock.elapsedRealtime())) {
            VoiceSessionController.WakeDecision.IgnoredStoppedOrLocked -> Unit
            VoiceSessionController.WakeDecision.NotWakeWord -> {
                // 무시된 잡음·오인식 단어를 HUD 최근 5줄에 실시간 표시!
                appendLiveLog("[무시] \"$text\" (호출어 아님)")
                updateMicHud(MicHudState.REBOOTING, "🟡 마이크 재부팅중 (호출어 아님)")
                scheduleSleepListening(180L, recreateRecognizer = false)
            }
            is VoiceSessionController.WakeDecision.SpeakWakeReply -> {
                appendLiveLog("⚡[호출감지:${decision.matchedKeyword}] \"$text\"")
                executeWakeUpSequence(decision.replySpeech)
            }
            is VoiceSessionController.WakeDecision.DirectOrder -> {
                appendLiveLog("⚡[호출+주문:${decision.matchedKeyword}] \"${decision.remainingText}\"")
                cancelActiveTimersOnly()
                cancelRecognizerKeepingInstance()
                setSleepStreamsMuted(false)
                playBeepSound(true)
                sendCallToPc()
                updateStateUi(VoiceState.PROCESSING)
                processActiveOrderSpeech(decision.remainingText, capturedAudio)
            }
        }
    }

    private fun executeWakeUpSequence(replySpeech: String) {
        if (isForceStopped.get()) return
        cancelActiveTimersOnly()
        cancelRecognizerKeepingInstance()
        setSleepStreamsMuted(false)
        playBeepSound(true)
        updateStateUi(VoiceState.WAKING_UP)
        updateMicHud(MicHudState.REBOOTING, "🟡 안내 출력중 (마이크 잠금)")
        sendCallToPc()

        val r = Runnable {
            if (!isForceStopped.get() && !isFinishing && !isDestroyed && sessionController.state == VoiceState.WAKING_UP) {
                speakFeedback(replySpeech, UTTERANCE_WAKE_UP)
            }
        }
        wakeSpeakRunnable = r
        handler.postDelayed(r, 120L)
    }

    private fun processActiveOrderSpeech(text: String, capturedAudio: ByteArray) {
        if (isForceStopped.get()) return
        binding.tvResult.text = text
        lastRawSpeech = text
        pendingClarifyEntry = null
        activeConfirmMatch = null
        val tableNo = currentTableNo()

        val cleaned = phrase100Matcher.stripWakeWords(text)
        if (cleaned.isEmpty()) {
            if (sessionController.resumeActiveListeningLocked()) {
                updateStateUi(VoiceState.ACTIVE_LISTENING)
                scheduleActiveMicOpen(200L)
            }
            return
        }

        if (phrase100Matcher.isConfirmNo(cleaned) && phrase100Matcher.matchOrdersOrServices(cleaned).isEmpty()) {
            voiceLogger.logOrderCapture(tableNo, "ACTIVE", text, capturedAudio, "LOCAL_100_CANCEL", "취소", false)
            handleCancelSpeech()
            return
        }

        val directReply = phrase100Matcher.matchDirectReply(cleaned)
        if (directReply != null) {
            val reply = phrase100Matcher.renderReply(directReply)
            voiceLogger.logOrderCapture(tableNo, "ACTIVE", text, capturedAudio, "LOCAL_100_DIRECT_REPLY", directReply.entry.standardName, false)
            saveRecordToDatabase("로컬100 안내: $text -> $reply", isSuccess = true)
            sessionController.enterCompletingOrder()
            updateStateUi(VoiceState.COMPLETING_ORDER)
            binding.tvStatus.text = "로컬 안내: $reply"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
            speakFeedback(reply, UTTERANCE_COMPLETE)
            return
        }

        val local100Matches = phrase100Matcher.matchOrdersOrServices(cleaned)
        if (local100Matches.isNotEmpty()) {
            if (local100Matches.size == 1 && local100Matches.first().entry.actionType == LocalPhrase100Matcher.ACTION_CLARIFY) {
                val clarify = local100Matches.first()
                pendingClarifyEntry = clarify.entry
                pendingClarifyQty = clarify.quantity
                val speech = phrase100Matcher.renderReply(clarify)
                voiceLogger.logOrderCapture(tableNo, "ACTIVE", text, capturedAudio, "LOCAL_100_CLARIFY", clarify.entry.standardName, false)
                if (sessionController.enterClarifyingChoice()) {
                    updateStateUi(VoiceState.CLARIFYING_CHOICE)
                    binding.tvStatus.text = "되묻기: $speech"
                    speakFeedback(speech, UTTERANCE_CLARIFY)
                }
                return
            }

            val concreteOrders = local100Matches.filter { it.entry.actionType != LocalPhrase100Matcher.ACTION_CLARIFY }
            val chosen = if (concreteOrders.isNotEmpty()) concreteOrders else local100Matches
            currentOrders.clear()
            currentOrders.addAll(chosen.map { OrderItem(it.entry.standardName, it.quantity) })
            activeConfirmMatch = if (chosen.size == 1) chosen.first() else null

            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "ACTIVE",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_100_MATCH",
                matchedSummary = currentOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            askForOrderConfirmation()
            return
        }

        val ruleMatch = VoiceScriptEngine.matchRule(cleaned, localVoiceRules)
        if (ruleMatch != null && ruleMatch.rule.actionType == LocalVoiceRule.ACTION_DIRECT_REPLY) {
            val reply = VoiceScriptEngine.renderSpeech(ruleMatch.rule.promptSpeech, ruleMatch.quantity, ruleMatch.rule.unit)
            voiceLogger.logOrderCapture(tableNo, "ACTIVE", text, capturedAudio, "LOCAL_RULE_DIRECT_REPLY", reply, false)
            saveRecordToDatabase("로컬규칙 안내: $text -> $reply", isSuccess = true)
            sessionController.enterCompletingOrder()
            updateStateUi(VoiceState.COMPLETING_ORDER)
            binding.tvStatus.text = "로컬 안내: $reply"
            speakFeedback(reply, UTTERANCE_COMPLETE)
            return
        }

        val fallbackStoreMatches = storeMenuDictionary.matchOrders(cleaned)
        if (fallbackStoreMatches.isNotEmpty()) {
            currentOrders.clear()
            currentOrders.addAll(fallbackStoreMatches.map { OrderItem(it.standardName, it.quantity) })
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "ACTIVE",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_STORE_JSON",
                matchedSummary = currentOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            askForOrderConfirmation()
            return
        }

        handleAiFallbackCandidate(text, capturedAudio, tableNo)
    }

    private fun processClarificationSpeech(text: String, capturedAudio: ByteArray) {
        if (isForceStopped.get()) return
        binding.tvResult.text = text
        lastRawSpeech = "${pendingClarifyEntry?.standardName ?: ""} -> $text"
        val tableNo = currentTableNo()

        if (phrase100Matcher.isConfirmNo(text)) {
            handleCancelSpeech()
            return
        }

        val matches = phrase100Matcher.matchOrdersOrServices(text)
            .filter { it.entry.actionType == LocalPhrase100Matcher.ACTION_ORDER }
        if (matches.isNotEmpty()) {
            val explicitQty = VoiceScriptEngine.parseExplicitQuantity(text)
            currentOrders.clear()
            currentOrders.addAll(
                matches.mapIndexed { idx, m ->
                    val qty = if (matches.size == 1 && idx == 0 && explicitQty == null) pendingClarifyQty else m.quantity
                    OrderItem(m.entry.standardName, qty)
                }
            )
            activeConfirmMatch = if (matches.size == 1) matches.first().copy(quantity = currentOrders.first().qty) else null
            pendingClarifyEntry = null
            voiceLogger.logOrderCapture(tableNo, "CLARIFY", text, capturedAudio, "LOCAL_100_CLARIFY_RESOLVED", currentOrders.joinToString(",") { "${it.item}x${it.qty}" }, false)
            askForOrderConfirmation()
            return
        }

        handleAiFallbackCandidate(lastRawSpeech, capturedAudio, tableNo)
    }

    private fun askForOrderConfirmation() {
        if (isForceStopped.get()) return
        val singleMatch = activeConfirmMatch
        val confirmSpeech = if (currentOrders.size == 1 && singleMatch != null) {
            phrase100Matcher.renderReply(singleMatch)
        } else {
            val summary = currentOrders.joinToString(", ") { order ->
                val entry = phrase100Matcher.findByStandardName(order.item)
                when {
                    entry?.isServiceOnly == true -> order.item
                    entry?.category == "반찬·쌈 리필" -> "${order.item} 리필"
                    entry != null && entry.unit.isNotBlank() -> "${order.item} ${VoiceScriptEngine.formatQtyText(order.qty, entry.unit)}"
                    else -> "${order.item} ${order.qty}개"
                }
            }
            "$summary 맞습니까?"
        }

        if (sessionController.enterConfirmingOrder()) {
            updateStateUi(VoiceState.CONFIRMING_ORDER)
            binding.tvStatus.text = "확인 대기 중: $confirmSpeech"
            speakFeedback(confirmSpeech, UTTERANCE_CONFIRM)
        }
    }

    private fun processConfirmationSpeech(text: String, capturedAudio: ByteArray) {
        if (isForceStopped.get()) return
        val tableNo = currentTableNo()

        val correctionMatches = phrase100Matcher.matchOrdersOrServices(text)
            .filter { it.entry.actionType == LocalPhrase100Matcher.ACTION_ORDER }
        if (correctionMatches.isNotEmpty() && !phrase100Matcher.isConfirmNo(text)) {
            currentOrders.clear()
            currentOrders.addAll(correctionMatches.map { OrderItem(it.entry.standardName, it.quantity) })
            activeConfirmMatch = if (correctionMatches.size == 1) correctionMatches.first() else null
            askForOrderConfirmation()
            return
        }

        if (phrase100Matcher.isConfirmYes(text)) {
            sessionController.enterCompletingOrder()
            updateStateUi(VoiceState.COMPLETING_ORDER)

            val singleMatch = activeConfirmMatch
            val completeSpeech = if (currentOrders.size == 1 && singleMatch != null) {
                phrase100Matcher.renderComplete(singleMatch)
            } else {
                val summary = currentOrders.joinToString(", ") { "${it.item} ${it.qty}개" }
                "$summary 바로 준비해 드리겠습니다."
            }

            binding.tvStatus.text = "주문 완료: $completeSpeech"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))

            lastSuccessfulOrders.clear()
            lastSuccessfulOrders.addAll(currentOrders.map { OrderItem(it.item, it.qty) })

            val summaryStr = currentOrders.joinToString(", ") { "${it.item} ${it.qty}" }
            voiceLogger.logOrderCapture(tableNo, "CONFIRMED", "$lastRawSpeech [확인:$text]", capturedAudio, "LOCAL_100_CONFIRMED", summaryStr, false)
            saveRecordToDatabase("원문: $lastRawSpeech (주문: $summaryStr)", isSuccess = true)
            sendOrderToPcMultiple(currentOrders)
            speakFeedback(completeSpeech, UTTERANCE_COMPLETE)
        } else {
            handleCancelSpeech()
        }
    }

    private fun handleCancelSpeech() {
        if (isForceStopped.get()) return
        sessionController.enterCompletingOrder()
        updateStateUi(VoiceState.COMPLETING_ORDER)
        binding.tvStatus.text = "주문이 취소되었습니다."
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
        saveRecordToDatabase("주문 취소 (원문: $lastRawSpeech)", isSuccess = false)
        speakFeedback("주문을 취소했습니다.", UTTERANCE_CANCEL)
    }

    private fun handleAiFallbackCandidate(rawText: String, capturedAudio: ByteArray, tableNo: String) {
        if (isForceStopped.get()) return
        val logRes = voiceLogger.logOrderCapture(
            tableNo = tableNo,
            stateName = "AI_FALLBACK_CANDIDATE",
            rawText = rawText,
            pcmAudioBytes = capturedAudio,
            matchStage = "AI_FALLBACK_CANDIDATE",
            matchedSummary = "UNMATCHED_LOCAL_100",
            usedExternalAi = true
        )

        val aiConfig = AiFallbackClient.loadConfig(sharedPreferences)
        binding.tvStatus.text = if (aiConfig.isEnabled) "🤖 외부 AI 확인 중..." else "📝 미인식 발화 로컬 기록 및 직원 알림"

        Thread {
            val aiResult = AiFallbackClient.queryFallback(rawText, tableNo, aiConfig)
            voiceLogger.logFallbackFailure(
                tableNo = tableNo,
                rawText = rawText,
                audioFilePath = logRes.audioFilePath,
                reason = aiResult.reason,
                aiReply = aiResult.replyText,
                usedExternalAi = aiResult.usedExternalAi
            )

            handler.post {
                if (isForceStopped.get() || sessionController.isStopped || isFinishing || isDestroyed) return@post
                saveRecordToDatabase("AI폴백 대상(${aiResult.reason}): '$rawText'", isSuccess = aiResult.success)
                sendUnhandledRequestToPc(rawText)
                sessionController.enterCompletingOrder()
                updateStateUi(VoiceState.COMPLETING_ORDER)
                binding.tvStatus.text = aiResult.replyText
                speakFeedback(aiResult.replyText, UTTERANCE_COMPLETE)
            }
        }.start()
    }

    private fun speakFeedback(speechText: String, utteranceId: String) {
        if (isForceStopped.get() || sessionController.isStopped) return
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        val watchdog = Runnable {
            if (!isForceStopped.get() && !sessionController.isStopped) {
                handleTtsUtteranceDone(utteranceId)
            }
        }
        ttsWatchdogRunnable = watchdog

        if (isTtsReady && tts != null) {
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
            }
            val result = tts?.speak(speechText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (result == TextToSpeech.SUCCESS) {
                handler.postDelayed(watchdog, 5500L)
                return
            }
        }
        handler.postDelayed(watchdog, 450L)
    }

    private fun playBeepSound(isSuccess: Boolean) {
        if (isForceStopped.get()) return
        try {
            toneGenerator?.startTone(
                if (isSuccess) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_CDMA_PIP,
                140
            )
        } catch (_: Exception) {
        }
    }

    private fun sendCallToPc() {
        val jsonObject = JSONObject().apply {
            put("table", currentTableNo())
            put("type", "call")
            put("item", "📢 사장님 호출!")
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        sendJsonToPcAsync(jsonObject.toString(), showToast = false)
    }

    private fun sendUnhandledRequestToPc(rawSpeech: String) {
        val jsonObject = JSONObject().apply {
            put("table", currentTableNo())
            put("type", "order")
            put("item", "❓ 확인필요 요청: $rawSpeech")
            put("count", 1)
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        sendJsonToPcAsync(jsonObject.toString(), showToast = false)
    }

    private fun sendOrderToPcMultiple(orders: List<OrderItem>) {
        val jsonObject = JSONObject().apply {
            put("table", currentTableNo())
            val arr = JSONArray()
            for (o in orders) {
                arr.put(JSONObject().apply {
                    put("item", o.item)
                    put("qty", o.qty)
                })
            }
            put("orders", arr)
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        sendJsonToPcAsync(jsonObject.toString(), showToast = true)
    }

    private fun sendJsonToPcAsync(jsonString: String, showToast: Boolean) {
        val pcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val pcPort = (sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888").toIntOrNull() ?: 8888

        Thread {
            var socket: Socket? = null
            var out: OutputStream? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(pcIp, pcPort), 3000)
                out = socket.getOutputStream()
                out.write(jsonString.toByteArray(Charsets.UTF_8))
                out.flush()
                if (showToast) {
                    handler.post {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this, "주문이 메인 PC로 전송되었습니다.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (_: Exception) {
                if (showToast) {
                    handler.post {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this, "PC 연결 실패: Wi-Fi 및 IP를 확인해 주세요.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } finally {
                try { out?.close(); socket?.close() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun currentTableNo(): String = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"

    private fun reloadLocalVoiceRules() {
        localVoiceRules = dbHelper.getAllVoiceRules()
    }

    private fun saveRecordToDatabase(text: String, isSuccess: Boolean) {
        dbHelper.insertRecord(currentTableNo(), text, isSuccess)
    }

    private fun getErrorMessage(errorCode: Int): String {
        return when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO -> "오디오오류"
            SpeechRecognizer.ERROR_CLIENT -> "클라이언트오류"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "권한부족"
            SpeechRecognizer.ERROR_NETWORK -> "네트워크오류"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "네트워크시간초과"
            SpeechRecognizer.ERROR_NO_MATCH -> "일치없음"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "서비스바쁨"
            SpeechRecognizer.ERROR_SERVER -> "서버오류"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "무음종료"
            else -> "기타오류"
        }
    }

    private fun showTableConfigDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_table_config, null)
        val etTableNumber = dialogView.findViewById<EditText>(R.id.etTableNumber)
        val etPcIp = dialogView.findViewById<EditText>(R.id.etPcIp)
        val etPcPort = dialogView.findViewById<EditText>(R.id.etPcPort)

        etTableNumber.setText(currentTableNo())
        etPcIp.setText(sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100")
        etPcPort.setText(sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888")

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(dialogView)
            .setPositiveButton("저장") { _, _ ->
                val enteredNo = etTableNumber.text.toString().trim()
                val enteredIp = etPcIp.text.toString().trim()
                val enteredPort = etPcPort.text.toString().trim()
                if (enteredNo.isNotEmpty() && enteredIp.isNotEmpty() && enteredPort.isNotEmpty()) {
                    sharedPreferences.edit().apply {
                        putString(KEY_TABLE_NO, enteredNo)
                        putString(KEY_PC_IP, enteredIp)
                        putString(KEY_PC_PORT, enteredPort)
                        apply()
                    }
                    binding.tvTableNumber.text = "${enteredNo}번"
                    Toast.makeText(this, "설정이 저장되었습니다.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        reloadLocalVoiceRules()
        if (wasPaused) {
            wasPaused = false
            if (!isForceStopped.get() && !sessionController.isStopped && isTtsInitialized && checkMicrophonePermission()) {
                sessionController.returnToSleepAfterTts(SystemClock.elapsedRealtime())
                updateStateUi(VoiceState.SLEEP)
                scheduleSleepListening(200L, recreateRecognizer = true)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        wasPaused = true
        handler.removeCallbacksAndMessages(null)
        clearRunnableRefs()
        try { tts?.stop() } catch (_: Exception) {}
        destroyRecognizerNow()
        setSleepStreamsMuted(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        isForceStopped.set(true)
        handler.removeCallbacksAndMessages(null)
        clearRunnableRefs()
        destroyRecognizerNow()
        setSleepStreamsMuted(false)
        tts?.shutdown()
        tts = null
        toneGenerator?.release()
        toneGenerator = null
        dbHelper.close()
    }
}
