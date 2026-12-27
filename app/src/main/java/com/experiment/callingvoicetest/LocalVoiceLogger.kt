package com.experiment.callingvoicetest

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VoiceLogResult(
    val audioFilePath: String?,
    val audioBytes: Int,
    val transcriptLogPath: String
)

/**
 * 로컬 우선 저장 로거:
 * 1) 녹음 PCM 버퍼를 로컬 .wav 파일로 저장 (filesDir/voice_logs/audio/)
 * 2) 변환된 텍스트 및 매칭 단계를 JSONL로 저장 (filesDir/voice_logs/transcripts/)
 * 3) 로컬 미매칭/외부 AI Fallback 발화를 학습용 실패 로그에 별도 기록 (filesDir/voice_logs/fallback_failures/)
 */
class LocalVoiceLogger(private val baseDir: File) {

    private val audioDir = File(baseDir, "audio")
    private val transcriptDir = File(baseDir, "transcripts")
    private val failureDir = File(baseDir, "fallback_failures")

    init {
        audioDir.mkdirs()
        transcriptDir.mkdirs()
        failureDir.mkdirs()
    }

    /**
     * 주문 음성 녹음 버퍼(있을 경우)와 인식 텍스트를 로컬 로그 폴더에 우선 저장한다.
     */
    fun logOrderCapture(
        tableNo: String,
        stateName: String,
        rawText: String,
        pcmAudioBytes: ByteArray?,
        matchStage: String,
        matchedSummary: String,
        usedExternalAi: Boolean
    ): VoiceLogResult {
        val now = Date()
        val dayStr = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(now)
        val tsFile = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.KOREA).format(now)
        val tsIso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.KOREA).format(now)

        var savedAudioPath: String? = null
        val pcmLen = pcmAudioBytes?.size ?: 0
        if (pcmAudioBytes != null && pcmAudioBytes.isNotEmpty()) {
            try {
                val wavFile = File(audioDir, "order_${tableNo}_${tsFile}.wav")
                wavFile.writeBytes(buildWavBytes(pcmAudioBytes))
                savedAudioPath = wavFile.absolutePath
                pruneOldAudioFiles(maxFiles = 200)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        val transcriptFile = File(transcriptDir, "$dayStr.jsonl")
        val json = JSONObject().apply {
            put("timestamp", tsIso)
            put("table", tableNo)
            put("state", stateName)
            put("raw_text", rawText)
            put("audio_file", savedAudioPath ?: "")
            put("audio_bytes", pcmLen)
            put("audio_status", if (savedAudioPath != null) "saved_wav" else "stt_buffer_unavailable")
            put("match_stage", matchStage)
            put("matched_summary", matchedSummary)
            put("used_external_ai", usedExternalAi)
        }

        try {
            transcriptFile.appendText(json.toString() + "\n", Charsets.UTF_8)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return VoiceLogResult(
            audioFilePath = savedAudioPath,
            audioBytes = pcmLen,
            transcriptLogPath = transcriptFile.absolutePath
        )
    }

    /**
     * 로컬 사전 매칭 실패 및 외부 AI Fallback 결과를 추후 사전 학습용으로 별도 기록한다.
     */
    fun logFallbackFailure(
        tableNo: String,
        rawText: String,
        audioFilePath: String?,
        reason: String,
        aiReply: String,
        usedExternalAi: Boolean
    ): String {
        val now = Date()
        val dayStr = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(now)
        val tsIso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.KOREA).format(now)

        val failFile = File(failureDir, "unmatched_$dayStr.jsonl")
        val json = JSONObject().apply {
            put("timestamp", tsIso)
            put("table", tableNo)
            put("raw_text", rawText)
            put("audio_file", audioFilePath ?: "")
            put("reason", reason)
            put("used_external_ai", usedExternalAi)
            put("ai_reply", aiReply)
        }

        try {
            failFile.appendText(json.toString() + "\n", Charsets.UTF_8)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return failFile.absolutePath
    }

    private fun pruneOldAudioFiles(maxFiles: Int) {
        val wavFiles = audioDir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: return
        if (wavFiles.size <= maxFiles) return
        wavFiles.sortBy { it.lastModified() }
        val toRemove = wavFiles.size - maxFiles
        for (i in 0 until toRemove) {
            wavFiles[i].delete()
        }
    }

    companion object {
        fun forApp(context: Context): LocalVoiceLogger {
            return LocalVoiceLogger(File(context.filesDir, "voice_logs"))
        }

        /**
         * Raw 16-bit mono PCM 데이터를 표준 RIFF WAVE(.wav) 바이트 배열로 감싼다.
         */
        fun buildWavBytes(
            pcmData: ByteArray,
            sampleRate: Int = 16000,
            channels: Int = 1,
            bitsPerSample: Int = 16
        ): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = (channels * bitsPerSample / 8).toShort()
            val dataSize = pcmData.size
            val chunkSize = 36 + dataSize

            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(chunkSize)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16) // Subchunk1Size for PCM
                putShort(1) // AudioFormat = 1 (PCM)
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign)
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize)
            }.array()

            val out = ByteArrayOutputStream(44 + dataSize)
            out.write(header)
            out.write(pcmData)
            return out.toByteArray()
        }
    }
}
