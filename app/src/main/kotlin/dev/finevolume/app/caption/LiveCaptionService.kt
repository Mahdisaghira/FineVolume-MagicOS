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
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class LiveCaptionService : Service() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var overlayController: LiveCaptionOverlayController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var captureJob: Job? = null
    private var networkJob: Job? = null
    private var chunkChannel: Channel<ByteArray>? = null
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
                startCaptureLoop(useMediaProjection = false, resultCode = Activity.RESULT_CANCELED, resultData = null)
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
                startCaptureLoop(useMediaProjection = true, resultCode = resultCode, resultData = resultData)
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
            .setContentText(if (useMediaProjection) "Capturing internal media audio" else "Listening via microphone")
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

    @SuppressLint("MissingPermission")
    private fun startCaptureLoop(useMediaProjection: Boolean, resultCode: Int, resultData: Intent?) {
        captureJob?.cancel()
        networkJob?.cancel()
        chunkChannel?.close()
        releaseAudioResources()

        LiveCaptionState.setRunning(true)
        overlayController.show(onCloseClick = { stopCaptioning() })

        // Bounded queue: drop oldest stale chunks if > 2 are backed up so captions stay live
        val channel = Channel<ByteArray>(capacity = 2, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        chunkChannel = channel

        // Dedicated network consumer coroutine (never blocks AudioRecord)
        networkJob = serviceScope.launch {
            // Ensure latest persisted settings are loaded from DataStore before first request
            settingsRepository.getLatestSettings()

            for (wavBytes in channel) {
                if (!isActive || !LiveCaptionState.isRunning.value) break
                val currentSettings = settingsRepository.cachedSettings
                val contextLines = LiveCaptionState.lines.value.takeLast(2)

                LiveCaptionState.setStatus(CaptionStatus.TRANSLATING)
                val result = GeminiCaptionClient.transcribeOrTranslate(
                    wavBytes = wavBytes,
                    apiKey = currentSettings.geminiApiKey,
                    baseUrl = currentSettings.geminiBaseUrl,
                    model = currentSettings.geminiModel,
                    outputMode = currentSettings.captionOutputMode,
                    recentContext = contextLines
                )
                result.onSuccess { text ->
                    if (text.isNotBlank()) {
                        LiveCaptionState.appendLine(text)
                    }
                    if (LiveCaptionState.isRunning.value) {
                        LiveCaptionState.setStatus(CaptionStatus.LISTENING)
                    }
                }.onFailure { err ->
                    val msg = err.message ?: "Caption error"
                    LiveCaptionState.setError(msg)
                }
            }
        }

        // Dedicated non-blocking AudioRecord producer coroutine
        captureJob = serviceScope.launch {
            try {
                // Always read latest persisted settings directly from storage on startup
                settingsRepository.getLatestSettings()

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
                LiveCaptionState.setStatus(CaptionStatus.LISTENING)

                val readChunk = ShortArray(1600)

                while (isActive && LiveCaptionState.isRunning.value) {
                    val chunkSec = settingsRepository.cachedSettings.captionChunkSeconds.coerceIn(1.5f, 4.0f)
                    val targetSamples = (SAMPLE_RATE * chunkSec).toInt()
                    val chunkBuffer = ShortArray(targetSamples)
                    var collected = 0

                    while (collected < targetSamples && isActive && LiveCaptionState.isRunning.value) {
                        val toRead = minOf(readChunk.size, targetSamples - collected)
                        val read = record.read(readChunk, 0, toRead)
                        if (read > 0) {
                            System.arraycopy(readChunk, 0, chunkBuffer, collected, read)
                            collected += read
                        } else if (read < 0) {
                            break
                        }
                    }

                    if (!isActive || !LiveCaptionState.isRunning.value || collected < SAMPLE_RATE / 2) {
                        continue
                    }

                    // Fast RMS + peak Voice Activity Detection (VAD) to skip silent chunks immediately
                    val rms = GeminiCaptionClient.computeRms(chunkBuffer, collected)
                    val peak = GeminiCaptionClient.computePeak(chunkBuffer, collected)
                    if (rms < SILENCE_RMS_THRESHOLD && peak < SILENCE_PEAK_THRESHOLD) {
                        continue
                    }

                    val pcmBytes = GeminiCaptionClient.shortsToLittleEndianBytes(chunkBuffer, collected)
                    val wavBytes = GeminiCaptionClient.encodePcm16MonoToWav(pcmBytes, SAMPLE_RATE)

                    // Non-blocking enqueue; stale chunks (> 2 backed up) are dropped automatically
                    channel.trySend(wavBytes)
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
        networkJob?.cancel()
        networkJob = null
        chunkChannel?.close()
        chunkChannel = null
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
        networkJob?.cancel()
        chunkChannel?.close()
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
        private const val SILENCE_RMS_THRESHOLD = 160.0
        private const val SILENCE_PEAK_THRESHOLD = 600
    }
}
