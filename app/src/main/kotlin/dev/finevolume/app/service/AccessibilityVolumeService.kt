package dev.finevolume.app.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import dagger.hilt.android.AndroidEntryPoint
import dev.finevolume.app.caption.LiveCaptionOverlayController
import dev.finevolume.app.data.SettingsRepository
import dev.finevolume.app.domain.*
import dev.finevolume.app.ui.overlay.VolumeOverlayController
import kotlinx.coroutines.*
import javax.inject.Inject

/**
 * Intercepts hardware volume keys with context-aware routing:
 * - Incoming call ringing (MODE_RINGTONE): pass through (return false) so Android Telecom silences ringer.
 * - Active phone / VoIP call (MODE_IN_CALL / MODE_IN_COMMUNICATION): route to STREAM_VOICE_CALL.
 * - Active alarm playback (USAGE_ALARM): route to STREAM_ALARM.
 * - Default: fine-grained STREAM_MUSIC control via FineVolume.
 */
@AndroidEntryPoint
class AccessibilityVolumeService : AccessibilityService() {

    @Inject lateinit var buttonBehaviorEngine: ButtonBehaviorEngine
    @Inject lateinit var volumeController: VolumeController
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var hapticFeedbackManager: HapticFeedbackManager
    @Inject lateinit var volumeOverlayController: VolumeOverlayController
    @Inject lateinit var liveCaptionOverlayController: LiveCaptionOverlayController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dragChannel = kotlinx.coroutines.channels.Channel<Float>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var repeatJob: Job? = null

    private fun getAudioManager(): AudioManager? {
        return getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    /**
     * Resolves the target Android audio stream for the current device state,
     * or returns null when the system should handle the volume key directly (e.g., incoming call ringer).
     */
    private fun resolveTargetStream(): Int? {
        val am = getAudioManager() ?: return AudioManager.STREAM_MUSIC
        val mode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)

        // Incoming call ringing: do not consume key event so Telecom silences ringer immediately
        if (mode == AudioManager.MODE_RINGTONE) {
            return null
        }

        // Active cellular or VoIP call: route hardware keys to voice call stream
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
            return AudioManager.STREAM_VOICE_CALL
        }

        // Active alarm playback: route hardware keys to alarm stream
        val isAlarmActive = runCatching {
            am.activePlaybackConfigurations.any { cfg ->
                cfg.audioAttributes.usage == AudioAttributes.USAGE_ALARM
            }
        }.getOrDefault(false)
        if (isAlarmActive) {
            return AudioManager.STREAM_ALARM
        }

