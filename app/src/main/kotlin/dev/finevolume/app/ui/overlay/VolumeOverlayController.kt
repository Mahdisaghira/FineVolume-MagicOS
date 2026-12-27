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
    private val _volumeKeyEventTick = MutableStateFlow(0L)
    private val _isVisible = MutableStateFlow(false)
    private val _isExpanded = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var hideJob: Job? = null
    private var dismissCollapsedHandler: (() -> Unit)? = null
    private var dismissExpandedHandler: (() -> Unit)? = null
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
                    detachCollapsedView()
                    dismissExpandedInternal()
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
        hideJob?.cancel()
        hideJob = null
        dismissCollapsedHandler = null
        dismissExpandedHandler = null
        appVolumeManager.stopObserving()
        detachCollapsedView()
        dismissExpandedInternal()
        this.serviceContext = null
        this.windowManager = null
        this.onVolumeChange = null
        this.onSettingsClick = null
        this.onMuteClick = null
    }

    fun show(volume: Float) {
        if (serviceContext == null) return
        if (!settingsRepository.cachedSettings.isEnabled) return

        _volumeLevel.value = volume.coerceIn(0f, 1f)
        _volumeKeyEventTick.value = _volumeKeyEventTick.value + 1L

        if (_isExpanded.value) {
            resetExpandedHideTimer()
            return
        }

        scope.launch {
            if (!_isVisible.value) {
                _isVisible.value = true
                attachCollapsedView()
            }
        }
    }

    private fun resetExpandedHideTimer() {
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(10000L)
            hide()
        }
    }

    private suspend fun hide() {
        withContext(Dispatchers.Main) {
            if (_isExpanded.value) {
                dismissExpandedHandler?.invoke() ?: dismissExpandedInternal()
            } else {
                dismissCollapsedHandler?.invoke() ?: run {
                    detachCollapsedView()
                    _isVisible.value = false
                }
            }
        }
    }

    val isExpanded: Boolean get() = _isExpanded.value

    fun dismissExpanded() {
        scope.launch {
            if (_isExpanded.value) {
                dismissExpandedHandler?.invoke() ?: dismissExpandedInternal()
            }
        }
    }

    private fun expandDialog() {
        if (!settingsRepository.cachedSettings.isEnabled) return
        if (_isExpanded.value) return
        _isExpanded.value = true
        resetExpandedHideTimer()

        scope.launch {
            detachCollapsedView()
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

            collapsedView = ComposeView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                elevation = 0f
                setViewTreeLifecycleOwner(this@VolumeOverlayController)
                setViewTreeSavedStateRegistryOwner(this@VolumeOverlayController)
                setViewTreeViewModelStoreOwner(this@VolumeOverlayController)

                setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_OUTSIDE) {
                        scope.launch {
                            dismissCollapsedHandler?.invoke() ?: run {
                                detachCollapsedView()
                                _isVisible.value = false
                            }
                        }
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
                            keyEventTickFlow = _volumeKeyEventTick,
                            onVolumeChange = { v ->
                                _volumeLevel.value = v
                                onVolumeChange?.invoke(v)
                            },
                            onExpandClick = { expandDialog() },
                            onDismissed = {
                                detachCollapsedView()
                                _isVisible.value = false
                            },
                            onRegisterDismissHandler = { handler ->
                                dismissCollapsedHandler = handler
                            },
                            resolution = settings.mediaResolution,
                            hapticLevel = settings.hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                    }
                }
            }

            val density = ctx.resources.displayMetrics.density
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
                gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
                // Base 6dp edge margin; full pill adds 4dp internal padding (= 10dp total), thin bar sits at 6dp
                x = (6 * density).roundToInt()
                y = 0
                dimAmount = 0f
            }

            windowManager?.addView(collapsedView, params)
        } catch (t: Throwable) {
            t.printStackTrace()
            collapsedView = null
            dismissCollapsedHandler = null
        }
    }

    private fun detachCollapsedView() {
        dismissCollapsedHandler = null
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

            val view = ComposeView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                elevation = 0f
                setViewTreeLifecycleOwner(this@VolumeOverlayController)
                setViewTreeSavedStateRegistryOwner(this@VolumeOverlayController)
                setViewTreeViewModelStoreOwner(this@VolumeOverlayController)

                setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_OUTSIDE) {
                        scope.launch {
                            dismissExpandedHandler?.invoke() ?: dismissExpandedInternal()
                        }
                        true
                    } else {
                        false
                    }
                }

                setContent {
                    MagicOsVolumeTheme {
                        MagicOsExpandedPanel(
                            volumeFlow = _volumeLevel,
                            onVolumeChange = { v ->
                                _volumeLevel.value = v
                                onVolumeChange?.invoke(v)
                                resetExpandedHideTimer()
                            },
                            onClose = { dismissExpandedInternal() },
                            onSystemSoundSettingsClick = {
                                pendingSystemSoundSettingsOpen = true
                                dismissExpandedHandler?.invoke() ?: dismissExpandedInternal()
                            },
                            onFineVolumeSettingsClick = {
                                pendingSettingsOpen = true
                                dismissExpandedHandler?.invoke() ?: dismissExpandedInternal()
                            },
                            onInteraction = { resetExpandedHideTimer() },
                            onRegisterDismissHandler = { handler ->
                                dismissExpandedHandler = handler
                            },
                            appVolumeManager = appVolumeManager,
                            settingsRepository = settingsRepository,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                    }
                }
            }

            expandedView = view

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
                gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
                x = 0
                y = 0
                dimAmount = 0f
            }

            windowManager?.addView(expandedView, params)
        } catch (t: Throwable) {
            t.printStackTrace()
            expandedView = null
            _isExpanded.value = false
            _isVisible.value = false
        }
    }

    private fun dismissExpandedInternal() {
        hideJob?.cancel()
        hideJob = null
        appVolumeManager.stopObserving()
        val view = expandedView ?: return
        expandedView = null
        dismissExpandedHandler = null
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
