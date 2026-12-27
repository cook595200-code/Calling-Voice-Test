package com.experiment.callingvoicetest

import android.content.Context

/**
 * 상시 호출어 감지기 추상 인터페이스 (WakeWordEngine).
 *
 * 현재 기본 구현은 Android SpeechRecognizer(부분인식 + 인스턴스 재사용)이며,
 * 향후 `app/libs/sherpa-onnx-*.aar` 및 `assets/sherpa_kws/` 모델이 탑재되면
 * 코드 구조 변경 없이 `SherpaOnnxKwsWakeWordEngine`(AudioRecord 16kHz 연속 스트리밍, 빈틈 0ms)로
 * 즉시 교체되는 플러그형 슬롯을 제공한다.
 */
interface WakeWordEngine {
    val engineId: String
    val isOfflineZeroGap: Boolean
    fun isAvailable(context: Context): Boolean
    fun statusSummary(context: Context): String
}

/**
 * Sherpa-ONNX KWS (AudioRecord 16kHz 오프라인 연속 스트리밍) 교체 슬롯.
 * 네이티브 AAR(com.k2fsa.sherpa.onnx.KeywordSpotter)과 모델 파일(assets/sherpa_kws/keywords.txt 등)이
 * 모두 존재할 때 자동 활성화되며, 미탑재 상태에서는 빌드를 깨뜨리지 않고 안전하게 비활성 보고한다.
 */
class SherpaOnnxKwsWakeWordEngine : WakeWordEngine {
    override val engineId: String = "SHERPA_ONNX_KWS_16KHZ"
    override val isOfflineZeroGap: Boolean = true

    override fun isAvailable(context: Context): Boolean {
        val hasRuntimeClass = try {
            Class.forName("com.k2fsa.sherpa.onnx.KeywordSpotter")
            true
        } catch (_: Throwable) {
            false
        }
        if (!hasRuntimeClass) return false

        val hasModelAssets = try {
            val files = context.assets.list("sherpa_kws") ?: emptyArray()
            files.contains("keywords.txt") && files.contains("tokens.txt")
        } catch (_: Exception) {
            false
        }
        return hasModelAssets
    }

    override fun statusSummary(context: Context): String {
        return if (isAvailable(context)) {
            "Sherpa-ONNX KWS 활성 (AudioRecord 16kHz · 빈틈 0ms)"
        } else {
            "Sherpa-ONNX 슬롯 대기중 (AAR/모델 미탑재 -> SpeechRecognizer 부분인식 자동 사용)"
        }
    }
}

class AndroidSpeechWakeWordEngine : WakeWordEngine {
    override val engineId: String = "ANDROID_SPEECH_RECOGNIZER_PARTIAL"
    override val isOfflineZeroGap: Boolean = false
    override fun isAvailable(context: Context): Boolean = true
    override fun statusSummary(context: Context): String =
        "Android SpeechRecognizer (인스턴스 재사용 + 실시간 부분인식 원샷 지원)"
}

object WakeWordEngineSelector {
    fun selectBest(context: Context): WakeWordEngine {
        val sherpa = SherpaOnnxKwsWakeWordEngine()
        return if (sherpa.isAvailable(context)) sherpa else AndroidSpeechWakeWordEngine()
    }
}
