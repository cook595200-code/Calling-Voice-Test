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

        // 강제 정지(OFF) 실행 -> 즉시 STOPPED, 기존 세션 무효화, 호출어 완전 차단
        ctrl.forceStop()
        assertEquals(VoiceSessionController.VoiceState.STOPPED, ctrl.state)
        assertTrue(ctrl.isStopped)
        assertFalse(ctrl.isCurrentSession(s1))
        assertEquals(
            VoiceSessionController.WakeDecision.IgnoredStoppedOrLocked,
            ctrl.onSleepSpeechResult("사장님", nowMs = 5_000L)
        )
        assertEquals(
            VoiceSessionController.WakeDecision.IgnoredStoppedOrLocked,
            ctrl.onManualWake(nowMs = 5_000L)
        )

        // [대기 시작(ON)] 누르면 SLEEP 복귀 및 정상 호출 허용
        assertTrue(ctrl.resumeToSleepFromStop(nowMs = 6_000L))
        assertEquals(VoiceSessionController.VoiceState.SLEEP, ctrl.state)
        val wake = ctrl.onSleepSpeechResult("사장님", nowMs = 6_100L)
        assertTrue(wake is VoiceSessionController.WakeDecision.SpeakWakeReply)
        assertEquals("네, 말씀하세요", (wake as VoiceSessionController.WakeDecision.SpeakWakeReply).replySpeech)
    }

    @Test
    fun threeSecondSilenceAutoSleeps_andImmediateRewakeWorksWithin3Seconds() {
        val ctrl = VoiceSessionController()

        // 1. SLEEP -> "사장님" -> WAKING_UP -> TTS onDone -> ACTIVE_LISTENING
        val wake1 = ctrl.onSleepSpeechResult("사장님", nowMs = 10_000L)
        assertTrue(wake1 is VoiceSessionController.WakeDecision.SpeakWakeReply)
        assertEquals(VoiceSessionController.VoiceState.WAKING_UP, ctrl.state)
        assertTrue(ctrl.isWakeWordLocked)

        // WAKING_UP 중 중복 호출어 차단 (자기 목소리/잔향 무한 루프 원천 차단)
        assertEquals(
            VoiceSessionController.WakeDecision.IgnoredStoppedOrLocked,
            ctrl.onSleepSpeechResult("사장님", nowMs = 10_100L)
        )

        // TTS onDone 완료 -> ACTIVE_LISTENING (중복 완료 콜백 무시)
        assertTrue(ctrl.onWakeReplyFinished())
        assertEquals(VoiceSessionController.VoiceState.ACTIVE_LISTENING, ctrl.state)
        assertFalse(ctrl.onWakeReplyFinished())

        // 2. 3초 무음 발생 -> 즉시 SLEEP 자동 꺼짐 (쿨다운 0ms)
        assertTrue(ctrl.onSilenceAutoSleep(nowMs = 13_300L))
        assertEquals(VoiceSessionController.VoiceState.SLEEP, ctrl.state)
        assertFalse(ctrl.isWakeWordLocked)

        // 3. 꺼진 직후 1초 만에 다시 "여기요" / "사장님" 재호출 -> 즉시 다시 켜짐!
        val wake2 = ctrl.onSleepSpeechResult("여기요", nowMs = 14_300L)
        assertTrue(wake2 is VoiceSessionController.WakeDecision.SpeakWakeReply)
        assertEquals(VoiceSessionController.VoiceState.WAKING_UP, ctrl.state)
    }

    @Test
    fun partialResultsInstantlyCatchExpandedWakeWords_andErrorBackoffProtectsThrottling() {
        val wakeSamples = listOf("사장", "사장님", "가장님", "차장님", "소장님", "선생님", "여기", "저기", "이모")
        for (sample in wakeSamples) {
            val ctrl = VoiceSessionController()
            val res = ctrl.onSleepPartialSpeech("저기요 $sample" , nowMs = 1_000L)
            assertTrue("Expected InstantWake for '$sample'", res is VoiceSessionController.PartialWakeDecision.InstantWake)
            assertEquals(VoiceSessionController.VoiceState.WAKING_UP, ctrl.state)
            assertTrue(ctrl.isWakeWordLocked)

            // 잠금 후 중복 부분인식은 즉시 차단
            assertEquals(
                VoiceSessionController.PartialWakeDecision.IgnoredStoppedOrLocked,
                ctrl.onSleepPartialSpeech(sample, nowMs = 1_050L)
            )
        }

        // 호출어 없는 일반 잡음은 KeepListening 유지
        val ctrl2 = VoiceSessionController()
        assertEquals(
            VoiceSessionController.PartialWakeDecision.KeepListening,
            ctrl2.onSleepPartialSpeech("오늘 고기 진짜 맛있다", nowMs = 2_000L)
        )
        assertEquals(VoiceSessionController.VoiceState.SLEEP, ctrl2.state)

        // 에러 코드별 안전 백오프 검증
        val noMatch = ctrl2.computeSleepErrorRecovery(7)
        assertFalse(noMatch.needRecreateRecognizer)
        assertEquals(180L, noMatch.delayMs)

        val busy1 = ctrl2.computeSleepErrorRecovery(8)
        assertTrue(busy1.needRecreateRecognizer)
        assertEquals(700L, busy1.delayMs)

        val busy2 = ctrl2.computeSleepErrorRecovery(8)
        assertTrue(busy2.delayMs > busy1.delayMs)

        val clientErr = ctrl2.computeSleepErrorRecovery(5)
        assertTrue(clientErr.needRecreateRecognizer)
        assertTrue(clientErr.delayMs >= 900L)
    }

    @Test
    fun localPhrases100Json_hasExact100EntriesAndCategoryDistribution() {
        val file = File("src/main/assets/local_phrases_100.json")
        assertTrue("local_phrases_100.json must exist", file.exists())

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

        // 고소음 오인식 포함 1차 로컬 매칭 검증
        val orderSamples = mapOf(
            "모둠구이 하나 주세요" to ("모둠구이" to 1),
            "고들쌀 2인분 주세요" to ("꼬들살" to 2),
            "볼항정 2인분" to ("뽈항정" to 2),
            "양념뽈쌀 1인분" to ("양념뽈살" to 1),
            "관자쌀 2인분" to ("관자살" to 2),
            "삼겹쌀 3인분" to ("삼겹살" to 3),
            "목쌀 2인분" to ("목살" to 2),
            "한정살 1인분" to ("항정살" to 1),
            "가부리살 2인분" to ("가브리살" to 2),
            "껍떼기 1인분" to ("돼지껍데기" to 1),
            "공기밥 두 개랑 콘샐러드 하나" to ("공깃밥" to 2),
            "된장꾹 하나 주세요" to ("된장국" to 1),
            "물냉 하나 비냉 하나" to ("물냉면" to 1),
            "불판 바까줘" to ("불판 교체" to 1),
            "물티수 두 개 주세요" to ("물티슈" to 2),
            "삼장 더 주세요" to ("쌈장" to 1)
        )
        for ((utterance, expected) in orderSamples) {
            val matches = matcher.matchOrdersOrServices(utterance)
            assertTrue("Expected match for '$utterance'", matches.isNotEmpty())
            assertEquals("Wrong item for '$utterance'", expected.first, matches.first().entry.standardName)
            assertEquals("Wrong qty for '$utterance'", expected.second, matches.first().quantity)
        }

        // 복합 주문 4개 동시 매칭 테스트
        val multi = matcher.matchOrdersOrServices("꼬들살 2인분이랑 뽈항정 1인분, 된장국 하나, 불판 교체해 주세요")
        assertEquals(listOf("꼬들살", "뽈항정", "된장국", "불판 교체"), multi.map { it.entry.standardName })
        assertEquals(listOf(2, 1, 1, 1), multi.map { it.quantity })

        // 즉시 안내(DIRECT_REPLY) 매칭 테스트
        assertNotNull(matcher.matchDirectReply("여기 추천 메뉴 뭐가 맛있어요?"))
        assertNotNull(matcher.matchDirectReply("화장실 어디예요?"))
        assertNotNull(matcher.matchDirectReply("와이파이 비밀번호 알려줘"))

        // 긍정/부정 응답 테스트
        assertTrue(matcher.isConfirmYes("네 맞아요"))
        assertTrue(matcher.isConfirmNo("아니요 취소할게요"))

        // 로컬 100가지에 없는 복합 질문 -> 미매칭(AI Fallback 대상)
        assertTrue(matcher.matchOrdersOrServices("내일 저녁 8시에 12명 단체 예약 가능한가요").isEmpty())
        assertEquals(null, matcher.matchDirectReply("내일 저녁 8시에 12명 단체 예약 가능한가요"))
    }

    @Test
    fun localVoiceLogger_writesWavAndJsonlAndFailureLogs() {
        val tempDir = Files.createTempDirectory("voice_logger_v03_test").toFile()
        try {
            val logger = LocalVoiceLogger(tempDir)
            val dummyPcm = ByteArray(320) { (it % 127).toByte() }
            val res = logger.logOrderCapture(
                tableNo = "3",
                stateName = "ACTIVE",
                rawText = "꼬들살 2인분 주세요",
                pcmAudioBytes = dummyPcm,
                matchStage = "LOCAL_100_MATCH",
                matchedSummary = "꼬들살x2",
                usedExternalAi = false
            )
            assertNotNull(res.audioFilePath)
            assertEquals(44 + dummyPcm.size, File(res.audioFilePath!!).length().toInt())

            val failPath = logger.logFallbackFailure(
                tableNo = "3",
                rawText = "단체 예약 가능한가요",
                audioFilePath = res.audioFilePath,
                reason = "AI_API_NOT_CONFIGURED",
                aiReply = "직원이 확인해 드리겠습니다.",
                usedExternalAi = false
            )
            assertTrue(File(failPath).readText(Charsets.UTF_8).contains("단체 예약 가능한가요"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun aiFallbackClient_handlesUnconfiguredSafelyAndParsesResponse() {
        val unconfigured = AiFallbackConfig("", "", "gpt-4o-mini")
        val res = AiFallbackClient.queryFallback("단체 예약 문의", "3", unconfigured)
        assertFalse(res.usedExternalAi)
        assertEquals("AI_API_NOT_CONFIGURED", res.reason)
        assertTrue(res.replyText.isNotBlank())
    }
}
