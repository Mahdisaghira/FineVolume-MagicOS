package dev.finevolume.app.ui.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import dev.finevolume.app.caption.LiveCaptionState
import dev.finevolume.app.data.AppThemeStyle
import dev.finevolume.app.data.SettingsRepository
import dev.finevolume.app.domain.AppVolumeManager
import dev.finevolume.app.service.HapticFeedbackManager
import dev.finevolume.app.ui.theme.NordicAuroraPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

data class MagicOsColors(
    val cardSurface: Color,
    val moreButtonSurface: Color,
    val moreButtonIcon: Color,
    val trackInactive: Color,
    val activeFill: Color,
    val thinBarActiveFill: Color,
    val activeTopHighlight: Color?,
    val iconPrimary: Color,
    val iconOnActiveFill: Color,
    val labelSecondary: Color,
    val subtleBorder: Color,
    val headerButtonSurface: Color,
    val accentBlue: Color,
    val ccActiveBg: Color,
    val ccActiveFg: Color,
    val activeDot: Color,
    val dotInactive: Color,
    val cardCornerRadius: Dp,
    val useDropShadow: Boolean,
    val isDark: Boolean
)

@Composable
private fun isMagicOsDarkTheme(): Boolean {
    val configNight = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return configNight || isSystemInDarkTheme()
}

@Composable
fun MagicOsVolumeTheme(content: @Composable () -> Unit) {
    val darkTheme = isMagicOsDarkTheme()
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = Color(0xFF007DFF),
            onPrimary = Color.White,
            surface = Color(0xF21E2024),
            onSurface = Color(0xFFF2F3F7)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF007DFF),
            onPrimary = Color.White,
            surface = Color(0xF5F7F8FA),
            onSurface = Color(0xFF1C1C1E)
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

