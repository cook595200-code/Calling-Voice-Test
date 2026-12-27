package com.experiment.callingvoicetest

import android.content.Context
import org.json.JSONObject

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
    val matchedSynonym: String
)

/**
 * 식당 현장 핵심 표현 100가지(assets/local_phrases_100.json) 전용 로컬 1차 매처.
 * 외부 AI API를 호출하기 전에 100가지 표현 + 유사 오인식 발음을 로컬에서 0원으로 우선 매칭한다.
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
        for (kw in wakeWords) {
            result = result.replace("${kw}님", "").replace(kw, "")
        }
        return result.trim()
    }

    /**
     * 100가지 로컬 사전에서 즉시 안내(DIRECT_REPLY) 매칭 확인 (추천메뉴/화장실/와이파이 등).
     */
    fun matchDirectReply(rawText: String): LocalPhraseMatch? {
        val text = rawText.trim()
        if (text.isEmpty()) return null
        val compact = text.replace(" ", "")
        for ((syn, entry) in actionableSynonyms) {
            if (entry.actionType != ACTION_DIRECT_REPLY) continue
            if (text.contains(syn) || compact.contains(syn.replace(" ", ""))) {
                return LocalPhraseMatch(entry, 1, syn)
            }
        }
        return null
    }

    /**
     * 100가지 로컬 사전에서 주문/서비스/되묻기 품목 전체(단일 + 복합 주문) 추출.
     */
    fun matchOrdersOrServices(rawText: String): List<LocalPhraseMatch> {
        val text = rawText.trim()
        if (text.isEmpty()) return emptyList()

        data class Hit(val entry: LocalPhraseEntry, val syn: String, val start: Int, val end: Int)
        val hits = mutableListOf<Hit>()

        // 구체적 ORDER를 CLARIFY보다 우선 매칭하기 위해 먼저 ORDER, 그 다음 CLARIFY 검사
        val orderedCandidates = actionableSynonyms.filter { it.second.actionType == ACTION_ORDER } +
            actionableSynonyms.filter { it.second.actionType == ACTION_CLARIFY }

        for ((syn, entry) in orderedCandidates) {
            if (syn.isBlank()) continue
            var idx = text.indexOf(syn)
            while (idx != -1) {
                val end = idx + syn.length
                val overlaps = hits.any { it.start < end && idx < it.end }
                if (!overlaps) {
                    hits.add(Hit(entry, syn, idx, end))
                }
                idx = text.indexOf(syn, idx + 1)
            }
        }

        if (hits.isEmpty()) {
            val compactText = text.replace(" ", "")
            for ((syn, entry) in orderedCandidates) {
                val compactSyn = syn.replace(" ", "")
                if (compactSyn.isBlank()) continue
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
                    LocalPhraseMatch(h.entry, qty, h.syn)
                }
            }
            return emptyList()
        }

        hits.sortBy { it.start }
        return hits.mapIndexed { i, h ->
            val segEnd = if (i + 1 < hits.size) hits[i + 1].start else text.length
            val seg = if (h.end <= segEnd) text.substring(h.end, segEnd) else ""
            val qty = if (h.entry.isServiceOnly) 1 else (VoiceScriptEngine.parseExplicitQuantity(seg) ?: 1)
            LocalPhraseMatch(h.entry, qty, h.syn)
        }
    }

    fun findByStandardName(name: String): LocalPhraseEntry? = phrases.find { it.standardName == name }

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
            val version = root.optString("version", "v0.3-reset-100")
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
