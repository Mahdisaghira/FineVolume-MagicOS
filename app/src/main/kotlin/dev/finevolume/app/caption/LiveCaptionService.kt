package dev.finevolume.app.caption

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.finevolume.app.R
import dev.finevolume.app.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

@AndroidEntryPoint
class LiveCaptionService : Service() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var overlayController: LiveCaptionOverlayController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var captureJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile
    private var activeSession: LiveSessionHandle? = null
    private val reconnectAttempts = AtomicInteger(0)

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCaptioning()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptioning()
                return START_NOT_STICKY
            }
            ACTION_START_MIC -> {
                startForegroundSafe(useMediaProjection = false)
                startLiveStreaming(useMediaProjection = false, resultCode = Activity.RESULT_CANCELED, resultData = null)
            }
            ACTION_START_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopCaptioning()
                    return START_NOT_STICKY
                }
                startForegroundSafe(useMediaProjection = true)
                startLiveStreaming(useMediaProjection = true, resultCode = resultCode, resultData = resultData)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundSafe(useMediaProjection: Boolean) {
        createNotificationChannel()
        val stopIntent = Intent(this, LiveCaptionService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FineVolume Live Caption")
            .setContentText(if (useMediaProjection) "Live translating internal media audio" else "Live translating microphone audio")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stopPendingIntent)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (useMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
        } else {
            0
        }

        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Live Caption & Translation",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active audio capture for FineVolume Live Caption"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun closeActiveSession() {
        reconnectJob?.cancel()
        reconnectJob = null
        activeSession?.close()
        activeSession = null
    }

    private fun connectWebSocketSession() {
        if (!LiveCaptionState.isRunning.value) return
        val currentSettings = settingsRepository.cachedSettings
        val apiKey = GeminiCaptionClient.sanitizeApiKey(currentSettings.geminiApiKey)
        if (apiKey.isEmpty()) {
            LiveCaptionState.setError("Missing Gemini API key")
            return
        }

        activeSession?.close()
        activeSession = null

        val session = GeminiCaptionClient.openLiveSession(
            apiKey = apiKey,
            baseUrl = currentSettings.geminiBaseUrl,
            model = currentSettings.geminiModel,
            outputMode = currentSettings.captionOutputMode,
            callbacks = object : LiveSessionCallbacks {
                override fun onSetupComplete() {
                    reconnectAttempts.set(0)
                    if (LiveCaptionState.isRunning.value) {
                        LiveCaptionState.setStatus(CaptionStatus.LISTENING)
                    }
                }

                override fun onTranscriptDelta(text: String) {
                    if (LiveCaptionState.isRunning.value) {
                        LiveCaptionState.appendStreamingFragment(text)
                    }
                }

                override fun onTurnComplete() {
                    if (LiveCaptionState.isRunning.value) {
                        LiveCaptionState.onTurnComplete()
                    }
                }

                override fun onGoAway(reason: String) {
                    if (LiveCaptionState.isRunning.value) {
                        scheduleReconnect(isGoAway = true, lastError = reason)
                    }
                }

                override fun onDisconnected(code: Int, reason: String) {
                    if (LiveCaptionState.isRunning.value && code != 1000) {
                        val detail = if (reason.isNotBlank()) "WS $code: $reason" else "WS closed ($code)"
                        scheduleReconnect(isGoAway = false, lastError = detail)
                    }
                }

                override fun onFailure(errorMessage: String) {
                    if (LiveCaptionState.isRunning.value) {
                        // Do not endlessly retry hard auth/config errors (400/401/403/404)
                        val isFatalConfigError = errorMessage.startsWith("400:") ||
                            errorMessage.startsWith("401:") ||
                            errorMessage.startsWith("403:") ||
                            errorMessage.startsWith("404:")
                        if (isFatalConfigError) {
                            LiveCaptionState.setError(errorMessage)
                        } else {
                            scheduleReconnect(isGoAway = false, lastError = errorMessage)
                        }
                    }
                }
            }
        )
        activeSession = session
    }

    private fun scheduleReconnect(isGoAway: Boolean, lastError: String) {
        if (!LiveCaptionState.isRunning.value) return
        if (reconnectJob?.isActive == true) return

        val attempt = if (isGoAway) 1 else reconnectAttempts.incrementAndGet()
        if (!isGoAway && attempt > MAX_RECONNECT_RETRIES) {
            LiveCaptionState.setError(lastError.ifBlank { "Live API disconnected" })
            return
        }

        LiveCaptionState.setStatus(CaptionStatus.RECONNECTING)
        val backoffMs = if (isGoAway) 500L else (1000L * (1L shl (attempt - 1).coerceAtMost(3))).coerceAtMost(8000L)

        reconnectJob = serviceScope.launch {
            delay(backoffMs)
            if (!isActive || !LiveCaptionState.isRunning.value) return@launch
            settingsRepository.getLatestSettings()
            connectWebSocketSession()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLiveStreaming(useMediaProjection: Boolean, resultCode: Int, resultData: Intent?) {
        captureJob?.cancel()
        captureJob = null
        closeActiveSession()
        releaseAudioResources()
        reconnectAttempts.set(0)

        LiveCaptionState.setRunning(true)
        overlayController.show(onCloseClick = { stopCaptioning() })

        captureJob = serviceScope.launch {
            try {
                // Always load latest persisted settings from DataStore before connecting
                settingsRepository.getLatestSettings()
                connectWebSocketSession()

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(SAMPLE_RATE * 2)

                val record: AudioRecord = if (useMediaProjection && resultData != null) {
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val mp = mpm.getMediaProjection(resultCode, resultData)
                        ?: throw IllegalStateException("Failed to obtain MediaProjection")
                    mediaProjection = mp
                    mp.registerCallback(projectionCallback, mainHandler)

                    val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(mp)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build()

                    val format = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()

                    AudioRecord.Builder()
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(minBuf * 2)
                        .setAudioPlaybackCaptureConfig(playbackConfig)
                        .build()
                } else {
                    AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                }

                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord initialization failed")
                }

                audioRecord = record
                record.startRecording()

                // Continuous 120ms PCM frames (1920 samples = 3840 bytes at 16kHz 16-bit Mono)
                val frameBuffer = ShortArray(FRAME_SAMPLES)
                var lastVoiceMs = System.currentTimeMillis()
                var lastKeepAliveSendMs = 0L

                while (isActive && LiveCaptionState.isRunning.value) {
                    val read = record.read(frameBuffer, 0, frameBuffer.size)
                    if (read < 0) break
                    if (read == 0) continue

                    val session = activeSession
                    if (session == null || !session.isReady) {
                        continue
                    }

                    val nowMs = System.currentTimeMillis()
                    val rms = GeminiCaptionClient.computeRms(frameBuffer, read)
                    val peak = GeminiCaptionClient.computePeak(frameBuffer, read)
                    val hasVoice = rms >= SILENCE_RMS_THRESHOLD || peak >= SILENCE_PEAK_THRESHOLD

                    if (hasVoice) {
                        lastVoiceMs = nowMs
                    }

                    val isActiveSpeechWindow = (nowMs - lastVoiceMs) <= TRAILING_SILENCE_STREAM_MS
                    val needsKeepAlive = (nowMs - lastKeepAliveSendMs) >= SILENCE_KEEPALIVE_INTERVAL_MS

                    if (isActiveSpeechWindow || needsKeepAlive) {
                        val pcmBytes = GeminiCaptionClient.shortsToLittleEndianBytes(frameBuffer, read)
                        session.sendPcmFrame(pcmBytes)
                        lastKeepAliveSendMs = nowMs
                    }
                }
            } catch (t: Throwable) {
                val msg = t.message ?: "Audio capture error"
                LiveCaptionState.setError(msg)
                mainHandler.post {
                    Toast.makeText(applicationContext, "Live Caption: $msg", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun releaseAudioResources() {
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null

        try { mediaProjection?.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
        try { mediaProjection?.stop() } catch (_: Throwable) {}
        mediaProjection = null
    }

    private fun stopCaptioning() {
        captureJob?.cancel()
        captureJob = null
        closeActiveSession()
        releaseAudioResources()
        overlayController.hide()
        LiveCaptionState.reset()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {}
        stopSelf()
    }

    override fun onDestroy() {
        captureJob?.cancel()
        closeActiveSession()
        releaseAudioResources()
        overlayController.hide()
        LiveCaptionState.reset()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_PROJECTION = "dev.finevolume.app.caption.START_PROJECTION"
        const val ACTION_START_MIC = "dev.finevolume.app.caption.START_MIC"
        const val ACTION_STOP = "dev.finevolume.app.caption.STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CHANNEL_ID = "finevolume_live_caption"
        private const val NOTIFICATION_ID = 4207

        private const val SAMPLE_RATE = 16000
        private const val FRAME_SAMPLES = 1920 // 120ms raw PCM frame (3840 bytes)
        private const val TRAILING_SILENCE_STREAM_MS = 2500L
        private const val SILENCE_KEEPALIVE_INTERVAL_MS = 25_000L
        private const val MAX_RECONNECT_RETRIES = 5

        private const val SILENCE_RMS_THRESHOLD = 140.0
        private const val SILENCE_PEAK_THRESHOLD = 520
    }
}
