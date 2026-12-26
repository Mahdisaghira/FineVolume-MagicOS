package dev.finevolume.app.caption

import android.content.Context
import android.content.Intent
import android.widget.Toast
import dev.finevolume.app.MainActivity
import dev.finevolume.app.data.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CaptionStatus {
    IDLE, LISTENING, TRANSLATING, ERROR
}

data class CaptionFeed(
    val committedLines: List<String> = emptyList(),
    val streamingLine: String = ""
) {
    val visibleLines: List<String>
        get() = if (streamingLine.isNotEmpty()) {
            (committedLines + streamingLine).takeLast(3)
        } else {
            committedLines.takeLast(3)
        }
}

object LiveCaptionState {
    const val EXTRA_OPEN_CAPTION_SETTINGS = "open_caption_settings"

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _status = MutableStateFlow(CaptionStatus.IDLE)
    val status: StateFlow<CaptionStatus> = _status.asStateFlow()

    private val _feed = MutableStateFlow(CaptionFeed())
    val feed: StateFlow<CaptionFeed> = _feed.asStateFlow()

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _lastSpeechTimestampMs = MutableStateFlow(0L)
    val lastSpeechTimestampMs: StateFlow<Long> = _lastSpeechTimestampMs.asStateFlow()

    fun setRunning(running: Boolean) {
        _isRunning.value = running
        if (!running) {
            _status.value = CaptionStatus.IDLE
            _errorMessage.value = null
        } else {
            _status.value = CaptionStatus.LISTENING
            _lastSpeechTimestampMs.value = System.currentTimeMillis()
        }
    }

    fun setStatus(status: CaptionStatus) {
        _status.value = status
        if (status != CaptionStatus.ERROR) {
            _errorMessage.value = null
        }
    }

    fun updateStreamingLine(partialText: String) {
        val trimmed = partialText.trim()
        if (trimmed.isEmpty()) return
        val current = _feed.value
        if (current.streamingLine == trimmed) return
        _feed.value = current.copy(streamingLine = trimmed)
        _errorMessage.value = null
        _lastSpeechTimestampMs.value = System.currentTimeMillis()
    }

    fun commitStreamingLine(finalText: String) {
        val trimmed = finalText.trim()
        val current = _feed.value
        if (trimmed.isEmpty()) {
            if (current.streamingLine.isNotEmpty()) {
                _feed.value = current.copy(streamingLine = "")
            }
            return
        }
        val updatedLines = (current.committedLines + trimmed).takeLast(3)
        _feed.value = CaptionFeed(committedLines = updatedLines, streamingLine = "")
        _lines.value = updatedLines
        _errorMessage.value = null
        _lastSpeechTimestampMs.value = System.currentTimeMillis()
    }

    fun clearStreamingLine() {
        val current = _feed.value
        if (current.streamingLine.isNotEmpty()) {
            _feed.value = current.copy(streamingLine = "")
        }
    }

    fun appendLine(line: String) {
        commitStreamingLine(line)
    }

    fun setError(message: String) {
        clearStreamingLine()
        _errorMessage.value = message
        _status.value = CaptionStatus.ERROR
        _lastSpeechTimestampMs.value = System.currentTimeMillis()
    }

    fun reset() {
        _isRunning.value = false
        _status.value = CaptionStatus.IDLE
        _feed.value = CaptionFeed()
        _lines.value = emptyList()
        _errorMessage.value = null
        _lastSpeechTimestampMs.value = 0L
    }

    fun toggle(context: Context, settingsRepository: SettingsRepository) {
        if (_isRunning.value) {
            try {
                val stopIntent = Intent(context, LiveCaptionService::class.java).apply {
                    action = LiveCaptionService.ACTION_STOP
                }
                context.startService(stopIntent)
            } catch (_: Throwable) {
                reset()
            }
            return
        }

        val apiKey = settingsRepository.cachedSettings.geminiApiKey.trim()
        if (apiKey.isEmpty()) {
            Toast.makeText(
                context,
                "Set your Gemini API key in Live Caption settings",
                Toast.LENGTH_LONG
            ).show()
            try {
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(EXTRA_OPEN_CAPTION_SETTINGS, true)
                }
                context.startActivity(intent)
            } catch (_: Throwable) {}
            return
        }

        try {
            val consentIntent = Intent(context, LiveCaptionConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            context.startActivity(consentIntent)
        } catch (t: Throwable) {
            Toast.makeText(context, "Unable to start Live Caption", Toast.LENGTH_SHORT).show()
        }
    }
}
