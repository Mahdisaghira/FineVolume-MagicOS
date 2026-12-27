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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

object GeminiCaptionClient {

    private const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    private const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

    private val WHITESPACE_AND_INVISIBLE_REGEX = Regex("[\\s\\u200B-\\u200D\\uFEFF]+")
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    // Models for which thinkingConfig returned HTTP 400 in this session
    private val modelsWithoutThinkingConfig = ConcurrentHashMap.newKeySet<String>()

    // Single shared OkHttpClient with HTTP/2, connection pooling, and Keep-Alive
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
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

    fun buildStreamGenerateContentUrl(baseUrl: String, model: String): String {
        val cleanBase = sanitizeBaseUrl(baseUrl)
        val cleanModel = sanitizeModelName(model)
        return "$cleanBase/v1beta/models/$cleanModel:streamGenerateContent?alt=sse"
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

        val cleanModel = sanitizeModelName(model)
        val endpoint = buildGenerateContentUrl(baseUrl, cleanModel)

        fun buildPingBody(includeThinkingConfig: Boolean): JSONObject {
            return JSONObject().apply {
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
                    put("maxOutputTokens", 16)
                    if (includeThinkingConfig) {
                        put("thinkingConfig", JSONObject().apply {
                            put("thinkingBudget", 0)
                        })
                    }
                })
            }
        }

        val useThinking = !modelsWithoutThinkingConfig.contains(cleanModel)
        val firstAttempt = executePost(endpoint, cleanKey, buildPingBody(useThinking))
        if (firstAttempt.isSuccess) {
            return Result.success("Connected successfully")
        }

        val errMsg = firstAttempt.exceptionOrNull()?.message.orEmpty()
        if (useThinking && errMsg.startsWith("400:")) {
            val retryAttempt = executePost(endpoint, cleanKey, buildPingBody(false))
            if (retryAttempt.isSuccess) {
                modelsWithoutThinkingConfig.add(cleanModel)
                return Result.success("Connected successfully")
            }
            return retryAttempt.map { "Connected successfully" }
        }

        return firstAttempt.map { "Connected successfully" }
    }

    /**
     * Streams transcription/translation via Gemini SSE endpoint (:streamGenerateContent?alt=sse),
     * invoking [onPartialText] incrementally as tokens arrive.
     */
    fun streamTranscribeOrTranslate(
        wavBytes: ByteArray,
        apiKey: String,
        baseUrl: String,
        model: String,
        outputMode: CaptionOutputMode,
        previousLine: String? = null,
        onPartialText: (String) -> Unit
    ): Result<String> {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalStateException("Missing Gemini API key"))
        }

        val cleanModel = sanitizeModelName(model)
        val endpoint = buildStreamGenerateContentUrl(baseUrl, cleanModel)

        val basePrompt = when (outputMode) {
            CaptionOutputMode.ORIGINAL ->
                "Ignore background music/noise. Transcribe ONLY clear spoken dialogue verbatim in its original language. Never invent greetings, filler words, or guesses if audio is unclear or cut off; return an empty string instead. Do not repeat words already transcribed in the previous context."
            CaptionOutputMode.PERSIAN ->
                "Ignore background music/noise. Translate ONLY clear spoken dialogue into natural Persian. Never invent greetings, filler words, or guesses if audio is unclear or cut off; return an empty string instead. Do not repeat words already translated in the previous context."
            CaptionOutputMode.ENGLISH ->
                "Ignore background music/noise. Translate ONLY clear spoken dialogue into natural English. Never invent greetings, filler words, or guesses if audio is unclear or cut off; return an empty string instead. Do not repeat words already translated in the previous context."
        }

        val prompt = if (!previousLine.isNullOrBlank()) {
            "$basePrompt\nPrevious line: ${previousLine.trim()}"
        } else {
            basePrompt
        }

        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        fun buildAudioBody(includeThinkingConfig: Boolean): JSONObject {
            return JSONObject().apply {
                put("contents", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().apply {
                            put(JSONObject().apply { put("text", prompt) })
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
                    put("maxOutputTokens", 64)
                    if (includeThinkingConfig) {
                        put("thinkingConfig", JSONObject().apply {
                            put("thinkingBudget", 0)
                        })
                    }
                })
            }
        }

        val useThinking = !modelsWithoutThinkingConfig.contains(cleanModel)
        val firstAttempt = executeSseStream(endpoint, cleanKey, buildAudioBody(useThinking), onPartialText)
        if (firstAttempt.isSuccess) {
            return firstAttempt
        }

        val errMsg = firstAttempt.exceptionOrNull()?.message.orEmpty()
        if (useThinking && errMsg.startsWith("400:")) {
            val retryAttempt = executeSseStream(endpoint, cleanKey, buildAudioBody(false), onPartialText)
            if (retryAttempt.isSuccess) {
                modelsWithoutThinkingConfig.add(cleanModel)
            }
            return retryAttempt
        }

        return firstAttempt
    }

    private fun executeSseStream(
        endpoint: String,
        cleanApiKey: String,
        requestBody: JSONObject,
        onPartialText: (String) -> Unit
    ): Result<String> {
        return try {
            val req = Request.Builder()
                .url(endpoint)
                .header("Accept", "text/event-stream")
                .header("x-goog-api-key", cleanApiKey)
                .header("Connection", "keep-alive")
                .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(req).execute().use { response ->
                val code = response.code
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    val serverError = extractServerErrorMessage(errBody)
                    val formatted = if (serverError.isNotEmpty()) {
                        "$code: $serverError"
                    } else {
                        "$code: ${response.message.ifBlank { "Request failed" }}"
                    }
                    return Result.failure(IOException(formatted))
                }

                val source = response.body?.source() ?: return Result.success("")
                val accumulated = StringBuilder()
                val nonSseFallback = StringBuilder()
                var sawSseData = false

                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val trimmedLine = line.trim()
                    if (trimmedLine.isEmpty() || trimmedLine.startsWith(":")) continue

                    if (trimmedLine.startsWith("data:")) {
                        sawSseData = true
                        val payload = trimmedLine.removePrefix("data:").trim()
                        if (payload.isEmpty() || payload == "[DONE]") continue

                        val delta = parseCandidateText(payload)
                        if (delta.isNotEmpty()) {
                            accumulated.append(delta)
                            val cleaned = cleanSubtitleText(accumulated.toString())
                            if (cleaned.isNotEmpty()) {
                                onPartialText(cleaned)
                            }
                        }
                    } else if (!sawSseData) {
                        nonSseFallback.append(trimmedLine)
                    }
                }

                // Fallback in case a custom HTTP proxy stripped SSE framing and returned plain JSON
                if (!sawSseData && nonSseFallback.isNotEmpty()) {
                    val parsed = parseCandidateText(nonSseFallback.toString())
                    if (parsed.isNotEmpty()) {
                        accumulated.append(parsed)
                        val cleaned = cleanSubtitleText(accumulated.toString())
                        if (cleaned.isNotEmpty()) {
                            onPartialText(cleaned)
                        }
                    }
                }

                Result.success(cleanSubtitleText(accumulated.toString()))
            }
        } catch (e: IOException) {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "Network error"
            Result.failure(IOException(detail))
        } catch (t: Throwable) {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: "Unexpected error"
            Result.failure(IOException(detail))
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

    private fun cleanSubtitleText(raw: String): String {
        val cleaned = raw.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        return if (cleaned == "\"\"" || cleaned == "''" || cleaned == "...") "" else cleaned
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
            .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]*>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return singleLine.take(120)
    }

    private fun parseCandidateText(responseBody: String): String {
        val trimmed = responseBody.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                buildString {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        append(extractTextFromResponseObject(obj))
                    }
                }
            } else {
                extractTextFromResponseObject(JSONObject(trimmed))
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun extractTextFromResponseObject(json: JSONObject): String {
        val candidates = json.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""

        val firstCandidate = candidates.optJSONObject(0) ?: return ""
        val content = firstCandidate.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""

        return buildString {
            for (i in 0 until parts.length()) {
                val partObj = parts.optJSONObject(i) ?: continue
                if (partObj.optBoolean("thought", false)) continue
                val partText = partObj.optString("text", "")
                if (partText.isNotEmpty()) {
                    append(partText)
                }
            }
        }
    }
}
