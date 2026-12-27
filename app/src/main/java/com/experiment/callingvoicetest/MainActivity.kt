package com.experiment.callingvoicetest

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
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

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: DatabaseHelper
    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var storeMenuDictionary: StoreMenuJsonDictionary
    private lateinit var voiceLogger: LocalVoiceLogger
    private lateinit var sessionController: VoiceSessionController

    // TTS & STT & Tone
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var toneGenerator: ToneGenerator? = null
    private var audioManager: AudioManager? = null

    // 로컬 음성 규칙 및 되묻기/확인 컨텍스트
    private var localVoiceRules: List<LocalVoiceRule> = emptyList()
    private var pendingClarifyRule: LocalVoiceRule? = null
    private var pendingClarifyQty: Int = 1
    private var activeConfirmRule: LocalVoiceRule? = null
    private var activeConfirmQty: Int = 1

    // 주문 데이터 모델 및 누적 리스트
    data class OrderItem(val item: String, var qty: Int)
    private val currentOrders = mutableListOf<OrderItem>()
    private val lastSuccessfulOrders = mutableListOf<OrderItem>()
    private var lastRawSpeech: String = ""

    // 현재 LISTENING 세션에서 onBufferReceived로 수집되는 로컬 오디오 버퍼
    private val capturedAudioBuffer = ByteArrayOutputStream()

    // 핸들러 및 개별 Runnable (removeCallbacksAndMessages(null) 전역 삭제 금지 -> 개별 취소로 상태 경합 차단)
    private val handler = Handler(Looper.getMainLooper())
    private var idleRestartRunnable: Runnable? = null
    private var wakeSpeakRunnable: Runnable? = null
    private var postTtsListenRunnable: Runnable? = null
    private var busyRetryRunnable: Runnable? = null
    private var unmuteStreamsRunnable: Runnable? = null
    private var ttsWatchdogRunnable: Runnable? = null

    private var isListening = false
    private var isTtsInitialized = false
    private var isTtsReady = false
    private var wasPaused = false

    // 6초 무응답 타임아웃 핸들러 (최대 재시도 초과 시 안전하게 IDLE 복귀)
    private val speechTimeoutRunnable = Runnable {
        val state = sessionController.state
        if (state == VoiceState.LISTENING ||
            state == VoiceState.CLARIFYING_CHOICE ||
            state == VoiceState.CONFIRMING_ORDER
        ) {
            Log.d(TAG, "무응답 타임아웃 발생 (state=$state)")
            cancelCurrentRecognitionOnly()
            when (val decision = sessionController.onActiveTimeoutOrNoMatch(isTimeout = true)) {
                is VoiceSessionController.RetryDecision.RetryListening -> {
                    playBeepSound(false)
                    if (decision.shouldSpeakPrompt) {
                        val nextUtteranceId = when (state) {
                            VoiceState.LISTENING -> UTTERANCE_RETRY_ORDER
                            VoiceState.CLARIFYING_CHOICE -> UTTERANCE_RETRY_CLARIFY
                            else -> UTTERANCE_RETRY_CONFIRM
                        }
                        speakFeedback("잘 안 들렸습니다. 다시 말씀해 주세요.", nextUtteranceId)
                    } else {
                        scheduleRecognitionStart(350L)
                    }
                }
                VoiceSessionController.RetryDecision.AbortToIdle -> {
                    playBeepSound(false)
                    sessionController.enterCompletingOrder()
                    binding.tvStatus.text = "응답이 없어 대기 모드로 돌아갑니다."
                    binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.light_gray))
                    speakFeedback("응답이 없어 대기 모드로 돌아갑니다. 필요하실 때 사장님을 불러 주세요.", UTTERANCE_CANCEL)
                }
            }
        }
    }

    companion object {
        private const val TAG = "CallingVoice"
        private const val PREF_NAME = "CallingVoicePref"
        private const val KEY_TABLE_NO = "table_number"
        private const val KEY_PC_IP = "pc_ip"
        private const val KEY_PC_PORT = "pc_port"
        private const val PERMISSION_REQUEST_CODE = 1000

        // TTS 종료 후 스피커 에코 감쇠 및 Android RecognitionService 정리 대기 시간
        private const val POST_TTS_ECHO_DELAY_MS = 350L
        private const val ACTIVE_SPEECH_TIMEOUT_MS = 6500L

        private const val UTTERANCE_WAKE_UP = "WAKE_UP_GUIDE"
        private const val UTTERANCE_RETRY_ORDER = "RETRY_ORDER_GUIDE"
        private const val UTTERANCE_CLARIFY = "CLARIFY_GUIDE"
        private const val UTTERANCE_RETRY_CLARIFY = "RETRY_CLARIFY_GUIDE"
        private const val UTTERANCE_CONFIRM = "CONFIRM_GUIDE"
        private const val UTTERANCE_RETRY_CONFIRM = "RETRY_CONFIRM_GUIDE"
        private const val UTTERANCE_COMPLETE = "COMPLETE_GUIDE"
        private const val UTTERANCE_CANCEL = "CANCEL_GUIDE"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = DatabaseHelper(this)
        sharedPreferences = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        storeMenuDictionary = StoreMenuJsonDictionary.loadFromAssets(this)
        voiceLogger = LocalVoiceLogger.forApp(this)
        sessionController = VoiceSessionController(
            wakeWords = storeMenuDictionary.wakeWords,
            wakeUpReply = storeMenuDictionary.wakeUpReply
        )
        reloadLocalVoiceRules()

        // 우측 하단 현재 빌드 버전 표시 (구버전 캐시 구분용)
        binding.tvBuildVersion.text = "v${BuildConfig.VERSION_NAME}"

        // 초기 설정 로드
        val savedTableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        val savedPcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val savedPcPort = sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888"

        binding.tvTableNumber.text = "${savedTableNo}번"
        binding.tvStatus.text = "상시 대기 중: '사장님'을 불러보세요."

        sharedPreferences.edit().apply {
            putString(KEY_TABLE_NO, savedTableNo)
            putString(KEY_PC_IP, savedPcIp)
            putString(KEY_PC_PORT, savedPcPort)
            apply()
        }

        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        initTextToSpeech()
        checkAndRequestPermissions()

        binding.btnCallVoice.setOnClickListener {
            if (checkMicrophonePermission()) {
                val decision = sessionController.onManualButtonWake(SystemClock.elapsedRealtime())
                if (decision is VoiceSessionController.WakeDecision.SpeakWakeReply) {
                    executeWakeUpSequence(decision.replySpeech)
                }
            } else {
                requestMicrophonePermission()
            }
        }

        binding.btnConfigTable.setOnClickListener {
            showTableConfigDialog()
        }

        binding.btnVoiceScripts.setOnClickListener {
            startActivity(Intent(this, VoiceScriptsActivity::class.java))
        }

        binding.btnViewHistory.setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }

        updateStateUi(VoiceState.IDLE)
    }

    private fun checkAndRequestPermissions() {
        if (!checkMicrophonePermission()) {
            requestMicrophonePermission()
        }
    }

    private fun checkMicrophonePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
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
                Toast.makeText(this, "마이크 권한이 승인되었습니다.", Toast.LENGTH_SHORT).show()
                if (sessionController.state == VoiceState.IDLE) {
                    startContinuousListening()
                }
            } else {
                binding.tvStatus.text = "마이크 권한이 없으면 동작하지 않습니다."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
                Toast.makeText(this, "마이크 권한 허용이 필수적입니다.", Toast.LENGTH_LONG).show()
            }
        }
    }

    // TTS 초기화 (기본 엔진에서 한국어 미지원 시 Google TTS로 자동 폴백)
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
                            Log.w(TAG, "기본 TTS 한국어 미지원 -> Google TTS로 재시도")
                            initTextToSpeech("com.google.android.tts")
                        } else {
                            Log.w(TAG, "한국어 TTS 미지원 -> 음성 출력 없이 대기 모드 가동")
                            isTtsInitialized = true
                            isTtsReady = false
                            if (checkMicrophonePermission() && sessionController.state == VoiceState.IDLE) {
                                startContinuousListening()
                            }
                        }
                    } else {
                        Log.d(TAG, "TTS 초기화 성공 (engine=${enginePackage ?: "default"})")
                        isTtsInitialized = true
                        isTtsReady = true
                        setupTtsProgressListener()
                        if (checkMicrophonePermission() && sessionController.state == VoiceState.IDLE) {
                            startContinuousListening()
                        }
                    }
                } else {
                    if (enginePackage == null) {
                        Log.w(TAG, "기본 TTS 초기화 실패 -> Google TTS로 재시도")
                        initTextToSpeech("com.google.android.tts")
                    } else {
                        Log.e(TAG, "TTS 초기화 실패 -> 음성 출력 없이 대기 모드 가동")
                        isTtsInitialized = true
                        isTtsReady = false
                        if (checkMicrophonePermission() && sessionController.state == VoiceState.IDLE) {
                            startContinuousListening()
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
                Log.d(TAG, "TTS Started: $utteranceId")
            }

            override fun onDone(utteranceId: String?) {
                Log.d(TAG, "TTS Done: $utteranceId")
                handler.post {
                    handleTtsUtteranceDone(utteranceId)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                Log.e(TAG, "TTS Error: $utteranceId")
                handler.post {
                    handleTtsUtteranceDone(utteranceId)
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.e(TAG, "TTS Error: $utteranceId (code=$errorCode)")
                handler.post {
                    handleTtsUtteranceDone(utteranceId)
                }
            }
        })
    }

    /**
     * TTS 출력 완료 후 상태 전환 제어.
     * 핵심 버그 수정:
     * 1) WAKE_UP_GUIDE 완료 시 sessionController.onWakeReplyFinished()로 1회만 WAKING_UP -> LISTENING 전환.
     * 2) TTS 직후 바로 SpeechRecognizer를 생성하지 않고 POST_TTS_ECHO_DELAY_MS(350ms) 안정화 후 시작하여
     *    스피커 에코 유입 및 ERROR_RECOGNIZER_BUSY로 인한 무한 루프를 원천 차단.
     */
    private fun handleTtsUtteranceDone(utteranceId: String?) {
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        ttsWatchdogRunnable = null

        if (isFinishing || isDestroyed) return

        when (utteranceId) {
            UTTERANCE_WAKE_UP -> {
                if (sessionController.onWakeReplyFinished()) {
                    Log.d(TAG, "호출 안내 완료 -> LISTENING 상태 진입 (호출 감지기 잠금 유지)")
                    updateStateUi(VoiceState.LISTENING)
                    scheduleRecognitionStart(POST_TTS_ECHO_DELAY_MS)
                } else {
                    Log.d(TAG, "중복 WAKE_UP 완료 콜백 무시 (현재 state=${sessionController.state})")
                }
            }
            UTTERANCE_RETRY_ORDER -> {
                if (sessionController.state == VoiceState.LISTENING) {
                    updateStateUi(VoiceState.LISTENING)
                    scheduleRecognitionStart(POST_TTS_ECHO_DELAY_MS)
                }
            }
            UTTERANCE_CLARIFY, UTTERANCE_RETRY_CLARIFY -> {
                if (sessionController.state == VoiceState.CLARIFYING_CHOICE) {
                    updateStateUi(VoiceState.CLARIFYING_CHOICE)
                    scheduleRecognitionStart(POST_TTS_ECHO_DELAY_MS)
                }
            }
            UTTERANCE_CONFIRM, UTTERANCE_RETRY_CONFIRM -> {
                if (sessionController.state == VoiceState.CONFIRMING_ORDER) {
                    updateStateUi(VoiceState.CONFIRMING_ORDER)
                    scheduleRecognitionStart(POST_TTS_ECHO_DELAY_MS)
                }
            }
            UTTERANCE_COMPLETE, UTTERANCE_CANCEL -> {
                returnToIdleWithCooldown()
            }
        }
    }

    private fun returnToIdleWithCooldown(delayMillis: Long = 900L) {
        pendingClarifyRule = null
        activeConfirmRule = null
        cancelActiveTimers()
        cancelCurrentRecognitionOnly()
        sessionController.resetToIdle(SystemClock.elapsedRealtime())
        updateStateUi(VoiceState.IDLE)
        scheduleIdleRestart(delayMillis)
    }

    private fun startContinuousListening() {
        if (!checkMicrophonePermission()) return
        if (sessionController.state != VoiceState.IDLE) {
            Log.d(TAG, "활성 대화 중이므로 IDLE 감지기 시작 생략 (state=${sessionController.state})")
            return
        }
        updateStateUi(VoiceState.IDLE)
        binding.tvResult.text = ""
        startSpeechRecognition()
    }

    private fun scheduleIdleRestart(delayMillis: Long) {
        idleRestartRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!isFinishing && !isDestroyed && sessionController.state == VoiceState.IDLE) {
                startContinuousListening()
            }
        }
        idleRestartRunnable = r
        handler.postDelayed(r, delayMillis)
    }

    private fun scheduleRecognitionStart(delayMillis: Long) {
        postTtsListenRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (isFinishing || isDestroyed) return@Runnable
            val s = sessionController.state
            if (s == VoiceState.LISTENING ||
                s == VoiceState.CLARIFYING_CHOICE ||
                s == VoiceState.CONFIRMING_ORDER
            ) {
                startSpeechRecognition()
            }
        }
        postTtsListenRunnable = r
        handler.postDelayed(r, delayMillis)
    }

    private fun cancelActiveTimers() {
        idleRestartRunnable?.let { handler.removeCallbacks(it) }
        idleRestartRunnable = null
        wakeSpeakRunnable?.let { handler.removeCallbacks(it) }
        wakeSpeakRunnable = null
        postTtsListenRunnable?.let { handler.removeCallbacks(it) }
        postTtsListenRunnable = null
        busyRetryRunnable?.let { handler.removeCallbacks(it) }
        busyRetryRunnable = null
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        ttsWatchdogRunnable = null
        handler.removeCallbacks(speechTimeoutRunnable)
    }

    private fun updateStateUi(state: VoiceState) {
        when (state) {
            VoiceState.IDLE -> {
                binding.btnCallVoice.text = "사장님 대기 중\n\n🎤 언제든 불러주세요"
                binding.tvStatus.text = "🎤 상시 대기 중: '사장님'을 불러보세요."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.light_gray))
            }
            VoiceState.WAKING_UP -> {
                binding.btnCallVoice.text = "예, 말씀하세요\n\n🔊 호출 잠금 ON"
                binding.tvStatus.text = "호출 완료: 예, 말씀하세요 (호출 감지기 잠금)"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
            }
            VoiceState.LISTENING -> {
                binding.btnCallVoice.text = "주문 듣는 중\n\n🎤 말씀해 주세요"
                binding.tvStatus.text = "🎤 주문이나 요청을 말씀해 주세요..."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.PROCESSING -> {
                binding.btnCallVoice.text = "주문 분석 중\n\n⚙️ 로컬 사전 확인"
                binding.tvStatus.text = "⚙️ 로컬 저장 및 주문 분석 중..."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.CLARIFYING_CHOICE -> {
                binding.btnCallVoice.text = "종류 선택 대기\n\n🎤 말씀해 주세요"
                val opts = pendingClarifyRule?.optionList()?.take(4)?.joinToString(", ") ?: ""
                binding.tvStatus.text = if (opts.isNotEmpty()) {
                    "🎤 종류를 선택해 주세요 ($opts)"
                } else {
                    "🎤 종류를 말씀해 주세요..."
                }
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.CONFIRMING_ORDER -> {
                binding.btnCallVoice.text = "주문 확인 대기\n\n🎤 네 / 아니오"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            }
            VoiceState.COMPLETING_ORDER -> {
                binding.btnCallVoice.text = "안내 중\n\n✅ 잠시만 기다려 주세요"
            }
        }
    }

    // SpeechRecognizer 실행 및 세션 토큰 기반 안전 제어
    private fun startSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            binding.tvStatus.text = "음성 인식이 불가능한 기기입니다."
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            return
        }

        val stateAtStart = sessionController.state
        if (stateAtStart == VoiceState.WAKING_UP ||
            stateAtStart == VoiceState.PROCESSING ||
            stateAtStart == VoiceState.COMPLETING_ORDER
        ) {
            Log.d(TAG, "STT 시작 금지 상태(state=$stateAtStart) -> 무시")
            return
        }

        cancelCurrentRecognitionOnly()
        capturedAudioBuffer.reset()

        val sessionId = sessionController.nextRecognitionSession()

        handler.removeCallbacks(speechTimeoutRunnable)
        if (stateAtStart == VoiceState.LISTENING ||
            stateAtStart == VoiceState.CLARIFYING_CHOICE ||
            stateAtStart == VoiceState.CONFIRMING_ORDER
        ) {
            handler.postDelayed(speechTimeoutRunnable, ACTIVE_SPEECH_TIMEOUT_MS)
        }

        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra("android.speech.extra.AUDIO_SOURCE", 6) // MediaRecorder.AudioSource.VOICE_RECOGNITION
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)

            if (stateAtStart == VoiceState.IDLE) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!sessionController.isCurrentSession(sessionId)) return
                isListening = true
                Log.d(TAG, "ReadyForSpeech (session=$sessionId, state=${sessionController.state})")
                updateStateUi(sessionController.state)
            }

            override fun onBeginningOfSpeech() {
                if (!sessionController.isCurrentSession(sessionId)) return
                handler.removeCallbacks(speechTimeoutRunnable)
                if (sessionController.state != VoiceState.IDLE) {
                    binding.tvStatus.text = "🎙️ 음성을 듣고 있습니다..."
                }
            }

            override fun onRmsChanged(rmsdB: Float) {}

            override fun onBufferReceived(buffer: ByteArray?) {
                if (!sessionController.isCurrentSession(sessionId)) return
                if (buffer != null && buffer.isNotEmpty() && sessionController.state != VoiceState.IDLE) {
                    // 최대 1MB(약 32초 16kHz mono)까지만 안전 버퍼링
                    if (capturedAudioBuffer.size() < 1_024_000) {
                        capturedAudioBuffer.write(buffer)
                    }
                }
            }

            override fun onEndOfSpeech() {
                if (!sessionController.isCurrentSession(sessionId)) return
                Log.d(TAG, "Speech End (session=$sessionId)")
            }

            override fun onError(error: Int) {
                if (!sessionController.isCurrentSession(sessionId)) {
                    Log.d(TAG, "이전 세션($sessionId)의 지연된 onError($error) 무시")
                    return
                }
                isListening = false
                handler.removeCallbacks(speechTimeoutRunnable)

                val currentState = sessionController.state
                val errorMsg = getErrorMessage(error)
                Log.d(TAG, "STT Error: $errorMsg ($error), state=$currentState")

                if (currentState == VoiceState.IDLE) {
                    scheduleIdleRestart(600L)
                    return
                }

                // 활성 대화 중 일시적 리소스 경합(BUSY/CLIENT)은 즉시 포기하지 않고 짧은 백오프 후 현재 상태 유지 재시도
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                    when (val busy = sessionController.onRecognizerBusy()) {
                        is VoiceSessionController.BusyDecision.RetryAfterMs -> {
                            Log.w(TAG, "STT 리소스 경합 백오프 재시도 (${busy.delayMs}ms, attempt=${busy.attempt})")
                            busyRetryRunnable?.let { handler.removeCallbacks(it) }
                            val r = Runnable {
                                if (!isFinishing && !isDestroyed && sessionController.state == currentState) {
                                    startSpeechRecognition()
                                }
                            }
                            busyRetryRunnable = r
                            handler.postDelayed(r, busy.delayMs)
                        }
                        VoiceSessionController.BusyDecision.FailToIdle -> {
                            playBeepSound(false)
                            sessionController.enterCompletingOrder()
                            binding.tvStatus.text = "음성 인식 초기화 지연으로 대기 모드로 복귀합니다."
                            speakFeedback("잠시 오류가 발생했습니다. 다시 사장님을 불러 주세요.", UTTERANCE_CANCEL)
                        }
                    }
                    return
                }

                // 무음 또는 매칭 실패: 최대 재시도 횟수 내에서만 재시도
                if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH) {
                    when (val retry = sessionController.onActiveTimeoutOrNoMatch(isTimeout = false)) {
                        is VoiceSessionController.RetryDecision.RetryListening -> {
                            Log.d(TAG, "활성 대화 중 무음/미매칭 재시도 (${retry.attempt})")
                            scheduleRecognitionStart(300L)
                        }
                        VoiceSessionController.RetryDecision.AbortToIdle -> {
                            playBeepSound(false)
                            sessionController.enterCompletingOrder()
                            binding.tvStatus.text = "음성이 들리지 않아 대기 모드로 돌아갑니다."
                            speakFeedback("주문이 들리지 않아 대기 모드로 돌아갑니다.", UTTERANCE_CANCEL)
                        }
                    }
                    return
                }

                // 기타 치명 오류
                binding.tvStatus.text = "인식 실패 ($errorMsg)"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.red_fail))
                playBeepSound(false)
                sessionController.enterCompletingOrder()
                speakFeedback("잘 안 들렸습니다. 다시 사장님을 불러 주세요.", UTTERANCE_CANCEL)
            }

            override fun onResults(results: Bundle?) {
                if (!sessionController.isCurrentSession(sessionId)) {
                    Log.d(TAG, "이전 세션($sessionId)의 지연된 onResults 무시")
                    return
                }
                isListening = false
                handler.removeCallbacks(speechTimeoutRunnable)

                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()?.trim() ?: ""
                val capturedAudio = capturedAudioBuffer.toByteArray()
                capturedAudioBuffer.reset()

                val currentState = sessionController.state
                Log.d(TAG, "STT Results: '$text' (state=$currentState, audioBytes=${capturedAudio.size})")

                if (text.isEmpty()) {
                    if (currentState == VoiceState.IDLE) {
                        scheduleIdleRestart(400L)
                    } else {
                        scheduleRecognitionStart(300L)
                    }
                    return
                }

                when (currentState) {
                    VoiceState.IDLE -> {
                        handleIdleResult(text, capturedAudio)
                    }
                    VoiceState.LISTENING -> {
                        if (sessionController.onOrderSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processOrderSpeech(text, capturedAudio)
                        }
                    }
                    VoiceState.CLARIFYING_CHOICE -> {
                        if (sessionController.onOrderSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processClarificationSpeech(text, capturedAudio)
                        }
                    }
                    VoiceState.CONFIRMING_ORDER -> {
                        if (sessionController.onOrderSpeechReceived()) {
                            updateStateUi(VoiceState.PROCESSING)
                            processConfirmationSpeech(text, capturedAudio)
                        }
                    }
                    else -> {
                        Log.d(TAG, "잠금 상태(state=$currentState)에서 들어온 STT 결과 무시: '$text'")
                    }
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        try {
            if (stateAtStart == VoiceState.IDLE) {
                val am = audioManager
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
                    am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
                    am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                }
                recognizer.startListening(intent)
                unmuteStreamsRunnable?.let { handler.removeCallbacks(it) }
                val unmute = Runnable {
                    val am2 = audioManager
                    if (am2 != null) {
                        am2.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                        am2.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0)
                        am2.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                    }
                }
                unmuteStreamsRunnable = unmute
                handler.postDelayed(unmute, 300L)
            } else {
                recognizer.startListening(intent)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            if (sessionController.state == VoiceState.IDLE) {
                scheduleIdleRestart(1000L)
            } else {
                returnToIdleWithCooldown(1000L)
            }
        }
    }

    // 1단계: IDLE 상태 호출어 판별 및 잠금 처리
    private fun handleIdleResult(text: String, capturedAudio: ByteArray) {
        when (val decision = sessionController.onIdleSpeechResult(text, SystemClock.elapsedRealtime())) {
            VoiceSessionController.WakeDecision.IgnoredLocked -> {
                Log.d(TAG, "호출어 감지기 잠금/쿨다운 중 -> 호출 무시: '$text'")
            }
            VoiceSessionController.WakeDecision.NotWakeWord -> {
                Log.d(TAG, "호출어 아님 (기록 보관): '$text'")
                saveRecordToDatabase("호출어 오인식: '$text'", isSuccess = false)
                scheduleIdleRestart(300L)
            }
            is VoiceSessionController.WakeDecision.SpeakWakeReply -> {
                executeWakeUpSequence(decision.replySpeech)
            }
            is VoiceSessionController.WakeDecision.DirectOrder -> {
                // "사장님 꼬들살 2인분 주세요"처럼 한 번에 말한 경우 호출 감지기 잠금 후 바로 PROCESSING
                cancelActiveTimers()
                cancelCurrentRecognitionOnly()
                playBeepSound(true)
                sendCallToPc()
                updateStateUi(VoiceState.PROCESSING)
                processOrderSpeech(decision.remainingText, capturedAudio)
            }
        }
    }

    // WAKING_UP: "예, 말씀하세요" 1회만 출력하고, 완료되면 LISTENING 상태로 전환
    private fun executeWakeUpSequence(replySpeech: String) {
        cancelActiveTimers()
        cancelCurrentRecognitionOnly()
        playBeepSound(true)
        updateStateUi(VoiceState.WAKING_UP)
        sendCallToPc()

        val r = Runnable {
            if (!isFinishing && !isDestroyed && sessionController.state == VoiceState.WAKING_UP) {
                speakFeedback(replySpeech, UTTERANCE_WAKE_UP)
            }
        }
        wakeSpeakRunnable = r
        handler.postDelayed(r, 250L)
    }

    // 사장님 호출 알림 메인 PC 전송
    private fun sendCallToPc() {
        val tableNo = currentTableNo()
        val jsonObject = JSONObject().apply {
            put("table", tableNo)
            put("type", "call")
            put("item", "📢 사장님 호출!")
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        sendJsonToPcAsync(jsonObject.toString(), showToast = false)
    }

    // 외부 AI Fallback / 미인식 요청을 메인 PC에도 알림
    private fun sendUnhandledRequestToPc(rawSpeech: String) {
        val tableNo = currentTableNo()
        val jsonObject = JSONObject().apply {
            put("table", tableNo)
            put("type", "order")
            put("item", "❓ 확인필요 요청: $rawSpeech")
            put("count", 1)
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        sendJsonToPcAsync(jsonObject.toString(), showToast = false)
    }

    // 2단계(로컬 저장 + 1차 로컬 사전 매칭) & 3단계(외부 AI Fallback) 핵심 파이프라인
    private fun processOrderSpeech(text: String, capturedAudio: ByteArray) {
        binding.tvResult.text = text
        lastRawSpeech = text
        activeConfirmRule = null
        pendingClarifyRule = null

        val tableNo = currentTableNo()

        // 호출어만 다시 들린 경우 (예: "사장님") -> 루프에 빠지지 않고 본론 주문을 계속 대기
        val cleaned = stripWakeWords(text)
        if (cleaned.isEmpty()) {
            Log.d(TAG, "LISTENING 중 호출어 단독 재입력 무시 -> 호출 잠금 유지 및 본론 주문 대기")
            if (sessionController.resumeListeningLocked()) {
                updateStateUi(VoiceState.LISTENING)
                binding.tvStatus.text = "🎤 네, 원하시는 메뉴나 요청을 말씀해 주세요."
                scheduleRecognitionStart(350L)
            }
            return
        }

        val orderTextInput = cleaned

        // 0. 취소 표현 확인
        if (checkCancellation(orderTextInput)) {
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_CANCEL",
                matchedSummary = "취소",
                usedExternalAi = false
            )
            return
        }

        // 특수 인텐트 1: "아까처럼", "같은 걸로"
        val isRepeatIntent = orderTextInput.contains("아까처럼") ||
            orderTextInput.contains("같은 걸로") ||
            orderTextInput.contains("같은걸로") ||
            orderTextInput.contains("방금 전처럼") ||
            orderTextInput.contains("방금처럼")
        if (isRepeatIntent) {
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_REPEAT",
                matchedSummary = lastSuccessfulOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            if (lastSuccessfulOrders.isNotEmpty()) {
                currentOrders.clear()
                currentOrders.addAll(lastSuccessfulOrders.map { OrderItem(it.item, it.qty) })
                askForOrderConfirmation()
            } else {
                binding.tvStatus.text = "이전 주문 내역 없음"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
                playBeepSound(false)
                sessionController.enterCompletingOrder()
                speakFeedback("이전 주문 내역이 없습니다. 메뉴를 말씀해 주세요.", UTTERANCE_CANCEL)
            }
            return
        }

        // 특수 인텐트 2: "하나 더", "더 줘"
        val hasMenu = hasMenuMentioned(orderTextInput) || storeMenuDictionary.matchOrders(orderTextInput).isNotEmpty()
        val isAddOneIntent = !hasMenu && (
            orderTextInput.contains("하나 더") ||
                orderTextInput.contains("한개 더") ||
                orderTextInput.contains("한 개 더") ||
                orderTextInput.contains("더 줘") ||
                orderTextInput.contains("더줘")
            )
        if (isAddOneIntent && (currentOrders.isNotEmpty() || lastSuccessfulOrders.isNotEmpty())) {
            if (currentOrders.isNotEmpty()) {
                currentOrders.forEach { it.qty += 1 }
            } else {
                currentOrders.addAll(lastSuccessfulOrders.map { OrderItem(it.item, it.qty + 1) })
            }
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_ADD_ONE",
                matchedSummary = currentOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            askForOrderConfirmation()
            return
        }

        // [2단계 1차 로컬 처리 - 외부 AI 호출 0건]
        // 2-A. 로컬 음성 응대 사전(110+ 규칙) 즉시 안내(DIRECT_REPLY: 화장실/와이파이/주차 등)
        val matchedRule = VoiceScriptEngine.matchRule(orderTextInput, localVoiceRules)
        if (matchedRule != null && matchedRule.rule.actionType == LocalVoiceRule.ACTION_DIRECT_REPLY) {
            val reply = VoiceScriptEngine.renderSpeech(
                matchedRule.rule.promptSpeech,
                matchedRule.quantity,
                matchedRule.rule.unit
            )
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_DIRECT_REPLY",
                matchedSummary = reply,
                usedExternalAi = false
            )
            sessionController.enterCompletingOrder()
            binding.tvStatus.text = "로컬 안내: $reply"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
            saveRecordToDatabase("로컬 안내: $text -> $reply", isSuccess = true)
            speakFeedback(reply, UTTERANCE_COMPLETE)
            return
        }

        // 2-B. 매장 전용 로컬 JSON 사전(assets/store_menu_dictionary.json) 1차 매칭
        val jsonMatches = storeMenuDictionary.matchOrders(orderTextInput)
        val multiParsed = parseMultipleOrdersNLP(orderTextInput)

        // 복합 주문(2개 이상)은 로컬 JSON 사전 또는 MenuDictionary 결과로 즉시 재확인
        if (jsonMatches.size >= 2) {
            currentOrders.clear()
            currentOrders.addAll(jsonMatches.map { OrderItem(it.standardName, it.quantity) })
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_JSON_DICT_MULTI",
                matchedSummary = currentOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            askForOrderConfirmation()
            return
        }
        if (multiParsed != null && multiParsed.size >= 2) {
            currentOrders.clear()
            currentOrders.addAll(multiParsed)
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_MENU_DICT_MULTI",
                matchedSummary = currentOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            askForOrderConfirmation()
            return
        }

        // 2-C. 단일 품목: 로컬 JSON 사전 매칭 우선 + 되묻기 규칙(소주/맥주/냉면 등) 지원
        if (matchedRule != null) {
            when (matchedRule.rule.actionType) {
                LocalVoiceRule.ACTION_CLARIFY -> {
                    pendingClarifyRule = matchedRule.rule
                    pendingClarifyQty = matchedRule.quantity
                    val clarifySpeech = VoiceScriptEngine.renderSpeech(
                        matchedRule.rule.promptSpeech,
                        matchedRule.quantity,
                        matchedRule.rule.unit
                    )
                    voiceLogger.logOrderCapture(
                        tableNo = tableNo,
                        stateName = "LISTENING",
                        rawText = text,
                        pcmAudioBytes = capturedAudio,
                        matchStage = "LOCAL_RULE_CLARIFY",
                        matchedSummary = matchedRule.rule.standardItem,
                        usedExternalAi = false
                    )
                    sessionController.enterClarifyingChoice()
                    binding.tvStatus.text = "되묻기: $clarifySpeech"
                    binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
                    speakFeedback(clarifySpeech, UTTERANCE_CLARIFY)
                    return
                }
                LocalVoiceRule.ACTION_CONFIRM -> {
                    val itemName = matchedRule.rule.standardItem.ifBlank { matchedRule.matchedPattern }
                    currentOrders.clear()
                    currentOrders.add(OrderItem(itemName, matchedRule.quantity))
                    activeConfirmRule = matchedRule.rule
                    activeConfirmQty = matchedRule.quantity
                    voiceLogger.logOrderCapture(
                        tableNo = tableNo,
                        stateName = "LISTENING",
                        rawText = text,
                        pcmAudioBytes = capturedAudio,
                        matchStage = "LOCAL_RULE_CONFIRM",
                        matchedSummary = "${itemName}x${matchedRule.quantity}",
                        usedExternalAi = false
                    )
                    askForOrderConfirmation()
                    return
                }
            }
        }

        if (jsonMatches.isNotEmpty()) {
            currentOrders.clear()
            currentOrders.addAll(jsonMatches.map { OrderItem(it.standardName, it.quantity) })
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_JSON_DICT",
                matchedSummary = currentOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            askForOrderConfirmation()
            return
        }

        if (multiParsed != null && multiParsed.isNotEmpty()) {
            currentOrders.clear()
            currentOrders.addAll(multiParsed)
            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "LISTENING",
                rawText = text,
                pcmAudioBytes = capturedAudio,
                matchStage = "LOCAL_MENU_DICT",
                matchedSummary = currentOrders.joinToString(",") { "${it.item}x${it.qty}" },
                usedExternalAi = false
            )
            askForOrderConfirmation()
            return
        }

        // [3단계 외부 AI Fallback]: 로컬 JSON 사전·규칙·학습 DB 모두 매칭 실패한 복합/미등록 발화
        handleExternalAiFallback(text, capturedAudio, tableNo)
    }

    private fun handleExternalAiFallback(rawText: String, capturedAudio: ByteArray, tableNo: String) {
        val logResult = voiceLogger.logOrderCapture(
            tableNo = tableNo,
            stateName = "PROCESSING_FALLBACK",
            rawText = rawText,
            pcmAudioBytes = capturedAudio,
            matchStage = "AI_FALLBACK_REQUIRED",
            matchedSummary = "UNMATCHED_LOCAL",
            usedExternalAi = true
        )

        val aiConfig = AiFallbackClient.loadConfig(sharedPreferences)
        binding.tvStatus.text = if (aiConfig.isEnabled) {
            "🤖 외부 AI 확인 중..."
        } else {
            "📝 미등록 요청 기록 및 직원 알림 전송 중..."
        }
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))

        Thread {
            val aiResult = AiFallbackClient.queryFallback(rawText, tableNo, aiConfig)

            // 추후 로컬 사전 학습용 실패 로그 별도 저장
            voiceLogger.logFallbackFailure(
                tableNo = tableNo,
                rawText = rawText,
                audioFilePath = logResult.audioFilePath,
                reason = aiResult.reason,
                aiReply = aiResult.replyText,
                usedExternalAi = aiResult.usedExternalAi
            )

            handler.post {
                if (isFinishing || isDestroyed) return@post
                saveRecordToDatabase(
                    "미인식/AI폴백(${aiResult.reason}): '$rawText' -> ${aiResult.replyText}",
                    isSuccess = aiResult.success
                )
                sendUnhandledRequestToPc(rawText)

                sessionController.enterCompletingOrder()
                binding.tvStatus.text = if (aiResult.success) {
                    "🤖 AI 안내: ${aiResult.replyText}"
                } else {
                    "확인 필요 요청 기록됨: '$rawText'"
                }
                binding.tvStatus.setTextColor(
                    ContextCompat.getColor(
                        this,
                        if (aiResult.success) R.color.green_success else R.color.red_fail
                    )
                )
                playBeepSound(aiResult.success)
                speakFeedback(aiResult.replyText, UTTERANCE_COMPLETE)
            }
        }.start()
    }

    // 되묻기("무슨 소주를 드릴까요?") 이후 손님 선택 처리
    private fun processClarificationSpeech(text: String, capturedAudio: ByteArray) {
        binding.tvResult.text = text
        lastRawSpeech = "${pendingClarifyRule?.standardItem ?: ""} -> $text"
        val tableNo = currentTableNo()

        if (checkCancellation(text)) {
            return
        }

        val clarifyRule = pendingClarifyRule
        val options = clarifyRule?.optionList()
        val matchedChoice = VoiceScriptEngine.matchRule(text, localVoiceRules, preferredItems = options)

        if (matchedChoice != null) {
            if (matchedChoice.rule.actionType == LocalVoiceRule.ACTION_DIRECT_REPLY) {
                val reply = VoiceScriptEngine.renderSpeech(
                    matchedChoice.rule.promptSpeech,
                    matchedChoice.quantity,
                    matchedChoice.rule.unit
                )
                voiceLogger.logOrderCapture(tableNo, "CLARIFYING", text, capturedAudio, "LOCAL_DIRECT_REPLY", reply, false)
                sessionController.enterCompletingOrder()
                binding.tvStatus.text = "안내 응답: $reply"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
                saveRecordToDatabase("로컬 안내: $text -> $reply", isSuccess = true)
                speakFeedback(reply, UTTERANCE_COMPLETE)
                return
            }

            if (matchedChoice.rule.actionType == LocalVoiceRule.ACTION_CONFIRM) {
                val resolvedQty = if (matchedChoice.hasExplicitQuantity) matchedChoice.quantity else pendingClarifyQty
                val itemName = matchedChoice.rule.standardItem.ifBlank { matchedChoice.matchedPattern }
                currentOrders.clear()
                currentOrders.add(OrderItem(itemName, resolvedQty))
                activeConfirmRule = matchedChoice.rule
                activeConfirmQty = resolvedQty
                pendingClarifyRule = null
                voiceLogger.logOrderCapture(tableNo, "CLARIFYING", text, capturedAudio, "LOCAL_CLARIFY_RESOLVED", "${itemName}x$resolvedQty", false)
                askForOrderConfirmation()
                return
            }
        }

        val jsonMatches = storeMenuDictionary.matchOrders(text)
        if (jsonMatches.isNotEmpty() && jsonMatches.none { it.standardName == clarifyRule?.standardItem }) {
            val explicitQty = VoiceScriptEngine.parseExplicitQuantity(text)
            currentOrders.clear()
            currentOrders.addAll(
                jsonMatches.mapIndexed { idx, m ->
                    val qty = if (jsonMatches.size == 1 && idx == 0 && explicitQty == null) pendingClarifyQty else m.quantity
                    OrderItem(m.standardName, qty)
                }
            )
            pendingClarifyRule = null
            voiceLogger.logOrderCapture(tableNo, "CLARIFYING", text, capturedAudio, "LOCAL_JSON_CLARIFY_RESOLVED", currentOrders.joinToString(",") { "${it.item}x${it.qty}" }, false)
            askForOrderConfirmation()
            return
        }

        val parsed = parseMultipleOrdersNLP(text)
        if (parsed != null && parsed.isNotEmpty() && parsed.none { it.item == clarifyRule?.standardItem }) {
            val explicitQty = VoiceScriptEngine.parseExplicitQuantity(text)
            if (parsed.size == 1 && explicitQty == null) {
                parsed.first().qty = pendingClarifyQty
            }
            currentOrders.clear()
            currentOrders.addAll(parsed)
            pendingClarifyRule = null
            askForOrderConfirmation()
            return
        }

        // 선택을 못 알아들은 경우 최대 재시도 확인 후 되묻기 또는 종료
        playBeepSound(false)
        sessionController.enterClarifyingChoice()
        val retryPrompt = clarifyRule?.promptSpeech ?: "어떤 종류로 드릴지 다시 말씀해 주세요."
        binding.tvStatus.text = "다시 되묻기: $retryPrompt"
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
        speakFeedback(retryPrompt, UTTERANCE_RETRY_CLARIFY)
    }

    private fun formatOrderForSpeech(orders: List<OrderItem>): String {
        return orders.joinToString(", ") { order ->
            val jsonEntry = storeMenuDictionary.findEntry(order.item)
            val menuItem = MenuDictionary.findByStandardName(order.item)
            when {
                jsonEntry?.isServiceOnly == true || menuItem?.isServiceOnly == true -> order.item
                jsonEntry?.category == "REFILL" || menuItem?.category == MenuDictionary.ItemCategory.REFILL -> "${order.item} 리필"
                jsonEntry != null && jsonEntry.unit.isNotBlank() ->
                    "${order.item} ${VoiceScriptEngine.formatQtyText(order.qty, jsonEntry.unit)}"
                menuItem != null && menuItem.category.defaultUnit.isNotBlank() ->
                    "${order.item} ${VoiceScriptEngine.formatQtyText(order.qty, menuItem.category.defaultUnit)}"
                else -> "${order.item} ${order.qty}개"
            }
        }
    }

    private fun askForOrderConfirmation() {
        val confirmRule = activeConfirmRule
        val confirmSpeech = if (currentOrders.size == 1 && confirmRule != null) {
            VoiceScriptEngine.renderSpeech(confirmRule.promptSpeech, activeConfirmQty, confirmRule.unit)
        } else {
            val orderText = formatOrderForSpeech(currentOrders)
            "$orderText 맞습니까?"
        }
        sessionController.enterConfirmingOrder()
        updateStateUi(VoiceState.CONFIRMING_ORDER)
        binding.tvStatus.text = "확인 대기 중: $confirmSpeech"
        speakFeedback(confirmSpeech, UTTERANCE_CONFIRM)
    }

    // 손님 확인("네" / "아니오" / 주문 수정) 처리
    private fun processConfirmationSpeech(text: String, capturedAudio: ByteArray) {
        val tableNo = currentTableNo()
        if (checkCancellation(text)) {
            return
        }

        // 즉석 주문 수정/추가 확인
        val jsonCorrection = storeMenuDictionary.matchOrders(text)
        val parsedCorrection = if (jsonCorrection.isNotEmpty()) {
            jsonCorrection.map { OrderItem(it.standardName, it.quantity) }
        } else {
            parseMultipleOrdersNLP(text)
        }

        if (parsedCorrection != null && parsedCorrection.isNotEmpty()) {
            for (newItem in parsedCorrection) {
                val existing = currentOrders.find { it.item == newItem.item }
                if (existing != null) {
                    existing.qty = newItem.qty
                } else {
                    currentOrders.add(newItem)
                }
            }
            activeConfirmRule = if (currentOrders.size == 1) {
                localVoiceRules.find {
                    it.actionType == LocalVoiceRule.ACTION_CONFIRM &&
                        it.standardItem == currentOrders.first().item
                }
            } else {
                null
            }
            activeConfirmQty = currentOrders.firstOrNull()?.qty ?: 1
            askForOrderConfirmation()
            return
        }

        val positivePatterns = listOf("네", "예", "응", "어", "그래", "추가", "올려", "맞아", "맞습", "오케이", "오케", "줘", "부탁", "주세요", "해주세요")
        val negativePatterns = listOf("아니", "아뇨", "아니요", "취소", "됐어", "틀려", "노")

        val isPositive = positivePatterns.any { text.contains(it) }
        val isNegative = negativePatterns.any { text.contains(it) }

        if (isPositive && !isNegative) {
            sessionController.enterCompletingOrder()
            updateStateUi(VoiceState.COMPLETING_ORDER)

            val orderText = formatOrderForSpeech(currentOrders)
            val firstItem = currentOrders.firstOrNull()
            val firstJsonEntry = firstItem?.let { storeMenuDictionary.findEntry(it.item) }
            val firstMenuItem = firstItem?.let { MenuDictionary.findByStandardName(it.item) }
            val confirmRule = activeConfirmRule

            val completeSpeech = if (currentOrders.size == 1 && confirmRule != null && confirmRule.completeSpeech.isNotBlank()) {
                VoiceScriptEngine.renderSpeech(confirmRule.completeSpeech, activeConfirmQty, confirmRule.unit)
            } else if (currentOrders.size == 1 && (firstJsonEntry != null || firstMenuItem != null)) {
                val isService = firstJsonEntry?.isServiceOnly == true || firstMenuItem?.isServiceOnly == true
                val isSupplies = firstJsonEntry?.category == "SUPPLIES" || firstMenuItem?.category == MenuDictionary.ItemCategory.SUPPLIES
                val isRefill = firstJsonEntry?.category == "REFILL" || firstMenuItem?.category == MenuDictionary.ItemCategory.REFILL
                when {
                    isService -> "${firstItem.item} 바로 도와드리겠습니다."
                    isSupplies -> "${firstItem.item} ${firstItem.qty}개 가져다 드리겠습니다."
                    isRefill -> "${firstItem.item} 더 가져다 드리겠습니다."
                    else -> "$orderText 바로 준비해 드리겠습니다."
                }
            } else {
                "$orderText 바로 준비해 드리겠습니다."
            }

            binding.tvStatus.text = "주문 성공: $completeSpeech"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))

            lastSuccessfulOrders.clear()
            lastSuccessfulOrders.addAll(currentOrders.map { OrderItem(it.item, it.qty) })

            if (lastRawSpeech.isNotEmpty() && currentOrders.isNotEmpty()) {
                val intentStr = currentOrders.joinToString(",") { it.item }
                val primaryQty = currentOrders.first().qty
                dbHelper.insertOrUpdateLearningRule(lastRawSpeech, intentStr, primaryQty)
            }

            voiceLogger.logOrderCapture(
                tableNo = tableNo,
                stateName = "CONFIRMED",
                rawText = "$lastRawSpeech [확인: $text]",
                pcmAudioBytes = capturedAudio,
                matchStage = "ORDER_CONFIRMED",
                matchedSummary = orderText,
                usedExternalAi = false
            )

            saveRecordToDatabase("원문: $lastRawSpeech (주문: $orderText)", isSuccess = true)
            sendOrderToPcMultiple(currentOrders)
            speakFeedback(completeSpeech, UTTERANCE_COMPLETE)
        } else {
            handleTotalCancel()
        }
    }

    private fun checkCancellation(text: String): Boolean {
        val isTotalCancel = text.contains("전체 취소") || text.contains("전부 취소") ||
            (text.contains("취소") && !hasMenuMentioned(text) && storeMenuDictionary.matchOrders(text).isEmpty()) ||
            text.contains("잠깐 취소") || text.contains("아니 취소")

        if (isTotalCancel) {
            handleTotalCancel()
            return true
        }

        val isItemCancel = text.contains("빼") || text.contains("제외") || text.contains("삭제") || text.contains("취소")
        if (isItemCancel) {
            val detectedMenus = (getMentionedMenus(text) + storeMenuDictionary.matchOrders(text).map { it.standardName }).distinct()
            if (detectedMenus.isNotEmpty()) {
                var removedAny = false
                for (menu in detectedMenus) {
                    if (currentOrders.removeAll { it.item == menu }) {
                        removedAny = true
                    }
                }
                if (removedAny) {
                    if (currentOrders.isNotEmpty()) {
                        val remainingText = formatOrderForSpeech(currentOrders)
                        val confirmSpeech = "일부 품목을 제외했습니다. $remainingText 맞습니까?"
                        sessionController.enterConfirmingOrder()
                        updateStateUi(VoiceState.CONFIRMING_ORDER)
                        binding.tvStatus.text = "확인 대기 중: $confirmSpeech"
                        speakFeedback(confirmSpeech, UTTERANCE_CONFIRM)
                    } else {
                        handleTotalCancel()
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun handleTotalCancel() {
        sessionController.enterCompletingOrder()
        updateStateUi(VoiceState.COMPLETING_ORDER)
        binding.tvStatus.text = "주문이 취소되었습니다."
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
        saveRecordToDatabase("주문 전체 취소 (원문: $lastRawSpeech)", isSuccess = false)
        speakFeedback("주문이 취소되었습니다. 대기 모드로 돌아갑니다.", UTTERANCE_CANCEL)
    }

    private fun stripWakeWords(text: String): String {
        var result = text
        for (kw in storeMenuDictionary.wakeWords.sortedByDescending { it.length }) {
            result = result.replace("${kw}님", "").replace(kw, "")
        }
        return result.trim()
    }

    private fun hasMenuMentioned(text: String): Boolean = getMentionedMenus(text).isNotEmpty()

    private fun getMentionedMenus(text: String): List<String> {
        val list = mutableListOf<String>()
        for ((synonym, menuItem) in MenuDictionary.SORTED_SYNONYMS) {
            if (text.contains(synonym) && !list.contains(menuItem.standardName)) {
                list.add(menuItem.standardName)
            }
        }
        return list
    }

    private fun reloadLocalVoiceRules() {
        localVoiceRules = dbHelper.getAllVoiceRules()
        Log.d(TAG, "로컬 음성 응대 규칙 로드 완료: ${localVoiceRules.size}개")
    }

    private fun parseQuantity(segment: String): Int {
        return VoiceScriptEngine.parseExplicitQuantity(segment) ?: 1
    }

    private fun parseMultipleOrdersNLP(text: String): List<OrderItem>? {
        val learnedRule = dbHelper.findLearningRule(text)
        if (learnedRule != null) {
            val intents = learnedRule.first.split(",")
            val qty = learnedRule.second
            val list = intents.mapNotNull { intent ->
                val trimmed = intent.trim()
                if (trimmed.isNotEmpty()) OrderItem(trimmed, qty) else null
            }
            if (list.isNotEmpty()) {
                Log.d(TAG, "DB 학습 규칙 적용 성공: '$text' -> $list")
                return list
            }
        }

        data class TempMatch(val item: MenuDictionary.MenuItem, val keyword: String, val index: Int)
        val matches = mutableListOf<TempMatch>()

        for ((synonym, menuItem) in MenuDictionary.SORTED_SYNONYMS) {
            var index = text.indexOf(synonym)
            while (index != -1) {
                val isDuplicate = matches.any {
                    (it.index <= index && index < it.index + it.keyword.length) ||
                        (index <= it.index && it.index < index + synonym.length)
                }
                if (!isDuplicate) {
                    matches.add(TempMatch(menuItem, synonym, index))
                }
                index = text.indexOf(synonym, index + 1)
            }
        }

        if (matches.isEmpty()) return null
        matches.sortBy { it.index }

        val orderItems = mutableListOf<OrderItem>()
        for (i in matches.indices) {
            val current = matches[i]
            val start = current.index + current.keyword.length
            val end = if (i + 1 < matches.size) matches[i + 1].index else text.length
            val segment = if (start <= end) text.substring(start, end) else ""
            val qty = if (current.item.isServiceOnly) 1 else parseQuantity(segment)
            orderItems.add(OrderItem(current.item.standardName, qty))
        }
        return orderItems
    }

    // TTS 출력 + 타임아웃 워치독 (TTS 콜백 누락 시에도 상태 전환 보장)
    private fun speakFeedback(speechText: String, utteranceId: String) {
        ttsWatchdogRunnable?.let { handler.removeCallbacks(it) }
        val watchdog = Runnable {
            Log.w(TAG, "TTS 응답 워치독 폴백 실행: $utteranceId")
            handleTtsUtteranceDone(utteranceId)
        }
        ttsWatchdogRunnable = watchdog

        if (isTtsReady && tts != null) {
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
            }
            val result = tts?.speak(speechText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (result == TextToSpeech.SUCCESS) {
                handler.postDelayed(watchdog, 7000L)
                return
            }
        }
        handler.postDelayed(watchdog, 600L)
    }

    private fun playBeepSound(isSuccess: Boolean) {
        try {
            if (isSuccess) {
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            } else {
                toneGenerator?.startTone(ToneGenerator.TONE_CDMA_PIP, 200)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun sendOrderToPcMultiple(orders: List<OrderItem>) {
        val jsonObject = JSONObject().apply {
            put("table", currentTableNo())
            val jsonArray = JSONArray()
            for (order in orders) {
                jsonArray.put(
                    JSONObject().apply {
                        put("item", order.item)
                        put("qty", order.qty)
                    }
                )
            }
            put("orders", jsonArray)
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        sendJsonToPcAsync(jsonObject.toString(), showToast = true)
    }

    private fun sendJsonToPcAsync(jsonString: String, showToast: Boolean) {
        val pcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val pcPort = (sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888").toIntOrNull() ?: 8888

        Thread {
            var socket: Socket? = null
            var outStream: OutputStream? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(pcIp, pcPort), 3000)
                outStream = socket.getOutputStream()
                outStream.write(jsonString.toByteArray(Charsets.UTF_8))
                outStream.flush()
                if (showToast) {
                    handler.post {
                        Toast.makeText(this, "주문 정보가 메인 PC로 전송되었습니다.", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                if (showToast) {
                    handler.post {
                        Toast.makeText(this, "PC 연결 실패: Wi-Fi 및 PC IP 설정을 확인해 주세요.", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                try {
                    outStream?.close()
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }.start()
    }

    private fun currentTableNo(): String = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"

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
                    Toast.makeText(this, "설정이 정상적으로 저장되었습니다.", Toast.LENGTH_SHORT).show()
                    returnToIdleWithCooldown(500L)
                } else {
                    Toast.makeText(this, "모든 항목을 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun cancelCurrentRecognitionOnly() {
        sessionController.invalidateRecognitionSession()
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        speechRecognizer = null
        isListening = false
    }

    private fun getErrorMessage(errorCode: Int): String {
        return when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO -> "오디오 입력 에러"
            SpeechRecognizer.ERROR_CLIENT -> "클라이언트 오류"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "권한 부족"
            SpeechRecognizer.ERROR_NETWORK -> "네트워크 오류"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "네트워크 타임아웃"
            SpeechRecognizer.ERROR_NO_MATCH -> "일치하는 인식 결과 없음"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "음성인식 서비스가 바쁨"
            SpeechRecognizer.ERROR_SERVER -> "서버 오류"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말이 들리지 않음"
            else -> "알 수 없는 음성 인식 오류"
        }
    }

    override fun onResume() {
        super.onResume()
        reloadLocalVoiceRules()
        if (wasPaused && isTtsInitialized && checkMicrophonePermission()) {
            wasPaused = false
            returnToIdleWithCooldown(500L)
        }
    }

    override fun onPause() {
        super.onPause()
        wasPaused = true
        cancelActiveTimers()
        cancelCurrentRecognitionOnly()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelActiveTimers()
        unmuteStreamsRunnable?.let { handler.removeCallbacks(it) }
        cancelCurrentRecognitionOnly()

        tts?.shutdown()
        tts = null

        toneGenerator?.release()
        toneGenerator = null

        dbHelper.close()
    }
}
