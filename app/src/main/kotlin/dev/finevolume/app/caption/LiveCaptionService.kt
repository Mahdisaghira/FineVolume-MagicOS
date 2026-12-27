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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

private data class AudioChunkPayload(
    val seqId: Long,
    val createdAtMs: Long,
    val wavBytes: ByteArray
)

@AndroidEntryPoint
class LiveCaptionService : Service() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var overlayController: LiveCaptionOverlayController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var captureJob: Job? = null
    private val networkJobs = mutableListOf<Job>()
    private var chunkChannel: Channel<AudioChunkPayload>? = null
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null

    private val chunkSeqCounter = AtomicLong(0L)
    private val inFlightRequests = AtomicInteger(0)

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

    private fun cancelWorkers() {
        captureJob?.cancel()
        captureJob = null
        networkJobs.forEach { it.cancel() }
        networkJobs.clear()
        chunkChannel?.close()
        chunkChannel = null
        inFlightRequests.set(0)
    }

    @SuppressLint("MissingPermission")
    private fun startCaptureLoop(useMediaProjection: Boolean, resultCode: Int, resultData: Intent?) {
        cancelWorkers()
        releaseAudioResources()
        chunkSeqCounter.set(0L)

        LiveCaptionState.setRunning(true)
        overlayController.show(onCloseClick = { stopCaptioning() })

        // Conflated / latest-only channel so stale chunks never accumulate in a queue
        val channel = Channel<AudioChunkPayload>(capacity = Channel.CONFLATED)
        chunkChannel = channel

        // Up to 2 concurrent in-flight SSE requests tracked by sequence ID
        repeat(MAX_CONCURRENT_REQUESTS) {
            val worker = serviceScope.launch {
                settingsRepository.getLatestSettings()

                for (chunk in channel) {
                    if (!isActive || !LiveCaptionState.isRunning.value) break

                    // Drop any queued chunk older than 2.5s so captions never drift behind live audio
                    val ageMs = System.currentTimeMillis() - chunk.createdAtMs
                    if (ageMs > MAX_QUEUED_CHUNK_AGE_MS) continue

                    val currentSettings = settingsRepository.cachedSettings
                    val prevLine = LiveCaptionState.lastCommittedLine()

                    inFlightRequests.incrementAndGet()
                    LiveCaptionState.setStatus(CaptionStatus.TRANSLATING)
                    try {
                        val result = GeminiCaptionClient.streamTranscribeOrTranslate(
                            wavBytes = chunk.wavBytes,
                            apiKey = currentSettings.geminiApiKey,
                            baseUrl = currentSettings.geminiBaseUrl,
                            model = currentSettings.geminiModel,
                            outputMode = currentSettings.captionOutputMode,
                            previousLine = prevLine,
                            onPartialText = { partial ->
                                if (LiveCaptionState.isRunning.value) {
                                    LiveCaptionState.updateStreamingLine(chunk.seqId, partial)
                                }
                            }
                        )
                        result.onSuccess { finalText ->
                            LiveCaptionState.commitStreamingLine(chunk.seqId, finalText)
                        }.onFailure { err ->
                            val msg = err.message ?: "Caption error"
                            LiveCaptionState.setErrorForSequence(chunk.seqId, msg)
                        }
                    } finally {
                        val remaining = inFlightRequests.decrementAndGet().coerceAtLeast(0)
                        if (remaining == 0 &&
                            LiveCaptionState.isRunning.value &&
                            LiveCaptionState.status.value != CaptionStatus.ERROR
                        ) {
                            LiveCaptionState.setStatus(CaptionStatus.LISTENING)
                        }
                    }
                }
            }
            networkJobs.add(worker)
        }

        // Dedicated non-blocking 16kHz AudioRecord producer with 250ms rolling overlap + 250ms pause VAD flush
        captureJob = serviceScope.launch {
            try {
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

                // 50ms read frames at 16kHz (800 samples)
                val readFrame = ShortArray(READ_FRAME_SAMPLES)
                val preRollFrame = ShortArray(READ_FRAME_SAMPLES)
                var preRollSize = 0

                // 250ms rolling overlap buffer from the end of the previous chunk
                val overlapTail = ShortArray(OVERLAP_SAMPLES)
                var overlapTailSize = 0
                var lastChunkFlushMs = 0L

                while (isActive && LiveCaptionState.isRunning.value) {
                    val maxChunkSec = settingsRepository.cachedSettings.captionChunkSeconds.coerceIn(1.0f, 4.0f)
                    val maxSamples = (SAMPLE_RATE * maxChunkSec).toInt()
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

                            // Pause-triggered early flush: >= 0.9s speech followed by ~250ms silence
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

                    val nowMs = System.currentTimeMillis()
                    val useOverlap = overlapTailSize > 0 && (nowMs - lastChunkFlushMs) <= OVERLAP_CONTINUITY_WINDOW_MS
                    val finalSamples = if (useOverlap) {
                        val combined = ShortArray(overlapTailSize + collected)
                        System.arraycopy(overlapTail, 0, combined, 0, overlapTailSize)
                        System.arraycopy(chunkBuffer, 0, combined, overlapTailSize, collected)
                        combined
                    } else {
                        chunkBuffer.copyOf(collected)
                    }

                    // Save last 250ms of current chunk as rolling overlap for next chunk
                    val tailCount = minOf(collected, OVERLAP_SAMPLES)
                    System.arraycopy(chunkBuffer, collected - tailCount, overlapTail, 0, tailCount)
                    overlapTailSize = tailCount
                    lastChunkFlushMs = nowMs

                    // Encode directly at 16kHz 16-bit Mono PCM WAV for crisp consonant clarity
                    val pcmBytes = GeminiCaptionClient.shortsToLittleEndianBytes(finalSamples, finalSamples.size)
                    val wavBytes = GeminiCaptionClient.encodePcm16MonoToWav(pcmBytes, SAMPLE_RATE)

                    val payload = AudioChunkPayload(
                        seqId = chunkSeqCounter.incrementAndGet(),
                        createdAtMs = nowMs,
                        wavBytes = wavBytes
                    )
                    channel.trySend(payload)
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
        cancelWorkers()
        releaseAudioResources()
        overlayController.hide()
        LiveCaptionState.reset()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {}
        stopSelf()
    }

    override fun onDestroy() {
        cancelWorkers()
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
        private const val READ_FRAME_SAMPLES = 800 // 50ms at 16kHz
        private const val OVERLAP_SAMPLES = 4000 // 250ms rolling audio overlap at 16kHz
        private const val OVERLAP_CONTINUITY_WINDOW_MS = 1500L
        private const val MIN_SPEECH_BEFORE_FLUSH_SAMPLES = 14400 // 0.9s at 16kHz
        private const val PAUSE_FLUSH_SILENCE_SAMPLES = 4000 // 250ms at 16kHz
        private const val MIN_VALID_CHUNK_SAMPLES = 4000 // 0.25s minimum valid audio

        private const val MAX_CONCURRENT_REQUESTS = 2
        private const val MAX_QUEUED_CHUNK_AGE_MS = 2500L

        private const val SILENCE_RMS_THRESHOLD = 160.0
        private const val SILENCE_PEAK_THRESHOLD = 600
    }
}
