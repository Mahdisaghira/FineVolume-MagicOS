package dev.finevolume.app.caption

import android.util.Base64
import dev.finevolume.app.data.CaptionOutputMode
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

object GeminiCaptionClient {

    private const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    private const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

    private val WHITESPACE_AND_INVISIBLE_REGEX = Regex("[\\s\\u200B-\\u200D\\uFEFF]+")
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    // Single shared OkHttpClient with HTTP/2, connection pooling, and Keep-Alive
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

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

    fun computePeak(samples: ShortArray, count: Int): Int {
        var peak = 0
        for (i in 0 until count) {
            val v = abs(samples[i].toInt())
            if (v > peak) peak = v
        }
        return peak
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
        writeShortLE(1)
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
                        put(JSONObject().apply { put("text", "OK") })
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
                "Transcribe spoken speech verbatim in its original language. Output ONLY the text, or empty string if silent/music."
            CaptionOutputMode.PERSIAN ->
                "Translate spoken speech into natural Persian (Farsi). Output ONLY the Persian subtitle, or empty string if silent/music."
            CaptionOutputMode.ENGLISH ->
                "Translate spoken speech into natural English. Output ONLY the English subtitle, or empty string if silent/music."
        }

        val fullPrompt = if (recentContext.isNotEmpty()) {
            val ctx = recentContext.takeLast(2).joinToString(" | ")
            "$baseInstruction\nPrev: $ctx"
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
                put("temperature", 0.0)
                put("maxOutputTokens", 128)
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
        return try {
            val req = Request.Builder()
                .url(endpoint)
                .header("x-goog-api-key", cleanApiKey)
                .header("Connection", "keep-alive")
                .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(req).execute().use { response ->
                val code = response.code
                val body = response.body?.string().orEmpty()

                if (!response.isSuccessful) {
                    val serverError = extractServerErrorMessage(body)
                    val formatted = if (serverError.isNotEmpty()) {
                        "$code: $serverError"
                    } else {
                        "$code: ${response.message.ifBlank { "Request failed" }}"
                    }
                    return Result.failure(IOException(formatted))
                }

                Result.success(parseCandidateText(body))
            }
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "Network error"
            Result.failure(IOException(detail))
        } catch (t: Throwable) {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: "Unexpected error"
            Result.failure(IOException(detail))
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
        } catch (_: Throwable) {}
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
