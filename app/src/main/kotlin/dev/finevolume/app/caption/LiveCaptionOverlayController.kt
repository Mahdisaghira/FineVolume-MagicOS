package dev.finevolume.app.caption

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import dev.finevolume.app.data.AppThemeStyle
import dev.finevolume.app.data.CaptionOutputMode
import dev.finevolume.app.data.SettingsRepository
import dev.finevolume.app.ui.theme.NordicAuroraPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@Singleton
class LiveCaptionOverlayController @Inject constructor(
    private val settingsRepository: SettingsRepository
) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private var serviceContext: Context? = null
    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var overlayLayoutParams: WindowManager.LayoutParams? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    init {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    fun attachContext(context: Context) {
        this.serviceContext = context
        this.windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    fun detachContext() {
        hide()
        this.serviceContext = null
        this.windowManager = null
    }

    fun show(onCloseClick: () -> Unit) {
        scope.launch {
            if (overlayView != null) return@launch
            val ctx = serviceContext ?: return@launch
            val wm = windowManager ?: return@launch

            try {
                if (lifecycleRegistry.currentState < Lifecycle.State.STARTED) {
                    lifecycleRegistry.currentState = Lifecycle.State.STARTED
                }
                if (lifecycleRegistry.currentState < Lifecycle.State.RESUMED) {
                    lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                }

                val density = ctx.resources.displayMetrics.density
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    x = 0
                    y = (110 * density).roundToInt()
                    dimAmount = 0f
                }

                val view = ComposeView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    elevation = 0f
                    setViewTreeLifecycleOwner(this@LiveCaptionOverlayController)
                    setViewTreeSavedStateRegistryOwner(this@LiveCaptionOverlayController)
                    setViewTreeViewModelStoreOwner(this@LiveCaptionOverlayController)

                    setContent {
                        LiveCaptionFloatingCard(
                            settingsRepository = settingsRepository,
                            onDrag = { dx, dy ->
                                val lp = overlayLayoutParams ?: return@LiveCaptionFloatingCard
                                lp.x += dx.roundToInt()
                                lp.y -= dy.roundToInt()
                                try {
                                    wm.updateViewLayout(this, lp)
                                } catch (_: Throwable) {}
                            },
                            onCloseClick = onCloseClick
                        )
                    }
                }

                overlayLayoutParams = params
                overlayView = view
                wm.addView(view, params)
            } catch (t: Throwable) {
                t.printStackTrace()
                overlayView = null
                overlayLayoutParams = null
            }
        }
    }

    fun hide() {
        scope.launch {
            overlayView?.let { view ->
                try {
                    windowManager?.removeView(view)
                } catch (_: Throwable) {}
            }
            overlayView = null
            overlayLayoutParams = null
        }
    }
}

