package com.experiment.callingvoicetest

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class AiFallbackConfig(
    val endpointUrl: String,
    val apiKey: String,
    val model: String
) {
    val isEnabled: Boolean
        get() = endpointUrl.isNotBlank() && apiKey.isNotBlank()
}

data class AiFallbackResult(
    val usedExternalAi: Boolean,
    val success: Boolean,
    val replyText: String,
    val reason: String
)

/**
 * 3단계 외부 AI Fallback 클라이언트.
 * 로컬 JSON 사전 / 110+ 음성 규칙 / 학습 DB에서 모두 매칭되지 않은 복합 질문일 때만 호출된다.
 * API 키가 미설정되어 있거나 오프라인일 때도 앱이 멈추지 않고 안전한 로컬 안내를 반환한다.
 */
object AiFallbackClient {

    const val KEY_AI_ENDPOINT = "ai_fallback_endpoint"
    const val KEY_AI_API_KEY = "ai_fallback_api_key"
    const val KEY_AI_MODEL = "ai_fallback_model"

    private const val DEFAULT_MODEL = "gpt-4o-mini"
    private const val DEFAULT_LOCAL_SAFE_REPLY =
        "죄송합니다. 정확히 확인이 필요한 요청입니다. 직원이 바로 확인해 드리겠습니다."

    fun loadConfig(prefs: SharedPreferences): AiFallbackConfig {
        return AiFallbackConfig(
            endpointUrl = prefs.getString(KEY_AI_ENDPOINT, "")?.trim() ?: "",
            apiKey = prefs.getString(KEY_AI_API_KEY, "")?.trim() ?: "",
            model = prefs.getString(KEY_AI_MODEL, DEFAULT_MODEL)?.trim().orEmpty().ifBlank { DEFAULT_MODEL }
        )
    }

    /**
     * 백그라운드 스레드에서 호출해야 한다.
     */
    fun queryFallback(
        userSpeech: String,
        tableNo: String,
        config: AiFallbackConfig
    ): AiFallbackResult {
        if (!config.isEnabled) {
            return AiFallbackResult(
                usedExternalAi = false,
                success = false,
                replyText = DEFAULT_LOCAL_SAFE_REPLY,
                reason = "AI_API_NOT_CONFIGURED"
            )
        }

        var conn: HttpURLConnection? = null
        return try {
            val url = URL(config.endpointUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 6000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }

            val payload = buildChatCompletionPayload(userSpeech, tableNo, config.model)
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
                val reply = extractAssistantReply(body)
                if (reply.isNotBlank()) {
                    AiFallbackResult(
                        usedExternalAi = true,
                        success = true,
                        replyText = reply,
                        reason = "AI_FALLBACK_SUCCESS"
                    )
                } else {
                    AiFallbackResult(
                        usedExternalAi = true,
                        success = false,
                        replyText = DEFAULT_LOCAL_SAFE_REPLY,
                        reason = "AI_EMPTY_RESPONSE"
                    )
                }
            } else {
                AiFallbackResult(
                    usedExternalAi = true,
                    success = false,
                    replyText = DEFAULT_LOCAL_SAFE_REPLY,
                    reason = "AI_HTTP_$status"
                )
            }
        } catch (e: Exception) {
            AiFallbackResult(
                usedExternalAi = true,
                success = false,
                replyText = DEFAULT_LOCAL_SAFE_REPLY,
                reason = "AI_NETWORK_ERROR:${e.javaClass.simpleName}"
            )
        } finally {
            conn?.disconnect()
        }
    }

    fun buildChatCompletionPayload(userSpeech: String, tableNo: String, model: String): JSONObject {
        val systemMsg = JSONObject().apply {
            put("role", "system")
            put(
                "content",
                "당신은 고깃집 '고기처럼 0819' 테이블 음성 주문 도우미입니다. " +
                    "손님의 복합 질문에 한국어 존댓말로 1~2문장 이내로 짧고 친절하게 답하세요. " +
                    "확실하지 않은 가격·재고·조리 요청은 직원이 확인해 드리겠다고 안내하세요."
            )
        }
        val userMsg = JSONObject().apply {
            put("role", "user")
            put("content", "${tableNo}번 테이블 손님 발화: $userSpeech")
        }
        return JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("max_tokens", 120)
            put("messages", JSONArray().put(systemMsg).put(userMsg))
        }
    }

    fun extractAssistantReply(responseJson: String): String {
        return try {
            val root = JSONObject(responseJson)
            val choices = root.optJSONArray("choices") ?: return ""
            if (choices.length() == 0) return ""
            val msg = choices.getJSONObject(0).optJSONObject("message") ?: return ""
            msg.optString("content", "").trim()
        } catch (_: Exception) {
            ""
        }
    }
}
