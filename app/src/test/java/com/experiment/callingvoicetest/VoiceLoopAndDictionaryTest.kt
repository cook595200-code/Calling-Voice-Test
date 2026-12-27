package com.experiment.callingvoicetest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VoiceLoopAndDictionaryTest {

    @Test
    fun wakeWordLocksDetector_andPreventsInfiniteLoop() {
        val ctrl = VoiceSessionController()

        // 1. IDLE에서 "사장님" 감지 -> WAKING_UP 전환 및 호출 감지기 잠금 ON
        val first = ctrl.onIdleSpeechResult("사장님", nowMs = 10_000L)
        assertTrue(first is VoiceSessionController.WakeDecision.SpeakWakeReply)
        assertEquals("예, 말씀하세요", (first as VoiceSessionController.WakeDecision.SpeakWakeReply).replySpeech)
        assertEquals(VoiceSessionController.VoiceState.WAKING_UP, ctrl.state)
        assertTrue(ctrl.isWakeWordLocked)

        // 2. WAKING_UP 중에 다시 "사장님"이 들어와도 잠금으로 완전 무시 (무한 루프 차단)
        val duplicateInWake = ctrl.onIdleSpeechResult("사장님", nowMs = 10_200L)
        assertEquals(VoiceSessionController.WakeDecision.IgnoredLocked, duplicateInWake)

        // 3. "예, 말씀하세요" TTS 1회 완료 -> LISTENING 전환 (중복 완료 콜백은 false)
        assertTrue(ctrl.onWakeReplyFinished())
        assertEquals(VoiceSessionController.VoiceState.LISTENING, ctrl.state)
        assertFalse(ctrl.onWakeReplyFinished())
        assertTrue(ctrl.isWakeWordLocked)

        // 4. LISTENING 중에도 호출 감지기는 잠금 상태 유지
        val duplicateInListen = ctrl.onIdleSpeechResult("사장님", nowMs = 10_800L)
        assertEquals(VoiceSessionController.WakeDecision.IgnoredLocked, duplicateInListen)

        // 5. 주문 수신 -> PROCESSING -> 완료 후 IDLE 복귀 및 쿨다운 적용
        assertTrue(ctrl.onOrderSpeechReceived())
        assertEquals(VoiceSessionController.VoiceState.PROCESSING, ctrl.state)

        ctrl.enterCompletingOrder()
        ctrl.resetToIdle(nowMs = 15_000L)
        assertEquals(VoiceSessionController.VoiceState.IDLE, ctrl.state)
        assertFalse(ctrl.isWakeWordLocked)

        // 쿨다운(1500ms) 이내 잔향 호출어 차단
        assertEquals(
            VoiceSessionController.WakeDecision.IgnoredLocked,
            ctrl.onIdleSpeechResult("사장님", nowMs = 15_500L)
        )
        // 쿨다운 이후 정상 재호출 허용
        val nextWake = ctrl.onIdleSpeechResult("사장님", nowMs = 17_000L)
        assertTrue(nextWake is VoiceSessionController.WakeDecision.SpeakWakeReply)
    }

    @Test
    fun staleRecognitionSessionId_isRejectedAfterCancel() {
        val ctrl = VoiceSessionController()
        val s1 = ctrl.nextRecognitionSession()
        assertTrue(ctrl.isCurrentSession(s1))

        ctrl.invalidateRecognitionSession()
        assertFalse(ctrl.isCurrentSession(s1))

        val s2 = ctrl.nextRecognitionSession()
        assertTrue(ctrl.isCurrentSession(s2))
        assertFalse(ctrl.isCurrentSession(s1))
    }

    @Test
    fun storeMenuJsonDictionary_matchesAllRequiredStoreItemsLocally() {
        val jsonFile = File("src/main/assets/store_menu_dictionary.json")
        assertTrue("store_menu_dictionary.json should exist at ${jsonFile.absolutePath}", jsonFile.exists())
        val dict = StoreMenuJsonDictionary.fromJson(jsonFile.readText(Charsets.UTF_8))

        val requiredSamples = mapOf(
            "꼬들살 2인분 주세요" to ("꼬들살" to 2),
            "양념뽈살 하나 주세요" to ("양념뽈살" to 1),
            "관자살 2인분" to ("관자살" to 2),
            "항정살 1인분" to ("항정살" to 1),
            "삼겹살 3인분" to ("삼겹살" to 3),
            "목살 2인분" to ("목살" to 2),
            "생갈비 2인분" to ("생갈비" to 2),
            "양념갈비 2인분" to ("양념갈비" to 2),
            "모둠 하나 주세요" to ("모둠" to 1),
            "소주 두 병 주세요" to ("소주" to 2),
            "맥주 하나 주세요" to ("맥주" to 1),
            "불판 교체해 주세요" to ("불판 교체" to 1),
            "된장국 하나 주세요" to ("된장국" to 1),
            "물티슈 두 개 주세요" to ("물티슈" to 2),
            "고들쌀 2인분이랑 물티수 하나" to ("꼬들살" to 2),
            "불판 바까줘" to ("불판 교체" to 1),
            "된장꾹 하나" to ("된장국" to 1)
        )

        for ((utterance, expected) in requiredSamples) {
            val matches = dict.matchOrders(utterance)
            assertTrue("Expected match for '$utterance'", matches.isNotEmpty())
            assertEquals("Wrong item for '$utterance'", expected.first, matches.first().standardName)
            assertEquals("Wrong qty for '$utterance'", expected.second, matches.first().quantity)
        }

        // 복합 주문 테스트
        val multi = dict.matchOrders("꼬들살 2인분이랑 양념뽈살 1인분, 된장국 하나, 불판 교체해 주세요")
        assertEquals(4, multi.size)
        assertEquals(listOf("꼬들살", "양념뽈살", "된장국", "불판 교체"), multi.map { it.standardName })
        assertEquals(listOf(2, 1, 1, 1), multi.map { it.quantity })

        // 사전에 없는 복합 질문은 미매칭 -> 외부 AI Fallback 대상
        val unknown = dict.matchOrders("주차장은 건물 뒤편에 몇 시간 무료인가요")
        assertTrue(unknown.isEmpty())
    }

    @Test
    fun localVoiceLogger_writesWavAndJsonlAndFailureLogs() {
        val tempDir = Files.createTempDirectory("voice_logger_test").toFile()
        try {
            val logger = LocalVoiceLogger(tempDir)
            val dummyPcm = ByteArray(320) { (it % 127).toByte() }

            val res = logger.logOrderCapture(
                tableNo = "3",
                stateName = "LISTENING",
                rawText = "꼬들살 2인분 주세요",
                pcmAudioBytes = dummyPcm,
                matchStage = "LOCAL_JSON_DICT",
                matchedSummary = "꼬들살x2",
                usedExternalAi = false
            )
            assertNotNull(res.audioFilePath)
            val wavFile = File(res.audioFilePath!!)
            assertTrue(wavFile.exists())
            assertEquals(44 + dummyPcm.size, wavFile.length().toInt())
            val header = wavFile.readBytes().copyOfRange(0, 4).toString(Charsets.US_ASCII)
            assertEquals("RIFF", header)

            val transcriptFile = File(res.transcriptLogPath)
            assertTrue(transcriptFile.exists())
            assertTrue(transcriptFile.readText(Charsets.UTF_8).contains("꼬들살 2인분 주세요"))

            val failPath = logger.logFallbackFailure(
                tableNo = "3",
                rawText = "아기 먹일 덜 매운 고기 추천해 주세요",
                audioFilePath = res.audioFilePath,
                reason = "AI_API_NOT_CONFIGURED",
                aiReply = "직원이 확인해 드리겠습니다.",
                usedExternalAi = false
            )
            val failFile = File(failPath)
            assertTrue(failFile.exists())
            assertTrue(failFile.readText(Charsets.UTF_8).contains("AI_API_NOT_CONFIGURED"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun aiFallbackClient_handlesUnconfiguredSafelyAndParsesResponse() {
        val unconfigured = AiFallbackConfig("", "", "gpt-4o-mini")
        val res = AiFallbackClient.queryFallback("추천 메뉴 뭐예요?", "3", unconfigured)
        assertFalse(res.usedExternalAi)
        assertFalse(res.success)
        assertEquals("AI_API_NOT_CONFIGURED", res.reason)
        assertTrue(res.replyText.isNotBlank())

        val mockJson = """
            {"choices":[{"message":{"role":"assistant","content":"꼬들살과 양념뽈살이 가장 인기 있습니다."}}]}
        """.trimIndent()
        assertEquals("꼬들살과 양념뽈살이 가장 인기 있습니다.", AiFallbackClient.extractAssistantReply(mockJson))
    }
}
