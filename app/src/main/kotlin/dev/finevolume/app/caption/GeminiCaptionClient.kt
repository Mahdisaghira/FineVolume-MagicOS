package dev.finevolume.app.caption

import android.util.Base64
import dev.finevolume.app.data.CaptionOutputMode
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.sqrt

interface LiveSessionCallbacks {
    fun onSetupComplete()
    fun onTranscriptDelta(text: String)
    fun onTurnComplete()
    fun onGoAway(reason: String)
    fun onDisconnected(code: Int, reason: String)
    fun onFailure(errorMessage: String)
}

class LiveSessionHandle(
    private val webSocket: WebSocket,
    private val readyFlag: AtomicBoolean
) {
    val isReady: Boolean get() = readyFlag.get()

    fun sendPcmFrame(pcmBytes: ByteArray): Boolean {
        if (!readyFlag.get()) return false
        if (webSocket.queueSize() > MAX_WS_QUEUE_BYTES) return false
        val base64Pcm = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                put("audio", JSONObject().apply {
                    put("data", base64Pcm)
                    put("mimeType", "audio/pcm;rate=16000")
                })
            })
        }
        return webSocket.send(payload.toString())
    }

    fun close(reason: String = "Client closed") {
        readyFlag.set(false)
        try {
            webSocket.close(1000, reason)
        } catch (_: Throwable) {
            try { webSocket.cancel() } catch (_: Throwable) {}
        }
    }

    companion object {
        private const val MAX_WS_QUEUE_BYTES = 128_000L
    }
}

object GeminiCaptionClient {

    private const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    private const val DEFAULT_MODEL = "gemini-4-live-translate"
    private const val LIVE_WS_PATH = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    private val WHITESPACE_AND_INVISIBLE_REGEX = Regex("[\\s\\u200B-\\u200D\\uFEFF]+")

    // Single shared OkHttpClient with 20s WebSocket ping keep-alive for mobile/VPN stability
    private val wsClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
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
        if (!cleaned.startsWith("http://", ignoreCase = true) &&
            !cleaned.startsWith("https://", ignoreCase = true) &&
            !cleaned.startsWith("ws://", ignoreCase = true) &&
            !cleaned.startsWith("wss://", ignoreCase = true)
        ) {
            cleaned = "https://$cleaned"
        }
        cleaned = cleaned.trimEnd('/')
        val wsIdx = cleaned.indexOf("/ws/", ignoreCase = true)
        if (wsIdx > 0) {
            cleaned = cleaned.substring(0, wsIdx).trimEnd('/')
        }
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

    fun buildLiveWebSocketUrl(baseUrl: String, apiKey: String): String {
        val cleanBase = sanitizeBaseUrl(baseUrl)
        val wsBase = when {
            cleanBase.startsWith("https://", ignoreCase = true) ->
                "wss://" + cleanBase.substring("https://".length)
            cleanBase.startsWith("http://", ignoreCase = true) ->
                "ws://" + cleanBase.substring("http://".length)
            cleanBase.startsWith("wss://", ignoreCase = true) || cleanBase.startsWith("ws://", ignoreCase = true) ->
                cleanBase
            else -> "wss://$cleanBase"
        }.trimEnd('/')

        val encodedKey = URLEncoder.encode(sanitizeApiKey(apiKey), "UTF-8")
        return "$wsBase$LIVE_WS_PATH?key=$encodedKey"
    }

    fun isLiveTranslateModel(model: String): Boolean {
        return sanitizeModelName(model).contains("live-translate", ignoreCase = true)
    }

