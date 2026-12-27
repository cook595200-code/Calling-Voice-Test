package com.experiment.callingvoicetest

/**
 * 보이스콜벨 v0.5-smart-hybrid 상태 머신 (순수 Kotlin, 단위 테스트 100% 커버).
 *
 * 핵심 개선 (v0.5):
 * - 원샷(One-Shot) 복합 발화 지원:
 *   SLEEP 중 onPartialResults에 호출어가 스치더라도 뒷말이 이어질 수 있으므로 리스너를 즉시 끊지 않고
 *   WakeDetectedKeepListening을 반환하여 발화 종료(onResults 또는 짧은 침묵)까지 문장 전체를 받는다.
 *   이후 호출어 + 주문이 함께 있으면 "네, 말씀하세요"를 건너뛰고 즉시 DirectOrder(원샷 확인)로 직행하고,
 *   호출어만 단독일 때만 WAKING_UP("네, 말씀하세요") -> onDone+300ms -> ACTIVE_LISTENING(5초 무음 대기)으로 진입한다.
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
        data class WakeDetectedKeepListening(val matchedKeyword: String, val partialText: String) : PartialWakeDecision()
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
     * [v0.5 원샷 보호] SLEEP 중 onPartialResults에서 호출어를 감지해도 리스너를 즉시 끊지 않는다!
     * 손님이 "사장님 물티슈 주세요"라고 이어 말할 수 있도록 SLEEP을 유지한 채
     * WakeDetectedKeepListening을 반환하여 발화 종료(onResults 또는 짧은 침묵 타이머)까지 끝까지 수집한다.
     */
    fun onSleepPartialSpeech(partialText: String, nowMs: Long): PartialWakeDecision {
        if (!canDetectWakeWord(nowMs)) {
            return PartialWakeDecision.IgnoredStoppedOrLocked
        }
        val text = partialText.trim()
        if (text.isEmpty()) return PartialWakeDecision.KeepListening

        val matched = findMatchedWakeWord(text) ?: return PartialWakeDecision.KeepListening
        return PartialWakeDecision.WakeDetectedKeepListening(matchedKeyword = matched, partialText = text)
    }

    /**
     * SLEEP 상태에서 전체 문장(onResults 또는 짧은 침묵 정산 결과)을 판별:
     * - 호출어 + 뒷말(주문/요청)이 함께 있으면: "네, 말씀하세요" 건너뛰고 즉시 DirectOrder(PROCESSING) 직행!
     * - 호출어만 단독이면: WAKING_UP("네, 말씀하세요") -> ACTIVE_LISTENING(5초 무음 대기) 진행!
     */
    fun onSleepSpeechResult(rawText: String, nowMs: Long): WakeDecision {
        if (!canDetectWakeWord(nowMs)) {
            return WakeDecision.IgnoredStoppedOrLocked
        }

        val text = rawText.trim()
        if (text.isEmpty()) return WakeDecision.NotWakeWord

        val matched = findMatchedWakeWord(text) ?: return WakeDecision.NotWakeWord

        val remaining = stripWakeWordsInternal(text)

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

    private fun stripWakeWordsInternal(text: String): String {
        var remaining = text
        for (kw in wakeWords.sortedByDescending { it.length }) {
            remaining = remaining.replace("${kw}님", " ").replace(kw, " ")
        }
        return remaining
            .replace(Regex("[,!?.~]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun computeSleepErrorRecovery(errorCode: Int): SleepErrorRecovery {
        return when (errorCode) {
            6 -> {
                consecutiveHardErrors = 0
                SleepErrorRecovery(needRecreateRecognizer = false, delayMs = 180L, label = "무음종료")
            }
            7 -> {
                consecutiveHardErrors = 0
                SleepErrorRecovery(needRecreateRecognizer = false, delayMs = 180L, label = "일치없음")
            }
            8 -> {
                consecutiveHardErrors += 1
                val backoff = (700L + (consecutiveHardErrors - 1) * 350L).coerceAtMost(2000L)
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = backoff, label = "서비스바쁨")
            }
            5 -> {
                consecutiveHardErrors += 1
                val backoff = (900L + (consecutiveHardErrors - 1) * 350L).coerceAtMost(2500L)
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = backoff, label = "클라이언트오류")
            }
            3 -> {
                consecutiveHardErrors += 1
                val backoff = (900L + (consecutiveHardErrors - 1) * 350L).coerceAtMost(2500L)
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = backoff, label = "오디오오류")
            }
            1, 2, 4 -> {
                consecutiveHardErrors += 1
                SleepErrorRecovery(needRecreateRecognizer = true, delayMs = 1500L, label = "네트워크/서버오류")
            }
            9 -> {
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