@Composable
private fun LiveCaptionFloatingCard(
    settingsRepository: SettingsRepository,
    onDrag: (Float, Float) -> Unit,
    onCloseClick: () -> Unit
) {
    val feed by LiveCaptionState.feed.collectAsState()
    val status by LiveCaptionState.status.collectAsState()
    val errorMsg by LiveCaptionState.errorMessage.collectAsState()
    val lastSpeechTs by LiveCaptionState.lastSpeechTimestampMs.collectAsState()
    val settings by settingsRepository.settings.collectAsState(initial = settingsRepository.cachedSettings)

    val configNight = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val isDark = configNight || isSystemInDarkTheme()
    val isNordic = settings.themeStyle == AppThemeStyle.NORDIC_AURORA

    // Auto-clear stale lines and gently fade if no new text arrives for 6 seconds
    var isQuietFade by remember { mutableStateOf(false) }
    LaunchedEffect(lastSpeechTs, status) {
        isQuietFade = false
        if ((status == CaptionStatus.LISTENING || status == CaptionStatus.TRANSLATING) && lastSpeechTs > 0L) {
            delay(6000L)
            LiveCaptionState.clearCaptions()
            isQuietFade = true
        }
    }
    val containerAlpha by animateFloatAsState(
        targetValue = if (isQuietFade) 0.55f else 1.0f,
        animationSpec = tween(350),
        label = "caption_silence_fade"
    )

    val cardBg = if (isNordic) {
        if (isDark) NordicAuroraPalette.DarkCaptionSurface else NordicAuroraPalette.LightCaptionSurface
    } else {
        if (isDark) Color(0xEB18191D) else Color(0xF0F5F7FA)
    }
    val cardBorder = if (isNordic) {
        if (isDark) NordicAuroraPalette.DarkBorder else NordicAuroraPalette.LightBorder
    } else {
        if (isDark) Color(0x26FFFFFF) else Color(0x22000000)
    }
    val textPrimary = if (isNordic) {
        if (isDark) NordicAuroraPalette.DarkTextPrimary else NordicAuroraPalette.LightTextPrimary
    } else {
        if (isDark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    }
    val textMuted = if (isNordic) {
        if (isDark) NordicAuroraPalette.DarkTextSecondary else NordicAuroraPalette.LightTextSecondary
    } else {
        if (isDark) Color(0x99F5F5F7) else Color(0x991C1C1E)
    }
    val closeBtnBg = if (isNordic) {
        if (isDark) Color(0xFF1C2A30) else NordicAuroraPalette.LightTrackInactive
    } else {
        if (isDark) Color(0x1FFFFFFF) else Color(0x14000000)
    }

    val dotColor = if (isNordic) {
        when (status) {
            CaptionStatus.LISTENING -> NordicAuroraPalette.EmeraldLuminous
            CaptionStatus.TRANSLATING -> NordicAuroraPalette.EmeraldLuminous
            CaptionStatus.RECONNECTING -> if (isDark) NordicAuroraPalette.GlacierFgDark else NordicAuroraPalette.GlacierFgLight
            CaptionStatus.ERROR -> Color(0xFFFF453A)
            CaptionStatus.IDLE -> textMuted
        }
    } else {
        when (status) {
            CaptionStatus.LISTENING -> Color(0xFF007DFF)
            CaptionStatus.TRANSLATING -> Color(0xFF34C759)
            CaptionStatus.RECONNECTING -> Color(0xFFFF9F0A)
            CaptionStatus.ERROR -> Color(0xFFFF3B30)
            CaptionStatus.IDLE -> textMuted
        }
    }

    val fontSp = settings.captionFontSize.spValue
    val shape = RoundedCornerShape(18.dp)
    val visibleLines = feed.visibleLines.takeLast(3)
    val captionTextDirection = if (settings.captionOutputMode == CaptionOutputMode.PERSIAN) {
        TextDirection.Rtl
    } else {
        TextDirection.ContentOrRtl
    }

    Box(
        modifier = Modifier
            .alpha(containerAlpha)
            .widthIn(min = 196.dp, max = 336.dp)
            .clip(shape)
            .background(cardBg)
            .border(1.dp, cardBorder, shape)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when (status) {
                            CaptionStatus.TRANSLATING -> "Live Translating"
                            CaptionStatus.RECONNECTING -> "Reconnecting..."
                            CaptionStatus.ERROR -> errorMsg ?: "Caption error"
                            CaptionStatus.LISTENING -> "Live Caption"
                            CaptionStatus.IDLE -> "Idle"
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (status == CaptionStatus.ERROR) Color(0xFFFF453A) else textMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(closeBtnBg)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onCloseClick
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Live Caption",
                        tint = textMuted,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(5.dp))

            if (visibleLines.isEmpty()) {
                Text(
                    text = if (status == CaptionStatus.RECONNECTING) "Reconnecting..." else "Listening for speech...",
                    style = TextStyle(
                        fontSize = fontSp.sp,
                        lineHeight = (fontSp + 5).sp,
                        color = textMuted,
                        textDirection = captionTextDirection
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                visibleLines.forEachIndexed { idx, line ->
                    val isLatest = idx == visibleLines.lastIndex
                    Text(
                        text = line,
                        style = TextStyle(
                            fontSize = fontSp.sp,
                            lineHeight = (fontSp + 6).sp,
                            fontWeight = if (isLatest) FontWeight.Medium else FontWeight.Normal,
                            color = if (isLatest) textPrimary else textMuted,
                            textDirection = captionTextDirection
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!isLatest) {
                        Spacer(modifier = Modifier.height(2.dp))
                    }
                }
            }
        }
    }
}
