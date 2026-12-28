package dev.finevolume.app.ui.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.finevolume.app.data.SettingsRepository
import dev.finevolume.app.domain.AppVolumeManager
import dev.finevolume.app.service.HapticFeedbackManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@Singleton
class VolumeOverlayController @Inject constructor(
    @ApplicationContext private val context: Context,
    val hapticFeedbackManager: HapticFeedbackManager,
    val settingsRepository: SettingsRepository,
    val appVolumeManager: AppVolumeManager
) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private var windowManager: WindowManager? = null
    private var serviceContext: Context? = null
    private var collapsedView: ComposeView? = null
    private var expandedView: ComposeView? = null

    private val _volumeLevel = MutableStateFlow(0f)
    private val _activeStreamType = MutableStateFlow(AudioManager.STREAM_MUSIC)
    private val _volumeKeyEventTick = MutableStateFlow(0L)
    private val _collapsedVisible = MutableStateFlow(false)
    private val _expandedVisible = MutableStateFlow(false)
    private val _isVisible = MutableStateFlow(false)
    private val _isExpanded = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var expandedHideJob: Job? = null
    private var collapsedRemoveJob: Job? = null
    private var expandedRemoveJob: Job? = null
    private var pendingSettingsOpen = false
    private var pendingSystemSoundSettingsOpen = false

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    var onVolumeChange: ((Float) -> Unit)? = null
    var onSettingsClick: (() -> Unit)? = null
    var onMuteClick: (() -> Unit)? = null

    init {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED

        scope.launch {
            settingsRepository.settings.collect { settings ->
                if (!settings.isEnabled) {
                    cancelExitJobs()
                    detachCollapsedViewImmediate()
                    dismissExpandedImmediate()
                    _isVisible.value = false
                    _isExpanded.value = false
                }
            }
        }
    }

    fun attachContext(context: Context) {
        this.serviceContext = context
        this.windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    fun detachContext() {
        cancelExitJobs()
        expandedHideJob?.cancel()
        expandedHideJob = null
        appVolumeManager.stopObserving()
        detachCollapsedViewImmediate()
        dismissExpandedImmediate()
        this.serviceContext = null
        this.windowManager = null
        this.onVolumeChange = null
        this.onSettingsClick = null
        this.onMuteClick = null
    }

    private fun cancelExitJobs() {
        collapsedRemoveJob?.cancel()
        collapsedRemoveJob = null
        expandedRemoveJob?.cancel()
        expandedRemoveJob = null
    }

    fun show(volume: Float, streamType: Int = AudioManager.STREAM_MUSIC) {
        if (serviceContext == null) return
        if (!settingsRepository.cachedSettings.isEnabled) return

        _activeStreamType.value = streamType
        _volumeLevel.value = volume.coerceIn(0f, 1f)
        _volumeKeyEventTick.value = _volumeKeyEventTick.value + 1L

        if (_isExpanded.value) {
            // Cancel mid-exit removal if user presses a volume key while expanded panel is fading out
            expandedRemoveJob?.cancel()
            expandedRemoveJob = null
            _expandedVisible.value = true
            resetExpandedHideTimer()
            return
        }

        scope.launch {
            // If mid-exit animation, cancel view removal and smoothly slide back in
            collapsedRemoveJob?.cancel()
            collapsedRemoveJob = null

            if (collapsedView == null) {
                _isVisible.value = true
                attachCollapsedView()
            } else {
                _isVisible.value = true
                _collapsedVisible.value = true
            }
        }
    }

    private fun handleCollapsedSliderChange(newVolume: Float) {
        val clamped = newVolume.coerceIn(0f, 1f)
        _volumeLevel.value = clamped
        val stream = _activeStreamType.value
        if (stream == AudioManager.STREAM_VOICE_CALL || stream == AudioManager.STREAM_ALARM) {
            try {
                val am = (serviceContext ?: context).getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null) {
                    val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
                    val idx = (clamped * max).roundToInt().coerceIn(0, max)
                    am.setStreamVolume(stream, idx, 0)
                }
            } catch (_: Throwable) {}
        } else {
            onVolumeChange?.invoke(clamped)
        }
    }

    private fun requestCollapsedDismiss() {
        if (collapsedView == null) return
        if (collapsedRemoveJob?.isActive == true) return
        _collapsedVisible.value = false
        collapsedRemoveJob = scope.launch {
            delay(EXIT_ANIM_MS)
            detachCollapsedViewImmediate()
            _isVisible.value = false
            collapsedRemoveJob = null
        }
    }

    private fun requestExpandedDismiss() {
        if (expandedView == null) return
        if (expandedRemoveJob?.isActive == true) return
        expandedHideJob?.cancel()
        expandedHideJob = null
        _expandedVisible.value = false
        expandedRemoveJob = scope.launch {
            delay(EXIT_ANIM_MS)
            dismissExpandedImmediate()
            expandedRemoveJob = null
        }
    }

    private fun resetExpandedHideTimer() {
        expandedHideJob?.cancel()
        expandedHideJob = scope.launch {
            delay(10000L)
            withContext(Dispatchers.Main) {
                requestExpandedDismiss()
            }
        }
    }

    val isExpanded: Boolean get() = _isExpanded.value

    fun dismissExpanded() {
        scope.launch {
            if (_isExpanded.value) {
                requestExpandedDismiss()
            }
        }
    }

    private fun expandDialog() {
        if (!settingsRepository.cachedSettings.isEnabled) return
        if (_isExpanded.value) return
        collapsedRemoveJob?.cancel()
        collapsedRemoveJob = null
        _isExpanded.value = true
        resetExpandedHideTimer()

        scope.launch {
            detachCollapsedViewImmediate()
            _isVisible.value = false
            attachExpandedView()
        }
    }

    private fun ensureLifecycleResumed() {
        if (lifecycleRegistry.currentState < Lifecycle.State.STARTED) {
            lifecycleRegistry.currentState = Lifecycle.State.STARTED
        }
        if (lifecycleRegistry.currentState < Lifecycle.State.RESUMED) {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
    }

    private fun attachCollapsedView() {
        if (collapsedView != null || expandedView != null || serviceContext == null) return
        if (!settingsRepository.cachedSettings.isEnabled) return

        try {
            ensureLifecycleResumed()
            val ctx = serviceContext!!
            _collapsedVisible.value = false

            val view = ComposeView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                elevation = 0f
                setViewTreeLifecycleOwner(this@VolumeOverlayController)
                setViewTreeSavedStateRegistryOwner(this@VolumeOverlayController)
                setViewTreeViewModelStoreOwner(this@VolumeOverlayController)

                setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_OUTSIDE) {
                        requestCollapsedDismiss()
                        true
                    } else {
                        false
                    }
                }

                setContent {
                    MagicOsVolumeTheme {
                        val settings = settingsRepository.cachedSettings
                        MagicOsCollapsedOverlay(
                            volumeFlow = _volumeLevel,
                            streamTypeFlow = _activeStreamType,
                            visibleFlow = _collapsedVisible,
                            keyEventTickFlow = _volumeKeyEventTick,
                            onVolumeChange = { v -> handleCollapsedSliderChange(v) },
                            onExpandClick = { expandDialog() },
                            onRequestDismiss = { requestCollapsedDismiss() },
                            resolution = settings.mediaResolution,
                            hapticLevel = settings.hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                    }
                }
            }

            val dm = ctx.resources.displayMetrics
            val density = dm.density
            val screenHeightPx = dm.heightPixels
            // Upper-middle vertical alignment (~27% from top) aligned near hardware volume buttons
            val collapsedTopOffsetPx = (screenHeightPx * 0.27f).roundToInt()

            // Stable 68dp transparent container width so WindowManager never snaps during thin-bar morph
            // FLAG_NOT_TOUCHABLE is NEVER set so thin-bar taps and drags always register
            val params = WindowManager.LayoutParams(
                (68 * density).roundToInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.RIGHT
                x = 0
                y = collapsedTopOffsetPx
                dimAmount = 0f
            }

            collapsedView = view
            windowManager?.addView(view, params)
            // Flip visible to true on the next UI frame so entry slide-in + fade runs smoothly every time
            view.post {
                if (collapsedView === view && collapsedRemoveJob == null) {
                    _collapsedVisible.value = true
                }
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            collapsedView = null
            _collapsedVisible.value = false
            _isVisible.value = false
        }
    }

    private fun detachCollapsedViewImmediate() {
        _collapsedVisible.value = false
        collapsedView?.let {
            try {
                windowManager?.removeView(it)
            } catch (t: Throwable) {
                t.printStackTrace()
            }
            collapsedView = null
        }
    }

    private fun attachExpandedView() {
        if (expandedView != null || serviceContext == null) return
        if (!settingsRepository.cachedSettings.isEnabled) return

        try {
            ensureLifecycleResumed()
            appVolumeManager.startObserving()
            val ctx = serviceContext!!
            _expandedVisible.value = false

            val view = ComposeView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                elevation = 0f
                setViewTreeLifecycleOwner(this@VolumeOverlayController)
                setViewTreeSavedStateRegistryOwner(this@VolumeOverlayController)
                setViewTreeViewModelStoreOwner(this@VolumeOverlayController)

                setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_OUTSIDE) {
                        requestExpandedDismiss()
                        true
                    } else {
                        false
                    }
                }

                setContent {
                    MagicOsVolumeTheme {
                        MagicOsExpandedPanel(
                            volumeFlow = _volumeLevel,
                            visibleFlow = _expandedVisible,
                            onVolumeChange = { v ->
                                _volumeLevel.value = v
                                onVolumeChange?.invoke(v)
                                resetExpandedHideTimer()
                            },
                            onRequestClose = { requestExpandedDismiss() },
                            onSystemSoundSettingsClick = {
                                pendingSystemSoundSettingsOpen = true
                                requestExpandedDismiss()
                            },
                            onFineVolumeSettingsClick = {
                                pendingSettingsOpen = true
                                requestExpandedDismiss()
                            },
                            onInteraction = { resetExpandedHideTimer() },
                            appVolumeManager = appVolumeManager,
                            settingsRepository = settingsRepository,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                    }
                }
            }

            expandedView = view

            val screenHeightPx = ctx.resources.displayMetrics.heightPixels
            // Upper-middle positioning (~20% from top, centered clearly above vertical midpoint)
            val expandedTopOffsetPx = (screenHeightPx * 0.20f).roundToInt()

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = expandedTopOffsetPx
                dimAmount = 0f
            }

            windowManager?.addView(expandedView, params)
            view.post {
                if (expandedView === view && expandedRemoveJob == null) {
                    _expandedVisible.value = true
                }
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            expandedView = null
            _expandedVisible.value = false
            _isExpanded.value = false
            _isVisible.value = false
        }
    }

    private fun dismissExpandedImmediate() {
        expandedHideJob?.cancel()
        expandedHideJob = null
        _expandedVisible.value = false
        appVolumeManager.stopObserving()
        val view = expandedView ?: return
        expandedView = null
        try {
            windowManager?.removeView(view)
        } catch (t: Throwable) {
            t.printStackTrace()
        }
        _isExpanded.value = false
        _isVisible.value = false

        if (pendingSystemSoundSettingsOpen) {
            pendingSystemSoundSettingsOpen = false
            try {
                val targetCtx = serviceContext ?: context
                val soundIntent = Intent(Settings.ACTION_SOUND_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                targetCtx.startActivity(soundIntent)
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        } else if (pendingSettingsOpen) {
            pendingSettingsOpen = false
            try {
                onSettingsClick?.invoke()
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        }
    }

    companion object {
        private const val EXIT_ANIM_MS = 220L
    }
}

internal fun cycleRingerMode(context: Context, audioManager: AudioManager): Int {
    return try {
        val notifManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        val current = audioManager.ringerMode
        val hasDnd = try {
            notifManager?.isNotificationPolicyAccessGranted == true
        } catch (_: Exception) { false }

        val nextMode = when (current) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
            AudioManager.RINGER_MODE_VIBRATE -> {
                if (hasDnd) {
                    AudioManager.RINGER_MODE_SILENT
                } else {
                    try {
                        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                        Toast.makeText(context, "Grant DND permission for Silent mode", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {}
                    AudioManager.RINGER_MODE_NORMAL
                }
            }
            AudioManager.RINGER_MODE_SILENT -> AudioManager.RINGER_MODE_NORMAL
            else -> AudioManager.RINGER_MODE_NORMAL
        }

        try {
            audioManager.ringerMode = nextMode
        } catch (e: Exception) {
            e.printStackTrace()
            try { audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE } catch (_: Exception) {}
        }
        audioManager.ringerMode
    } catch (e: Exception) {
        e.printStackTrace()
        AudioManager.RINGER_MODE_NORMAL
    }
}
