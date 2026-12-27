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
    IDLE, LISTENING, TRANSLATING, RECONNECTING, ERROR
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

    private const val MAX_VISIBLE_LINES = 3
    private const val SOFT_LINE_WRAP_CHARS = 92
    private val MULTI_ASCII_SPACE = Regex(" {2,}")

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

    private val stateLock = Any()

    fun setRunning(running: Boolean) {
        synchronized(stateLock) {
            _feed.value = CaptionFeed()
            _lines.value = emptyList()
            _errorMessage.value = null
            _isRunning.value = running
            if (!running) {
                _status.value = CaptionStatus.IDLE
                _lastSpeechTimestampMs.value = 0L
            } else {
                _status.value = CaptionStatus.LISTENING
                _lastSpeechTimestampMs.value = System.currentTimeMillis()
            }
        }
    }

    fun setStatus(status: CaptionStatus) {
        synchronized(stateLock) {
            _status.value = status
            if (status != CaptionStatus.ERROR) {
                _errorMessage.value = null
            }
        }
    }

    /**
     * Appends an incremental UTF-8 transcript fragment from the Gemini Live WebSocket
     * while preserving Persian half-spaces (\u200C) and rolling long continuous speech
     * cleanly into up to 3 visible lines.
     */
    fun appendStreamingFragment(fragment: String) {
        // Preserve Persian ZWNJ (\u200C); only normalize newlines/tabs
        val normalized = fragment
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace('\t', ' ')
        if (normalized.isEmpty()) return

        synchronized(stateLock) {
            val current = _feed.value
            val combined = (current.streamingLine + normalized)
                .replace(MULTI_ASCII_SPACE, " ")
                .trimStart()
            if (combined.isEmpty()) return

            if (combined.length > SOFT_LINE_WRAP_CHARS) {
                val splitIdx = combined.lastIndexOf(' ', SOFT_LINE_WRAP_CHARS)
                if (splitIdx > 24) {
                    val finishedLine = combined.substring(0, splitIdx).trim()
                    val remainder = combined.substring(splitIdx + 1).trimStart()
                    val updatedCommitted = (current.committedLines + finishedLine).takeLast(MAX_VISIBLE_LINES)
                    _feed.value = CaptionFeed(committedLines = updatedCommitted, streamingLine = remainder)
                    _lines.value = updatedCommitted
                } else {
                    _feed.value = current.copy(streamingLine = combined)
                }
            } else {
                _feed.value = current.copy(streamingLine = combined)
            }

            _status.value = CaptionStatus.TRANSLATING
            _errorMessage.value = null
            _lastSpeechTimestampMs.value = System.currentTimeMillis()
        }
    }

    /**
     * Finalizes the current streaming turn into committedLines when serverContent.turnComplete arrives.
     */
    fun onTurnComplete() {
        synchronized(stateLock) {
            val current = _feed.value
            val finished = current.streamingLine.trim()
            if (finished.isNotEmpty()) {
                val updatedCommitted = (current.committedLines + finished).takeLast(MAX_VISIBLE_LINES)
                _feed.value = CaptionFeed(committedLines = updatedCommitted, streamingLine = "")
                _lines.value = updatedCommitted
                _lastSpeechTimestampMs.value = System.currentTimeMillis()
            } else if (current.streamingLine.isNotEmpty()) {
                _feed.value = current.copy(streamingLine = "")
            }
            if (_isRunning.value && _status.value == CaptionStatus.TRANSLATING) {
                _status.value = CaptionStatus.LISTENING
            }
        }
    }

    fun clearCaptions() {
        synchronized(stateLock) {
            _feed.value = CaptionFeed()
            _lines.value = emptyList()
        }
    }

    fun setError(message: String) {
        synchronized(stateLock) {
            val current = _feed.value
            if (current.streamingLine.isNotEmpty()) {
                _feed.value = current.copy(streamingLine = "")
            }
            _errorMessage.value = message
            _status.value = CaptionStatus.ERROR
            _lastSpeechTimestampMs.value = System.currentTimeMillis()
        }
    }

    fun reset() {
        synchronized(stateLock) {
            _isRunning.value = false
            _status.value = CaptionStatus.IDLE
            _feed.value = CaptionFeed()
            _lines.value = emptyList()
            _errorMessage.value = null
            _lastSpeechTimestampMs.value = 0L
        }
    }

    fun toggle(context: Context, settingsRepository: SettingsRepository) {
        if (_isRunning.value) {
            clearCaptions()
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

        clearCaptions()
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
