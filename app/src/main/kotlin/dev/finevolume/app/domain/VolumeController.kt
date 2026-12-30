package dev.finevolume.app.domain

import android.media.AudioManager
import dev.finevolume.app.backend.BackendSelector
import dev.finevolume.app.data.SettingsRepository
import dev.finevolume.app.domain.model.AudioStream
import dev.finevolume.app.domain.model.VolumeState
import dev.finevolume.app.ui.overlay.VolumeOverlayController
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-level API for mutating volume state.
 * Translates intent ("step up") into concrete position changes on the active backend.
 */
@Singleton
class VolumeController @Inject constructor(
    private val backendSelector: BackendSelector,
    private val settingsRepository: SettingsRepository,
    private val profileManager: ProfileManager,
    private val volumeOverlayController: VolumeOverlayController
) {
    private val backend get() = backendSelector.activeBackend.value

    /**
     * Returns the true effective resolution — never more than the backend can provide.
     * This is what the UI should display as the actual capability.
     */
    fun effectiveResolution(@Suppress("UNUSED_PARAMETER") stream: AudioStream): Int {
        return backend.capabilities().effectiveResolution
    }

    /**
     * Effective resolution given a requested resolution.
     * Returns min(requested, backend capability).
     */
    fun effectiveResolution(@Suppress("UNUSED_PARAMETER") stream: AudioStream, requested: Int): Int =
        min(requested, backend.capabilities().effectiveResolution)

    suspend fun getState(stream: AudioStream): VolumeState =
        backend.getState(stream)

    private val mutex = kotlinx.coroutines.sync.Mutex()
    
    // Maintain internal precise position to prevent rounding loss on small increments
    private val precisePositions = mutableMapOf<AudioStream, Float>()
    private val lastUpdateTime = mutableMapOf<AudioStream, Long>()

   suspend fun stepUp(stream: AudioStream, steps: Int) {
        stepInternal(stream, steps, deltaSign = +1)
    }

    suspend fun stepDown(stream: AudioStream, steps: Int) {
        stepInternal(stream, steps, deltaSign = -1)
    }

    private suspend fun stepInternal(stream: AudioStream, steps: Int, deltaSign: Int) {
        val requested = settingsRepository.cachedSettings.mediaResolution.coerceAtLeast(1)
        val caps = backend.capabilities()
        val now = android.os.SystemClock.uptimeMillis()

        val newPosition = mutex.withLock {
            val state = backend.getState(stream)
            val nativeMax = state.nativeMax.coerceAtLeast(1)

            val pos = if (!caps.supportsSubStepGain) {
                // Native integer backend: guarantee at least 1 real hardware step on every press (including first press)
                val stepCount = max(1, ((steps.toFloat() / requested.toFloat()) * nativeMax.toFloat()).roundToInt())
                val nextIndex = (state.nativeIndex + deltaSign * stepCount).coerceIn(0, nativeMax)
                nextIndex.toFloat() / nativeMax.toFloat()
            } else {
                // Shizuku sub-step backend: apply fine fractional delta immediately from live or recent precise position
                val lastTime = lastUpdateTime[stream] ?: 0L
                val currentPos = if (now - lastTime < 1500L && precisePositions.containsKey(stream)) {
                    precisePositions[stream]!!
                } else {
                    state.position
                }
                val delta = (steps.toFloat() / requested.toFloat()) * deltaSign
                (currentPos + delta).coerceIn(0f, 1f)
            }

            precisePositions[stream] = pos
            lastUpdateTime[stream] = now
            pos
        }

        backend.setPosition(stream, newPosition)
        volumeOverlayController.show(newPosition, stream.androidStream)
    }


   

    suspend fun setAbsolute(stream: AudioStream, position: Float) {
        val pos = position.coerceIn(0f, 1f)
        val now = android.os.SystemClock.uptimeMillis()
        mutex.withLock {
            precisePositions[stream] = pos
            lastUpdateTime[stream] = now
        }
        backend.setPosition(stream, pos)
    }
}
