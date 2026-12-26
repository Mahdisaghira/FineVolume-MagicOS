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
import java.net.URLEncoder
import kotlin.math.sqrt

object GeminiCaptionClient {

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

    fun transcribeOrTranslate(
        wavBytes: ByteArray,
        apiKey: String,
        baseUrl: String,
        model: String,
        outputMode: CaptionOutputMode,
        recentContext: List<String>
    ): Result<String> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalStateException("Missing Gemini API key"))
        }

        val cleanBase = baseUrl.trim().trimEnd('/').ifEmpty { "https://generativelanguage.googleapis.com" }
        val cleanModel = model.trim().ifEmpty { "gemini-2.5-flash" }
        val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
        val endpoint = "$cleanBase/v1beta/models/$cleanModel:generateContent?key=$encodedKey"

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

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(requestBody.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                val msg = when (code) {
                    400, 401, 403 -> "Invalid Gemini API key"
                    404 -> "Invalid Gemini model or URL"
                    429 -> "Gemini API rate limit reached"
                    else -> "API error ($code)"
                }
                return Result.failure(IOException(msg))
            }

            val json = JSONObject(body)
            val candidates = json.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                return Result.success("")
            }
            val content = candidates.optJSONObject(0)?.optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            val text = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val partText = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                        if (partText.isNotEmpty()) append(partText)
                    }
                }
            }.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()

            // Drop empty quotes or noise-only markers
            val cleaned = if (text == "\"\"" || text == "''" || text == "...") "" else text
            Result.success(cleaned)
        } catch (e: IOException) {
            Result.failure(IOException("Network error"))
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }
}