    fun buildSetupPayload(model: String, outputMode: CaptionOutputMode): String {
        val cleanModel = sanitizeModelName(model)
        val isTranslateModel = isLiveTranslateModel(cleanModel)

        val setupObj = JSONObject().apply {
            put("model", "models/$cleanModel")

            if (isTranslateModel) {
                val targetLang = when (outputMode) {
                    CaptionOutputMode.PERSIAN -> "fa"
                    CaptionOutputMode.ENGLISH -> "en"
                    CaptionOutputMode.ORIGINAL -> "en"
                }
                // Important: Do NOT set temperature or thinkingBudget on gemini-4-live-translate
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().apply { put("AUDIO") })
                    put("translationConfig", JSONObject().apply {
                        put("targetLanguageCode", targetLang)
                        put("echoTargetLanguage", true)
                    })
                })
                put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply {
                            put(
                                "text",
                                "Translate spoken dialogue into natural, idiomatic everyday language. " +
                                    "Never transliterate English words into Persian script (e.g., translate 'hardliner' as '\u062A\u0646\u062F\u0631\u0648'). " +
                                    "Ignore background music."
                            )
                        })
                    })
                })
            } else {
                // Fallback for general Live models (e.g., gemini-4-live): omit translationConfig and use TEXT modality
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().apply { put("TEXT") })
                })
                put("inputAudioTranscription", JSONObject())
                val instruction = when (outputMode) {
                    CaptionOutputMode.ORIGINAL ->
                        "Transcribe spoken dialogue verbatim in its original language. Output only the subtitle text. Ignore background music."
                    CaptionOutputMode.PERSIAN ->
                        "Translate spoken dialogue into natural, idiomatic Persian subtitles. Never transliterate English words into Persian script. Output only the Persian subtitle. Ignore background music."
                    CaptionOutputMode.ENGLISH ->
                        "Translate spoken dialogue into natural English subtitles. Output only the English subtitle. Ignore background music."
                }
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", instruction) })
                    })
                })
            }
        }

        return JSONObject().apply { put("setup", setupObj) }.toString()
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

    /**
     * Opens a short WebSocket handshake to verify API key, Base URL, and Live model setupComplete.
     */
    fun testConnection(
        apiKey: String,
        baseUrl: String,
        model: String
    ): Result<String> {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalStateException("Missing Gemini API key"))
        }

        val wsUrl = buildLiveWebSocketUrl(baseUrl, cleanKey)
        val setupJson = buildSetupPayload(model, CaptionOutputMode.PERSIAN)
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<Result<String>?>(null)

        fun finish(res: Result<String>, ws: WebSocket?) {
            if (resultRef.compareAndSet(null, res)) {
                try { ws?.close(1000, "Test complete") } catch (_: Throwable) {}
                latch.countDown()
            }
        }

        val req = Request.Builder().url(wsUrl).build()
        val socket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupJson)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleTestMessage(text, webSocket)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleTestMessage(bytes.utf8(), webSocket)
            }

            private fun handleTestMessage(raw: String, ws: WebSocket) {
                try {
                    val json = JSONObject(raw)
                    if (json.has("setupComplete")) {
                        finish(Result.success("Connected (Live API)"), ws)
                    } else if (json.has("error")) {
                        val msg = extractServerErrorMessage(raw)
                        finish(Result.failure(IOException(msg.ifEmpty { "Setup error" })), ws)
                    }
                } catch (_: Throwable) {}
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                val msg = if (reason.isNotBlank()) "WS $code: $reason" else "WS closed ($code)"
                finish(Result.failure(IOException(msg)), webSocket)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val msg = if (reason.isNotBlank()) "WS $code: $reason" else "WS closed ($code)"
                finish(Result.failure(IOException(msg)), webSocket)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val formatted = formatWebSocketFailure(t, response)
                finish(Result.failure(IOException(formatted)), webSocket)
            }
        })

        val completed = latch.await(10, TimeUnit.SECONDS)
        if (!completed) {
            try { socket.cancel() } catch (_: Throwable) {}
            return Result.failure(IOException("Connection timed out waiting for Live API handshake"))
        }

        return resultRef.get() ?: Result.failure(IOException("Connection failed"))
    }

    /**
     * Opens a persistent bidirectional Gemini Live API WebSocket session.
     */
    fun openLiveSession(
        apiKey: String,
        baseUrl: String,
        model: String,
        outputMode: CaptionOutputMode,
        callbacks: LiveSessionCallbacks
    ): LiveSessionHandle {
        val cleanKey = sanitizeApiKey(apiKey)
        val cleanModel = sanitizeModelName(model)
        val isTranslateModel = isLiveTranslateModel(cleanModel)
        val wsUrl = buildLiveWebSocketUrl(baseUrl, cleanKey)
        val setupJson = buildSetupPayload(cleanModel, outputMode)
        val readyFlag = AtomicBoolean(false)

        val req = Request.Builder().url(wsUrl).build()
        val socket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupJson)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseLiveServerMessage(text, isTranslateModel, outputMode, readyFlag, callbacks)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                parseLiveServerMessage(bytes.utf8(), isTranslateModel, outputMode, readyFlag, callbacks)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                readyFlag.set(false)
                try { webSocket.close(code, reason) } catch (_: Throwable) {}
                callbacks.onDisconnected(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                readyFlag.set(false)
                callbacks.onDisconnected(code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                readyFlag.set(false)
                callbacks.onFailure(formatWebSocketFailure(t, response))
            }
        })

        return LiveSessionHandle(socket, readyFlag)
    }

    private fun parseLiveServerMessage(
        rawJson: String,
        isTranslateModel: Boolean,
        outputMode: CaptionOutputMode,
        readyFlag: AtomicBoolean,
        callbacks: LiveSessionCallbacks
    ) {
        if (rawJson.isBlank()) return
        try {
            val json = JSONObject(rawJson)

            if (json.has("setupComplete")) {
                if (readyFlag.compareAndSet(false, true)) {
                    callbacks.onSetupComplete()
                }
                return
            }

            if (json.has("goAway")) {
                val goAway = json.optJSONObject("goAway")
                val timeLeft = goAway?.optString("timeLeft", "").orEmpty()
                readyFlag.set(false)
                callbacks.onGoAway(if (timeLeft.isNotEmpty()) "goAway ($timeLeft)" else "goAway")
                return
            }

            val serverContent = json.optJSONObject("serverContent") ?: return

            if (outputMode == CaptionOutputMode.ORIGINAL) {
                val inputTranscript = serverContent
                    .optJSONObject("inputTranscription")
                    ?.optString("text", "")
                    .orEmpty()
                if (inputTranscript.isNotEmpty()) {
                    callbacks.onTranscriptDelta(inputTranscript)
                }
            } else if (isTranslateModel) {
                // gemini-4-live-translate: read incremental text from outputTranscription; ignore audio blobs
                val outputTranscript = serverContent
                    .optJSONObject("outputTranscription")
                    ?.optString("text", "")
                    .orEmpty()
                if (outputTranscript.isNotEmpty()) {
                    callbacks.onTranscriptDelta(outputTranscript)
                }
            } else {
                // General Live model (TEXT mode): read modelTurn.parts[].text
                val parts = serverContent
                    .optJSONObject("modelTurn")
                    ?.optJSONArray("parts")
                if (parts != null) {
                    val sb = StringBuilder()
                    for (i in 0 until parts.length()) {
                        val partObj = parts.optJSONObject(i) ?: continue
                        if (partObj.optBoolean("thought", false)) continue
                        val partText = partObj.optString("text", "")
                        if (partText.isNotEmpty()) {
                            sb.append(partText)
                        }
                    }
                    if (sb.isNotEmpty()) {
                        callbacks.onTranscriptDelta(sb.toString())
                    }
                }
            }

            if (serverContent.optBoolean("turnComplete", false) ||
                serverContent.optBoolean("generationComplete", false)
            ) {
                callbacks.onTurnComplete()
            }
        } catch (_: Throwable) {}
    }

    private fun formatWebSocketFailure(t: Throwable, response: Response?): String {
        if (response != null) {
            val code = response.code
            val errBody = try { response.body?.string().orEmpty() } catch (_: Throwable) { "" }
            val serverError = extractServerErrorMessage(errBody)
            return if (serverError.isNotEmpty()) {
                "$code: $serverError"
            } else {
                "$code: ${response.message.ifBlank { t.message ?: "WebSocket connection failed" }}"
            }
        }
        return t.message?.takeIf { it.isNotBlank() } ?: "WebSocket network error"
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
}
