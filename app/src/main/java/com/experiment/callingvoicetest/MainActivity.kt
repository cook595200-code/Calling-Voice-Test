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

    // 최우선 마스터 강제 정지 플래그 (스레드 안전, 0.1초 즉시 전면 차단)
    private val isForceStopped = AtomicBoolean(false)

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
    private var unmuteStreamsRunnable: Runnable? = null
    private var ttsWatchdogRunnable: Runnable? = null

    private var isTtsInitialized = false
    private var isTtsReady = false
    private var wasPaused = false

    // 3초 무음 자동 꺼짐 타이머: 주문/선택/확인 듣기 중 3초 침묵 시 추가 멘트 없이 즉시 SLEEP 복귀
    private val silenceAutoSleepRunnable = Runnable {
        if (isForceStopped.get() || sessionController.isStopped) return@Runnable
        if (sessionController.isActiveListeningPhase) {
            Log.d(TAG, "3초 무음 감지 -> 즉시 주문 마이크 종료 및 SLEEP 자동 복귀")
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
        // SLEEP 절전 대기 시 조용한 재시작 간격
        private const val SLEEP_RESTART_DELAY_MS = 350L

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

        val mergedWakeWords = (listOf("사장님", "여기요", "저기요") + phrase100Matcher.wakeWords).distinct()
        sessionController = VoiceSessionController(
            wakeWords = mergedWakeWords,
            wakeUpReply = phrase100Matcher.wakeUpReply
        )
        reloadLocalVoiceRules()

        // 우측 하단 빌드 버전 표시 (구버전 구분용)
        binding.tvBuildVersion.text = "v${BuildConfig.VERSION_NAME}"

        // 초기 테이블/PC 설정 로드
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

        // [최우선 물리 스위치] 강제 정지(OFF) <-> 대기 시작(ON)
        binding.btnForceStop.setOnClickListener {
            if (isForceStopped.get() || sessionController.isStopped) {
                resumeSystemFromForceStop()
            } else {
                forceStopAllImmediately()
            }
        }

        // 중앙 원형 버튼: SLEEP 상태에서만 수동 깨우기 (STOPPED 상태에서는 절대 무시)
        binding.btnCallVoice.setOnClickListener {
            if (isForceStopped.get() || sessionController.isStopped) {
                Toast.makeText(this, "현재 강제 정지(OFF) 상태입니다. 상단 [대기 시작(ON)] 버튼을 눌러주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (checkMicrophonePermission()) {
                val decision = sessionController.onManualWake(SystemClock.elapsedRealtime())
                if (decision is VoiceSessionController.WakeDecision.SpeakWakeReply) {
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
        initTextToSpeech()
        checkAndRequestPermissions()
    }

    /**
     * [최우선 핵심 기능] 0.1초 내 즉시 전면 강제 종료 (OFF).
     * 마이크(stopListening -> cancel -> destroy), TTS(stop), ToneGenerator, 모든 Handler 타이머를
     * 원자적으로 전부 차단하여 어떤 지연 콜백도 루프를 재시작할 수 없게 만든다.
     */
    private fun forceStopAllImmediately() {
        Log.w(TAG, ">>> [강제 정지 (OFF)] 실행: 모든 STT/TTS/타이머 즉시 종료 <<<")
        isForceStopped.set(true)
        sessionController.forceStop()

        // 1. 모든 예약 타이머·Runnable 전면 제거
        handler.removeCallbacksAndMessages(null)
        clearRunnableRefs()

        // 2. TTS 및 비프음 즉시 중단
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        try {
            toneGenerator?.stopTone()
        } catch (_: Exception) {
        }

        // 3. SpeechRecognizer 즉시 stopListening -> cancel -> destroy
        destroyRecognizerNow()

        // 4. 혹시 남아있을 오디오 음소거 상태 복구
        restoreAudioStreamsNow()

        // 5. 컨텍스트 정리 및 OFF UI 즉시 반영
        pendingClarifyEntry = null
        activeConfirmMatch = null
        capturedAudioBuffer.reset()
        updateStateUi(VoiceState.STOPPED)
    }

    /**
     * [대기 시작 (ON)] 스위치: 강제 정지(STOPPED) -> 절전 대기(SLEEP)로 안전 복귀.
     */
    private fun resumeSystemFromForceStop() {
        if (!checkMicrophonePermission()) {
            requestMicrophonePermission()
            return
        }
        Log.d(TAG, ">>> [대기 시작 (ON)] 실행: SLEEP 절전 대기 진입 <<<")
        isForceStopped.set(false)
        if (sessionController.resumeToSleepFromStop(SystemClock.elapsedRealtime())) {
            updateStateUi(VoiceState.SLEEP)
            scheduleSleepListening(200L)
        }
    }

    private fun destroyRecognizerNow() {
        sessionController.invalidateRecognitionSession()
        val rec = speechRecognizer
        speechRecognizer = null
        if (rec != null) {
            try {
                rec.stopListening()
            } catch (_: Exception) {
            }
            try {
                rec.cancel()
            } catch (_: Exception) {
            }
            try {
                rec.destroy()
            } catch (_: Exception) {
            }
        }
    }

    private fun restoreAudioStreamsNow() {
        val am = audioManager ?: return
        try {
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
            am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
        } catch (_: Exception) {
        }
    }

    private fun clearRunnableRefs() {
        sleepRestartRunnable = null
        wakeSpeakRunnable = null
        postTtsMicRunnable = null
        busyRetryRunnable = null
        unmuteStreamsRunnable = null
        ttsWatchdogRunnable = null
    }

    private fun cancelActiveTimersOnly() {
        sleepRestartRunnable?.let { handler.removeCallbacks(it) }
        wakeSpeakRunnable?.let { handler.removeCallbacks(it) }
        postTtsMicRunnable?.let { handler.removeCallbacks(it) }
        busyRetryRunnable?.let { handler.removeCallbacks(it) }
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacks(silenceAutoSleepRunnable)
        sleepRestartRunnable = null
        wakeSpeakRunnable = null
        postTtsMicRunnable = null
        busyRetryRunnable = null
        ttsWatchdogRunnable = null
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
                if (!isForceStopped.get() && sessionController.state == VoiceState.SLEEP) {
                    scheduleSleepListening(200L)
                }
            } else {
                binding.tvStatus.text = "마이크 권한이 필요합니다."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            }
        }
    }

    // TTS 초기화 (한국어 미지원 시 Google TTS 자동 폴백)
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
                                scheduleSleepListening(250L)
                            }
                        }
                    } else {
                        isTtsInitialized = true
                        isTtsReady = true
                        setupTtsProgressListener()
                        if (!isForceStopped.get() && checkMicrophonePermission() && sessionController.state == VoiceState.SLEEP) {
                            scheduleSleepListening(250L)
                        }
                    }
                } else {
                    if (enginePackage == null) {
                        initTextToSpeech("com.google.android.tts")
                    } else {
                        isTtsInitialized = true
                        isTtsReady = false
                        if (!isForceStopped.get() && checkMicrophonePermission() && sessionController.state == VoiceState.SLEEP) {
                            scheduleSleepListening(250L)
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
                Log.e(TAG, "TTS Error: $utteranceId")
                handler.post { handleTtsUtteranceDone(utteranceId) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.e(TAG, "TTS Error: $utteranceId (code=$errorCode)")
                handler.post { handleTtsUtteranceDone(utteranceId) }
            }
        })
    }

    /**
     * 자가 음성 유입 원천 차단:
     * UtteranceProgressListener.onDone 이후 정확히 300ms 딜레이 뒤에 주문 듣기 마이크를 연다.
     * 강제 정지(STOPPED) 상태라면 모든 콜백을 즉시 무시한다.
     */
    private fun handleTtsUtteranceDone(utteranceId: String?) {
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        ttsWatchdogRunnable = null

        if (isForceStopped.get() || sessionController.isStopped || isFinishing || isDestroyed) return

        when (utteranceId) {
            UTTERANCE_WAKE_UP -> {
                if (sessionController.onWakeReplyFinished()) {
                    Log.d(TAG, "TTS 완료 -> 300ms 후 ACTIVE_LISTENING 마이크 오픈")
                    updateStateUi(VoiceState.ACTIVE_LISTENING)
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

    /**
     * 3초 무음 자동 꺼짐 처리:
     * 추가 TTS 멘트를 재생하지 않고 주문 마이크를 즉시 닫은 뒤 어두운 SLEEP 상태로 복귀한다.
     * 쿨다운 0ms이므로 바로 직후 손님이 "사장님"을 다시 부르면 즉시 켜진다.
     */
    private fun enterSleepOnSilence() {
        if (isForceStopped.get() || sessionController.isStopped) return
        cancelActiveTimersOnly()
        destroyRecognizerNow()
        pendingClarifyEntry = null
        activeConfirmMatch = null
        if (sessionController.onSilenceAutoSleep(SystemClock.elapsedRealtime())) {
            updateStateUi(VoiceState.SLEEP)
            binding.tvStatus.text = "3초 무음으로 대기 모드 전환 — '사장님'을 부르면 바로 켜집니다."
            scheduleSleepListening(220L)
        }
    }

    /**
     * 완료/취소 TTS 출력 후 SLEEP(절전 대기)로 복귀.
     */
    private fun returnToSleepAfterTts() {
        if (isForceStopped.get() || sessionController.isStopped) return
        cancelActiveTimersOnly()
        destroyRecognizerNow()
        pendingClarifyEntry = null
        activeConfirmMatch = null
        sessionController.returnToSleepAfterTts(SystemClock.elapsedRealtime())
        updateStateUi(VoiceState.SLEEP)
        scheduleSleepListening(450L)
    }

    private fun scheduleSleepListening(delayMs: Long) {
        if (isForceStopped.get() || sessionController.isStopped) return
        sleepRestartRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!isForceStopped.get() && !isFinishing && !isDestroyed && sessionController.state == VoiceState.SLEEP) {
                startSpeechRecognition()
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
                startSpeechRecognition()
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
                binding.btnCallVoice.text = "강제 정지됨 (OFF)\n\n🔇 마이크·음성 완전 중단"
                binding.tvStatus.text = "🛑 강제 정지(OFF) 상태입니다. 상단 [대기 시작(ON)]을 누르면 다시 시작합니다."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            }
            VoiceState.SLEEP -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#050505"))
                binding.btnForceStop.text = "🛑 강제 정지 (OFF)"
                binding.btnForceStop.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D32F2F"))
                binding.btnCallVoice.alpha = 0.45f
                binding.btnCallVoice.text = "절전 대기 중 (SLEEP)\n\n🎤 '사장님'을 불러주세요"
                binding.tvStatus.text = "절전 대기 중: '사장님', '여기요', '저기요'로 호출해 주세요."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.light_gray))
            }
            VoiceState.WAKING_UP -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnForceStop.text = "🛑 강제 정지 (OFF)"
                binding.btnForceStop.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D32F2F"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "네, 말씀하세요\n\n🔊 음성 안내 중..."
                binding.tvStatus.text = "호출 감지됨: 네, 말씀하세요 (마이크 잠금)"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
            }
            VoiceState.ACTIVE_LISTENING -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "주문 듣는 중 (ACTIVE)\n\n🎤 말씀해 주세요"
                binding.tvStatus.text = "🎤 주문을 말씀해 주세요 (3초 무음 시 자동 대기 전환)"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.PROCESSING -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "주문 확인 중\n\n⚙️ 로컬 100사전 분석"
                binding.tvStatus.text = "⚙️ 로컬 100가지 사전에서 주문 확인 중..."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.CLARIFYING_CHOICE -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "종류 선택 대기\n\n🎤 말씀해 주세요"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.CONFIRMING_ORDER -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "주문 확인 대기\n\n🎤 네 / 아니오"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.COMPLETING_ORDER -> {
                binding.rootLayout.setBackgroundColor(Color.parseColor("#141B24"))
                binding.btnCallVoice.alpha = 1.0f
                binding.btnCallVoice.text = "안내 중\n\n✅ 잠시만 기다려 주세요"
            }
        }
    }

    private fun startSpeechRecognition() {
        if (isForceStopped.get() || sessionController.isStopped || isFinishing || isDestroyed) return
        if (!checkMicrophonePermission()) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            binding.tvStatus.text = "음성 인식을 사용할 수 없는 기기입니다."
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            return
        }

        val stateAtStart = sessionController.state
        if (stateAtStart != VoiceState.SLEEP && !sessionController.isActiveListeningPhase) {
            Log.d(TAG, "STT 시작 비허용 상태(state=$stateAtStart) -> 생략")
            return
        }

        destroyRecognizerNow()
        capturedAudioBuffer.reset()

        val sessionId = sessionController.nextRecognitionSession()

        // ACTIVE 듣기 단계에서는 3초 무음 자동 꺼짐 타이머 즉시 가동
        handler.removeCallbacks(silenceAutoSleepRunnable)
        if (sessionController.isActiveListeningPhase) {
            handler.postDelayed(silenceAutoSleepRunnable, SILENCE_AUTO_SLEEP_MS)
        }

        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra("android.speech.extra.AUDIO_SOURCE", 6) // VOICE_RECOGNITION

            if (stateAtStart == VoiceState.SLEEP) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                Log.d(TAG, "ReadyForSpeech (session=$sessionId, state=${sessionController.state})")
            }

            override fun onBeginningOfSpeech() {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) return
                // 손님이 3초 안에 말을 시작했으므로 3초 무음 자동 꺼짐 타이머 해제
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
                Log.d(TAG, "EndOfSpeech (session=$sessionId)")
            }

            override fun onError(error: Int) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) {
                    Log.d(TAG, "정지/이전 세션($sessionId)의 onError($error) 무시")
                    return
                }
                handler.removeCallbacks(silenceAutoSleepRunnable)
                val currentState = sessionController.state
                Log.d(TAG, "STT Error($error) in state=$currentState")

                if (currentState == VoiceState.SLEEP) {
                    // 절전 대기 중 침묵/미인식은 조용히 재대기 (소리/토스트 없음)
                    scheduleSleepListening(SLEEP_RESTART_DELAY_MS)
                    return
                }

                // TTS 직후 1회성 리소스 경합(BUSY/CLIENT)만 300ms 후 1회 재시도
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                    when (val busy = sessionController.onRecognizerBusy()) {
                        is VoiceSessionController.BusyDecision.RetryAfterMs -> {
                            busyRetryRunnable?.let { handler.removeCallbacks(it) }
                            val r = Runnable {
                                if (!isForceStopped.get() && sessionController.state == currentState) {
                                    startSpeechRecognition()
                                }
                            }
                            busyRetryRunnable = r
                            handler.postDelayed(r, busy.delayMs)
                        }
                        VoiceSessionController.BusyDecision.SleepNow -> {
                            enterSleepOnSilence()
                        }
                    }
                    return
                }

                // ACTIVE 중 침묵(ERROR_SPEECH_TIMEOUT) / 미매칭(ERROR_NO_MATCH) / 기타 오류 -> 루프 방지 위해 즉시 조용히 SLEEP 꺼짐!
                enterSleepOnSilence()
            }

            override fun onResults(results: Bundle?) {
                if (isForceStopped.get() || !sessionController.isCurrentSession(sessionId)) {
                    Log.d(TAG, "정지/이전 세션($sessionId)의 onResults 무시")
                    return
                }
                handler.removeCallbacks(silenceAutoSleepRunnable)

                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()?.trim() ?: ""
                val capturedAudio = capturedAudioBuffer.toByteArray()
                capturedAudioBuffer.reset()

                val currentState = sessionController.state
                Log.d(TAG, "STT Result: '$text' (state=$currentState)")

                if (text.isEmpty()) {
                    if (currentState == VoiceState.SLEEP) {
                        scheduleSleepListening(SLEEP_RESTART_DELAY_MS)
                    } else {
                        enterSleepOnSilence()
                    }
                    return
                }

                when (currentState) {
                    VoiceState.SLEEP -> handleSleepSpeech(text, capturedAudio)
                    VoiceState.ACTIVE_LISTENING -> {
                        if (sessionController.onActiveSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processActiveOrderSpeech(text, capturedAudio)
                        }
                    }
                    VoiceState.CLARIFYING_CHOICE -> {
                        if (sessionController.onActiveSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processClarificationSpeech(text, capturedAudio)
                        }
                    }
                    VoiceState.CONFIRMING_ORDER -> {
                        if (sessionController.onActiveSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processConfirmationSpeech(text, capturedAudio)
                        }
                    }
                    else -> {
                        Log.d(TAG, "잠금/정지 상태(state=$currentState) 결과 무시")
                    }
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        try {
            if (stateAtStart == VoiceState.SLEEP) {
                val am = audioManager
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
                    am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
                    am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                }
                recognizer.startListening(intent)
                unmuteStreamsRunnable?.let { handler.removeCallbacks(it) }
                val unmute = Runnable { restoreAudioStreamsNow() }
                unmuteStreamsRunnable = unmute
                handler.postDelayed(unmute, 250L)
            } else {
                recognizer.startListening(intent)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            if (!isForceStopped.get()) {
                if (sessionController.state == VoiceState.SLEEP) {
                    scheduleSleepListening(600L)
                } else {
                    enterSleepOnSilence()
                }
            }
        }
    }

    // [SLEEP 절전 대기] 오직 호출어("사장님", "여기요", "저기요")만 감지 (외부 AI 호출 0원)
    private fun handleSleepSpeech(text: String, capturedAudio: ByteArray) {
        if (isForceStopped.get()) return
        when (val decision = sessionController.onSleepSpeechResult(text, SystemClock.elapsedRealtime())) {
            VoiceSessionController.WakeDecision.IgnoredStoppedOrLocked -> {
                Log.d(TAG, "SLEEP 호출 무시 (잠금/정지 상태)")
            }
            VoiceSessionController.WakeDecision.NotWakeWord -> {
                // 호출어가 아닌 잡음/대화에는 아무 소리도 내지 않고 조용히 대기 유지
                scheduleSleepListening(SLEEP_RESTART_DELAY_MS)
            }
            is VoiceSessionController.WakeDecision.SpeakWakeReply -> {
                executeWakeUpSequence(decision.replySpeech)
            }
            is VoiceSessionController.WakeDecision.DirectOrder -> {
                cancelActiveTimersOnly()
                destroyRecognizerNow()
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
        destroyRecognizerNow()
        playBeepSound(true)
        updateStateUi(VoiceState.WAKING_UP)
        sendCallToPc()

        val r = Runnable {
            if (!isForceStopped.get() && !isFinishing && !isDestroyed && sessionController.state == VoiceState.WAKING_UP) {
                speakFeedback(replySpeech, UTTERANCE_WAKE_UP)
            }
        }
        wakeSpeakRunnable = r
        handler.postDelayed(r, 180L)
    }

    /**
     * [PROCESSING] 100가지 로컬 사전(local_phrases_100.json) 1차 매칭 -> 미매칭만 AI Fallback 기록
     */
    private fun processActiveOrderSpeech(text: String, capturedAudio: ByteArray) {
        if (isForceStopped.get()) return
        binding.tvResult.text = text
        lastRawSpeech = text
        pendingClarifyEntry = null
        activeConfirmMatch = null
        val tableNo = currentTableNo()

        // 호출어만 또 말한 경우 -> 루프 없이 ACTIVE_LISTENING 유지
        val cleaned = phrase100Matcher.stripWakeWords(text)
        if (cleaned.isEmpty()) {
            if (sessionController.resumeActiveListeningLocked()) {
                updateStateUi(VoiceState.ACTIVE_LISTENING)
                scheduleActiveMicOpen(250L)
            }
            return
        }

        // 0. 취소 응답 확인
        if (phrase100Matcher.isConfirmNo(cleaned) && phrase100Matcher.matchOrdersOrServices(cleaned).isEmpty()) {
            voiceLogger.logOrderCapture(tableNo, "ACTIVE", text, capturedAudio, "LOCAL_100_CANCEL", "취소", false)
            handleCancelSpeech()
            return
        }

        // 1. 100가지 로컬 사전: 즉시 안내(DIRECT_REPLY: 추천메뉴/화장실/와이파이)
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

        // 2. 100가지 로컬 사전: 주문/서비스/되묻기 1차 매칭 (외부 AI 호출 0원)
        val local100Matches = phrase100Matcher.matchOrdersOrServices(cleaned)
        if (local100Matches.isNotEmpty()) {
            // 단일 모호 항목(소주/맥주/고기 추가 등) -> 되묻기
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

            // 구체적 주문/서비스 (단일 또는 복합 주문) -> 로컬 즉시 재확인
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

        // 3. 보조 로컬 사전(SQLite 110+ 규칙 & StoreMenuJsonDictionary) 확인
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

        // 4. 로컬 100가지 사전에서 매칭 불가 -> AI Fallback 대상 분류 및 로컬 로그 기록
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
            activeConfirmMatch = if (matches.size == 1) {
                matches.first().copy(quantity = currentOrders.first().qty)
            } else {
                null
            }
            pendingClarifyEntry = null
            voiceLogger.logOrderCapture(tableNo, "CLARIFY", text, capturedAudio, "LOCAL_100_CLARIFY_RESOLVED", currentOrders.joinToString(",") { "${it.item}x${it.qty}" }, false)
            askForOrderConfirmation()
            return
        }

        // 되묻기에서도 이해 못하면 루프 돌지 않고 AI Fallback 후보 기록 후 대기 복귀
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

        // 확인 단계에서 다른 메뉴로 수정 발화한 경우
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
                Log.w(TAG, "TTS 워치독 폴백: $utteranceId")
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
                try {
                    out?.close()
                    socket?.close()
                } catch (_: Exception) {
                }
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
                scheduleSleepListening(300L)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        wasPaused = true
        handler.removeCallbacksAndMessages(null)
        clearRunnableRefs()
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        destroyRecognizerNow()
        restoreAudioStreamsNow()
    }

    override fun onDestroy() {
        super.onDestroy()
        isForceStopped.set(true)
        handler.removeCallbacksAndMessages(null)
        clearRunnableRefs()
        destroyRecognizerNow()
        restoreAudioStreamsNow()
        tts?.shutdown()
        tts = null
        toneGenerator?.release()
        toneGenerator = null
        dbHelper.close()
    }
}
