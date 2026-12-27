package com.experiment.callingvoicetest

/**
 * 보이스콜벨 v0.3-reset-100 상태 머신 (순수 Kotlin, 단위 테스트 100% 커버).
 *
 * 상태 흐름:
 * STOPPED (강제 정지 OFF: 모든 마이크/TTS/타이머 완전 중단)
 *   <-> SLEEP (절전 대기: 오직 호출어 "사장님/여기요/저기요"만 감지, 외부 AI 호출 0원)
 *   -> WAKING_UP ("네, 말씀하세요" 1회 출력, 호출 감지기 잠금 ON)
 *   -> ACTIVE_LISTENING (onDone + 300ms 후 마이크 오픈, 3초 무음 시 즉시 SLEEP 자동 꺼짐)
 *   -> PROCESSING (로컬 로그 저장 -> 100가지 로컬 사전 1차 매칭 -> 미매칭만 AI Fallback 기록)
 *   -> CLARIFYING_CHOICE / CONFIRMING_ORDER (3초 무음 시 즉시 SLEEP 자동 꺼짐)
 *   -> COMPLETING_ORDER (짧은 완료 안내 후 SLEEP 복귀 -> 재호출 즉시 가능)
 */
class VoiceSessionController(
    private val wakeWords: List<String> = listOf("사장님", "여기요", "저기요", "사장", "사잔", "사정"),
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
        data class SpeakWakeReply(val replySpeech: String) : WakeDecision()
        data class DirectOrder(val remainingText: String) : WakeDecision()
    }

    sealed class BusyDecision {
        data class RetryAfterMs(val delayMs: Long) : BusyDecision()
        object SleepNow : BusyDecision()
    }

    var state: VoiceState = VoiceState.SLEEP
        private set

    var isWakeWordLocked: Boolean = false
        private set

    var recognitionSessionId: Long = 0L
        private set

    private var wakeCooldownUntilMs: Long = 0L
    private var busyRetryCount: Int = 0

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

    /**
     * [강제 정지 (OFF)] 물리 스위치: 0.1초 내 즉시 전면 정지.
     * 이후 사용자가 resumeFromStop()을 호출하기 전까지 모든 콜백/호출어를 100% 차단한다.
     */
    fun forceStop() {
        state = VoiceState.STOPPED
        isWakeWordLocked = true
        busyRetryCount = 0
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
        wakeCooldownUntilMs = nowMs
        invalidateRecognitionSession()
        return true
    }

    fun canDetectWakeWord(nowMs: Long): Boolean {
        return state == VoiceState.SLEEP && !isWakeWordLocked && nowMs >= wakeCooldownUntilMs
    }

    /**
     * SLEEP 상태에서 호출어("사장님", "여기요", "저기요") 감지 시 즉시 잠금 후 WAKING_UP 전환.
     */
    fun onSleepSpeechResult(rawText: String, nowMs: Long): WakeDecision {
        if (!canDetectWakeWord(nowMs)) {
            return WakeDecision.IgnoredStoppedOrLocked
        }

        val text = rawText.trim()
        if (text.isEmpty()) return WakeDecision.NotWakeWord

        val matchedWake = wakeWords.any { text.contains(it) }
        if (!matchedWake) {
            return WakeDecision.NotWakeWord
        }

        var remaining = text
        for (kw in wakeWords.sortedByDescending { it.length }) {
            remaining = remaining.replace("${kw}님", "").replace(kw, "")
        }
        remaining = remaining.trim()

        isWakeWordLocked = true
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
     * 중앙 버튼 터치로 수동 깨우기 (STOPPED 상태에서는 무시).
     */
    fun onManualWake(nowMs: Long): WakeDecision {
        if (state != VoiceState.SLEEP) {
            return WakeDecision.IgnoredStoppedOrLocked
        }
        isWakeWordLocked = true
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs
        invalidateRecognitionSession()
        state = VoiceState.WAKING_UP
        return WakeDecision.SpeakWakeReply(wakeUpReply)
    }

    /**
     * TTS "네, 말씀하세요" onDone 완료 후 1회만 WAKING_UP -> ACTIVE_LISTENING 전환.
     */
    fun onWakeReplyFinished(): Boolean {
        if (state != VoiceState.WAKING_UP) return false
        state = VoiceState.ACTIVE_LISTENING
        busyRetryCount = 0
        return true
    }

    /**
     * ACTIVE_LISTENING / CLARIFYING_CHOICE / CONFIRMING_ORDER에서 손님 발화 수신 시 PROCESSING 전환.
     */
    fun onActiveSpeechReceived(): Boolean {
        if (!isActiveListeningPhase) return false
        state = VoiceState.PROCESSING
        busyRetryCount = 0
        return true
    }

    /**
     * 3초 무음(침묵) 감지 시: 추가 TTS 없이 즉시 SLEEP(대기 상태)로 꺼짐.
     * 자가 음성이 없었으므로 쿨다운 0ms -> 이후 3초 내 다시 "사장님" 호출 시 즉시 켜짐!
     */
    fun onSilenceAutoSleep(nowMs: Long): Boolean {
        if (!isActiveListeningPhase) return false
        state = VoiceState.SLEEP
        isWakeWordLocked = false
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs // 즉시 재호출 가능!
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
            BusyDecision.RetryAfterMs(delayMs = 300L)
        } else {
            BusyDecision.SleepNow
        }
    }

    /**
     * 완료/취소 TTS 종료 후 SLEEP(대기 상태) 복귀.
     * 짧은 400ms 에코 쿨다운만 적용하여 손님이 곧바로 다시 불러도 즉시 켜짐.
     */
    fun returnToSleepAfterTts(nowMs: Long) {
        if (isStopped) return
        state = VoiceState.SLEEP
        isWakeWordLocked = false
        busyRetryCount = 0
        wakeCooldownUntilMs = nowMs + postTtsCooldownMs
        invalidateRecognitionSession()
    }
}
