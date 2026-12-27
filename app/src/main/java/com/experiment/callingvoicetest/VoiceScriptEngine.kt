package com.experiment.callingvoicetest

import java.util.regex.Pattern

data class MatchedVoiceRule(
    val rule: LocalVoiceRule,
    val matchedPattern: String,
    val quantity: Int,
    val hasExplicitQuantity: Boolean
)

/**
 * 태블릿 로컬 음성 사전(110+ 발화 규칙)을 기반으로
 * 손님 발화를 매칭하고, 수량을 추출하며, 자연스러운 한국어 되묻기/확인/완료 문장을 생성하는 엔진.
 */
object VoiceScriptEngine {

    private val NUMERIC_QTY_PATTERN = Pattern.compile("(\\d+)\\s*(인분|개|병|잔|캔|그릇|접시|장|통|번|명|컵|세트)?")
    private val KOREAN_UNIT_QTY_PATTERN = Pattern.compile("(한|두|세|네|다섯|여섯|일곱|여덟|아홉|열|일|이|삼|사|오|육|칠|팔|구|십)\\s*(인분|개|병|잔|캔|그릇|접시|장|통|번|명|컵|세트)")
    private val KOREAN_STANDALONE_QTY_PATTERN = Pattern.compile("(하나|둘|셋|넷|다섯|여섯|일곱|여덟|아홉)(?=\\s|$|[가-힣]*요)")

    private val KOREAN_NUMBER_MAP = mapOf(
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

    /**
     * 문장 조각에서 명시적인 수량만 안전하게 추출합니다.
     * ("참이슬이요"의 "이", "사이다"의 "사", "열무국수"의 "열" 등을 숫자로 오인하지 않도록 단위/어절 경계 검사)
     */
    fun parseExplicitQuantity(segment: String): Int? {
        if (segment.isBlank()) return null

        val unitMatcher = KOREAN_UNIT_QTY_PATTERN.matcher(segment)
        if (unitMatcher.find()) {
            val word = unitMatcher.group(1)
            val parsed = KOREAN_NUMBER_MAP[word]
            if (parsed != null) return parsed
        }

        val numMatcher = NUMERIC_QTY_PATTERN.matcher(segment)
        if (numMatcher.find()) {
            val num = numMatcher.group(1)?.toIntOrNull()
            if (num != null && num in 1..50) return num
        }

        val standaloneMatcher = KOREAN_STANDALONE_QTY_PATTERN.matcher(segment)
        if (standaloneMatcher.find()) {
            val word = standaloneMatcher.group(1)
            val parsed = KOREAN_NUMBER_MAP[word]
            if (parsed != null) return parsed
        }

        return null
    }

    /**
     * 로컬 규칙 목록에서 가장 정확하게 일치하는 규칙을 찾습니다.
     * - preferredItems가 주어지면(되묻기 응답 단계) 해당 후보 품목과 일치하는 규칙을 최우선 매칭합니다.
     * - 일반 단계에서는 구체적 품목/응답(CONFIRM/DIRECT_REPLY)을 모호한 되묻기(CLARIFY)보다 우선합니다.
     */
    fun matchRule(
        rawText: String,
        rules: List<LocalVoiceRule>,
        preferredItems: List<String>? = null
    ): MatchedVoiceRule? {
        val text = rawText.trim()
        if (text.isEmpty()) return null

        if (!preferredItems.isNullOrEmpty()) {
            val preferredRules = rules.filter { rule ->
                preferredItems.any { candidate ->
                    candidate.equals(rule.standardItem, ignoreCase = true)
                }
            }
            findLongestMatch(text, preferredRules)?.let { return it }
        }

        val specificRules = rules.filter { it.actionType != LocalVoiceRule.ACTION_CLARIFY }
        findLongestMatch(text, specificRules)?.let { return it }

        val clarifyRules = rules.filter { it.actionType == LocalVoiceRule.ACTION_CLARIFY }
        return findLongestMatch(text, clarifyRules)
    }

    private fun findLongestMatch(text: String, rules: List<LocalVoiceRule>): MatchedVoiceRule? {
        val candidates = mutableListOf<Triple<String, LocalVoiceRule, Int>>()
        val normalizedNoSpace = text.replace(" ", "")

        for (rule in rules) {
            for (pattern in rule.patternList()) {
                val idx = text.indexOf(pattern)
                if (idx != -1) {
                    candidates.add(Triple(pattern, rule, idx))
                } else {
                    val patternNoSpace = pattern.replace(" ", "")
                    if (patternNoSpace.isNotEmpty() && normalizedNoSpace.contains(patternNoSpace)) {
                        candidates.add(Triple(pattern, rule, 0))
                    }
                }
            }
        }

        val best = candidates.maxByOrNull { it.first.length } ?: return null
        val (pattern, rule, matchIdx) = best

        val afterSegment = if (matchIdx + pattern.length <= text.length) {
            text.substring(matchIdx + pattern.length)
        } else {
            ""
        }
        val beforeSegment = if (matchIdx > 0 && matchIdx <= text.length) {
            text.substring(0, matchIdx)
        } else {
            ""
        }

        val explicitQty = parseExplicitQuantity(afterSegment)
            ?: parseExplicitQuantity(pattern)
            ?: parseExplicitQuantity(beforeSegment)

        return MatchedVoiceRule(
            rule = rule,
            matchedPattern = pattern,
            quantity = explicitQty ?: 1,
            hasExplicitQuantity = explicitQty != null
        )
    }

    /**
     * 수량과 단위를 자연스러운 한국어 수량 표현으로 변환합니다.
     * 예: (1, "병") -> "하나", (2, "병") -> "두 병", (2, "인분") -> "2인분"
     */
    fun formatQtyText(qty: Int, unit: String): String {
        if (unit == "인분") {
            return "${qty}인분"
        }
        if (qty == 1) {
            return "하나"
        }
        val effectiveUnit = if (unit.isNotBlank()) unit else "개"
        val koreanNum = when (qty) {
            2 -> "두"
            3 -> "세"
            4 -> "네"
            5 -> "다섯"
            else -> qty.toString()
        }
        return if (qty in 2..5) "$koreanNum $effectiveUnit" else "${qty}$effectiveUnit"
    }

    /**
     * 끝소리 받침 여부에 따라 "요" / "이요"를 자연스럽게 붙입니다.
     * 예: "하나" -> "하나요", "두 병" -> "두 병이요", "2인분" -> "2인분이요"
     */
    fun formatQtySay(qty: Int, unit: String): String {
        val qtyText = formatQtyText(qty, unit)
        return appendYoParticle(qtyText)
    }

    fun appendYoParticle(phrase: String): String {
        val trimmed = phrase.trim()
        if (trimmed.isEmpty()) return "요"
        val lastChar = trimmed.last()
        val hasBatchim = when {
            lastChar in '\uAC00'..'\uD7A3' -> (lastChar.code - 0xAC00) % 28 != 0
            lastChar in listOf('0', '1', '3', '6', '7', '8') -> true
            else -> false
        }
        return if (hasBatchim) "${trimmed}이요" else "${trimmed}요"
    }

    /**
     * 규칙 템플릿의 플레이스홀더({qty}, {qty_text}, {qty_say})를 실제 문장으로 치환합니다.
     */
    fun renderSpeech(template: String, qty: Int, unit: String): String {
        if (template.isBlank()) return ""
        return template
            .replace("{qty_say}", formatQtySay(qty, unit))
            .replace("{qty_text}", formatQtyText(qty, unit))
            .replace("{qty}", qty.toString())
    }
}
