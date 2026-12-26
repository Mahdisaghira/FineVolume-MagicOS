package dev.finevolume.app.ui.overlay

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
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
    private val _isVisible = MutableStateFlow(false)
    private val _isExpanded = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var hideJob: Job? = null
    private var dismissCollapsedHandler: (() -> Unit)? = null
    private var dismissExpandedHandler: (() -> Unit)? = null
    private var pendingSettingsOpen = false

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

        if (_isExpanded.value) {
            resetHideTimer()
            return
        }

        scope.launch {
            if (!_isVisible.value) {
                _isVisible.value = true
                attachCollapsedView()
            }
        }

        resetHideTimer()
    }

    private fun resetHideTimer() {
        hideJob?.cancel()
        val timeout = if (_isExpanded.value) 10000L else 3000L
        hideJob = scope.launch {
            delay(timeout)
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
        resetHideTimer()

        scope.launch {
            detachCollapsedView()
            _isVisible.value = false
            attachExpandedView()
        }
    }

    private fun applyOptionalBlur(params: WindowManager.LayoutParams, radiusDp: Int) {
        params.dimAmount = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val wm = windowManager
                if (wm != null && wm.isCrossWindowBlurEnabled) {
                    val density = serviceContext?.resources?.displayMetrics?.density ?: 3f
                    params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    params.blurBehindRadius = (radiusDp * density).roundToInt().coerceIn(8, 80)
                }
            } catch (_: Throwable) {}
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
                            onVolumeChange = { v ->
                                _volumeLevel.value = v
                                onVolumeChange?.invoke(v)
                                resetHideTimer()
                            },
                            onExpandClick = { expandDialog() },
                            onInteraction = { resetHideTimer() },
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
                x = (12 * density).roundToInt()
                y = 0
                applyOptionalBlur(this, radiusDp = 18)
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
                                resetHideTimer()
                            },
                            onClose = { dismissExpandedInternal() },
                            onSettingsClick = {
                                pendingSettingsOpen = true
                                dismissExpandedHandler?.invoke() ?: dismissExpandedInternal()
                            },
                            onInteraction = { resetHideTimer() },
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
                x = (12 * density).roundToInt()
                y = 0
                applyOptionalBlur(this, radiusDp = 24)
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
        if (pendingSettingsOpen) {
            pendingSettingsOpen = false
            try {
                onSettingsClick?.invoke()
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        }
    }
}

object LiveCaptionHelper {
    fun isEnabled(context: Context): Boolean {
        return try {
            val odi = Settings.Secure.getInt(context.contentResolver, "odi_captions_enabled", -1)
            if (odi != -1) {
                odi == 1
            } else {
                val acc = Settings.Secure.getInt(context.contentResolver, "accessibility_captioning_enabled", -1)
                if (acc != -1) {
                    acc == 1
                } else {
                    val captioning = context.getSystemService(Context.CAPTIONING_SERVICE) as? android.view.accessibility.CaptioningManager
                    captioning?.isEnabled ?: false
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun toggle(context: Context, onStateChanged: (Boolean) -> Unit) {
        val currentState = isEnabled(context)
        val targetState = !currentState
        val targetVal = if (targetState) 1 else 0
        var toggled = false

        try {
            Settings.Secure.putInt(context.contentResolver, "odi_captions_enabled", targetVal)
            Settings.Secure.putInt(context.contentResolver, "accessibility_captioning_enabled", targetVal)
            toggled = true
        } catch (_: Throwable) {}

        if (!toggled) {
            try {
                if (rikka.shizuku.Shizuku.pingBinder() &&
                    rikka.shizuku.Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    val newProcMethod = rikka.shizuku.Shizuku::class.java.getDeclaredMethod(
                        "newProcess",
                        Array<String>::class.java,
                        Array<String>::class.java,
                        String::class.java
                    )
                    newProcMethod.isAccessible = true
                    val p = newProcMethod.invoke(
                        null,
                        arrayOf("settings", "put", "secure", "odi_captions_enabled", targetVal.toString()),
                        null,
                        null
                    ) as? java.lang.Process
                    p?.waitFor()

                    val p2 = newProcMethod.invoke(
                        null,
                        arrayOf("settings", "put", "secure", "accessibility_captioning_enabled", targetVal.toString()),
                        null,
                        null
                    ) as? java.lang.Process
                    p2?.waitFor()
                    toggled = true
                }
            } catch (_: Throwable) {}
        }

        if (!toggled) {
            try {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "settings put secure odi_captions_enabled $targetVal; settings put secure accessibility_captioning_enabled $targetVal"))
                if (p.waitFor() == 0) {
                    toggled = true
                }
            } catch (_: Throwable) {}
        }

        if (toggled) {
            onStateChanged(targetState)
            Toast.makeText(
                context,
                if (targetState) "Live Caption On" else "Live Caption Off",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val intents = listOf(
            Intent("com.android.settings.action.LIVE_CAPTION"),
            Intent(Settings.ACTION_CAPTIONING_SETTINGS),
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                Toast.makeText(context, "Opening Live Caption Settings", Toast.LENGTH_SHORT).show()
                return
            } catch (_: Throwable) {}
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
