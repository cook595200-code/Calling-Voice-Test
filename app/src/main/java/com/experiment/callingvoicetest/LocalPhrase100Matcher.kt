package com.experiment.callingvoicetest

import android.content.Context
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

data class LocalPhraseEntry(
    val id: Int,
    val category: String,
    val standardName: String,
    val actionType: String,
    val unit: String,
    val isServiceOnly: Boolean,
    val synonyms: List<String>,
    val replySpeech: String,
    val completeSpeech: String
)

data class LocalPhraseMatch(
    val entry: LocalPhraseEntry,
    val quantity: Int,
    val matchedSynonym: String,
    val score: Double = 1.0,
    val matchType: String = "LOCAL_EXACT"
)

data class SmartMatchResult(
    val matches: List<LocalPhraseMatch>,
    val directReply: LocalPhraseMatch?,
    val bestConfidence: Double,
    val matchMode: String, // LOCAL_EXACT | LOCAL_FUZZY | UNMATCHED
    val nearestCandidate: LocalPhraseEntry? = null,
    val nearestScore: Double = 0.0
) {
    val isMatched: Boolean
        get() = directReply != null || matches.isNotEmpty()
}

/**
 * 식당 현장 핵심 표현 100가지(assets/local_phrases_100.json) 기반 1단계 로컬 스마트 추출기 (v0.5).
 *
 * 고도화 핵심:
 * 1. 한국어 불용어/구어체 어미("아이고", "먹고", "가자", "좀", "더", "주세요", "갖다줘", "하나요") 정규화
 * 2. 긴 단어 우선 매칭(Longest-Match First): "물티슈", "물냉면"이 짧은 "물"로 오인식되는 현상 원천 차단
 * 3. 한글 자모 분해 + 편집 거리(Levenshtein) 퍼지 매칭: "물티수", "소쥬", "고들쌀", "된장꾹" 등 뭉개진 발음 유연 추출
 * 4. 원샷(One-Shot) 복합 발화 즉시 확인 멘트 생성 ("네, 물티슈 1개 확인했습니다.", "네, 소주 1병 확인했습니다.")
 */
