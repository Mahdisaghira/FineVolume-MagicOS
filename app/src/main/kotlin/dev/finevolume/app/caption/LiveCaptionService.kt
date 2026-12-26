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

        // Capacity 1 with DROP_OLDEST: drop stale queued chunks if more than 1 chunk is waiting
        val channel = Channel<ByteArray>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        chunkChannel = channel

        // Dedicated SSE streaming network consumer coroutine (never blocks AudioRecord)
        networkJob = serviceScope.launch {
            settingsRepository.getLatestSettings()

            for (wavBytes in channel) {
                if (!isActive || !LiveCaptionState.isRunning.value) break
                val currentSettings = settingsRepository.cachedSettings

                LiveCaptionState.setStatus(CaptionStatus.TRANSLATING)
                val result = GeminiCaptionClient.streamTranscribeOrTranslate(
                    wavBytes = wavBytes,
                    apiKey = currentSettings.geminiApiKey,
                    baseUrl = currentSettings.geminiBaseUrl,
                    model = currentSettings.geminiModel,
                    outputMode = currentSettings.captionOutputMode,
                    onPartialText = { partial ->
                        if (LiveCaptionState.isRunning.value) {
                            LiveCaptionState.updateStreamingLine(partial)
                        }
                    }
                )
                result.onSuccess { finalText ->
                    LiveCaptionState.commitStreamingLine(finalText)
                    if (LiveCaptionState.isRunning.value) {
                        LiveCaptionState.setStatus(CaptionStatus.LISTENING)
                    }
                }.onFailure { err ->
                    val msg = err.message ?: "Caption error"
                    LiveCaptionState.setError(msg)
                }
            }
        }

        // Dedicated non-blocking AudioRecord producer coroutine with 8kHz downsample + pause-triggered VAD flush
        captureJob = serviceScope.launch {
            try {
                settingsRepository.getLatestSettings()

                val minBuf = AudioRecord.getMinBufferSize(
                    CAPTURE_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(CAPTURE_SAMPLE_RATE * 2)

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
                        .setSampleRate(CAPTURE_SAMPLE_RATE)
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
                        CAPTURE_SAMPLE_RATE,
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

                // 50ms read frames at 16kHz (800 samples) for responsive pause detection
                val readFrame = ShortArray(READ_FRAME_SAMPLES)
                val preRollFrame = ShortArray(READ_FRAME_SAMPLES)
                var preRollSize = 0

                while (isActive && LiveCaptionState.isRunning.value) {
                    val maxChunkSec = settingsRepository.cachedSettings.captionChunkSeconds.coerceIn(1.0f, 4.0f)
                    val maxSamples = (CAPTURE_SAMPLE_RATE * maxChunkSec).toInt()
                    val chunkBuffer = ShortArray(maxSamples)

                    var collected = 0
                    var hasSpeech = false
                    var speechSamples = 0
                    var trailingSilenceSamples = 0

                    while (collected < maxSamples && isActive && LiveCaptionState.isRunning.value) {
                        val toRead = minOf(readFrame.size, maxSamples - collected)
                        val read = record.read(readFrame, 0, toRead)
                        if (read < 0) break
                        if (read == 0) continue

                        val frameRms = GeminiCaptionClient.computeRms(readFrame, read)
                        val framePeak = GeminiCaptionClient.computePeak(readFrame, read)
                        val frameHasSpeech = frameRms >= SILENCE_RMS_THRESHOLD || framePeak >= SILENCE_PEAK_THRESHOLD

                        if (!hasSpeech) {
                            if (frameHasSpeech) {
                                hasSpeech = true
                                // Prepend 50ms pre-roll so the first syllable is never clipped
                                if (preRollSize > 0) {
                                    val copyPre = minOf(preRollSize, maxSamples - collected)
                                    System.arraycopy(preRollFrame, 0, chunkBuffer, collected, copyPre)
                                    collected += copyPre
                                    preRollSize = 0
                                }
                                val copyNow = minOf(read, maxSamples - collected)
                                System.arraycopy(readFrame, 0, chunkBuffer, collected, copyNow)
                                collected += copyNow
                                speechSamples += copyNow
                                trailingSilenceSamples = 0
                            } else {
                                // Skip leading silence while keeping a 50ms pre-roll frame
                                System.arraycopy(readFrame, 0, preRollFrame, 0, read)
                                preRollSize = read
                            }
                        } else {
                            val copyNow = minOf(read, maxSamples - collected)
                            System.arraycopy(readFrame, 0, chunkBuffer, collected, copyNow)
                            collected += copyNow

                            if (frameHasSpeech) {
                                speechSamples += copyNow
                                trailingSilenceSamples = 0
                            } else {
                                trailingSilenceSamples += copyNow
                            }

                            // Smart pause-triggered early flush: >= 0.8s speech followed by ~350ms pause
                            if (speechSamples >= MIN_SPEECH_BEFORE_FLUSH_SAMPLES &&
                                trailingSilenceSamples >= PAUSE_FLUSH_SILENCE_SAMPLES
                            ) {
                                break
                            }
                        }
                    }

                    if (!isActive || !LiveCaptionState.isRunning.value || !hasSpeech || collected < MIN_VALID_CHUNK_SAMPLES) {
                        continue
                    }

                    // Downsample 16kHz -> 8kHz Mono PCM (50% smaller upload payload)
                    val downsampled8k = GeminiCaptionClient.downsample16kTo8k(chunkBuffer, collected)
                    val pcmBytes = GeminiCaptionClient.shortsToLittleEndianBytes(downsampled8k, downsampled8k.size)
                    val wavBytes = GeminiCaptionClient.encodePcm16MonoToWav(pcmBytes, UPLOAD_SAMPLE_RATE)

                    // Non-blocking enqueue; stale queued chunks (> 1 waiting) are dropped automatically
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

        private const val CAPTURE_SAMPLE_RATE = 16000
        private const val UPLOAD_SAMPLE_RATE = 8000
        private const val READ_FRAME_SAMPLES = 800 // 50ms at 16kHz
        private const val MIN_SPEECH_BEFORE_FLUSH_SAMPLES = 12800 // 0.8s at 16kHz
        private const val PAUSE_FLUSH_SILENCE_SAMPLES = 5600 // 350ms at 16kHz
        private const val MIN_VALID_CHUNK_SAMPLES = 4000 // 0.25s minimum valid audio

        private const val SILENCE_RMS_THRESHOLD = 160.0
        private const val SILENCE_PEAK_THRESHOLD = 600
    }
}
