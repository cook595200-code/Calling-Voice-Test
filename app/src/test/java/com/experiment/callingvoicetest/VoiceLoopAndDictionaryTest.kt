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
    fun forceStopImmediatelyBlocksAllTransitionsUntilManualResume() {
        val ctrl = VoiceSessionController()
        val s1 = ctrl.nextRecognitionSession()
        assertTrue(ctrl.isCurrentSession(s1))

        ctrl.forceStop()
        assertEquals(VoiceSessionController.VoiceState.STOPPED, ctrl.state)
        assertTrue(ctrl.isStopped)
        assertFalse(ctrl.isCurrentSession(s1))
        assertEquals(
            VoiceSessionController.WakeDecision.IgnoredStoppedOrLocked,
            ctrl.onSleepSpeechResult("사장님", nowMs = 5_000L)
        )

        assertTrue(ctrl.resumeToSleepFromStop(nowMs = 6_000L))
        assertEquals(VoiceSessionController.VoiceState.SLEEP, ctrl.state)
        val wake = ctrl.onSleepSpeechResult("사장님", nowMs = 6_100L)
        assertTrue(wake is VoiceSessionController.WakeDecision.SpeakWakeReply)
    }

    @Test
    fun oneShotPartialDoesNotCutOffTrailingOrder_andStandaloneWakeOpensActiveListening() {
        val ctrl = VoiceSessionController()

        // 1. 부분 인식에 "사장님"이 스쳐도 뒷말("물티슈 주세요")이 이어지므로 SLEEP을 유지하며 계속 듣는다!
        val partial1 = ctrl.onSleepPartialSpeech("사장님", nowMs = 10_000L)
        assertTrue(partial1 is VoiceSessionController.PartialWakeDecision.WakeDetectedKeepListening)
        assertEquals(VoiceSessionController.VoiceState.SLEEP, ctrl.state)
        assertFalse(ctrl.isWakeWordLocked)

        // 2. 이어서 전체 문장 "사장님 물티슈 주세요" 완료 -> "네, 말씀하세요" 건너뛰고 DirectOrder 직행!
        val finalOneShot = ctrl.onSleepSpeechResult("사장님 물티슈 주세요", nowMs = 10_900L)
        assertTrue(finalOneShot is VoiceSessionController.WakeDecision.DirectOrder)
        assertEquals("물티슈 주세요", (finalOneShot as VoiceSessionController.WakeDecision.DirectOrder).remainingText)
        assertEquals(VoiceSessionController.VoiceState.PROCESSING, ctrl.state)
        assertTrue(ctrl.isWakeWordLocked)

        // 완료 후 SLEEP 복귀
        ctrl.returnToSleepAfterTts(nowMs = 12_000L)

        // 3. 호출어만 단독("사장님~")일 때는 WAKING_UP("네, 말씀하세요") -> ACTIVE_LISTENING 전환!
        val standalone = ctrl.onSleepSpeechResult("사장님~", nowMs = 13_000L)
        assertTrue(standalone is VoiceSessionController.WakeDecision.SpeakWakeReply)
        assertEquals(VoiceSessionController.VoiceState.WAKING_UP, ctrl.state)
        assertTrue(ctrl.onWakeReplyFinished())
        assertEquals(VoiceSessionController.VoiceState.ACTIVE_LISTENING, ctrl.state)

        // 4. 5초 무음 자동 꺼짐 후 즉시 재호출 가능
        assertTrue(ctrl.onSilenceAutoSleep(nowMs = 18_000L))
        assertEquals(VoiceSessionController.VoiceState.SLEEP, ctrl.state)
        val rewake = ctrl.onSleepSpeechResult("여기요", nowMs = 18_500L)
        assertTrue(rewake is VoiceSessionController.WakeDecision.SpeakWakeReply)
    }

    @Test
    fun longestMatchAndFuzzySmartMatching_handlesOneShotAndNoisyColloquialSpeech() {
        val file = File("src/main/assets/local_phrases_100.json")
        assertTrue(file.exists())
        val matcher = LocalPhrase100Matcher.fromJson(file.readText(Charsets.UTF_8))

        // 1. "사장님 물티슈 주세요" -> 짧은 "물"이 아니라 긴 "물티슈"로 정확 매칭 + 원샷 확인 멘트!
        val wetTissue = matcher.analyzeSmart("사장님 물티슈 주세요")
        assertTrue(wetTissue.isMatched)
        assertEquals(1, wetTissue.matches.size)
        assertEquals("물티슈", wetTissue.matches.first().entry.standardName)
        assertEquals(1, wetTissue.matches.first().quantity)
        assertEquals("네, 물티슈 1개 확인했습니다.", matcher.renderOneShotConfirmSpeech(wetTissue.matches))

        // 2. "사장님 물냉면 하나요" -> 짧은 "물"이 아니라 "물냉면"!
        val coldNoodle = matcher.analyzeSmart("사장님 물냉면 하나요")
        assertEquals(1, coldNoodle.matches.size)
        assertEquals("물냉면", coldNoodle.matches.first().entry.standardName)

        // 3. "사장님 물 좀 더 주세요" -> 진짜 "물" 주문!
        val water = matcher.analyzeSmart("사장님 물 좀 더 주세요")
        assertEquals(1, water.matches.size)
        assertEquals("물", water.matches.first().entry.standardName)

        // 4. 구어체 불용어 포함: "아이고 소주 하나 더 먹고 가자" -> 소주 1병!
        val sojuColloquial = matcher.analyzeSmart("아이고 소주 하나 더 먹고 가자")
        assertTrue(sojuColloquial.isMatched)
        assertEquals("소주", sojuColloquial.matches.first().entry.standardName)
        assertEquals(1, sojuColloquial.matches.first().quantity)
        assertEquals("네, 소주 1병 확인했습니다.", matcher.renderOneShotConfirmSpeech(sojuColloquial.matches))

        // 5. "여기 소주 한 병 더 줘" -> 소주 1병!
        val sojuOneShot = matcher.analyzeSmart("여기 소주 한 병 더 줘")
        assertEquals("소주", sojuOneShot.matches.first().entry.standardName)
        assertEquals(1, sojuOneShot.matches.first().quantity)
        assertEquals("네, 소주 1병 확인했습니다.", matcher.renderOneShotConfirmSpeech(sojuOneShot.matches))

        // 6. 사전에 없는 새로운 발음 뭉개짐 -> 자모 퍼지 매칭(LOCAL_FUZZY)으로 구제!
        val fuzzy1 = matcher.analyzeSmart("사장님 물티시 하나 갖다줘")
        assertTrue("Expected fuzzy match for '물티시'", fuzzy1.isMatched)
        assertEquals("LOCAL_FUZZY", fuzzy1.matchMode)
        assertEquals("물티슈", fuzzy1.matches.first().entry.standardName)

        val fuzzy2 = matcher.analyzeSmart("된장지개 두 개 주세요")
        assertTrue("Expected fuzzy match for '된장지개'", fuzzy2.isMatched)
        assertEquals("LOCAL_FUZZY", fuzzy2.matchMode)
        assertEquals("된장찌개", fuzzy2.matches.first().entry.standardName)
        assertEquals(2, fuzzy2.matches.first().quantity)

        // 7. 완전 미등록 복합 질문 -> UNMATCHED (2단계 AI Fallback 대상)
        val unknown = matcher.analyzeSmart("내일 저녁에 단체 20명 룸 예약되나요")
        assertFalse(unknown.isMatched)
        assertEquals("UNMATCHED", unknown.matchMode)
    }

    @Test
    fun localPhrases100Json_hasExact100EntriesAndCategoryDistribution() {
        val file = File("src/main/assets/local_phrases_100.json")
        assertTrue(file.exists())

        val matcher = LocalPhrase100Matcher.fromJson(file.readText(Charsets.UTF_8))
        assertEquals(100, matcher.phrases.size)

        val counts = matcher.phrases.groupingBy { it.category }.eachCount()
        assertEquals(10, counts["호출"])
        assertEquals(20, counts["고기주문"])
        assertEquals(15, counts["식사·사이드"])
        assertEquals(15, counts["주류·음료"])
        assertEquals(10, counts["불판·숯"])
        assertEquals(12, counts["반찬·쌈 리필"])
        assertEquals(10, counts["식기·편의"])
        assertEquals(8, counts["안내·계산·응답"])
    }

    @Test
    fun cloudAiFallbackClient_handlesMissingKeySafelyAndParsesGeminiJson() {
        val unconfigured = GeminiCloudAiFallbackClient(apiKey = "")
        assertFalse(unconfigured.isConfigured())
        val safeRes = unconfigured.interpret("아기 먹을 덜 매운 고기 추천해줘", "3", nearestLocalHint = "꼬들살")
        assertFalse(safeRes.usedCloudAi)
        assertTrue(safeRes.confirmSpeech.contains("꼬들살"))

        val mockGeminiResponse = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "{\"품목\":\"꼬들살\",\"수량\":2,\"요청사항\":\"덜 맵게\",\"짧은확인멘트\":\"네, 꼬들살 2인분 확인했습니다.\"}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = GeminiCloudAiFallbackClient.parseGeminiJsonResponse(mockGeminiResponse, "원문")
        assertTrue(parsed.success)
        assertTrue(parsed.usedCloudAi)
        assertEquals("꼬들살", parsed.item)
        assertEquals(2, parsed.quantity)
        assertEquals("네, 꼬들살 2인분 확인했습니다.", parsed.confirmSpeech)
    }

    @Test
    fun errorBackoffAndLocalLoggerWorkProperly() {
        val ctrl = VoiceSessionController()
        assertFalse(ctrl.computeSleepErrorRecovery(7).needRecreateRecognizer)
        assertTrue(ctrl.computeSleepErrorRecovery(8).needRecreateRecognizer)
        assertTrue(ctrl.computeSleepErrorRecovery(5).delayMs >= 900L)

        val tempDir = Files.createTempDirectory("voice_logger_v05_test").toFile()
        try {
            val logger = LocalVoiceLogger(tempDir)
            val pcm = ByteArray(160) { 1 }
            val res = logger.logOrderCapture("3", "ONE_SHOT", "사장님 물티슈 주세요", pcm, "LOCAL_EXACT_ONESHOT", "물티슈 1개", false)
            assertNotNull(res.audioFilePath)
            assertEquals(44 + pcm.size, File(res.audioFilePath!!).length().toInt())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