@Composable
fun rememberMagicOsColors(themeStyle: AppThemeStyle = AppThemeStyle.MAGIC_OS): MagicOsColors {
    val isDark = isMagicOsDarkTheme()
    return remember(isDark, themeStyle) {
        if (themeStyle == AppThemeStyle.NORDIC_AURORA) {
            if (isDark) {
                MagicOsColors(
                    cardSurface = NordicAuroraPalette.DarkOverlaySurface,
                    moreButtonSurface = NordicAuroraPalette.DarkOverlaySurface,
                    moreButtonIcon = NordicAuroraPalette.EmeraldMist,
                    trackInactive = NordicAuroraPalette.DarkTrackInactive,
                    activeFill = NordicAuroraPalette.EmeraldPrimary,
                    thinBarActiveFill = NordicAuroraPalette.EmeraldLuminous,
                    activeTopHighlight = NordicAuroraPalette.EmeraldLuminous,
                    iconPrimary = NordicAuroraPalette.DarkTextPrimary,
                    iconOnActiveFill = NordicAuroraPalette.DarkTextPrimary,
                    labelSecondary = NordicAuroraPalette.DarkTextSecondary,
                    subtleBorder = NordicAuroraPalette.DarkBorder,
                    headerButtonSurface = NordicAuroraPalette.DarkTrackInactive,
                    accentBlue = NordicAuroraPalette.EmeraldLuminous,
                    ccActiveBg = NordicAuroraPalette.GlacierBgDark,
                    ccActiveFg = NordicAuroraPalette.GlacierFgDark,
                    activeDot = NordicAuroraPalette.EmeraldLuminous,
                    dotInactive = NordicAuroraPalette.DarkDotInactive,
                    cardCornerRadius = 20.dp,
                    useDropShadow = false,
                    isDark = true
                )
            } else {
                MagicOsColors(
                    cardSurface = NordicAuroraPalette.LightOverlaySurface,
                    moreButtonSurface = NordicAuroraPalette.LightOverlaySurface,
                    moreButtonIcon = NordicAuroraPalette.EmeraldPrimary,
                    trackInactive = NordicAuroraPalette.LightTrackInactive,
                    activeFill = NordicAuroraPalette.EmeraldPrimary,
                    thinBarActiveFill = NordicAuroraPalette.EmeraldPrimary,
                    activeTopHighlight = NordicAuroraPalette.EmeraldLuminous,
                    iconPrimary = NordicAuroraPalette.LightTextPrimary,
                    iconOnActiveFill = Color.White,
                    labelSecondary = NordicAuroraPalette.LightTextSecondary,
                    subtleBorder = NordicAuroraPalette.LightBorder,
                    headerButtonSurface = NordicAuroraPalette.LightTrackInactive,
                    accentBlue = NordicAuroraPalette.EmeraldPrimary,
                    ccActiveBg = NordicAuroraPalette.GlacierBgLight,
                    ccActiveFg = NordicAuroraPalette.GlacierFgLight,
                    activeDot = NordicAuroraPalette.EmeraldPrimary,
                    dotInactive = NordicAuroraPalette.LightDotInactive,
                    cardCornerRadius = 20.dp,
                    useDropShadow = false,
                    isDark = false
                )
            }
        } else {
            if (isDark) {
                MagicOsColors(
                    cardSurface = Color(0xF21E2024),
                    moreButtonSurface = Color(0xF21E2024),
                    moreButtonIcon = Color(0xFFF2F3F7),
                    trackInactive = Color(0xFF383A40),
                    activeFill = Color(0xFFF2F3F7),
                    thinBarActiveFill = Color(0xFFF2F3F7),
                    activeTopHighlight = null,
                    iconPrimary = Color(0xFFF2F3F7),
                    iconOnActiveFill = Color(0xFF1C1C1E),
                    labelSecondary = Color(0xFFB5B8C0),
                    subtleBorder = Color(0x22FFFFFF),
                    headerButtonSurface = Color(0x1CFFFFFF),
                    accentBlue = Color(0xFF007DFF),
                    ccActiveBg = Color(0xFF007DFF),
                    ccActiveFg = Color.White,
                    activeDot = Color(0xFF007DFF),
                    dotInactive = Color(0xFF555860),
                    cardCornerRadius = 26.dp,
                    useDropShadow = false,
                    isDark = true
                )
            } else {
                MagicOsColors(
                    cardSurface = Color(0xF5F7F8FA),
                    moreButtonSurface = Color(0xFFF7F8FA),
                    moreButtonIcon = Color(0xFF1C1C1E),
                    trackInactive = Color(0xFFDCDFE4),
                    activeFill = Color(0xFFFFFFFF),
                    thinBarActiveFill = Color(0xFFFFFFFF),
                    activeTopHighlight = null,
                    iconPrimary = Color(0xFF1C1C1E),
                    iconOnActiveFill = Color(0xFF1C1C1E),
                    labelSecondary = Color(0xFF555860),
                    subtleBorder = Color(0x18000000),
                    headerButtonSurface = Color(0x12000000),
                    accentBlue = Color(0xFF007DFF),
                    ccActiveBg = Color(0xFF007DFF),
                    ccActiveFg = Color.White,
                    activeDot = Color(0xFF007DFF),
                    dotInactive = Color(0xFFB8BCC4),
                    cardCornerRadius = 26.dp,
                    useDropShadow = true,
                    isDark = false
                )
            }
        }
    }
}

private fun volumeIconForLevel(level: Float): ImageVector {
    return when {
        level <= 0.005f -> Icons.AutoMirrored.Rounded.VolumeOff
        level < 0.45f -> Icons.AutoMirrored.Rounded.VolumeDown
        else -> Icons.AutoMirrored.Rounded.VolumeUp
    }
}

private fun collapsedIconForStream(streamType: Int, level: Float): ImageVector {
    return when (streamType) {
        AudioManager.STREAM_VOICE_CALL -> Icons.Rounded.Call
        AudioManager.STREAM_ALARM -> Icons.Rounded.Alarm
        else -> volumeIconForLevel(level)
    }
}

