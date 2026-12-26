package dev.finevolume.app.caption

import android.util.Base64
import dev.finevolume.app.data.CaptionOutputMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sqrt

object GeminiCaptionClient {

    private const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    private const val DEFAULT_MODEL = "gemini-2.5-flash"

    private val WHITESPACE_AND_INVISIBLE_REGEX = Regex("[\\s\\u200B-\\u200D\\uFEFF]+")

    fun sanitizeApiKey(raw: String): String {
        return raw.replace(WHITESPACE_AND_INVISIBLE_REGEX, "").trim()
    }

    fun sanitizeBaseUrl(raw: String): String {
        var cleaned = raw.replace(WHITESPACE_AND_INVISIBLE_REGEX, "").trim()
        if (cleaned.isEmpty()) return DEFAULT_BASE_URL
        if (!cleaned.startsWith("http://", ignoreCase = true) && !cleaned.startsWith("https://", ignoreCase = true)) {
            cleaned = "https://$cleaned"
        }
        cleaned = cleaned.trimEnd('/')
        // Strip accidental trailing /v1beta or /v1 suffix
        while (cleaned.endsWith("/v1beta", ignoreCase = true) || cleaned.endsWith("/v1", ignoreCase = true)) {
            cleaned = cleaned.substringBeforeLast('/').trimEnd('/')
        }
        return cleaned.ifEmpty { DEFAULT_BASE_URL }
    }

    fun sanitizeModelName(raw: String): String {
        var cleaned = raw.replace(WHITESPACE_AND_INVISIBLE_REGEX, "").trim()
        cleaned = cleaned.trimStart('/')
        if (cleaned.startsWith("models/", ignoreCase = true)) {
            cleaned = cleaned.substring("models/".length)
        }
        cleaned = cleaned.substringBefore(':').trim('/')
        return cleaned.ifEmpty { DEFAULT_MODEL }
    }

    fun buildGenerateContentUrl(baseUrl: String, model: String): String {
        val cleanBase = sanitizeBaseUrl(baseUrl)
        val cleanModel = sanitizeModelName(model)
        return "$cleanBase/v1beta/models/$cleanModel:generateContent"
    }

    fun computeRms(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / count.toDouble())
    }

    fun shortsToLittleEndianBytes(samples: ShortArray, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun encodePcm16MonoToWav(pcmData: ByteArray, sampleRate: Int = 16000): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize

        val out = ByteArrayOutputStream(44 + dataSize)
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        writeAscii("RIFF")
        writeIntLE(chunkSize)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(channels)
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(blockAlign)
        writeShortLE(bitsPerSample)
        writeAscii("data")
        writeIntLE(dataSize)
        out.write(pcmData)
        return out.toByteArray()
    }

    fun testConnection(
        apiKey: String,
        baseUrl: String,
        model: String
    ): Result<String> {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalStateException("Missing Gemini API key"))
        }

        val endpoint = buildGenerateContentUrl(baseUrl, model)
        val requestBody = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", "Reply with OK") })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.0)
                put("maxOutputTokens", 8)
            })
        }

        return executePost(endpoint, cleanKey, requestBody).map {
            "Connected successfully"
        }
    }

    fun transcribeOrTranslate(
        wavBytes: ByteArray,
        apiKey: String,
        baseUrl: String,
        model: String,
        outputMode: CaptionOutputMode,
        recentContext: List<String>
    ): Result<String> {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalStateException("Missing Gemini API key"))
        }

        val endpoint = buildGenerateContentUrl(baseUrl, model)

        val baseInstruction = when (outputMode) {
            CaptionOutputMode.ORIGINAL ->
                "Transcribe the spoken audio verbatim in its original language (including Persian, English, etc.). Output ONLY the spoken text. If there is only music, noise, or silence, output an empty string."
            CaptionOutputMode.PERSIAN ->
                "Listen to the audio in any language and translate the spoken dialogue into natural, fluent Persian (Farsi). Output ONLY the Persian subtitle text without any explanation, prefix, or timestamps. If there is only music, noise, or silence, output an empty string."
            CaptionOutputMode.ENGLISH ->
                "Listen to the audio in any language and translate the spoken dialogue into natural English. Output ONLY the English subtitle text without explanation or timestamps. If only music, noise, or silence, output an empty string."
        }

        val fullPrompt = if (recentContext.isNotEmpty()) {
            val ctx = recentContext.takeLast(2).joinToString(" | ")
            "$baseInstruction\nPrevious subtitle context (do not repeat): $ctx"
        } else {
            baseInstruction
        }

        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val requestBody = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", fullPrompt) })
                        put(JSONObject().apply {
                            put("inline_data", JSONObject().apply {
                                put("mime_type", "audio/wav")
                                put("data", base64Audio)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.1)
                put("maxOutputTokens", 256)
            })
        }

        return executePost(endpoint, cleanKey, requestBody).map { responseText ->
            val cleaned = responseText.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
            if (cleaned == "\"\"" || cleaned == "''" || cleaned == "...") "" else cleaned
        }
    }

    private fun executePost(
        endpoint: String,
        cleanApiKey: String,
        requestBody: JSONObject
    ): Result<String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", cleanApiKey)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(requestBody.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                val serverError = extractServerErrorMessage(body)
                val formatted = if (serverError.isNotEmpty()) {
                    "$code: $serverError"
                } else {
                    "$code: ${conn.responseMessage ?: "Request failed"}"
                }
                return Result.failure(IOException(formatted))
            }

            Result.success(parseCandidateText(body))
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "Network error"
            Result.failure(IOException(detail))
        } catch (t: Throwable) {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: "Unexpected error"
            Result.failure(IOException(detail))
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun extractServerErrorMessage(errorBody: String): String {
        val trimmed = errorBody.trim()
        if (trimmed.isEmpty()) return ""
        try {
            val json = JSONObject(trimmed)
            val errObj = json.optJSONObject("error")
            if (errObj != null) {
                val msg = errObj.optString("message", "").trim()
                if (msg.isNotEmpty()) return msg.take(160)
                val status = errObj.optString("status", "").trim()
                if (status.isNotEmpty()) return status
            }
            val topMsg = json.optString("message", "").trim()
            if (topMsg.isNotEmpty()) return topMsg.take(160)
        } catch (_: Throwable) {
            // Non-JSON response (e.g. proxy HTML/plain text)
        }
        val singleLine = trimmed
            .replace(Regex("<[^>]*>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return singleLine.take(120)
    }

    private fun parseCandidateText(responseBody: String): String {
        if (responseBody.isBlank()) return ""
        return try {
            val json = JSONObject(responseBody)
            val candidates = json.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""

            val firstCandidate = candidates.optJSONObject(0) ?: return ""
            val content = firstCandidate.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""

            buildString {
                for (i in 0 until parts.length()) {
                    val partObj = parts.optJSONObject(i) ?: continue
                    val partText = partObj.optString("text", "")
                    if (partText.isNotEmpty()) {
                        append(partText)
                    }
                }
            }
        } catch (_: Throwable) {
            ""
        }
    }
}
