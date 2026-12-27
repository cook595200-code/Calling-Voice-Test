package com.experiment.callingvoicetest

/**
 * 보이스콜벨 호출-주문 대화 상태 머신 (순수 Kotlin, 단위 테스트 가능).
 *
 * 상태 흐름:
 * IDLE (호출 대기)
 *   -> WAKING_UP ("예, 말씀하세요" 1회 출력, 호출 감지기 잠금 ON)
 *   -> LISTENING (본론 주문 녹음/STT, 호출 감지기 잠금 유지)
 *   -> PROCESSING (로컬 로그 저장 -> 로컬 1차 매칭 -> 필요 시 외부 AI Fallback)
 *   -> CLARIFYING_CHOICE / CONFIRMING_ORDER / COMPLETING_ORDER
 *   -> IDLE (쿨다운 후 호출 감지기 잠금 OFF)
 */
class VoiceSessionController(
    private val wakeWords: List<String> = listOf("사장님", "사장", "사잔", "사정"),
    private val wakeUpReply: String = "예, 말씀하세요",
    private val wakeCooldownMs: Long = 1500L,
    private val maxListeningRetries: Int = 2,
    private val maxBusyRetries: Int = 2
) {
    enum class VoiceState {
        IDLE,
        WAKING_UP,
        LISTENING,
        PROCESSING,
        CLARIFYING_CHOICE,
        CONFIRMING_ORDER,
        COMPLETING_ORDER
    }

    sealed class WakeDecision {
        object IgnoredLocked : WakeDecision()
        object NotWakeWord : WakeDecision()
        data class SpeakWakeReply(val replySpeech: String) : WakeDecision()
        data class DirectOrder(val remainingText: String) : WakeDecision()
    }

    sealed class RetryDecision {
        data class RetryListening(val attempt: Int, val shouldSpeakPrompt: Boolean) : RetryDecision()
        object AbortToIdle : RetryDecision()
    }

    sealed class BusyDecision {
        data class RetryAfterMs(val delayMs: Long, val attempt: Int) : BusyDecision()
        object FailToIdle : BusyDecision()
    }

    var state: VoiceState = VoiceState.IDLE
        private set

    var isWakeWordLocked: Boolean = false
        private set

    var recognitionSessionId: Long = 0L
        private set

    private var wakeCooldownUntilMs: Long = 0L
    private var listeningRetryCount: Int = 0
    private var busyRetryCount: Int = 0

    fun nextRecognitionSession(): Long {
        recognitionSessionId += 1L
        return recognitionSessionId
    }

    fun invalidateRecognitionSession(): Long {
        recognitionSessionId += 1L
        return recognitionSessionId
    }

    fun isCurrentSession(sessionId: Long): Boolean = sessionId == recognitionSessionId

    /**
     * 호출어 감지가 가능한 상태인지 확인 (IDLE이고 잠금/쿨다운이 아닐 때만 허용).
     */
    fun canDetectWakeWord(nowMs: Long): Boolean {
        return state == VoiceState.IDLE && !isWakeWordLocked && nowMs >= wakeCooldownUntilMs
    }

    /**
     * IDLE 상태에서 인식된 텍스트를 검사하여 호출어이면 즉시 잠금 후 상태 전환.
     * 이미 WAKING_UP/LISTENING/PROCESSING 등 잠금 상태라면 무조건 IgnoredLocked 반환하여
     * "예, 말씀하세요" 무한 루프를 구조적으로 차단한다.
     */
    fun onIdleSpeechResult(rawText: String, nowMs: Long): WakeDecision {
        if (!canDetectWakeWord(nowMs)) {
            return WakeDecision.IgnoredLocked
        }

        val text = rawText.trim()
        if (text.isEmpty()) return WakeDecision.NotWakeWord

        val matchedWake = wakeWords.any { text.contains(it) }
        if (!matchedWake) {
            return WakeDecision.NotWakeWord
        }

        // 호출어 제거 후 뒤에 바로 본론 주문이 붙어 있는지 확인 ("사장님 꼬들살 2인분")
        var remaining = text
        for (kw in wakeWords.sortedByDescending { it.length }) {
            remaining = remaining.replace("${kw}님", "").replace(kw, "")
        }
        remaining = remaining.trim()

        isWakeWordLocked = true
        listeningRetryCount = 0
        busyRetryCount = 0
        invalidateRecognitionSession()

        return if (remaining.length >= 2) {
            state = VoiceState.PROCESSING
            WakeDecision.DirectOrder(remaining)
        } else {
            state = VoiceState.WAKING_UP
            WakeDecision.SpeakWakeReply(wakeUpReply)
        }
    }

    /**
     * 수동 버튼 터치로 호출 시작할 때 (현재 IDLE이거나 강제 재시작 시 호출어 잠금 후 WAKING_UP 진입).
     */
    fun onManualButtonWake(nowMs: Long): WakeDecision {
        if (state == VoiceState.WAKING_UP || state == VoiceState.LISTENING || state == VoiceState.PROCESSING) {
            return WakeDecision.IgnoredLocked
        }
        isWakeWordLocked = true
        listeningRetryCount = 0
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs
        invalidateRecognitionSession()
        state = VoiceState.WAKING_UP
        return WakeDecision.SpeakWakeReply(wakeUpReply)
    }

    /**
     * "예, 말씀하세요" 1회 출력이 완료되면 WAKING_UP -> LISTENING으로 1회만 전환.
     * 이미 전환된 뒤 워치독이나 중복 콜백이 들어오면 false를 반환하여 중복 실행 방지.
     */
    fun onWakeReplyFinished(): Boolean {
        if (state != VoiceState.WAKING_UP) return false
        state = VoiceState.LISTENING
        listeningRetryCount = 0
        busyRetryCount = 0
        return true
    }

    /**
     * LISTENING / CLARIFYING_CHOICE / CONFIRMING_ORDER에서 음성이 정상 수신되면 PROCESSING으로 전환.
     */
    fun onOrderSpeechReceived(): Boolean {
        if (state != VoiceState.LISTENING &&
            state != VoiceState.CLARIFYING_CHOICE &&
            state != VoiceState.CONFIRMING_ORDER
        ) {
            return false
        }
        state = VoiceState.PROCESSING
        listeningRetryCount = 0
        busyRetryCount = 0
        return true
    }

    /**
     * LISTENING 중 호출어만 다시 들렸을 때 루프("예, 말씀하세요")를 반복하지 않고
     * 호출 잠금을 유지한 채 본론 주문 대기(LISTENING)로 복귀.
     */
    fun resumeListeningLocked(): Boolean {
        if (state != VoiceState.PROCESSING && state != VoiceState.LISTENING) return false
        isWakeWordLocked = true
        state = VoiceState.LISTENING
        return true
    }

    /**
     * 모호한 주문 -> 되묻기 상태로 전환.
     */
    fun enterClarifyingChoice() {
        isWakeWordLocked = true
        state = VoiceState.CLARIFYING_CHOICE
        listeningRetryCount = 0
        busyRetryCount = 0
    }

    /**
     * 로컬/규칙 매칭 완료 -> 재확인 응답 대기 상태로 전환.
     */
    fun enterConfirmingOrder() {
        isWakeWordLocked = true
        state = VoiceState.CONFIRMING_ORDER
        listeningRetryCount = 0
        busyRetryCount = 0
    }

    /**
     * 최종 완료/취소/AI안내 TTS 재생 상태로 전환.
     */
    fun enterCompletingOrder() {
        isWakeWordLocked = true
        state = VoiceState.COMPLETING_ORDER
        invalidateRecognitionSession()
    }

    /**
     * LISTENING / CLARIFY / CONFIRM 중 무응답·매칭실패 시 최대 재시도 횟수 내에서만 재시도.
     */
    fun onActiveTimeoutOrNoMatch(isTimeout: Boolean): RetryDecision {
        if (state != VoiceState.LISTENING &&
            state != VoiceState.CLARIFYING_CHOICE &&
            state != VoiceState.CONFIRMING_ORDER
        ) {
            return RetryDecision.AbortToIdle
        }
        listeningRetryCount += 1
        return if (listeningRetryCount <= maxListeningRetries) {
            RetryDecision.RetryListening(
                attempt = listeningRetryCount,
                shouldSpeakPrompt = isTimeout && listeningRetryCount == 1
            )
        } else {
            RetryDecision.AbortToIdle
        }
    }

    /**
     * TTS 직후 STT 리소스 경합(ERROR_RECOGNIZER_BUSY 등) 발생 시 즉시 IDLE로 포기하지 않고
     * 짧은 백오프 후 현재 대화 상태를 유지한 채 재시도.
     */
    fun onRecognizerBusy(): BusyDecision {
        busyRetryCount += 1
        return if (busyRetryCount <= maxBusyRetries) {
            BusyDecision.RetryAfterMs(
                delayMs = 350L * busyRetryCount,
                attempt = busyRetryCount
            )
        } else {
            BusyDecision.FailToIdle
        }
    }

    /**
     * 대화 사이클 완전 종료 후 IDLE 복귀 및 쿨다운 적용 (스피커 에코로 인한 호출 재감지 방지).
     */
    fun resetToIdle(nowMs: Long) {
        state = VoiceState.IDLE
        isWakeWordLocked = false
        listeningRetryCount = 0
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs + wakeCooldownMs
        invalidateRecognitionSession()
    }
}