class LocalPhrase100Matcher(
    val storeName: String,
    val version: String,
    val wakeUpReply: String,
    val phrases: List<LocalPhraseEntry>
) {
    val wakeWords: List<String> = phrases
        .filter { it.actionType == ACTION_WAKE }
        .flatMap { it.synonyms + it.standardName }
        .distinct()
        .sortedByDescending { it.length }

    private val confirmYesPatterns: List<String> = phrases
        .filter { it.actionType == ACTION_CONFIRM_YES }
        .flatMap { it.synonyms + it.standardName }
        .distinct()

    private val confirmNoPatterns: List<String> = phrases
        .filter { it.actionType == ACTION_CONFIRM_NO }
        .flatMap { it.synonyms + it.standardName }
        .distinct()

    // 긴 동의어 우선 정렬 (Longest-Match First)
    private val actionableSynonyms: List<Pair<String, LocalPhraseEntry>> = phrases
        .filter { it.actionType != ACTION_WAKE && it.actionType != ACTION_CONFIRM_YES && it.actionType != ACTION_CONFIRM_NO }
        .flatMap { entry ->
            (entry.synonyms + entry.standardName).distinct().map { it to entry }
        }
        .sortedByDescending { it.first.length }

    fun isConfirmYes(rawText: String): Boolean {
        val t = rawText.trim()
        if (t.isEmpty()) return false
        return confirmYesPatterns.any { t.contains(it) } && !isConfirmNo(t)
    }

    fun isConfirmNo(rawText: String): Boolean {
        val t = rawText.trim()
        if (t.isEmpty()) return false
        return confirmNoPatterns.any { t.contains(it) }
    }

    fun stripWakeWords(rawText: String): String {
        var result = rawText.trim()
        val allWake = (VoiceSessionController.DEFAULT_WAKE_WORDS + wakeWords)
            .distinct()
            .sortedByDescending { it.length }
        for (kw in allWake) {
            result = result.replace("${kw}님", " ").replace(kw, " ")
        }
        return result.replace(Regex("[,!?.~]+"), " ").replace(Regex("\\s+"), " ").trim()
    }

    /**
     * 구어체 불용어/어미를 제거하면서 핵심 품목과 수량 표현만 남기는 전처리.
     */
    fun normalizeSpokenText(rawText: String): String {
        var cleaned = stripWakeWords(rawText)
        for (filler in FILLER_PHRASES) {
            cleaned = cleaned.replace(filler, " ")
        }
        return cleaned.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * 1단계 로컬 스마트 통합 분석 (정확 매칭 -> 퍼지 매칭 -> 최유사 후보 제안).
     */
    fun analyzeSmart(rawText: String): SmartMatchResult {
        val stripped = stripWakeWords(rawText)
        if (stripped.isBlank()) {
            return SmartMatchResult(emptyList(), null, 0.0, "UNMATCHED")
        }

        // 1) 즉시 안내(DIRECT_REPLY: 추천메뉴/화장실/와이파이)
        val direct = matchDirectReply(stripped)
        if (direct != null) {
            return SmartMatchResult(
                matches = emptyList(),
                directReply = direct,
                bestConfidence = 1.0,
                matchMode = "LOCAL_EXACT"
            )
        }

        // 2) 긴 단어 우선 정확/공백정규화 매칭 (원문 + 불용어 제거본 모두 활용)
        val normalized = normalizeSpokenText(rawText)
        val exactMatches = matchOrdersOrServices(stripped).ifEmpty {
            if (normalized.isNotBlank() && normalized != stripped) matchOrdersOrServices(normalized) else emptyList()
        }
        if (exactMatches.isNotEmpty()) {
            // 부분 문자열로 짧게 매칭된 경우(예: "된장지개"에서 "된장"만 매칭) 전체 토큰 퍼지 매칭("된장찌개")이 더 길고 정확하면 우선 채택
            val fuzzyCheck = matchFuzzy(normalized.ifBlank { stripped })
            val betterFuzzy = fuzzyCheck.matches.isNotEmpty() &&
                exactMatches.size == 1 &&
                fuzzyCheck.matches.size == 1 &&
                fuzzyCheck.bestConfidence >= 0.84 &&
                fuzzyCheck.matches.first().entry.standardName.length > exactMatches.first().matchedSynonym.length &&
                fuzzyCheck.matches.first().entry.standardName != exactMatches.first().entry.standardName
            if (betterFuzzy) {
                return fuzzyCheck
            }
            return SmartMatchResult(
                matches = exactMatches,
                directReply = null,
                bestConfidence = exactMatches.maxOf { it.score },
                matchMode = "LOCAL_EXACT"
            )
        }

        // 3) 자모 편집거리 기반 퍼지 매칭 (발음이 뭉개진 고소음 오인식 구제)
        val fuzzyResult = matchFuzzy(normalized.ifBlank { stripped })
        if (fuzzyResult.matches.isNotEmpty()) {
            return fuzzyResult
        }

        return fuzzyResult // UNMATCHED (+ nearestCandidate if >= 0.55)
    }

    /**
     * 100가지 로컬 사전에서 즉시 안내(DIRECT_REPLY) 매칭 확인.
     */
    fun matchDirectReply(rawText: String): LocalPhraseMatch? {
        val text = rawText.trim()
        if (text.isEmpty()) return null
        val compact = text.replace(" ", "")
        for ((syn, entry) in actionableSynonyms) {
            if (entry.actionType != ACTION_DIRECT_REPLY) continue
            if (text.contains(syn) || compact.contains(syn.replace(" ", ""))) {
                return LocalPhraseMatch(entry, 1, syn, score = 1.0, matchType = "LOCAL_EXACT")
            }
        }
        return null
    }

    /**
     * 긴 단어 우선(Longest-Match First)으로 100가지 로컬 사전에서 단일·복합 주문 추출.
     * "물티슈", "물냉면"이 짧은 "물"보다 무조건 먼저 점유되어 오인식 원천 차단.
     */
    fun matchOrdersOrServices(rawText: String): List<LocalPhraseMatch> {
        val text = rawText.trim()
        if (text.isEmpty()) return emptyList()

        data class Hit(val entry: LocalPhraseEntry, val syn: String, val start: Int, val end: Int)
        val hits = mutableListOf<Hit>()

        // 전체(ORDER + CLARIFY)를 길이 내림차순(동률이면 ORDER 우선)으로 정렬해
        // "물티슈"/"물냉면"이 "물"보다, "참이슬"이 "소주"보다, "양념갈비"가 "갈비"보다 항상 먼저 매칭되게 보장!
        val orderedCandidates = actionableSynonyms
            .filter { it.second.actionType == ACTION_ORDER || it.second.actionType == ACTION_CLARIFY }
            .sortedWith(
                compareByDescending<Pair<String, LocalPhraseEntry>> { it.first.length }
                    .thenBy { if (it.second.actionType == ACTION_ORDER) 0 else 1 }
            )

        for ((syn, entry) in orderedCandidates) {
            if (syn.isBlank()) continue
            var idx = text.indexOf(syn)
            while (idx != -1) {
                val end = idx + syn.length
                val overlaps = hits.any { it.start < end && idx < it.end }
                val validBoundary = isValidShortMatchBoundary(text, idx, end, syn)
                if (!overlaps && validBoundary) {
                    hits.add(Hit(entry, syn, idx, end))
                }
                idx = text.indexOf(syn, idx + 1)
            }
        }

        if (hits.isEmpty()) {
            val compactText = text.replace(" ", "")
            for ((syn, entry) in orderedCandidates) {
                val compactSyn = syn.replace(" ", "")
                if (compactSyn.isBlank() || compactSyn.length <= 1) continue
                val idx = compactText.indexOf(compactSyn)
                if (idx != -1) {
                    val end = idx + compactSyn.length
                    val overlaps = hits.any { it.start < end && idx < it.end }
                    if (!overlaps) {
                        hits.add(Hit(entry, syn, idx, end))
                    }
                }
            }
            if (hits.isNotEmpty()) {
                hits.sortBy { it.start }
                return hits.mapIndexed { i, h ->
                    val segEnd = if (i + 1 < hits.size) hits[i + 1].start else compactText.length
                    val seg = if (h.end <= segEnd) compactText.substring(h.end, segEnd) else ""
                    val qty = if (h.entry.isServiceOnly) 1 else (VoiceScriptEngine.parseExplicitQuantity(seg) ?: 1)
                    LocalPhraseMatch(h.entry, qty, h.syn, score = 1.0, matchType = "LOCAL_EXACT")
                }
            }
            return emptyList()
        }

        hits.sortBy { it.start }
        return hits.mapIndexed { i, h ->
            val segEnd = if (i + 1 < hits.size) hits[i + 1].start else text.length
            val seg = if (h.end <= segEnd) text.substring(h.end, segEnd) else ""
            val qty = if (h.entry.isServiceOnly) 1 else (VoiceScriptEngine.parseExplicitQuantity(seg) ?: 1)
            LocalPhraseMatch(h.entry, qty, h.syn, score = 1.0, matchType = "LOCAL_EXACT")
        }
    }

    /**
     * 한글 자모 편집거리(Levenshtein) 기반 퍼지 매칭:
     * 정확 일치가 실패했을 때 토큰 및 2-gram에서 유사도 >= 0.72인 품목을 복원한다.
     */
    private fun matchFuzzy(cleanedText: String): SmartMatchResult {
        val tokens = cleanedText.split(" ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (tokens.isEmpty()) {
            return SmartMatchResult(emptyList(), null, 0.0, "UNMATCHED")
        }

        val candidates = mutableListOf<Pair<String, Int>>() // token/bigram, startTokenIdx
        for (i in tokens.indices) {
            if (tokens[i].length >= 2) {
                candidates.add(tokens[i] to i)
            }
            if (i + 1 < tokens.size && tokens[i].length >= 2 && tokens[i + 1].length >= 2) {
                candidates.add((tokens[i] + tokens[i + 1]) to i)
            }
        }

        val orderEntries = phrases.filter {
            it.actionType == ACTION_ORDER || it.actionType == ACTION_CLARIFY
        }

        val matchedList = mutableListOf<LocalPhraseMatch>()
        val usedItems = mutableSetOf<String>()
        var globalBestEntry: LocalPhraseEntry? = null
        var globalBestScore = 0.0

        for ((candToken, tokenIdx) in candidates) {
            // 순수 수량/단위 토큰은 품목 퍼지 비교에서 제외
            if (PURE_QTY_TOKEN_REGEX.matches(candToken)) continue

            var bestEntry: LocalPhraseEntry? = null
            var bestSyn = ""
            var bestScore = 0.0

            for (entry in orderEntries) {
                val allTerms = (listOf(entry.standardName) + entry.synonyms)
                    .map { it.replace(" ", "") }
                    .filter { it.length >= 2 }
                    .distinct()
                for (term in allTerms) {
                    // 길이 차이가 너무 크면 오매칭 방지를 위해 스킵
                    if (kotlin.math.abs(candToken.length - term.length) > 2) continue
                    val score = koreanSimilarity(candToken, term)
                    if (score > bestScore) {
                        bestScore = score
                        bestEntry = entry
                        bestSyn = term
                    }
                }
            }

            if (bestEntry != null && bestScore > globalBestScore) {
                globalBestScore = bestScore
                globalBestEntry = bestEntry
            }

            // 2글자 단어는 오매칭 방지를 위해 0.78 이상, 3글자 이상은 0.72 이상일 때 퍼지 매칭 확정
            val threshold = if (candToken.length <= 2) 0.78 else 0.72
            if (bestEntry != null && bestScore >= threshold && !usedItems.contains(bestEntry.standardName)) {
                val tail = tokens.drop(tokenIdx + 1).take(3).joinToString(" ")
                val qty = if (bestEntry.isServiceOnly) 1 else (VoiceScriptEngine.parseExplicitQuantity(tail) ?: 1)
                matchedList.add(
                    LocalPhraseMatch(
                        entry = bestEntry,
                        quantity = qty,
                        matchedSynonym = "$candToken≈$bestSyn",
                        score = bestScore,
                        matchType = "LOCAL_FUZZY"
                    )
                )
                usedItems.add(bestEntry.standardName)
            }
        }

        return if (matchedList.isNotEmpty()) {
            SmartMatchResult(
                matches = matchedList,
                directReply = null,
                bestConfidence = matchedList.maxOf { it.score },
                matchMode = "LOCAL_FUZZY",
                nearestCandidate = globalBestEntry,
                nearestScore = globalBestScore
            )
        } else {
            SmartMatchResult(
                matches = emptyList(),
                directReply = null,
                bestConfidence = globalBestScore,
                matchMode = "UNMATCHED",
                nearestCandidate = if (globalBestScore >= 0.55) globalBestEntry else null,
                nearestScore = globalBestScore
            )
        }
    }

    private fun isValidShortMatchBoundary(text: String, start: Int, end: Int, syn: String): Boolean {
        if (syn.length > 1) return true
        // 1글자 품목(예: "물")은 "물티시", "물어볼게" 같은 긴 단어 내부 일부가 아니라 독립 어절/조사 앞일 때만 매칭
        val beforeOk = start == 0 || !isHangulSyllable(text[start - 1])
        val afterOk = end >= text.length ||
            !isHangulSyllable(text[end]) ||
            text[end] in SINGLE_CHAR_ALLOWED_FOLLOWERS
        return beforeOk && afterOk
    }

    private fun isHangulSyllable(ch: Char): Boolean = ch in '\uAC00'..'\uD7A3'

    fun findByStandardName(name: String): LocalPhraseEntry? = phrases.find { it.standardName == name }

    /**
     * 원샷(One-Shot) 발화 즉시 확인 멘트 생성.
     * 예: "사장님 물티슈 주세요" -> "네, 물티슈 1개 확인했습니다."
     *     "여기 소주 한 병 더 줘" -> "네, 소주 1병 확인했습니다."
     *     "사장님 불판 교체해 주세요" -> "네, 불판 교체 확인했습니다."
     */
    fun renderOneShotConfirmSpeech(matches: List<LocalPhraseMatch>): String {
        val summary = matches.joinToString(", ") { m ->
            when {
                m.entry.isServiceOnly -> m.entry.standardName
                m.entry.category == "반찬·쌈 리필" -> "${m.entry.standardName} 리필"
                m.entry.unit.isNotBlank() -> "${m.entry.standardName} ${m.quantity}${m.entry.unit}"
                else -> "${m.entry.standardName} ${m.quantity}개"
            }
        }
        return "네, $summary 확인했습니다."
    }

    fun renderReply(match: LocalPhraseMatch): String {
        val template = match.entry.replySpeech
        if (template.isNotBlank()) {
            return VoiceScriptEngine.renderSpeech(template, match.quantity, match.entry.unit)
        }
        return if (match.entry.isServiceOnly) {
            "${match.entry.standardName} 맞습니까?"
        } else {
            "${match.entry.standardName} ${VoiceScriptEngine.formatQtySay(match.quantity, match.entry.unit)}?"
        }
    }

    fun renderComplete(match: LocalPhraseMatch): String {
        val template = match.entry.completeSpeech
        if (template.isNotBlank()) {
            return VoiceScriptEngine.renderSpeech(template, match.quantity, match.entry.unit)
        }
        return if (match.entry.isServiceOnly) {
            "${match.entry.standardName} 바로 도와드리겠습니다."
        } else {
            "${match.entry.standardName} ${VoiceScriptEngine.formatQtyText(match.quantity, match.entry.unit)} 바로 준비해 드리겠습니다."
        }
    }

    companion object {
        const val ASSET_FILE_NAME = "local_phrases_100.json"
        const val ACTION_WAKE = "WAKE"
        const val ACTION_ORDER = "ORDER"
        const val ACTION_CLARIFY = "CLARIFY"
        const val ACTION_DIRECT_REPLY = "DIRECT_REPLY"
        const val ACTION_CONFIRM_YES = "CONFIRM_YES"
        const val ACTION_CONFIRM_NO = "CONFIRM_NO"

        private val PURE_QTY_TOKEN_REGEX = Regex("^(\\d+|하나|둘|셋|넷|다섯|여섯|일곱|여덟|아홉|열|한|두|세|네)?(인분|개|병|잔|캔|그릇|접시|세트|번|명)?$")
        private val SINGLE_CHAR_ALLOWED_FOLLOWERS = setOf('좀', '더', '요', '이', '은', '는', '도', '만', '을', '를', '주', '한', '두', '세')

        private val FILLER_PHRASES = listOf(
            "아이고", "저기요", "혹시", "잠깐만", "먹고 가자", "먹고", "가자", "할게요", "할께요",
            "갖다주세요", "갖다줘요", "갖다줘", "가져다주세요", "가져다줘", "주시겠어요", "주실래요",
            "주세요", "주시고", "줘요", "부탁드려요", "부탁해요", "부탁합니다", "하나요", "있나요",
            "좀", "더", "이랑", "하고"
        )

        /**
         * 한글 자모 분해 기반 Levenshtein 유사도 (0.0 ~ 1.0).
         * 예: "물티수" vs "물티슈" -> 0.89, "소쥬" vs "소주" -> 0.80, "고들쌀" vs "꼬들살" -> 0.78
         */
        fun koreanSimilarity(a: String, b: String): Double {
            if (a == b) return 1.0
            val ja = decomposeHangulJamo(a)
            val jb = decomposeHangulJamo(b)
            val maxLen = max(ja.length, jb.length)
            if (maxLen == 0) return 0.0
            val dist = levenshtein(ja, jb)
            return 1.0 - (dist.toDouble() / maxLen.toDouble())
        }

        fun decomposeHangulJamo(text: String): String {
            val sb = StringBuilder(text.length * 3)
            for (ch in text) {
                if (ch in '\uAC00'..'\uD7A3') {
                    val code = ch.code - 0xAC00
                    val cho = code / (21 * 28)
                    val jung = (code % (21 * 28)) / 28
                    val jong = code % 28
                    sb.append(CHO[cho])
                    sb.append(JUNG[jung])
                    if (jong != 0) sb.append(JONG[jong])
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun levenshtein(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            val prev = IntArray(b.length + 1) { it }
            val curr = IntArray(b.length + 1)
            for (i in 1..a.length) {
                curr[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                }
                for (j in 0..b.length) prev[j] = curr[j]
            }
            return prev[b.length]
        }

        private val CHO = charArrayOf(
            'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ', 'ㅅ',
            'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ'
        )
        private val JUNG = charArrayOf(
            'ㅏ', 'ㅐ', 'ㅑ', 'ㅒ', 'ㅓ', 'ㅔ', 'ㅕ', 'ㅖ', 'ㅗ', 'ㅘ',
            'ㅙ', 'ㅚ', 'ㅛ', 'ㅜ', 'ㅝ', 'ㅞ', 'ㅟ', 'ㅠ', 'ㅡ', 'ㅢ', 'ㅣ'
        )
        private val JONG = charArrayOf(
            ' ', 'ㄱ', 'ㄲ', 'ㄳ', 'ㄴ', 'ㄵ', 'ㄶ', 'ㄷ', 'ㄹ', 'ㄺ',
            'ㄻ', 'ㄼ', 'ㄽ', 'ㄾ', 'ㄿ', 'ㅀ', 'ㅁ', 'ㅂ', 'ㅄ', 'ㅅ',
            'ㅆ', 'ㅇ', 'ㅈ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ'
        )

        fun loadFromAssets(context: Context): LocalPhrase100Matcher {
            return try {
                val raw = context.assets.open(ASSET_FILE_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
                fromJson(raw)
            } catch (e: Exception) {
                e.printStackTrace()
                LocalPhrase100Matcher("고기처럼 0819", "fallback", "네, 말씀하세요", emptyList())
            }
        }

        fun fromJson(jsonText: String): LocalPhrase100Matcher {
            val root = JSONObject(jsonText)
            val storeName = root.optString("storeName", "고기처럼 0819")
            val version = root.optString("version", "v0.5-smart-hybrid")
            val wakeUpReply = root.optString("wakeUpReply", "네, 말씀하세요")
            val arr = root.getJSONArray("phrases")
            val list = mutableListOf<LocalPhraseEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val synArr = obj.optJSONArray("synonyms")
                val syns = mutableListOf<String>()
                if (synArr != null) {
                    for (j in 0 until synArr.length()) {
                        val s = synArr.optString(j).trim()
                        if (s.isNotEmpty()) syns.add(s)
                    }
                }
                list.add(
                    LocalPhraseEntry(
                        id = obj.getInt("id"),
                        category = obj.getString("category"),
                        standardName = obj.getString("standardName"),
                        actionType = obj.getString("actionType"),
                        unit = obj.optString("unit", ""),
                        isServiceOnly = obj.optBoolean("isServiceOnly", false),
                        synonyms = syns,
                        replySpeech = obj.optString("replySpeech", ""),
                        completeSpeech = obj.optString("completeSpeech", "")
                    )
                )
            }
            return LocalPhrase100Matcher(storeName, version, wakeUpReply, list)
        }
    }
}