        return AudioManager.STREAM_MUSIC
    }

    private fun adjustSystemStreamAndShowOverlay(streamType: Int, direction: Direction, hapticLevel: Int) {
        val am = getAudioManager() ?: return
        val adjustDir = if (direction == Direction.UP) {
            AudioManager.ADJUST_RAISE
        } else {
            AudioManager.ADJUST_LOWER
        }
        try {
            am.adjustStreamVolume(streamType, adjustDir, 0)
            val max = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val cur = am.getStreamVolume(streamType).coerceIn(0, max)
            val normalized = (cur.toFloat() / max.toFloat()).coerceIn(0f, 1f)
            volumeOverlayController.show(normalized, streamType)
            hapticFeedbackManager.vibrate(hapticLevel)
        } catch (_: Exception) {}
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            volumeOverlayController.attachContext(this)
            liveCaptionOverlayController.attachContext(this)

            // Conflated drag processor for media volume
            scope.launch {
                for (newVolume in dragChannel) {
                    try {
                        volumeController.setAbsolute(
                            dev.finevolume.app.domain.model.AudioStream.MUSIC,
                            newVolume
                        )
                    } catch (_: Exception) {}
                }
            }

            volumeOverlayController.onVolumeChange = { newVolume ->
                dragChannel.trySend(newVolume)
            }

            volumeOverlayController.onSettingsClick = {
                try {
                    val intent = android.content.Intent(this@AccessibilityVolumeService, dev.finevolume.app.MainActivity::class.java).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    try {
                        val fallback = android.content.Intent(android.provider.Settings.ACTION_SOUND_SETTINGS).apply {
                            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(fallback)
                    } catch (_: Exception) {}
                }
            }

            volumeOverlayController.onMuteClick = {
                try {
                    getAudioManager()?.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_TOGGLE_MUTE,
                        0
                    )
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        event ?: return false
        val keyCode = event.keyCode

        // If the expanded volume overlay is open, intercept the BACK key to dismiss it
        if (keyCode == KeyEvent.KEYCODE_BACK && volumeOverlayController.isExpanded) {
            if (event.action == KeyEvent.ACTION_UP) {
                volumeOverlayController.dismissExpanded()
            }
            return true
        }

        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }

        val settings = settingsRepository.cachedSettings
        if (!settings.isEnabled) {
            return false
        }

        val targetStream = resolveTargetStream()
        if (targetStream == null) {
            // Incoming call ringing (MODE_RINGTONE): let Android Telecom silence the ringer cleanly
            repeatJob?.cancel()
            repeatJob = null
            return false
        }

        val direction = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) Direction.UP else Direction.DOWN

        try {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    // Suppress OS hardware auto-repeat to avoid duplicate event storms
                    if (event.repeatCount > 0) return true

                    if (targetStream == AudioManager.STREAM_VOICE_CALL || targetStream == AudioManager.STREAM_ALARM) {
                        adjustSystemStreamAndShowOverlay(targetStream, direction, settings.hapticLevel)

                        repeatJob?.cancel()
                        val systemRepeatMs = settings.longPressRepeatIntervalMs.coerceIn(110, 500).toLong()
                        repeatJob = scope.launch {
                            delay(350L)
                            while (isActive) {
                                val currentStream = resolveTargetStream()
                                if (currentStream != targetStream) break
                                adjustSystemStreamAndShowOverlay(targetStream, direction, settings.hapticLevel)
                                delay(systemRepeatMs)
                            }
                        }
                        return true
                    }

                    // Default Media (STREAM_MUSIC) fine-grained control
                    val action = buttonBehaviorEngine.handleKeyEvent(event, settings)
                    executeAction(action)

                    repeatJob?.cancel()
                    val steps = settings.mediaIncrement.coerceAtLeast(1)
                    val repeatInterval = settings.longPressRepeatIntervalMs.coerceIn(20, 500).toLong()

                    repeatJob = scope.launch {
                        delay(350L) // Standard Android initial hold threshold
                        while (isActive) {
                            try {
                                when (direction) {
                                    Direction.UP -> volumeController.stepUp(
                                        dev.finevolume.app.domain.model.AudioStream.MUSIC, steps
                                    )
                                    Direction.DOWN -> volumeController.stepDown(
                                        dev.finevolume.app.domain.model.AudioStream.MUSIC, steps
                                    )
                                }
                                hapticFeedbackManager.vibrate(settings.hapticLevel)
                            } catch (_: Exception) {}
                            delay(repeatInterval)
                        }
                    }
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    repeatJob?.cancel()
                    repeatJob = null
                    if (targetStream == AudioManager.STREAM_MUSIC) {
                        buttonBehaviorEngine.handleKeyEvent(event, settings)
                    }
                    return true
                }
                else -> return false
            }
        } catch (_: Exception) {
            return false
        }
    }

    private fun executeAction(action: KeyAction) {
        val settings = settingsRepository.cachedSettings
        when (action) {
            is KeyAction.StepVolume -> {
                scope.launch {
                    try {
                        when (action.direction) {
                            Direction.UP -> volumeController.stepUp(
                                dev.finevolume.app.domain.model.AudioStream.MUSIC, action.steps
                            )
                            Direction.DOWN -> volumeController.stepDown(
                                dev.finevolume.app.domain.model.AudioStream.MUSIC, action.steps
                            )
                        }
                        hapticFeedbackManager.vibrate(settings.hapticLevel)
                    } catch (_: Exception) {}
                }
            }
            is KeyAction.Consume, is KeyAction.PassThrough -> {
                // No-op
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not used - only intercepting keys
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        repeatJob?.cancel()
        repeatJob = null
        scope.coroutineContext[Job]?.cancelChildren()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        repeatJob?.cancel()
        repeatJob = null
        dragChannel.close()
        scope.cancel()
        volumeOverlayController.detachContext()
        liveCaptionOverlayController.detachContext()
        super.onDestroy()
    }
}