@Composable
fun MagicOsCollapsedOverlay(
    volumeFlow: MutableStateFlow<Float>,
    streamTypeFlow: MutableStateFlow<Int>,
    visibleFlow: MutableStateFlow<Boolean>,
    keyEventTickFlow: MutableStateFlow<Long>,
    onVolumeChange: (Float) -> Unit,
    onExpandClick: () -> Unit,
    onRequestDismiss: () -> Unit,
    settingsRepository: SettingsRepository,
    hapticFeedbackManager: HapticFeedbackManager? = null
) {
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    val settings by settingsRepository.settings.collectAsState(initial = settingsRepository.cachedSettings)
    val volume by volumeFlow.collectAsState()
    val activeStream by streamTypeFlow.collectAsState()
    val isVisible by visibleFlow.collectAsState()
    val keyTick by keyEventTickFlow.collectAsState()
    val colors = rememberMagicOsColors(settings.themeStyle)
    val density = LocalDensity.current
    val rootView = LocalView.current

    val resolution = settings.mediaResolution
    val hapticLevel = settings.hapticLevel

    val effectiveResolution = remember(activeStream, resolution) {
        if (activeStream == AudioManager.STREAM_VOICE_CALL || activeStream == AudioManager.STREAM_ALARM) {
            runCatching { audioManager?.getStreamMaxVolume(activeStream)?.coerceAtLeast(1) ?: 7 }.getOrDefault(7)
        } else {
            resolution.coerceAtLeast(1)
        }
    }

    var isThinBar by remember { mutableStateOf(false) }
    var isInteracting by remember { mutableStateOf(false) }
    var touchActivityTick by remember { mutableStateOf(0L) }
    var hitboxRect by remember { mutableStateOf<Rect?>(null) }

    // Track rapid hardware volume key presses
    val initialKeyTick = remember { keyTick }
    var lastKeyPressMs by remember { mutableStateOf(0L) }
    var rapidKeyCount by remember { mutableStateOf(0) }

    LaunchedEffect(keyTick) {
        if (keyTick != initialKeyTick) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastKeyPressMs <= 650L) {
                rapidKeyCount += 1
            } else {
                rapidKeyCount = 1
            }
            lastKeyPressMs = now
            if (!isThinBar && !isInteracting && rapidKeyCount >= 2) {
                isThinBar = true
            }
        }
    }

    // Auto-shrink to thin bar after ~800ms idle; request animated exit after ~2.0s idle in thin bar
    LaunchedEffect(isVisible, isThinBar, isInteracting, keyTick, touchActivityTick) {
        if (!isVisible || isInteracting) return@LaunchedEffect
        if (!isThinBar) {
            delay(800L)
            isThinBar = true
        } else {
            delay(2000L)
            onRequestDismiss()
        }
    }

    // Exclude the thin-bar / pill hitbox from Android 10+ edge-back system gestures
    DisposableEffect(rootView, hitboxRect, isVisible) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rect = hitboxRect
            if (isVisible && rect != null && !rect.isEmpty) {
                ViewCompat.setSystemGestureExclusionRects(rootView, listOf(rect))
            } else {
                ViewCompat.setSystemGestureExclusionRects(rootView, emptyList())
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    ViewCompat.setSystemGestureExclusionRects(rootView, emptyList())
                } catch (_: Throwable) {}
            }
        }
    }

    // Entry & Exit slide + fade animation (guaranteed smooth on every attach & dismiss)
    val hiddenOffsetPx = with(density) { 68.dp.toPx() }
    val slideOffsetX by animateFloatAsState(
        targetValue = if (isVisible) 0f else hiddenOffsetPx,
        animationSpec = if (isVisible) {
            tween(durationMillis = 220, easing = FastOutSlowInEasing)
        } else {
            tween(durationMillis = 210, easing = FastOutLinearInEasing)
        },
        label = "magicos_entry_exit_x"
    )
    val overlayAlpha by animateFloatAsState(
        targetValue = if (isVisible) 1f else 0f,
        animationSpec = if (isVisible) {
            tween(durationMillis = 200, easing = FastOutSlowInEasing)
        } else {
            tween(durationMillis = 190, easing = FastOutLinearInEasing)
        },
        label = "magicos_entry_exit_alpha"
    )

    // Smooth 260ms Pill <-> Thin-Bar morph (no abrupt if/else view swapping)
    val pillWidth by animateDpAsState(
        targetValue = if (isThinBar) 8.dp else 44.dp,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "magicos_pill_width"
    )
    val pillCorner by animateDpAsState(
        targetValue = if (isThinBar) 4.dp else 22.dp,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "magicos_pill_corner"
    )
    val edgeMargin by animateDpAsState(
        targetValue = if (isThinBar) 6.dp else 10.dp,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "magicos_edge_margin"
    )
    val chromeAlpha by animateFloatAsState(
        targetValue = if (isThinBar) 0f else 1f,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "magicos_chrome_alpha"
    )

    val expandFromThinBar: () -> Unit = {
        isThinBar = false
        rapidKeyCount = 0
        touchActivityTick += 1L
    }

    // Stable 68dp transparent container matching WindowManager width
    Box(
        contentAlignment = Alignment.CenterEnd,
        modifier = Modifier
            .width(68.dp)
            .background(Color.Transparent)
            .graphicsLayer {
                translationX = slideOffsetX
                alpha = overlayAlpha
            }
    ) {
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
        ) {
            // Transparent 36dp+ edge-aligned hitbox wrapping the pill/thin-bar so taps & drags never miss
            Box(
                contentAlignment = Alignment.CenterEnd,
                modifier = Modifier
                    .widthIn(min = 36.dp)
                    .padding(end = edgeMargin)
                    .onGloballyPositioned { coords ->
                        val b = coords.boundsInRoot()
                        // Expand exclusion rect to the right screen edge so Honor edge-back never steals taps
                        val padRightPx = with(density) { 12.dp.toPx() }
                        val padVertPx = with(density) { 8.dp.toPx() }
                        hitboxRect = Rect(
                            (b.left - padRightPx).roundToInt().coerceAtLeast(0),
                            (b.top - padVertPx).roundToInt().coerceAtLeast(0),
                            (b.right + padRightPx).roundToInt(),
                            (b.bottom + padVertPx).roundToInt()
                        )
                    }
                    .then(
                        if (isThinBar) {
                            Modifier
                                .pointerInput(Unit) {
                                    detectTapGestures { expandFromThinBar() }
                                }
                                .pointerInput(Unit) {
                                    detectVerticalDragGestures(
                                        onDragStart = { expandFromThinBar() }
                                    ) { change, _ ->
                                        change.consume()
                                    }
                                }
                        } else {
                            Modifier
                        }
                    )
            ) {
                val capsuleShape = RoundedCornerShape(pillCorner)
                Box(
                    modifier = Modifier
                        .clip(capsuleShape)
                        .background(colors.cardSurface)
                        .border(1.dp, colors.subtleBorder, capsuleShape)
                ) {
                    MagicOsVerticalPillSlider(
                        value = volume,
                        onValueChange = { v ->
                            onVolumeChange(v)
                            touchActivityTick += 1L
                        },
                        onInteraction = { touchActivityTick += 1L },
                        onDraggingChanged = { dragging ->
                            isInteracting = dragging
                            if (dragging) {
                                isThinBar = false
                                touchActivityTick += 1L
                            }
                        },
                        colors = colors,
                        activeFillOverride = if (isThinBar) colors.thinBarActiveFill else null,
                        vectorIcon = collapsedIconForStream(activeStream, volume),
                        contentDescription = when (activeStream) {
                            AudioManager.STREAM_VOICE_CALL -> "Call Volume"
                            AudioManager.STREAM_ALARM -> "Alarm Volume"
                            else -> "Media Volume"
                        },
                        width = pillWidth,
                        height = 156.dp,
                        cornerRadius = pillCorner,
                        iconAlpha = chromeAlpha,
                        interactive = !isThinBar,
                        resolution = effectiveResolution,
                        hapticLevel = hapticLevel,
                        hapticFeedbackManager = hapticFeedbackManager
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Compact circular '...' button underneath (smoothly fades with pill morph)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .padding(end = edgeMargin)
                    .width(44.dp)
                    .alpha(chromeAlpha)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colors.moreButtonSurface)
                        .border(1.dp, colors.subtleBorder, CircleShape)
                        .then(
                            if (!isThinBar && isVisible) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { onExpandClick() }
                            } else {
                                Modifier
                            }
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "Expand Volume Panel",
                        tint = colors.moreButtonIcon,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MagicOsExpandedPanel(
    volumeFlow: MutableStateFlow<Float>,
    visibleFlow: MutableStateFlow<Boolean>,
    onVolumeChange: (Float) -> Unit,
    onRequestClose: () -> Unit,
    onSystemSoundSettingsClick: () -> Unit,
    onFineVolumeSettingsClick: () -> Unit,
    onInteraction: () -> Unit,
    appVolumeManager: AppVolumeManager,
    settingsRepository: SettingsRepository,
    hapticFeedbackManager: HapticFeedbackManager
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val layoutDirection = LocalLayoutDirection.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val settings by settingsRepository.settings.collectAsState(initial = settingsRepository.cachedSettings)
    val resolution = settings.mediaResolution.coerceAtLeast(1)
    val hapticLevel = settings.hapticLevel
    val activeApps by appVolumeManager.activeAppSessions.collectAsState()
    val isShizukuReady = remember(appVolumeManager) { appVolumeManager.isShizukuReady() }
    val isCaptionRunning by LiveCaptionState.isRunning.collectAsState()

    val mediaVolume by volumeFlow.collectAsState()
    val isPanelVisible by visibleFlow.collectAsState()
    val colors = rememberMagicOsColors(settings.themeStyle)
    val scope = rememberCoroutineScope()

    val isPersianOrRtl = remember(layoutDirection) {
        layoutDirection == LayoutDirection.Rtl ||
            Locale.getDefault().language.equals("fa", ignoreCase = true)
    }
    val headerTitle = if (isPersianOrRtl) {
        "\u062A\u0646\u0638\u06CC\u0645 \u0645\u06CC\u0632\u0627\u0646 \u0635\u062F\u0627"
    } else {
        "Volume"
    }
    val alarmLabel = if (isPersianOrRtl) {
        "\u0622\u0644\u0627\u0631\u0645"
    } else {
        "Alarm"
    }

    var currentRingerMode by remember {
        mutableStateOf(runCatching { audioManager.ringerMode }.getOrDefault(AudioManager.RINGER_MODE_NORMAL))
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                try { currentRingerMode = audioManager.ringerMode } catch (_: Exception) {}
            }
        }
        val filter = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (_: Exception) {}
        onDispose { try { context.unregisterReceiver(receiver) } catch (_: Exception) {} }
    }

    val ringMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_RING).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var ringVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_RING) / ringMax }.getOrDefault(0.5f)) }
    val notifMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var notifVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION) / notifMax }.getOrDefault(0.5f)) }
    val alarmMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var alarmVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_ALARM) / alarmMax }.getOrDefault(0.5f)) }
    val callMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var callVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL) / callMax }.getOrDefault(0.5f)) }

    val isRingMuted = currentRingerMode != AudioManager.RINGER_MODE_NORMAL || ringVol <= 0.005f

    // 2-page swipeable pager: Page 0 = All System Volumes (5 sliders), Page 1 = Per-App Volumes
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })

    LaunchedEffect(pagerState.currentPage) {
        onInteraction()
    }

    // Smooth scale (0.90f <-> 1.0f) + fade (220ms)
    val panelScale by animateFloatAsState(
        targetValue = if (isPanelVisible) 1.0f else 0.90f,
        animationSpec = if (isPanelVisible) {
            tween(durationMillis = 220, easing = FastOutSlowInEasing)
        } else {
            tween(durationMillis = 200, easing = FastOutLinearInEasing)
        },
        label = "magicos_expanded_scale"
    )
    val panelAlpha by animateFloatAsState(
        targetValue = if (isPanelVisible) 1.0f else 0f,
        animationSpec = if (isPanelVisible) {
            tween(durationMillis = 220, easing = FastOutSlowInEasing)
        } else {
            tween(durationMillis = 190, easing = FastOutLinearInEasing)
        },
        label = "magicos_expanded_alpha"
    )

    val cardWidth = (configuration.screenWidthDp * 0.90f).dp.coerceIn(292.dp, 360.dp)
    val cardShape = RoundedCornerShape(colors.cardCornerRadius)

    Box(
        modifier = Modifier
            .width(cardWidth)
            .graphicsLayer {
                scaleX = panelScale
                scaleY = panelScale
                alpha = panelAlpha
            }
            .shadow(
                elevation = if (colors.useDropShadow) 10.dp else 0.dp,
                shape = cardShape,
                clip = true,
                ambientColor = Color(0x18000000),
                spotColor = Color(0x18000000)
            )
            .clip(cardShape)
            .background(colors.cardSurface)
            .border(1.dp, colors.subtleBorder, cardShape)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 16.dp)
        ) {
            // Minimal Header Row: Sound Settings Gear (tap: System Sound Settings, long-press: FineVolume Settings) | Centered Title | Compact CC Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(colors.headerButtonSurface)
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSystemSoundSettingsClick() },
                            onLongClick = { onFineVolumeSettingsClick() }
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Sound Settings",
                        tint = colors.iconPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }

                Text(
                    text = headerTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.iconPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                )

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (isCaptionRunning) colors.ccActiveBg else colors.headerButtonSurface)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            onInteraction()
                            LiveCaptionState.toggle(context, settingsRepository)
                            onRequestClose()
                        }
                ) {
                    Icon(
                        imageVector = if (isCaptionRunning) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionOff,
                        contentDescription = "Live Caption",
                        tint = if (isCaptionRunning) colors.ccActiveFg else colors.iconPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxWidth()
            ) { page ->
                if (page == 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.Top
                    ) {
                        MagicOsLabeledSliderColumn(
                            label = "Media",
                            value = mediaVolume,
                            onValueChange = onVolumeChange,
                            onInteraction = onInteraction,
                            colors = colors,
                            vectorIcon = volumeIconForLevel(mediaVolume),
                            columnWidth = 48.dp,
                            pillWidth = 42.dp,
                            resolution = resolution,
                            hapticLevel = hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                        MagicOsLabeledSliderColumn(
                            label = "Ring",
                            value = ringVol,
                            onValueChange = { v ->
                                ringVol = v
                                val index = (v * ringMax).roundToInt().coerceIn(0, ringMax.toInt())
                                try { audioManager.setStreamVolume(AudioManager.STREAM_RING, index, 0) } catch (_: Throwable) {}
                            },
                            onInteraction = onInteraction,
                            colors = colors,
                            vectorIcon = if (isRingMuted) Icons.Rounded.NotificationsOff else Icons.Rounded.NotificationsActive,
                            columnWidth = 48.dp,
                            pillWidth = 42.dp,
                            resolution = ringMax.toInt().coerceAtLeast(1),
                            hapticLevel = hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                        MagicOsLabeledSliderColumn(
                            label = "Notif",
                            value = if (isRingMuted) 0f else notifVol,
                            onValueChange = { v ->
                                if (!isRingMuted) {
                                    notifVol = v
                                    val index = (v * notifMax).roundToInt().coerceIn(0, notifMax.toInt())
                                    try { audioManager.setStreamVolume(AudioManager.STREAM_NOTIFICATION, index, 0) } catch (_: Throwable) {}
                                }
                            },
                            onInteraction = onInteraction,
                            colors = colors,
                            vectorIcon = Icons.Rounded.Sms,
                            columnWidth = 48.dp,
                            pillWidth = 42.dp,
                            resolution = notifMax.toInt().coerceAtLeast(1),
                            hapticLevel = hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                        MagicOsLabeledSliderColumn(
                            label = alarmLabel,
                            value = alarmVol,
                            onValueChange = { v ->
                                alarmVol = v
                                val index = (v * alarmMax).roundToInt().coerceIn(0, alarmMax.toInt())
                                try { audioManager.setStreamVolume(AudioManager.STREAM_ALARM, index, 0) } catch (_: Throwable) {}
                            },
                            onInteraction = onInteraction,
                            colors = colors,
                            vectorIcon = Icons.Rounded.Alarm,
                            columnWidth = 48.dp,
                            pillWidth = 42.dp,
                            resolution = alarmMax.toInt().coerceAtLeast(1),
                            hapticLevel = hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                        MagicOsLabeledSliderColumn(
                            label = "Call",
                            value = callVol,
                            onValueChange = { v ->
                                callVol = v
                                val index = (v * callMax).roundToInt().coerceIn(0, callMax.toInt())
                                try { audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, index, 0) } catch (_: Throwable) {}
                            },
                            onInteraction = onInteraction,
                            colors = colors,
                            vectorIcon = Icons.Rounded.Call,
                            columnWidth = 48.dp,
                            pillWidth = 42.dp,
                            resolution = callMax.toInt().coerceAtLeast(1),
                            hapticLevel = hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = if (activeApps.size <= 3) {
                                Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                            } else {
                                Arrangement.spacedBy(12.dp)
                            },
                            verticalAlignment = Alignment.Top
                        ) {
                            MagicOsLabeledSliderColumn(
                                label = "Media",
                                value = mediaVolume,
                                onValueChange = onVolumeChange,
                                onInteraction = onInteraction,
                                colors = colors,
                                vectorIcon = volumeIconForLevel(mediaVolume),
                                resolution = resolution,
                                hapticLevel = hapticLevel,
                                hapticFeedbackManager = hapticFeedbackManager
                            )
                            activeApps.forEach { app ->
                                MagicOsLabeledSliderColumn(
                                    label = app.appName,
                                    value = app.volume,
                                    onValueChange = { newVol -> appVolumeManager.setAppVolume(app.packageName, newVol) },
                                    onInteraction = onInteraction,
                                    colors = colors,
                                    appIcon = app.icon,
                                    vectorIcon = Icons.Rounded.MusicNote,
                                    resolution = resolution,
                                    hapticLevel = hapticLevel,
                                    hapticFeedbackManager = hapticFeedbackManager
                                )
                            }
                        }

                        if (!isShizukuReady) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.headerButtonSurface)
                                    .clickable {
                                        onInteraction()
                                        try {
                                            val intent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                            if (intent != null) {
                                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                context.startActivity(intent)
                                            } else {
                                                val browserIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://shizuku.rikka.app/"))
                                                browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                context.startActivity(browserIntent)
                                            }
                                        } catch (_: Throwable) {}
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    tint = colors.accentBlue,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "Open Shizuku",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.iconPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(2) { index ->
                    val isSelected = pagerState.currentPage == index
                    val dotWidth by animateDpAsState(
                        targetValue = if (isSelected) 14.dp else 6.dp,
                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                        label = "magicos_page_dot"
                    )
                    Box(
                        modifier = Modifier
                            .height(6.dp)
                            .width(dotWidth)
                            .clip(CircleShape)
                            .background(if (isSelected) colors.activeDot else colors.dotInactive)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                onInteraction()
                                scope.launch { pagerState.animateScrollToPage(index) }
                            }
                    )
                }
            }
        }
    }
}

@Composable
private fun MagicOsLabeledSliderColumn(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    onInteraction: () -> Unit,
    colors: MagicOsColors,
    vectorIcon: ImageVector,
    appIcon: ImageBitmap? = null,
    columnWidth: Dp = 54.dp,
    pillWidth: Dp = 46.dp,
    resolution: Int = 500,
    hapticLevel: Int = 1,
    hapticFeedbackManager: HapticFeedbackManager? = null
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(columnWidth)
    ) {
        MagicOsVerticalPillSlider(
            value = value,
            onValueChange = onValueChange,
            onInteraction = onInteraction,
            colors = colors,
            vectorIcon = vectorIcon,
            appIcon = appIcon,
            contentDescription = label,
            width = pillWidth,
            height = 148.dp,
            cornerRadius = pillWidth / 2f,
            resolution = resolution,
            hapticLevel = hapticLevel,
            hapticFeedbackManager = hapticFeedbackManager
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun MagicOsVerticalPillSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onInteraction: () -> Unit,
    colors: MagicOsColors,
    vectorIcon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    appIcon: ImageBitmap? = null,
    activeFillOverride: Color? = null,
    width: Dp = 44.dp,
    height: Dp = 148.dp,
    cornerRadius: Dp = 22.dp,
    iconAlpha: Float = 1f,
    interactive: Boolean = true,
    onDraggingChanged: ((Boolean) -> Unit)? = null,
    resolution: Int = 500,
    hapticLevel: Int = 1,
    hapticFeedbackManager: HapticFeedbackManager? = null
) {
    var isDragging by remember { mutableStateOf(false) }
    var trackHeightPx by remember { mutableStateOf(0f) }
    var lastReportedStep by remember { mutableStateOf(-1) }
    var lastHapticTime by remember { mutableStateOf(0L) }
    val density = LocalDensity.current
    val res = resolution.coerceAtLeast(1)

    val animatedVolume by animateFloatAsState(
        targetValue = value.coerceIn(0f, 1f),
        animationSpec = if (isDragging) tween(0) else spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "magicos_v_slider_anim"
    )

    val triggerHaptic: () -> Unit = {
        if (hapticLevel > 0) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastHapticTime >= 35L) {
                lastHapticTime = now
                hapticFeedbackManager?.vibrate(hapticLevel)
            }
        }
    }

    val gestureModifier = if (interactive) {
        Modifier
            .pointerInput(res, hapticLevel) {
                detectVerticalDragGestures(
                    onDragStart = {
                        isDragging = true
                        onDraggingChanged?.invoke(true)
                        onInteraction()
                    },
                    onDragEnd = {
                        isDragging = false
                        onDraggingChanged?.invoke(false)
                        onInteraction()
                    },
                    onDragCancel = {
                        isDragging = false
                        onDraggingChanged?.invoke(false)
                        onInteraction()
                    }
                ) { change, _ ->
                    change.consume()
                    if (trackHeightPx > 0f) {
                        val raw = 1f - (change.position.y / trackHeightPx).coerceIn(0f, 1f)
                        val step = (raw * res.toFloat()).roundToInt().coerceIn(0, res)
                        if (step != lastReportedStep) {
                            lastReportedStep = step
                            onValueChange(step.toFloat() / res)
                            triggerHaptic()
                        }
                        onInteraction()
                    }
                }
            }
            .pointerInput(res, hapticLevel) {
                detectTapGestures { offset ->
                    if (trackHeightPx > 0f) {
                        val raw = 1f - (offset.y / trackHeightPx).coerceIn(0f, 1f)
                        val step = (raw * res.toFloat()).roundToInt().coerceIn(0, res)
                        lastReportedStep = step
                        onValueChange(step.toFloat() / res)
                        triggerHaptic()
                        onInteraction()
                    }
                }
            }
    } else {
        Modifier
    }

    val effectiveFillColor = activeFillOverride ?: colors.activeFill

    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(cornerRadius))
            .background(colors.trackInactive)
            .onGloballyPositioned { coordinates -> trackHeightPx = coordinates.size.height.toFloat() }
            .then(gestureModifier)
    ) {
        if (trackHeightPx > 0f && animatedVolume > 0.002f) {
            val fillHeightDp = with(density) { (trackHeightPx * animatedVolume).toDp() }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(fillHeightDp)
                    .align(Alignment.BottomCenter)
                    .background(effectiveFillColor)
            ) {
                if (colors.activeTopHighlight != null && activeFillOverride == null && fillHeightDp >= 6.dp) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .align(Alignment.TopCenter)
                            .background(colors.activeTopHighlight.copy(alpha = 0.75f))
                    )
                }
            }
        }

        if (iconAlpha > 0.01f) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 11.dp)
                    .alpha(iconAlpha)
            ) {
                if (appIcon != null) {
                    Image(
                        bitmap = appIcon,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                    )
                } else {
                    val iconTint = if (animatedVolume > 0.18f) colors.iconOnActiveFill else colors.iconPrimary
                    Icon(
                        imageVector = vectorIcon,
                        contentDescription = contentDescription,
                        tint = iconTint,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}
