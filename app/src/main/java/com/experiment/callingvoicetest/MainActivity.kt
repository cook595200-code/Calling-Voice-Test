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
import com.experiment.callingvoicetest.databinding.ActivityMainBinding
import org.json.JSONObject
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

    // TTS & STT & Tone
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var toneGenerator: ToneGenerator? = null
    
    // 대화 상태 정의
    enum class ConversationState {
        IDLE,               // 상시 "사장님" 호출어 감지 대기 상태
        WAKING_UP,          // "사장님" 감지 후 TTS "손님 말씀하세요" 재생 중
        WAITING_ORDER,      // 손님 주문 대기 상태
        CONFIRMING_ORDER,   // "계란찜 하나 추가할까요?" TTS 후 네/아니오 대기 상태
        COMPLETING_ORDER    // "계란찜 하나 올리겠습니다" 재생 중 및 완료 처리 상태
    }

    private var currentState = ConversationState.IDLE
    private var currentMenu: String = ""
    private var currentCount: Int = 1
    private var lastRawSpeech: String = ""

    // 복합 주문 데이터 모델 및 누적용 리스트
    data class OrderItem(val item: String, var qty: Int)
    private val currentOrders = mutableListOf<OrderItem>()
    private val lastSuccessfulOrders = mutableListOf<OrderItem>()

    // 타이머 및 핸들러
    private val handler = Handler(Looper.getMainLooper())
    private var isListening = false
    private var isTtsInitialized = false

    // 5초 무응답 타임아웃 핸들러
    private val speechTimeoutRunnable = Runnable {
        if (currentState == ConversationState.WAITING_ORDER || currentState == ConversationState.CONFIRMING_ORDER) {
            Log.d("CallingVoice", "5초 무응답 타임아웃 발생")
            playBeepSound(false)
            
            val nextUtteranceId = if (currentState == ConversationState.WAITING_ORDER) "RETRY_ORDER_GUIDE" else "RETRY_CONFIRM_GUIDE"
            val text = "잘 안 들렸습니다. 다시 말씀해주세요."
            
            cancelCurrentRecognitionOnly()
            speakFeedback(text, nextUtteranceId)
        }
    }

    // 설정 키 상수
    private val PREF_NAME = "CallingVoicePref"
    private val KEY_TABLE_NO = "table_number"
    private val KEY_PC_IP = "pc_ip"
    private val KEY_PC_PORT = "pc_port"

    private val PERMISSION_REQUEST_CODE = 1000

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = DatabaseHelper(this)
        sharedPreferences = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

        // 초기 설정 로드 (기본값 설정)
        val savedTableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        val savedPcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val savedPcPort = sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888"

        binding.tvTableNumber.text = "${savedTableNo}번"
        binding.tvStatus.text = "상시 대기 중: '사장님'을 불러보세요."

        // SharedPreferences 초기 설정 보존
        sharedPreferences.edit().apply {
            putString(KEY_TABLE_NO, savedTableNo)
            putString(KEY_PC_IP, savedPcIp)
            putString(KEY_PC_PORT, savedPcPort)
            apply()
        }

        // ToneGenerator 초기화
        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // TTS 초기화
        initTextToSpeech()

        // 권한 체크
        checkAndRequestPermissions()

        // UI 이벤트 바인딩
        binding.btnCallVoice.setOnClickListener {
            if (checkMicrophonePermission()) {
                // 직접 터치 시 대화 플로우 강제 실행 (강제 깨우기)
                currentState = ConversationState.IDLE
                triggerWakeUp()
            } else {
                requestMicrophonePermission()
            }
        }

        binding.btnConfigTable.setOnClickListener {
            showTableConfigDialog()
        }

        binding.btnViewHistory.setOnClickListener {
            val intent = Intent(this, HistoryActivity::class.java)
            startActivity(intent)
        }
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
                // 권한 승인 후 상시 대기 시작
                if (currentState == ConversationState.IDLE) {
                    startContinuousListening()
                }
            } else {
                binding.tvStatus.text = "마이크 권한이 없으면 동작하지 않습니다."
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
                Toast.makeText(this, "마이크 권한 허용이 필수적입니다.", Toast.LENGTH_LONG).show()
            }
        }
    }

    // TTS 초기화
    private fun initTextToSpeech() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale.KOREAN)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    Toast.makeText(this, "한국어 TTS 데이터를 지원하지 않는 기기입니다.", Toast.LENGTH_SHORT).show()
                } else {
                    isTtsInitialized = true
                    setupTtsProgressListener()
                    // TTS 가 준비되면 즉시 상시 감지 모드를 시작함
                    if (checkMicrophonePermission()) {
                        startContinuousListening()
                    }
                }
            } else {
                Toast.makeText(this, "TTS 초기화 실패", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // TTS 완료 리스너 설정 (대화 상태 흐름 제어)
    private fun setupTtsProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                Log.d("CallingVoice", "TTS Started: $utteranceId")
            }

            override fun onDone(utteranceId: String?) {
                Log.d("CallingVoice", "TTS Done: $utteranceId")
                handler.post {
                    when (utteranceId) {
                        "WAKE_UP_GUIDE", "RETRY_ORDER_GUIDE" -> {
                            // "손님 말씀하세요" 또는 "다시 말씀해주세요" 출력 완료 -> 주문 접수 STT 시작
                            currentState = ConversationState.WAITING_ORDER
                            startSpeechRecognition()
                        }
                        "CONFIRM_GUIDE", "RETRY_CONFIRM_GUIDE" -> {
                            // "추가할까요?" 또는 "다시 말씀해주세요" 출력 완료 -> 네/아니오 감지 STT 시작
                            startSpeechRecognition()
                        }
                        "COMPLETE_GUIDE", "CANCEL_GUIDE" -> {
                            // 대화 흐름 종료 -> IDLE 복귀 및 다시 상시 대기
                            currentState = ConversationState.IDLE
                            startContinuousListeningDelayed(800)
                        }
                    }
                }
            }

            override fun onError(utteranceId: String?) {
                Log.e("CallingVoice", "TTS Error: $utteranceId")
                handler.post {
                    // 오류 발생 시 다시 상시 대기로 복구
                    currentState = ConversationState.IDLE
                    startContinuousListeningDelayed(1000)
                }
            }
        })
    }

    // 상시 감지 루프 시작
    private fun startContinuousListening() {
        if (!checkMicrophonePermission()) return
        
        currentState = ConversationState.IDLE
        binding.tvStatus.text = "🎤 주변 소음 필터링 중... 언제든 '사장님'을 불러보세요."
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.light_gray))
        binding.tvResult.text = ""

        startSpeechRecognition()
    }

    // 약간의 딜레이를 주어 리스너 충돌을 막고 안전하게 마이크를 재시작
    private fun startContinuousListeningDelayed(delayMillis: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (currentState == ConversationState.IDLE) {
                startContinuousListening()
            }
        }, delayMillis)
    }

    // SpeechRecognizer 실행 및 제어
    private fun startSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            binding.tvStatus.text = "음성 인식이 불가능한 기기입니다."
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            return
        }

        cancelCurrentRecognitionOnly()

        // IDLE이 아닌 대화 흐름 진행 시 무응답 방지를 위한 5초 타이머 스케줄링
        handler.removeCallbacks(speechTimeoutRunnable)
        if (currentState == ConversationState.WAITING_ORDER || currentState == ConversationState.CONFIRMING_ORDER) {
            handler.postDelayed(speechTimeoutRunnable, 5000)
            Log.d("CallingVoice", "5초 무응답 타임아웃 타이머 스케줄링 완료")
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        
        // 고깃집 소음과 에코 차단을 위한 오디오 튜닝 힌트 및 STT 인텐트 구성
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            
            // 빔포밍 하드웨어 최적화 및 잡음 제거용 오디오 소스 강제
            // MediaRecorder.AudioSource.VOICE_RECOGNITION = 6
            putExtra("android.speech.extra.AUDIO_SOURCE", 6)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            
            // 상태별 타임아웃 튜닝 (상시 대기 시 소음으로 인한 무한 캡처 예방)
            if (currentState == ConversationState.IDLE) {
                // 상시 대기 중에는 호출어 판단을 빨리 하도록 타임아웃을 짧게 지정
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
            } else {
                // 주문 접수 및 확답 대기 중에는 말을 끝까지 경청하도록 함
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            }
        }

        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                Log.d("CallingVoice", "ReadyForSpeech. Current State: $currentState")
                
                when (currentState) {
                    ConversationState.IDLE -> {
                        binding.tvStatus.text = "🎤 사장님 상시 감지 중..."
                        binding.tvStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.light_gray))
                    }
                    ConversationState.WAITING_ORDER -> {
                        binding.tvStatus.text = "🎤 손님 말씀해주세요... (고기 추가 등)"
                        binding.tvStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.yellow_text))
                    }
                    ConversationState.CONFIRMING_ORDER -> {
                        binding.tvStatus.text = "🎤 네 / 아니오로 대답해주세요."
                        binding.tvStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.yellow_text))
                    }
                    else -> {}
                }
            }

            override fun onBeginningOfSpeech() {
                Log.d("CallingVoice", "Speech Beginning")
                // 사용자가 말을 시작했으므로 5초 무응답 타이머 취소
                handler.removeCallbacks(speechTimeoutRunnable)
                if (currentState != ConversationState.IDLE) {
                    binding.tvStatus.text = "음성을 인식하는 중입니다..."
                }
            }

            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                Log.d("CallingVoice", "Speech End")
            }

            override fun onError(error: Int) {
                isListening = false
                val errorMsg = getErrorMessage(error)
                Log.d("CallingVoice", "STT Error: $errorMsg ($error)")

                // 오류 발생 시 타이머 해제
                handler.removeCallbacks(speechTimeoutRunnable)

                if (currentState == ConversationState.IDLE) {
                    // 상시 대기 중 소음으로 인한 무반응/에러는 무음 재시작으로 자연스럽게 루프
                    startContinuousListeningDelayed(300)
                } else {
                    // 손님이 주문 또는 확답 중일 때
                    if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH) {
                        // Error 6 (무음/타임아웃) 이거나 Error 7 (매치 없음) 인 경우,
                        // 피드백 멘트 없이 마이크를 다시 열어 상시 대기 및 입력을 계속 경청함
                        Log.d("CallingVoice", "소음/무음 감지: 피드백 없이 재시작하여 대기 유지")
                        handler.postDelayed({
                            if (currentState == ConversationState.WAITING_ORDER || currentState == ConversationState.CONFIRMING_ORDER) {
                                startSpeechRecognition()
                            }
                        }, 300)
                    } else {
                        // 그 외의 치명적 리소스 에러 등은 실패로 복구
                        binding.tvStatus.text = "인식 실패 ($errorMsg)"
                        binding.tvStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.red_fail))
                        
                        playBeepSound(false)
                        speakFeedback("잘 안 들렸습니다. 다시 사장님을 불러 주세요.", "CANCEL_GUIDE")
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                handler.removeCallbacks(speechTimeoutRunnable) // 결과가 왔으므로 타이머 취소
                
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()?.trim() ?: ""
                Log.d("CallingVoice", "STT Results: '$text', State: $currentState")

                if (text.isEmpty()) {
                    if (currentState == ConversationState.IDLE) {
                        startContinuousListeningDelayed(300)
                    } else {
                        // 결과가 비어있어도 대기를 재시작하여 흐름 유지
                        startSpeechRecognition()
                    }
                    return
                }

                when (currentState) {
                    ConversationState.IDLE -> {
                        // 손님이 "사장님"이라고 말했는지 검사
                        // 잡음이 섞인 환경을 고려하여 "사장", "사장님", "사잔님", "사점님" 등 포괄적 매치
                        if (text.contains("사장님") || text.contains("사장") || text.contains("사잔") || text.contains("사정")) {
                            triggerWakeUp()
                        } else {
                            // "사장님" 호출이 아닌 다른 텍스트 오인식 시 SQLite에 비성공(성공여부 false) 기록 보관
                            Log.d("CallingVoice", "호출어 오인식 기록: '$text'")
                            saveRecordToDatabase("호출어 오인식: '$text'", isSuccess = false)
                            
                            // 즉시 상시 대기 재작동
                            startContinuousListeningDelayed(200)
                        }
                    }
                    ConversationState.WAITING_ORDER -> {
                        processOrderSpeech(text)
                    }
                    ConversationState.CONFIRMING_ORDER -> {
                        processConfirmationSpeech(text)
                    }
                    else -> {
                        startContinuousListeningDelayed(300)
                    }
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        try {
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            e.printStackTrace()
            if (currentState == ConversationState.IDLE) {
                startContinuousListeningDelayed(1000)
            }
        }
    }

    // 2. 손님이 "사장님"을 말했을 때 깨우기 처리
    private fun triggerWakeUp() {
        currentState = ConversationState.WAKING_UP
        cancelCurrentRecognitionOnly()
        
        // 띵 소리 출력
        playBeepSound(true)
        
        binding.tvStatus.text = "호출 완료: 손님 말씀하세요"
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
        
        // "사장님" 외침 즉시 메인 PC 화면 팝업을 위해 소켓 송신
        sendCallToPc()

        // 3. TTS: "손님 말씀하세요"
        handler.postDelayed({
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "WAKE_UP_GUIDE")
            }
            tts?.speak("손님 말씀하세요", TextToSpeech.QUEUE_FLUSH, params, "WAKE_UP_GUIDE")
        }, 300)
    }

    // 사장님 호출 알림 메인 PC 전송 (화면 팝업용)
    private fun sendCallToPc() {
        val tableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        val pcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val pcPortString = sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888"
        val pcPort = pcPortString.toIntOrNull() ?: 8888

        val jsonObject = JSONObject().apply {
            put("table", tableNo)
            put("type", "call")
            put("item", "📢 사장님 호출!")
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        val jsonString = jsonObject.toString()

        Thread {
            var socket: Socket? = null
            var outStream: OutputStream? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(pcIp, pcPort), 2000)
                outStream = socket.getOutputStream()
                outStream.write(jsonString.toByteArray(Charsets.UTF_8))
                outStream.flush()
                Log.d("CallingVoice", "사장님 호출 알림 PC 송신 완료")
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                try {
                    outStream?.close()
                    socket?.close()
                } catch (ex: Exception) {
                    ex.printStackTrace()
                }
            }
        }.start()
    }

    // 취소 패턴 검사 및 동작 처리
    private fun checkCancellation(text: String): Boolean {
        // 전체 취소 키워드 검사 (특정 메뉴 언급 없이 "취소", "안할래" 등인 경우 포함)
        val isTotalCancel = text.contains("전체 취소") || text.contains("전부 취소") || 
                            (text.contains("취소") && !hasMenuMentioned(text)) || 
                            text.contains("잠깐 취소") || text.contains("아니 취소")

        if (isTotalCancel) {
            handleTotalCancel()
            return true
        }

        // 품목 일부 취소 검사 (예: "소주 빼주세요", "삼겹살은 취소")
        val isItemCancel = text.contains("빼") || text.contains("제외") || text.contains("삭제") || text.contains("취소")
        if (isItemCancel) {
            val detectedMenus = getMentionedMenus(text)
            if (detectedMenus.isNotEmpty()) {
                var removedAny = false
                for (menu in detectedMenus) {
                    val removed = currentOrders.removeAll { it.item == menu }
                    if (removed) removedAny = true
                }

                if (removedAny) {
                    if (currentOrders.isNotEmpty()) {
                        // 남은 주문 재확인 처리
                        val remainingText = currentOrders.joinToString(", ") { "${it.item} ${it.qty}개" }
                        val confirmSpeech = "일부 품목을 제외했습니다. $remainingText 추가할까요?"
                        currentState = ConversationState.CONFIRMING_ORDER
                        binding.tvStatus.text = "확인 대기 중: $confirmSpeech"
                        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
                        
                        val params = Bundle().apply {
                            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "CONFIRM_GUIDE")
                        }
                        tts?.speak(confirmSpeech, TextToSpeech.QUEUE_FLUSH, params, "CONFIRM_GUIDE")
                    } else {
                        handleTotalCancel()
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun hasMenuMentioned(text: String): Boolean {
        return getMentionedMenus(text).isNotEmpty()
    }

    private fun getMentionedMenus(text: String): List<String> {
        val list = mutableListOf<String>()
        for ((synonym, menuItem) in MenuDictionary.SORTED_SYNONYMS) {
            if (text.contains(synonym)) {
                if (!list.contains(menuItem.standardName)) {
                    list.add(menuItem.standardName)
                }
            }
        }
        return list
    }

    private fun handleTotalCancel() {
        currentState = ConversationState.COMPLETING_ORDER
        binding.tvStatus.text = "주문이 취소되었습니다."
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
        
        saveRecordToDatabase("주문 전체 취소 (원문: $lastRawSpeech)", isSuccess = false)
        speakFeedback("주문이 취소되었습니다. 대기 모드로 돌아갑니다.", "CANCEL_GUIDE")
    }

    // 5. 손님 주문 텍스트 자연어 처리 (복합 주문 및 특수 인텐트 반영)
    private fun processOrderSpeech(text: String) {
        binding.tvResult.text = text
        lastRawSpeech = text // 학습용 원문 저장
        
        // 0. 취소 표현이 감지되었는지 확인
        if (checkCancellation(text)) {
            return
        }

        // 특수 인텐트 1: "아까처럼", "같은 걸로"
        val isRepeatIntent = text.contains("아까처럼") || text.contains("같은 걸로") || text.contains("같은걸로") || text.contains("방금 전처럼") || text.contains("방금처럼")
        if (isRepeatIntent) {
            if (lastSuccessfulOrders.isNotEmpty()) {
                currentOrders.clear()
                currentOrders.addAll(lastSuccessfulOrders.map { OrderItem(it.item, it.qty) })
                askForOrderConfirmation()
            } else {
                binding.tvStatus.text = "이전 주문 내역 없음"
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
                playBeepSound(false)
                speakFeedback("이전 주문 내역이 없습니다. 다시 말씀해주세요.", "CANCEL_GUIDE")
            }
            return
        }

        // 특수 인텐트 2: "하나 더", "더 줘"
        val isAddOneIntent = text.contains("하나 더") || text.contains("한개 더") || text.contains("한 개 더") || text.contains("더 줘") || text.contains("더줘") || text.contains("추가") || text.contains("더")
        if (isAddOneIntent) {
            if (currentOrders.isNotEmpty()) {
                for (item in currentOrders) {
                    item.qty += 1
                }
                askForOrderConfirmation()
                return
            } else if (lastSuccessfulOrders.isNotEmpty()) {
                currentOrders.clear()
                currentOrders.addAll(lastSuccessfulOrders.map { OrderItem(it.item, it.qty + 1) })
                askForOrderConfirmation()
                return
            }
        }

        val parsed = parseMultipleOrdersNLP(text)
        if (parsed != null && parsed.isNotEmpty()) {
            currentOrders.clear()
            currentOrders.addAll(parsed)
            askForOrderConfirmation()
        } else {
            // 소리나는 고깃집 환경을 감안해 메뉴가 분석 안 될 때 대응
            binding.tvStatus.text = "메뉴 파악 불가: '$text'"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            
            playBeepSound(false)
            speakFeedback("메뉴를 정확히 파악하지 못했습니다. 다시 주문해주세요.", "CANCEL_GUIDE")
        }
    }

    // 발화 및 화면 표시를 위한 맞춤형 텍스트 생성
    private fun formatOrderForSpeech(orders: List<OrderItem>): String {
        return orders.joinToString(", ") { order ->
            val menuItem = MenuDictionary.findByStandardName(order.item)
            when {
                menuItem?.isServiceOnly == true -> order.item
                menuItem?.category == MenuDictionary.ItemCategory.REFILL -> "${order.item} 리필"
                else -> "${order.item} ${order.qty}개"
            }
        }
    }

    private fun askForOrderConfirmation() {
        val orderText = formatOrderForSpeech(currentOrders)
        val confirmSpeech = "$orderText 맞습니까?"
        currentState = ConversationState.CONFIRMING_ORDER
        
        binding.tvStatus.text = "확인 대기 중: $confirmSpeech"
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
        
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "CONFIRM_GUIDE")
        }
        tts?.speak(confirmSpeech, TextToSpeech.QUEUE_FLUSH, params, "CONFIRM_GUIDE")
    }

    // 7. 손님: "네" 대답 확인 처리 (복합 주문 및 실전 주문 수정 반영)
    private fun processConfirmationSpeech(text: String) {
        // "소주 빼줘" 등 취소 의도가 확인되었는지 먼저 체크
        if (checkCancellation(text)) {
            return
        }

        // 실전 주문 수정 흐름: 메뉴 및 수량 파싱이 먼저 검출된다면 주문 수정/병합으로 진행
        val parsedCorrection = parseMultipleOrdersNLP(text)
        if (parsedCorrection != null && parsedCorrection.isNotEmpty()) {
            for (newItem in parsedCorrection) {
                val existing = currentOrders.find { it.item == newItem.item }
                if (existing != null) {
                    existing.qty = newItem.qty // 수량 수정
                } else {
                    currentOrders.add(newItem) // 신규 품목 추가
                }
            }
            askForOrderConfirmation() // 수정된 주문 목록으로 다시 확인 대기
            return
        }

        // 긍정 표현 매칭
        val positivePatterns = listOf("네", "예", "어", "응", "그래", "추가", "올려", "맞아", "오케이", "오케", "넵", "부탁", "줘", "해주세요")
        val negativePatterns = listOf("아니", "아뇨", "아니오", "취소", "틀렸어", "틀림", "놉")

        var isPositive = false
        var isNegative = false

        for (pattern in positivePatterns) {
            if (text.contains(pattern)) {
                isPositive = true
                break
            }
        }

        for (pattern in negativePatterns) {
            if (text.contains(pattern)) {
                isNegative = true
                break
            }
        }

        if (isPositive && !isNegative) {
            // 주문 수락 및 전송
            currentState = ConversationState.COMPLETING_ORDER
            
            val orderText = formatOrderForSpeech(currentOrders)
            val firstItem = currentOrders.firstOrNull()
            val firstMenuItem = firstItem?.let { MenuDictionary.findByStandardName(it.item) }

            val completeSpeech = if (currentOrders.size == 1 && firstMenuItem != null) {
                when {
                    firstMenuItem.isServiceOnly -> "${firstItem.item} 준비해 드리겠습니다"
                    firstMenuItem.category == MenuDictionary.ItemCategory.SUPPLIES -> "${firstItem.item} ${firstItem.qty}개 가져다 드리겠습니다"
                    firstMenuItem.category == MenuDictionary.ItemCategory.REFILL -> "${firstItem.item} 더 가져다 드리겠습니다"
                    else -> "$orderText 올리겠습니다"
                }
            } else {
                "$orderText 올리겠습니다"
            }
            binding.tvStatus.text = "주문 성공: $completeSpeech"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
            
            // 성공 주문 보관 (아까처럼 / 같은 걸로 대응)
            lastSuccessfulOrders.clear()
            lastSuccessfulOrders.addAll(currentOrders.map { OrderItem(it.item, it.qty) })

            // 학습 데이터 SQLite 저장
            if (lastRawSpeech.isNotEmpty() && currentOrders.isNotEmpty()) {
                val intentStr = currentOrders.joinToString(",") { it.item }
                val primaryQty = currentOrders.first().qty
                dbHelper.insertOrUpdateLearningRule(lastRawSpeech, intentStr, primaryQty)
                Log.d("CallingVoice", "메뉴 학습 완료: '$lastRawSpeech' -> Intent: '$intentStr'")
                Toast.makeText(this@MainActivity, "🤖 학습 완료: '$lastRawSpeech' -> $intentStr", Toast.LENGTH_LONG).show()
            }

            // SQLite 기록 저장
            val dbRecordText = "원문: $lastRawSpeech (Intent: $orderText)"
            saveRecordToDatabase(dbRecordText, isSuccess = true)

            // 9. JSON 데이터 생성 및 10. 로컬 WIFI로 메인 PC 전송 (복합 전송 대응)
            sendOrderToPcMultiple(currentOrders)

            speakFeedback(completeSpeech, "COMPLETE_GUIDE")
        } else {
            handleTotalCancel()
        }
    }

    // 복합 주문 파싱을 처리하는 보조 수량 파싱 함수
    private fun parseQuantity(segment: String): Int {
        // 1. 숫자 정규식 매칭 (예: 2인분, 2개, 3 등)
        val numberPattern = java.util.regex.Pattern.compile("(\\d+)\\s*(인분|개|병|잔|그릇|개짜리)?")
        val matcher = numberPattern.matcher(segment)
        if (matcher.find()) {
            val numStr = matcher.group(1)
            val parsed = numStr?.toIntOrNull()
            if (parsed != null) return parsed
        }

        // 2. 한글 수량 키워드 매칭
        val quantityMap = mapOf(
            "하나" to 1, "한" to 1, "일" to 1,
            "둘" to 2, "두" to 2, "이" to 2,
            "셋" to 3, "세" to 3, "삼" to 3,
            "넷" to 4, "네" to 4, "사" to 4,
            "다섯" to 5, "오" to 5,
            "여섯" to 6, "육" to 6,
            "일곱" to 7, "칠" to 7,
            "여덟" to 8, "팔" to 8,
            "아홉" to 9, "구" to 9,
            "열" to 10, "십" to 10
        )

        for ((key, value) in quantityMap) {
            if (segment.contains(key)) {
                return value
            }
        }
        return 1
    }

    // 복합 주문 파싱 핵심 로직
    private fun parseMultipleOrdersNLP(text: String): List<OrderItem>? {
        // 1. SQLite 누적 데이터 기반 학습 규칙을 먼저 매칭 (인식률 개선 구조)
        val learnedRule = dbHelper.findLearningRule(text)
        if (learnedRule != null) {
            val intents = learnedRule.first.split(",")
            val qty = learnedRule.second
            val list = mutableListOf<OrderItem>()
            for (intent in intents) {
                if (intent.isNotEmpty()) {
                    list.add(OrderItem(intent.trim(), qty))
                }
            }
            if (list.isNotEmpty()) {
                Log.d("CallingVoice", "DB 학습 규칙 적용 성공: '$text' -> $list")
                Toast.makeText(this@MainActivity, "💡 학습 규칙 적용: '$text' -> ${learnedRule.first}", Toast.LENGTH_LONG).show()
                return list
            }
        }

        // 2. MenuDictionary 기반 Intent 및 수량 추출 (200+ 단어 및 동의어 지원)
        data class TempMatch(val item: MenuDictionary.MenuItem, val keyword: String, val index: Int)
        val matches = mutableListOf<TempMatch>()

        for ((synonym, menuItem) in MenuDictionary.SORTED_SYNONYMS) {
            var index = text.indexOf(synonym)
            while (index != -1) {
                // 키워드가 겹치는 경우 예방 (예: "생맥주" 매칭 후 "맥주" 중복 방지)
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

        // 등장 위치 순 정렬
        matches.sortBy { it.index }

        val orderItems = mutableListOf<OrderItem>()
        for (i in 0 until matches.size) {
            val current = matches[i]
            val start = current.index + current.keyword.length
            val end = if (i + 1 < matches.size) matches[i + 1].index else text.length
            
            val segment = if (start <= end) text.substring(start, end) else ""
            val qty = if (current.item.isServiceOnly) 1 else parseQuantity(segment)
            orderItems.add(OrderItem(current.item.standardName, qty))
        }

        return orderItems
    }

    // 피드백 읽기 전용 TTS 실행 편의 함수
    private fun speakFeedback(speechText: String, utteranceId: String) {
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
        }
        tts?.speak(speechText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
    }

    // 띵 소리 출력 (성공/오류 톤 분리)
    private fun playBeepSound(isSuccess: Boolean) {
        try {
            if (isSuccess) {
                // TONE_PROP_BEEP: 청아한 띵 소리
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            } else {
                // TONE_CDMA_PIP: 삑- 짤막한 에러 알림음
                toneGenerator?.startTone(ToneGenerator.TONE_CDMA_PIP, 200)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // 10. 로컬 WIFI로 메인 PC 전송 (복합 주문 JSON 대응)
    private fun sendOrderToPcMultiple(orders: List<OrderItem>) {
        val tableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        val pcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val pcPortString = sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888"
        val pcPort = pcPortString.toIntOrNull() ?: 8888

        // JSON 데이터 생성
        val jsonObject = JSONObject().apply {
            put("table", tableNo)
            val jsonArray = org.json.JSONArray()
            for (order in orders) {
                val itemObj = JSONObject().apply {
                    put("item", order.item)
                    put("qty", order.qty)
                }
                jsonArray.put(itemObj)
            }
            put("orders", jsonArray)
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        val jsonString = jsonObject.toString()

        // 비동기 TCP 소켓 전송
        Thread {
            var socket: Socket? = null
            var outStream: OutputStream? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(pcIp, pcPort), 3000)
                outStream = socket.getOutputStream()
                
                outStream.write(jsonString.toByteArray(Charsets.UTF_8))
                outStream.flush()
                
                handler.post {
                    Toast.makeText(this, "주문 정보가 메인 PC로 송신되었습니다.", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                handler.post {
                    Toast.makeText(this, "PC 연결 실패: Wi-Fi 및 PC IP 설정을 확인해 주세요.", Toast.LENGTH_LONG).show()
                }
            } finally {
                try {
                    outStream?.close()
                    socket?.close()
                } catch (ex: Exception) {
                    ex.printStackTrace()
                }
            }
        }.start()
    }

    // 13. 음성파일 저장 금지, 텍스트 데이터만 SQLite DB 저장
    private fun saveRecordToDatabase(text: String, isSuccess: Boolean) {
        val currentTableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        dbHelper.insertRecord(currentTableNo, text, isSuccess)
    }

    // 다목적 설정 (테이블 번호, 메인 PC IP, 포트 설정) 다이얼로그
    private fun showTableConfigDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_table_config, null)
        val etTableNumber = dialogView.findViewById<EditText>(R.id.etTableNumber)
        val etPcIp = dialogView.findViewById<EditText>(R.id.etPcIp)
        val etPcPort = dialogView.findViewById<EditText>(R.id.etPcPort)
        
        // 현재 설정 값 적용
        val currentTableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        val currentPcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val currentPcPort = sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888"

        etTableNumber.setText(currentTableNo)
        etPcIp.setText(currentPcIp)
        etPcPort.setText(currentPcPort)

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

                    // 설정 변경 후 다시 상시 대기 모드로 재시작
                    currentState = ConversationState.IDLE
                    startContinuousListeningDelayed(500)
                } else {
                    Toast.makeText(this, "모든 항목을 입력해주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun cancelCurrentRecognitionOnly() {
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
        // 액티비티가 다시 활성화되었을 때, TTS 및 권한이 정상적이라면 상시 감지 가동
        if (isTtsInitialized && checkMicrophonePermission()) {
            currentState = ConversationState.IDLE
            startContinuousListeningDelayed(500)
        }
    }

    override fun onPause() {
        super.onPause()
        // 백그라운드로 이동할 때 불필요한 마이크 캡처 자원 차단
        cancelCurrentRecognitionOnly()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelCurrentRecognitionOnly()
        
        tts?.shutdown()
        tts = null
        
        toneGenerator?.release()
        toneGenerator = null
        
        dbHelper.close()
    }
}
