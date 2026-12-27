package com.experiment.callingvoicetest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceScriptEngineTest {

    private val rules = DefaultVoiceScripts.INITIAL_RULES

    @Test
    fun defaultVoiceScripts_containsAtLeast100Rules() {
        assertTrue("Expected at least 100 local rules, got ${rules.size}", rules.size >= 100)
    }

    @Test
    fun sojuGenericRequest_triggersClarifyQuestion() {
        val match = VoiceScriptEngine.matchRule("소주 하나 주세요", rules)
        assertNotNull(match)
        assertEquals(LocalVoiceRule.ACTION_CLARIFY, match!!.rule.actionType)
        assertEquals("소주", match.rule.standardItem)
        assertEquals(1, match.quantity)
        val speech = VoiceScriptEngine.renderSpeech(match.rule.promptSpeech, match.quantity, match.rule.unit)
        assertEquals("무슨 소주를 드릴까요?", speech)
    }

    @Test
    fun chamisulSpecificRequest_triggersNaturalConfirmQuestion() {
        val match = VoiceScriptEngine.matchRule("참이슬 하나 주세요", rules)
        assertNotNull(match)
        assertEquals(LocalVoiceRule.ACTION_CONFIRM, match!!.rule.actionType)
        assertEquals("참이슬", match.rule.standardItem)
        assertEquals(1, match.quantity)
        val speech = VoiceScriptEngine.renderSpeech(match.rule.promptSpeech, match.quantity, match.rule.unit)
        assertEquals("참이슬 하나요?", speech)
    }

    @Test
    fun chamisulTwoBottles_rendersNaturalKoreanBatchim() {
        val match = VoiceScriptEngine.matchRule("참이슬 두 병 주세요", rules)
        assertNotNull(match)
        assertEquals("참이슬", match!!.rule.standardItem)
        assertEquals(2, match.quantity)
        val speech = VoiceScriptEngine.renderSpeech(match.rule.promptSpeech, match.quantity, match.rule.unit)
        assertEquals("참이슬 두 병이요?", speech)
    }

    @Test
    fun clarifyChoiceResponse_doesNotMisparseIyoAsTwo() {
        val match = VoiceScriptEngine.matchRule(
            "참이슬이요",
            rules,
            preferredItems = listOf("참이슬", "처음처럼", "새로", "진로")
        )
        assertNotNull(match)
        assertEquals("참이슬", match!!.rule.standardItem)
        assertEquals(1, match.quantity)
        assertEquals(false, match.hasExplicitQuantity)
    }

    @Test
    fun storeInfoQuestion_returnsDirectReply() {
        val match = VoiceScriptEngine.matchRule("화장실 어디예요?", rules)
        assertNotNull(match)
        assertEquals(LocalVoiceRule.ACTION_DIRECT_REPLY, match!!.rule.actionType)
        assertTrue(match.rule.promptSpeech.contains("화장실"))
    }
}
