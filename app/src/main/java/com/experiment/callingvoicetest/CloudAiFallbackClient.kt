package com.experiment.callingvoicetest

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class CloudAiParsedResponse(
    val usedCloudAi: Boolean,
    val success: Boolean,
    val item: String,
    val quantity: Int,
    val requestNote: String,
    val confirmSpeech: String,
    val reason: String
)

/**
 * 2단계 클라우드 경량 AI Fallback 추상 인터페이스 (Gemini Flash 등 교체 가능).
 */
interface CloudAiFallbackClient {
    fun isConfigured(): Boolean
    fun interpret(
        userSpeech: String,
        tableNo: String,
        nearestLocalHint: String? = null
    ): CloudAiParsedResponse
}

/**
 * Gemini 2.0 Flash 기반 경량 JSON 해석 클라이언트.
 *
 * API 키 로드 우선순위 (Git 시크릿 보호):
 * 1) SharedPreferences ("gemini_api_key")
 * 2) BuildConfig.GEMINI_API_KEY (루트 `.env` 또는 `local.properties`의 `GEMINI_API_KEY=...`에서 빌드 시 자동 주입, Git 미포함)
 *
 * API 키가 비어 있거나 오프라인일 때도 절대 크래시하지 않고,
 * 1단계 최유사 후보 재확인 멘트 또는 정중한 직원 확인 안내를 반환한다.
 */
class GeminiCloudAiFallbackClient(
    private val apiKey: String,
    private val model: String = DEFAULT_MODEL
) : CloudAiFallbackClient {

    override fun isConfigured(): Boolean = apiKey.isNotBlank()

    override fun interpret(
        userSpeech: String,
        tableNo: String,
        nearestLocalHint: String?
    ): CloudAiParsedResponse {
        if (!isConfigured()) {
            val safeSpeech = if (!nearestLocalHint.isNullOrBlank()) {
                "혹시 ${nearestLocalHint} 말씀하셨나요? 다시 한 번 말씀해 주세요."
            } else {
                DEFAULT_SAFE_REPLY
            }
            return CloudAiParsedResponse(
                usedCloudAi = false,
                success = false,
                item = nearestLocalHint ?: "",
                quantity = 1,
                requestNote = userSpeech,
                confirmSpeech = safeSpeech,
                reason = "GEMINI_API_KEY_NOT_SET"
            )
        }

        var conn: HttpURLConnection? = null
        return try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 6000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val payload = buildGeminiPayload(userSpeech, tableNo)
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }

            if (status in 200..299) {
                parseGeminiJsonResponse(body, userSpeech)
            } else {
                CloudAiParsedResponse(
                    usedCloudAi = true,
                    success = false,
                    item = nearestLocalHint ?: "",
                    quantity = 1,
                    requestNote = userSpeech,
                    confirmSpeech = DEFAULT_SAFE_REPLY,
                    reason = "GEMINI_HTTP_$status"
                )
            }
        } catch (e: Exception) {
            CloudAiParsedResponse(
                usedCloudAi = true,
                success = false,
                item = nearestLocalHint ?: "",
                quantity = 1,
                requestNote = userSpeech,
                confirmSpeech = DEFAULT_SAFE_REPLY,
                reason = "GEMINI_NETWORK_ERROR:${e.javaClass.simpleName}"
            )
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        const val PREF_GEMINI_API_KEY = "gemini_api_key"
        const val PREF_GEMINI_MODEL = "gemini_model"
        const val DEFAULT_MODEL = "gemini-2.0-flash"
        const val DEFAULT_SAFE_REPLY = "죄송합니다. 정확히 확인이 필요한 요청입니다. 직원이 바로 확인해 드리겠습니다."

        fun fromPreferences(prefs: SharedPreferences, buildConfigKey: String = ""): GeminiCloudAiFallbackClient {
            val prefKey = prefs.getString(PREF_GEMINI_API_KEY, "")?.trim().orEmpty()
            val effectiveKey = prefKey.ifBlank { buildConfigKey.trim() }
            val model = prefs.getString(PREF_GEMINI_MODEL, DEFAULT_MODEL)?.trim().orEmpty().ifBlank { DEFAULT_MODEL }
            return GeminiCloudAiFallbackClient(effectiveKey, model)
        }

        fun buildGeminiPayload(userSpeech: String, tableNo: String): JSONObject {
            val prompt = """
                당신은 고깃집 '고기처럼 0819'의 테이블 음성 주문 해석 AI입니다.
                손님 발화를 아래 JSON 형식으로만 답하세요(마크다운 금지):
                {"품목":"표준 품목명 또는 빈문자열","수량":1,"요청사항":"핵심 요청 요약","짧은확인멘트":"한국어 존댓말 1문장 확인 멘트"}
                대표 메뉴: 모둠구이, 꼬들살, 뽈항정, 양념뽈살, 관자살, 삼겹살, 목살, 항정살, 가브리살, 생갈비, 양념갈비, 공깃밥, 된장찌개, 된장국, 계란찜, 물냉면, 비빔냉면, 볶음밥, 소주, 맥주, 불판 교체, 숯 추가, 물티슈, 앞치마.
                테이블: ${tableNo}번
                손님 발화: $userSpeech
            """.trimIndent()

            val part = JSONObject().put("text", prompt)
            val content = JSONObject().put("parts", JSONArray().put(part))
            val genConfig = JSONObject()
                .put("temperature", 0.1)
                .put("maxOutputTokens", 140)
                .put("responseMimeType", "application/json")

            return JSONObject()
                .put("contents", JSONArray().put(content))
                .put("generationConfig", genConfig)
        }

        fun parseGeminiJsonResponse(rawBody: String, fallbackSpeech: String): CloudAiParsedResponse {
            return try {
                val root = JSONObject(rawBody)
                val candidates = root.optJSONArray("candidates") ?: return emptyFail(fallbackSpeech, "GEMINI_NO_CANDIDATES")
                if (candidates.length() == 0) return emptyFail(fallbackSpeech, "GEMINI_EMPTY_CANDIDATES")
                val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
                    ?: return emptyFail(fallbackSpeech, "GEMINI_NO_PARTS")
                val text = parts.getJSONObject(0).optString("text", "").trim()
                val cleaned = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                val parsed = JSONObject(cleaned)

                val item = parsed.optString("품목", parsed.optString("item", "")).trim()
                val qty = parsed.optInt("수량", parsed.optInt("qty", 1)).coerceIn(1, 50)
                val req = parsed.optString("요청사항", parsed.optString("request", fallbackSpeech)).trim()
                val confirm = parsed.optString("짧은확인멘트", parsed.optString("confirmSpeech", "")).trim()
                    .ifBlank { if (item.isNotBlank()) "네, $item ${qty}개 확인했습니다." else DEFAULT_SAFE_REPLY }

                CloudAiParsedResponse(
                    usedCloudAi = true,
                    success = true,
                    item = item,
                    quantity = qty,
                    requestNote = req,
                    confirmSpeech = confirm,
                    reason = "GEMINI_FLASH_SUCCESS"
                )
            } catch (e: Exception) {
                emptyFail(fallbackSpeech, "GEMINI_PARSE_ERROR:${e.javaClass.simpleName}")
            }
        }

        private fun emptyFail(raw: String, reason: String): CloudAiParsedResponse {
            return CloudAiParsedResponse(
                usedCloudAi = true,
                success = false,
                item = "",
                quantity = 1,
                requestNote = raw,
                confirmSpeech = DEFAULT_SAFE_REPLY,
                reason = reason
            )
        }
    }
}
