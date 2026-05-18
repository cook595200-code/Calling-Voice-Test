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

    // 타이머 및 핸들러
    private val handler = Handler(Looper.getMainLooper())
    private var isListening = false
    private var isTtsInitialized = false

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
        binding.tvStatus.text = "음성 대기 중: '사장님'을 불러보세요."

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
                        "WAKE_UP_GUIDE" -> {
                            // "손님 말씀하세요" 출력 완료 -> 주문 접수 STT 시작
                            currentState = ConversationState.WAITING_ORDER
                            startSpeechRecognition()
                        }
                        "CONFIRM_GUIDE" -> {
                            // "계란찜 하나 추가할까요?" 출력 완료 -> 네/아니오 감지 STT 시작
                            // currentState 는 CONFIRMING_ORDER 유지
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

                if (currentState == ConversationState.IDLE) {
                    // 상시 대기 중 소음으로 인한 무반응/에러는 무음 재시작으로 자연스럽게 루프
                    startContinuousListeningDelayed(300)
                } else {
                    // 손님이 주문 또는 확답 중 말을 하지 않거나 실패했을 때
                    binding.tvStatus.text = "인식 실패 ($errorMsg)"
                    binding.tvStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.red_fail))
                    
                    // 주문 대기 실패 시 또는 확인 실패 시 경고음 출력 후 상시 대기로 복귀
                    playBeepSound(false)
                    speakFeedback("잘 안 들렸습니다. 다시 사장님을 불러 주세요.", "CANCEL_GUIDE")
                }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()?.trim() ?: ""
                Log.d("CallingVoice", "STT Results: '$text', State: $currentState")

                if (text.isEmpty()) {
                    if (currentState == ConversationState.IDLE) {
                        startContinuousListeningDelayed(300)
                    } else {
                        speakFeedback("다시 사장님을 불러 주세요.", "CANCEL_GUIDE")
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
                            // "사장님" 호출이 아니면 즉시 상시 대기 재작동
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
        
        // 3. TTS: "손님 말씀하세요"
        handler.postDelayed({
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "WAKE_UP_GUIDE")
            }
            tts?.speak("손님 말씀하세요", TextToSpeech.QUEUE_FLUSH, params, "WAKE_UP_GUIDE")
        }, 300)
    }

    // 5. 손님: "계란찜 하나요" 주문 텍스트 자연어 처리
    private fun processOrderSpeech(text: String) {
        binding.tvResult.text = text
        
        val parsed = parseOrderNLP(text)
        if (parsed != null) {
            currentMenu = parsed.first
            currentCount = parsed.second
            
            // 6. AI: "계란찜 하나 추가할까요?"
            val confirmSpeech = "${currentMenu} ${currentCount}개 추가할까요?"
            currentState = ConversationState.CONFIRMING_ORDER
            
            binding.tvStatus.text = "확인 대기 중: $confirmSpeech"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.yellow_text))
            
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "CONFIRM_GUIDE")
            }
            tts?.speak(confirmSpeech, TextToSpeech.QUEUE_FLUSH, params, "CONFIRM_GUIDE")
        } else {
            // 소리나는 고깃집 환경을 감안해 메뉴가 분석 안 될 때 대응
            binding.tvStatus.text = "메뉴 파악 불가: '$text'"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            
            playBeepSound(false)
            speakFeedback("메뉴를 정확히 파악하지 못했습니다. 다시 주문해주세요.", "CANCEL_GUIDE")
        }
    }

    // 7. 손님: "네" 대답 확인 처리
    private fun processConfirmationSpeech(text: String) {
        // 긍정 표현 매칭 ("네", "예", "어", "응", "그래", "추가해", "올려", "맞아", "오케이")
        val positivePatterns = listOf("네", "예", "어", "응", "그래", "추가", "올려", "맞아", "오케이", "오케", "넵")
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
            
            // 8. TTS: "계란찜 하나 올리겠습니다"
            val completeSpeech = "${currentMenu} ${currentCount}개 올리겠습니다"
            binding.tvStatus.text = "주문 성공: $completeSpeech"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.green_success))
            
            // SQLite 기록 저장 (음성파일 저장 금지! 오직 텍스트 기록만 저장)
            saveRecordToDatabase("${currentMenu} ${currentCount}개", isSuccess = true)

            // 9. JSON 데이터 생성 및 10. 로컬 WIFI로 메인 PC 전송
            sendOrderToPc(currentMenu, currentCount)

            speakFeedback(completeSpeech, "COMPLETE_GUIDE")
        } else {
            // 주문 취소
            currentState = ConversationState.COMPLETING_ORDER
            binding.tvStatus.text = "주문이 취소되었습니다."
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.red_fail))
            
            saveRecordToDatabase("주문 취소: ${currentMenu} ${currentCount}개", isSuccess = false)
            
            speakFeedback("주문이 취소되었습니다. 대기 모드로 돌아갑니다.", "CANCEL_GUIDE")
        }
    }

    // 고깃집 소음과 텍스트 유연함을 견디는 한국어 정규식 & 키워드 분석 NLP
    private fun parseOrderNLP(text: String): Pair<String, Int>? {
        val menuKeywords = listOf(
            "삼겹살", "목살", "갈비", "계란찜", "된장찌개", "김치찌개", "물냉면", "비빔냉면", "냉면", "공기밥", "공깃밥", "소주", "맥주", "콜라", "사이다"
        )
        
        var detectedMenu: String? = null
        for (menu in menuKeywords) {
            if (text.contains(menu)) {
                detectedMenu = menu
                break
            }
        }

        if (detectedMenu == null) return null

        // 한글 숫자 매핑 딕셔너리
        val quantityMap = mapOf(
            "하나" to 1, "한" to 1, "일" to 1, "1" to 1,
            "둘" to 2, "두" to 2, "이" to 2, "2" to 2,
            "셋" to 3, "세" to 3, "삼" to 3, "3" to 3,
            "넷" to 4, "네" to 4, "사" to 4, "4" to 4,
            "다섯" to 5, "오" to 5, "5" to 5,
            "여섯" to 6, "육" to 6, "6" to 6,
            "일곱" to 7, "칠" to 7, "7" to 7,
            "여덟" to 8, "팔" to 8, "8" to 8,
            "아홉" to 9, "구" to 9, "9" to 9,
            "열" to 10, "십" to 10, "10" to 10
        )

        var count = 1
        for ((key, value) in quantityMap) {
            // 메뉴 이름 뒤에 오는 수량 수식 감지
            if (text.contains(key)) {
                count = value
                break
            }
        }

        return Pair(detectedMenu, count)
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

    // 10. 로컬 WIFI로 메인 PC 전송 (비동기 소켓 전송)
    private fun sendOrderToPc(menu: String, count: Int) {
        val tableNo = sharedPreferences.getString(KEY_TABLE_NO, "3") ?: "3"
        val pcIp = sharedPreferences.getString(KEY_PC_IP, "192.168.0.100") ?: "192.168.0.100"
        val pcPortString = sharedPreferences.getString(KEY_PC_PORT, "8888") ?: "8888"
        val pcPort = pcPortString.toIntOrNull() ?: 8888

        // JSON 데이터 생성
        val jsonObject = JSONObject().apply {
            put("table", tableNo)
            put("item", menu)
            put("count", count)
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date()))
        }
        val jsonString = jsonObject.toString()

        // 비동기 TCP 소켓 전송
        Thread {
            var socket: Socket? = null
            var outStream: OutputStream? = null
            try {
                socket = Socket()
                // 연결 제한시간 3초 설정
                socket.connect(InetSocketAddress(pcIp, pcPort), 3000)
                outStream = socket.getOutputStream()
                
                // JSON 문자열을 UTF-8 바이트 스트림으로 송출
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
