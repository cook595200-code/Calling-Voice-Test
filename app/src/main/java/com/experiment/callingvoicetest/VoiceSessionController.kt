package com.experiment.callingvoicetest

/**
 * 보이스콜벨 v0.4-wake-fix 상태 머신 (순수 Kotlin, 단위 테스트 100% 커버).
 *
 * 핵심 개선 (v0.4):
 * - SLEEP 대기 중 onPartialResults(실시간 부분 인식)에서 호출어 및 유사 오인식 발음이
 *   포함되는 즉시 0.1초 내에 잠금 및 WAKING_UP("네, 말씀하세요") 전환.
 * - Android SpeechRecognizer 에러 코드별 안전 복구 백오프/재생성 정책 내장.
 */
class VoiceSessionController(
    private val wakeWords: List<String> = DEFAULT_WAKE_WORDS,
    private val wakeUpReply: String = "네, 말씀하세요",
    private val postTtsCooldownMs: Long = 400L,
    private val maxBusyRetries: Int = 1
) {
    enum class VoiceState {
        STOPPED,
        SLEEP,
        WAKING_UP,
        ACTIVE_LISTENING,
        PROCESSING,
        CLARIFYING_CHOICE,
        CONFIRMING_ORDER,
        COMPLETING_ORDER
    }

    sealed class WakeDecision {
        object IgnoredStoppedOrLocked : WakeDecision()
        object NotWakeWord : WakeDecision()
        data class SpeakWakeReply(val replySpeech: String, val matchedKeyword: String = "") : WakeDecision()
        data class DirectOrder(val remainingText: String, val matchedKeyword: String = "") : WakeDecision()
    }

    sealed class PartialWakeDecision {
        object IgnoredStoppedOrLocked : PartialWakeDecision()
        object KeepListening : PartialWakeDecision()
        data class InstantWake(val matchedKeyword: String, val replySpeech: String) : PartialWakeDecision()
    }

    sealed class BusyDecision {
        data class RetryAfterMs(val delayMs: Long) : BusyDecision()
        object SleepNow : BusyDecision()
    }

    data class SleepErrorRecovery(
        val needRecreateRecognizer: Boolean,
        val delayMs: Long,
        val label: String
    )

    var state: VoiceState = VoiceState.SLEEP
        private set

    var isWakeWordLocked: Boolean = false
        private set

    var recognitionSessionId: Long = 0L
        private set

    private var wakeCooldownUntilMs: Long = 0L
    private var busyRetryCount: Int = 0
    private var consecutiveHardErrors: Int = 0

    val isStopped: Boolean
        get() = state == VoiceState.STOPPED

    val isActiveListeningPhase: Boolean
        get() = state == VoiceState.ACTIVE_LISTENING ||
            state == VoiceState.CLARIFYING_CHOICE ||
            state == VoiceState.CONFIRMING_ORDER

    fun nextRecognitionSession(): Long {
        recognitionSessionId += 1L
        return recognitionSessionId
    }

    fun invalidateRecognitionSession(): Long {
        recognitionSessionId += 1L
        return recognitionSessionId
    }

    fun isCurrentSession(sessionId: Long): Boolean = sessionId == recognitionSessionId && !isStopped

    fun onMicReadySucceeded() {
        consecutiveHardErrors = 0
    }

    /**
     * [강제 정지 (OFF)] 물리 스위치: 0.1초 내 즉시 전면 정지.
     */
    fun forceStop() {
        state = VoiceState.STOPPED
        isWakeWordLocked = true
        busyRetryCount = 0
        consecutiveHardErrors = 0
        invalidateRecognitionSession()
    }

    /**
     * [대기 시작 (ON)] 스위치: STOPPED -> SLEEP 전환.
     */
    fun resumeToSleepFromStop(nowMs: Long): Boolean {
        if (state != VoiceState.STOPPED) return false
        state = VoiceState.SLEEP
        isWakeWordLocked = false
        busyRetryCount = 0
        consecutiveHardErrors = 0
        wakeCooldownUntilMs = nowMs
        invalidateRecognitionSession()
        return true
    }

    fun canDetectWakeWord(nowMs: Long): Boolean {
        return state == VoiceState.SLEEP && !isWakeWordLocked && nowMs >= wakeCooldownUntilMs
    }

    /**
     * [v0.4 핵심] SLEEP 중 onPartialResults 실시간 부분 인식에서 호출어를 즉시 낚아챔.
     * 문장 종료(onResults)를 기다리지 않고 호출 키워드 포함 즉시 잠금 + WAKING_UP 전환.
     */
    fun onSleepPartialSpeech(partialText: String, nowMs: Long): PartialWakeDecision {
        if (!canDetectWakeWord(nowMs)) {
            return PartialWakeDecision.IgnoredStoppedOrLocked
        }
        val text = partialText.trim()
        if (text.isEmpty()) return PartialWakeDecision.KeepListening

        val matched = findMatchedWakeWord(text) ?: return PartialWakeDecision.KeepListening

        isWakeWordLocked = true
        busyRetryCount = 0
        consecutiveHardErrors = 0
        invalidateRecognitionSession()
        state = VoiceState.WAKING_UP
        return PartialWakeDecision.InstantWake(matchedKeyword = matched, replySpeech = wakeUpReply)
    }

    /**
     * SLEEP 상태에서 최종 인식 결과(onResults)로 호출어 감지 시 처리 (부분 인식을 건너뛴 기기 보완).
     */
    fun onSleepSpeechResult(rawText: String, nowMs: Long): WakeDecision {
        if (!canDetectWakeWord(nowMs)) {
            return WakeDecision.IgnoredStoppedOrLocked
        }

        val text = rawText.trim()
        if (text.isEmpty()) return WakeDecision.NotWakeWord

        val matched = findMatchedWakeWord(text) ?: return WakeDecision.NotWakeWord

        var remaining = text
        for (kw in wakeWords.sortedByDescending { it.length }) {
            remaining = remaining.replace("${kw}님", "").replace(kw, "")
        }
        remaining = remaining.trim()

        isWakeWordLocked = true
        busyRetryCount = 0
        consecutiveHardErrors = 0
        invalidateRecognitionSession()

        return if (remaining.length >= 2) {
            state = VoiceState.PROCESSING
            WakeDecision.DirectOrder(remaining, matched)
        } else {
            state = VoiceState.WAKING_UP
            WakeDecision.SpeakWakeReply(wakeUpReply, matched)
        }
    }

    /**
     * SLEEP 중 Android SpeechRecognizer 에러 코드별 안전 복구 전략 계산.
     * - ERROR_NO_MATCH(7) / ERROR_SPEECH_TIMEOUT(6): 인스턴스 재사용 + 180ms 초고속 재개
     * - ERROR_RECOGNIZER_BUSY(8): 재생성 + 700ms~2000ms 점진 백오프 (스로틀링 탈출)
     * - ERROR_CLIENT(5) / ERROR_AUDIO(3): 재생성 + 900ms~2500ms 점진 백오프
     * - ERROR_NETWORK(1/2) / ERROR_SERVER(4): 재생성 + 1500ms 백오프
     */
    fun computeSleepErrorRecovery(errorCode: Int): SleepErrorRecovery {
        return when (errorCode) {
            6 -> { // ERROR_SPEECH_TIMEOUT
                consecutiveHardErrors = 0
                SleepErrorRecovery(needRecreateRecognizer = false, delayMs = 180L, label = "무음종료")
            }
            7 -> { // ERROR_NO_MATCH
                consecutiveHardErrors = 0
                SleepErrorRecovery(needRecreateRecognizer = false, delayMs = 180L, label = "일치없음")
            }
            8 -> { // ERROR_RECOGNIZER_BUSY
                consecutiveHardErrors += 1
                val backoff = (700L + (consecutiveHardErrors - 1) * 350L).coerceAtMost(2000L)
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = backoff, label = "서비스바쁨")
            }
            5 -> { // ERROR_CLIENT
                consecutiveHardErrors += 1
                val backoff = (900L + (consecutiveHardErrors - 1) * 350L).coerceAtMost(2500L)
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = backoff, label = "클라이언트오류")
            }
            3 -> { // ERROR_AUDIO
                consecutiveHardErrors += 1
                val backoff = (900L + (consecutiveHardErrors - 1) * 350L).coerceAtMost(2500L)
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = backoff, label = "오디오오류")
            }
            1, 2, 4 -> { // NETWORK_TIMEOUT, NETWORK, SERVER
                consecutiveHardErrors += 1
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = 1500L, label = "네트워크/서버오류")
            }
            9 -> { // ERROR_INSUFFICIENT_PERMISSIONS
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = 3000L, label = "마이크권한부족")
            }
            else -> {
                consecutiveHardErrors += 1
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = 1000L, label = "기타오류")
            }
        }
    }

    private fun findMatchedWakeWord(text: String): String? {
        val compact = text.replace(" ", "")
        for (kw in wakeWords.sortedByDescending { it.length }) {
            if (kw.isBlank()) continue
            if (text.contains(kw) || compact.contains(kw.replace(" ", ""))) {
                return kw
            }
        }
        return null
    }

    fun onManualWake(nowMs: Long): WakeDecision {
        if (state != VoiceState.SLEEP) {
            return WakeDecision.IgnoredStoppedOrLocked
        }
        isWakeWordLocked = true
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs
        invalidateRecognitionSession()
        state = VoiceState.WAKING_UP
        return WakeDecision.SpeakWakeReply(wakeUpReply, "수동버튼")
    }

    fun onWakeReplyFinished(): Boolean {
        if (state != VoiceState.WAKING_UP) return false
        state = VoiceState.ACTIVE_LISTENING
        busyRetryCount = 0
        return true
    }

    fun onActiveSpeechReceived(): Boolean {
        if (!isActiveListeningPhase) return false
        state = VoiceState.PROCESSING
        busyRetryCount = 0
        return true
    }

    fun onSilenceAutoSleep(nowMs: Long): Boolean {
        if (!isActiveListeningPhase) return false
        state = VoiceState.SLEEP
        isWakeWordLocked = false
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs
        invalidateRecognitionSession()
        return true
    }

    fun enterClarifyingChoice(): Boolean {
        if (isStopped) return false
        isWakeWordLocked = true
        state = VoiceState.CLARIFYING_CHOICE
        busyRetryCount = 0
        return true
    }

    fun enterConfirmingOrder(): Boolean {
        if (isStopped) return false
        isWakeWordLocked = true
        state = VoiceState.CONFIRMING_ORDER
        busyRetryCount = 0
        return true
    }

    fun enterCompletingOrder(): Boolean {
        if (isStopped) return false
        isWakeWordLocked = true
        state = VoiceState.COMPLETING_ORDER
        invalidateRecognitionSession()
        return true
    }

    fun resumeActiveListeningLocked(): Boolean {
        if (isStopped) return false
        if (state != VoiceState.PROCESSING && state != VoiceState.ACTIVE_LISTENING) return false
        isWakeWordLocked = true
        state = VoiceState.ACTIVE_LISTENING
        return true
    }

    fun onRecognizerBusy(): BusyDecision {
        if (isStopped) return BusyDecision.SleepNow
        busyRetryCount += 1
        return if (busyRetryCount <= maxBusyRetries) {
            BusyDecision.RetryAfterMs(delayMs = 400L)
        } else {
            BusyDecision.SleepNow
        }
    }

    fun returnToSleepAfterTts(nowMs: Long) {
        if (isStopped) return
        state = VoiceState.SLEEP
        isWakeWordLocked = false
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs + postTtsCooldownMs
        invalidateRecognitionSession()
    }

    companion object {
        val DEFAULT_WAKE_WORDS: List<String> = listOf(
            "사장님", "사장", "가장님", "차장님", "소장님", "선생님",
            "여기요", "여기", "저기요", "저기", "이모님", "이모",
            "사잔님", "사잔", "사정님", "사정", "싸장님", "사랑님", "화장님"
        )
    }
}
