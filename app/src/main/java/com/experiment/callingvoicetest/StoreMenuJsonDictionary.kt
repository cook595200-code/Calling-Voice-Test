package com.experiment.callingvoicetest

import android.content.Context
import org.json.JSONObject

data class StoreMenuEntry(
    val standardName: String,
    val category: String,
    val unit: String,
    val isServiceOnly: Boolean,
    val synonyms: List<String>
)

data class StoreMenuMatch(
    val standardName: String,
    val quantity: Int,
    val unit: String,
    val category: String,
    val isServiceOnly: Boolean,
    val matchedSynonym: String
)

/**
 * 매장 전용 로컬 JSON 사전(assets/store_menu_dictionary.json) 로더 및 1차 매칭기.
 * 외부 AI API 호출 없이 로컬에서 주문/서비스 품목과 수량을 즉시 추출한다.
 */
class StoreMenuJsonDictionary(
    val storeName: String,
    val dictionaryVersion: String,
    val wakeWords: List<String>,
    val wakeUpReply: String,
    val entries: List<StoreMenuEntry>
) {
    private val sortedSynonyms: List<Pair<String, StoreMenuEntry>> = entries
        .flatMap { entry ->
            val all = (entry.synonyms + entry.standardName).distinct()
            all.map { syn -> syn to entry }
        }
        .sortedByDescending { it.first.length }

    /**
     * 발화 문장에서 로컬 JSON 사전에 등록된 모든 품목과 수량을 추출한다.
     * - 긴 동의어를 먼저 매칭하여 겹치는 오매칭 방지 (예: "생맥주" > "맥주", "양념갈비" > "갈비").
     * - 공백을 제외한 매칭도 보조 지원 ("불판교체" == "불판 교체", "양념뽈살" == "양념 뽈살").
     */
    fun matchOrders(rawText: String): List<StoreMenuMatch> {
        val text = rawText.trim()
        if (text.isEmpty()) return emptyList()

        data class Hit(val entry: StoreMenuEntry, val synonym: String, val start: Int, val end: Int)
        val hits = mutableListOf<Hit>()

        for ((synonym, entry) in sortedSynonyms) {
            if (synonym.isBlank()) continue
            var idx = text.indexOf(synonym)
            while (idx != -1) {
                val end = idx + synonym.length
                val overlaps = hits.any { it.start < end && idx < it.end }
                if (!overlaps) {
                    hits.add(Hit(entry, synonym, idx, end))
                }
                idx = text.indexOf(synonym, idx + 1)
            }
        }

        // 공백 제거 정규화 보조 매칭 (예: "불판교체" vs "불판 교체", "양념 뽈살" vs "양념뽈살")
        if (hits.isEmpty()) {
            val compactText = text.replace(" ", "")
            for ((synonym, entry) in sortedSynonyms) {
                val compactSyn = synonym.replace(" ", "")
                if (compactSyn.isBlank()) continue
                val idx = compactText.indexOf(compactSyn)
                if (idx != -1) {
                    val end = idx + compactSyn.length
                    val overlaps = hits.any { it.start < end && idx < it.end }
                    if (!overlaps) {
                        hits.add(Hit(entry, synonym, idx, end))
                    }
                }
            }
            if (hits.isNotEmpty()) {
                hits.sortBy { it.start }
                return hits.mapIndexed { i, hit ->
                    val segEnd = if (i + 1 < hits.size) hits[i + 1].start else compactText.length
                    val segment = if (hit.end <= segEnd) compactText.substring(hit.end, segEnd) else ""
                    val qty = if (hit.entry.isServiceOnly) 1 else (VoiceScriptEngine.parseExplicitQuantity(segment) ?: 1)
                    StoreMenuMatch(
                        standardName = hit.entry.standardName,
                        quantity = qty,
                        unit = hit.entry.unit,
                        category = hit.entry.category,
                        isServiceOnly = hit.entry.isServiceOnly,
                        matchedSynonym = hit.synonym
                    )
                }
            }
        }

        if (hits.isEmpty()) return emptyList()

        hits.sortBy { it.start }
        return hits.mapIndexed { i, hit ->
            val segEnd = if (i + 1 < hits.size) hits[i + 1].start else text.length
            val segment = if (hit.end <= segEnd) text.substring(hit.end, segEnd) else ""
            val qty = if (hit.entry.isServiceOnly) 1 else (VoiceScriptEngine.parseExplicitQuantity(segment) ?: 1)
            StoreMenuMatch(
                standardName = hit.entry.standardName,
                quantity = qty,
                unit = hit.entry.unit,
                category = hit.entry.category,
                isServiceOnly = hit.entry.isServiceOnly,
                matchedSynonym = hit.synonym
            )
        }
    }

    fun findEntry(standardName: String): StoreMenuEntry? {
        return entries.find { it.standardName == standardName }
    }

    fun formatConfirmSpeech(matches: List<StoreMenuMatch>): String {
        val summary = matches.joinToString(", ") { match ->
            when {
                match.isServiceOnly -> match.standardName
                match.category == "REFILL" -> "${match.standardName} 리필"
                match.unit.isNotBlank() -> "${match.standardName} ${VoiceScriptEngine.formatQtyText(match.quantity, match.unit)}"
                else -> "${match.standardName} ${match.quantity}개"
            }
        }
        return "$summary 맞습니까?"
    }

    companion object {
        const val ASSET_FILE_NAME = "store_menu_dictionary.json"

        fun loadFromAssets(context: Context): StoreMenuJsonDictionary {
            return try {
                val jsonText = context.assets.open(ASSET_FILE_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
                fromJson(jsonText)
            } catch (e: Exception) {
                e.printStackTrace()
                emptyFallback()
            }
        }

        fun fromJson(jsonText: String): StoreMenuJsonDictionary {
            val root = JSONObject(jsonText)
            val storeName = root.optString("storeName", "고기처럼 0819")
            val version = root.optString("dictionaryVersion", "0.2-fix-loop")
            val wakeUpReply = root.optString("wakeUpReply", "예, 말씀하세요")

            val wakeWordsArr = root.optJSONArray("wakeWords")
            val wakeWords = mutableListOf<String>()
            if (wakeWordsArr != null) {
                for (i in 0 until wakeWordsArr.length()) {
                    val w = wakeWordsArr.optString(i).trim()
                    if (w.isNotEmpty()) wakeWords.add(w)
                }
            }
            if (wakeWords.isEmpty()) {
                wakeWords.addAll(listOf("사장님", "사장", "사잔", "사정"))
            }

            val itemsArr = root.optJSONArray("items")
            val entries = mutableListOf<StoreMenuEntry>()
            if (itemsArr != null) {
                for (i in 0 until itemsArr.length()) {
                    val obj = itemsArr.getJSONObject(i)
                    val synArr = obj.optJSONArray("synonyms")
                    val synonyms = mutableListOf<String>()
                    if (synArr != null) {
                        for (j in 0 until synArr.length()) {
                            val s = synArr.optString(j).trim()
                            if (s.isNotEmpty()) synonyms.add(s)
                        }
                    }
                    entries.add(
                        StoreMenuEntry(
                            standardName = obj.getString("standardName"),
                            category = obj.optString("category", "MEAL"),
                            unit = obj.optString("unit", "개"),
                            isServiceOnly = obj.optBoolean("isServiceOnly", false),
                            synonyms = synonyms
                        )
                    )
                }
            }

            return StoreMenuJsonDictionary(
                storeName = storeName,
                dictionaryVersion = version,
                wakeWords = wakeWords,
                wakeUpReply = wakeUpReply,
                entries = entries
            )
        }

        fun emptyFallback(): StoreMenuJsonDictionary {
            return StoreMenuJsonDictionary(
                storeName = "고기처럼 0819",
                dictionaryVersion = "fallback",
                wakeWords = listOf("사장님", "사장", "사잔", "사정"),
                wakeUpReply = "예, 말씀하세요",
                entries = emptyList()
            )
        }
    }
}
