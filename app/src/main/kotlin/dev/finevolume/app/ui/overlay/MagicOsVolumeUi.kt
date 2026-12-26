package dev.finevolume.app.ui.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.finevolume.app.data.SettingsRepository
import dev.finevolume.app.domain.AppVolumeManager
import dev.finevolume.app.service.HapticFeedbackManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class MagicOsColors(
    val cardSurface: Color,
    val trackInactive: Color,
    val activeFill: Color,
    val iconPrimary: Color,
    val iconOnActive: Color,
    val labelSecondary: Color,
    val subtleRim: Color,
    val chipSurface: Color,
    val chipActiveSurface: Color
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
            primary = Color(0xFF0A84FF),
            onPrimary = Color.White,
            surface = Color(0xEC1D1E22),
            onSurface = Color(0xFFF2F2F2)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF007DFF),
            onPrimary = Color.White,
            surface = Color(0xECF5F6F8),
            onSurface = Color(0xFF1C1C1E)
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

@Composable
fun rememberMagicOsColors(): MagicOsColors {
    val isDark = isMagicOsDarkTheme()
    return remember(isDark) {
        if (isDark) {
            MagicOsColors(
                cardSurface = Color(0xEC1D1E22),
                trackInactive = Color(0x26FFFFFF),
                activeFill = Color(0xFF0A84FF),
                iconPrimary = Color(0xFFF2F2F2),
                iconOnActive = Color(0xFFFFFFFF),
                labelSecondary = Color(0xB3F2F2F2),
                subtleRim = Color(0x1EFFFFFF),
                chipSurface = Color(0x1FFFFFFF),
                chipActiveSurface = Color(0xFF0A84FF)
            )
        } else {
            MagicOsColors(
                cardSurface = Color(0xECF5F6F8),
                trackInactive = Color(0x1A000000),
                activeFill = Color(0xFF007DFF),
                iconPrimary = Color(0xFF1C1C1E),
                iconOnActive = Color(0xFFFFFFFF),
                labelSecondary = Color(0xA61C1C1E),
                subtleRim = Color(0x66FFFFFF),
                chipSurface = Color(0x12000000),
                chipActiveSurface = Color(0xFF007DFF)
            )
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

@Composable
fun MagicOsCollapsedOverlay(
    volumeFlow: MutableStateFlow<Float>,
    onVolumeChange: (Float) -> Unit,
    onExpandClick: () -> Unit,
    onInteraction: () -> Unit,
    onDismissed: () -> Unit,
    onRegisterDismissHandler: ((() -> Unit) -> Unit)? = null,
    resolution: Int = 120,
    hapticLevel: Int = 1,
    hapticFeedbackManager: HapticFeedbackManager? = null
) {
    val volume by volumeFlow.collectAsState()
    val colors = rememberMagicOsColors()
    val scope = rememberCoroutineScope()

    var visible by remember { mutableStateOf(false) }
    val isDismissing = remember { mutableStateOf(false) }

    val handleDismiss: () -> Unit = remember(onDismissed) {
        {
            if (!isDismissing.value) {
                isDismissing.value = true
                scope.launch {
                    visible = false
                    delay(170L)
                    onDismissed()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        onRegisterDismissHandler?.invoke(handleDismiss)
        visible = true
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            initialOffsetX = { fullWidth -> (fullWidth * 0.55f).roundToInt() }
        ) + fadeIn(animationSpec = tween(durationMillis = 180)),
        exit = slideOutHorizontally(
            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
            targetOffsetX = { fullWidth -> (fullWidth * 0.55f).roundToInt() }
        ) + fadeOut(animationSpec = tween(durationMillis = 140))
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = colors.cardSurface,
                shadowElevation = 10.dp,
                border = BorderStroke(0.5.dp, colors.subtleRim)
            ) {
                MagicOsVerticalPillSlider(
                    value = volume,
                    onValueChange = onVolumeChange,
                    onInteraction = onInteraction,
                    colors = colors,
                    vectorIcon = volumeIconForLevel(volume),
                    contentDescription = "Media Volume",
                    width = 52.dp,
                    height = 216.dp,
                    cornerRadius = 26.dp,
                    resolution = resolution,
                    hapticLevel = hapticLevel,
                    hapticFeedbackManager = hapticFeedbackManager
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                shape = CircleShape,
                color = colors.cardSurface,
                shadowElevation = 8.dp,
                border = BorderStroke(0.5.dp, colors.subtleRim),
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onExpandClick() }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "Expand Volume Panel",
                        tint = colors.iconPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun MagicOsExpandedPanel(
    volumeFlow: MutableStateFlow<Float>,
    onVolumeChange: (Float) -> Unit,
    onClose: () -> Unit,
    onSettingsClick: () -> Unit,
    onInteraction: () -> Unit,
    onRegisterDismissHandler: ((() -> Unit) -> Unit)? = null,
    appVolumeManager: AppVolumeManager,
    settingsRepository: SettingsRepository,
    hapticFeedbackManager: HapticFeedbackManager
) {
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val settings by settingsRepository.settings.collectAsState(initial = settingsRepository.cachedSettings)
    val resolution = settings.mediaResolution.coerceAtLeast(1)
    val hapticLevel = settings.hapticLevel
    val activeApps by appVolumeManager.activeAppSessions.collectAsState()
    val isShizukuReady = remember(appVolumeManager) { appVolumeManager.isShizukuReady() }

    val mediaVolume by volumeFlow.collectAsState()
    val colors = rememberMagicOsColors()

    var showSystemStreams by remember { mutableStateOf(false) }
    var currentRingerMode by remember { mutableStateOf(runCatching { audioManager.ringerMode }.getOrDefault(AudioManager.RINGER_MODE_NORMAL)) }
    var isCaptionActive by remember { mutableStateOf(LiveCaptionHelper.isEnabled(context)) }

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

    DisposableEffect(context) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                isCaptionActive = LiveCaptionHelper.isEnabled(context)
            }
        }
        try {
            val uri = Settings.Secure.getUriFor("odi_captions_enabled")
                ?: Settings.Secure.getUriFor("accessibility_captioning_enabled")
            if (uri != null) context.contentResolver.registerContentObserver(uri, false, observer)
        } catch (_: Throwable) {}
        onDispose { try { context.contentResolver.unregisterContentObserver(observer) } catch (_: Throwable) {} }
    }

    val ringMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_RING).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var ringVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_RING) / ringMax }.getOrDefault(0.5f)) }
    val notifMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var notifVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION) / notifMax }.getOrDefault(0.5f)) }
    val callMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var callVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL) / callMax }.getOrDefault(0.5f)) }
    val alarmMax = remember { runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM).toFloat().coerceAtLeast(1f) }.getOrDefault(1f) }
    var alarmVol by remember { mutableStateOf(runCatching { audioManager.getStreamVolume(AudioManager.STREAM_ALARM) / alarmMax }.getOrDefault(0.5f)) }

    val isRingMuted = currentRingerMode != AudioManager.RINGER_MODE_NORMAL || ringVol <= 0.005f

    var isPanelVisible by remember { mutableStateOf(false) }
    val isDismissing = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val handleClose: () -> Unit = remember(onClose) {
        {
            if (!isDismissing.value) {
                isDismissing.value = true
                scope.launch {
                    isPanelVisible = false
                    delay(150L)
                    onClose()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        onRegisterDismissHandler?.invoke(handleClose)
        isPanelVisible = true
    }

    AnimatedVisibility(
        visible = isPanelVisible,
        enter = scaleIn(
            initialScale = 0.90f,
            transformOrigin = TransformOrigin(1f, 0.5f),
            animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)
        ) + fadeIn(animationSpec = tween(durationMillis = 180)),
        exit = scaleOut(
            targetScale = 0.92f,
            transformOrigin = TransformOrigin(1f, 0.5f),
            animationSpec = tween(durationMillis = 130, easing = FastOutSlowInEasing)
        ) + fadeOut(animationSpec = tween(durationMillis = 130))
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = colors.cardSurface,
            shadowElevation = 14.dp,
            border = BorderStroke(0.5.dp, colors.subtleRim),
            modifier = Modifier
                .padding(vertical = 8.dp, horizontal = 4.dp)
                .widthIn(min = 176.dp, max = 336.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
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

                    if (!showSystemStreams) {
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
                    } else {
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
                            vectorIcon = if (isRingMuted) Icons.Rounded.NotificationsOff else Icons.Rounded.Notifications,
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
                            vectorIcon = if (isRingMuted || notifVol <= 0.005f) Icons.Rounded.NotificationsOff else Icons.Rounded.Notifications,
                            resolution = notifMax.toInt().coerceAtLeast(1),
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
                            resolution = callMax.toInt().coerceAtLeast(1),
                            hapticLevel = hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                        MagicOsLabeledSliderColumn(
                            label = "Alarm",
                            value = alarmVol,
                            onValueChange = { v ->
                                alarmVol = v
                                val index = (v * alarmMax).roundToInt().coerceIn(0, alarmMax.toInt())
                                try { audioManager.setStreamVolume(AudioManager.STREAM_ALARM, index, 0) } catch (_: Throwable) {}
                            },
                            onInteraction = onInteraction,
                            colors = colors,
                            vectorIcon = Icons.Rounded.Alarm,
                            resolution = alarmMax.toInt().coerceAtLeast(1),
                            hapticLevel = hapticLevel,
                            hapticFeedbackManager = hapticFeedbackManager
                        )
                    }
                }

                if (!showSystemStreams && !isShizukuReady) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.chipSurface)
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
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = colors.activeFill,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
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

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MagicOsActionChip(
                        icon = when (currentRingerMode) {
                            AudioManager.RINGER_MODE_SILENT -> Icons.Rounded.NotificationsOff
                            AudioManager.RINGER_MODE_VIBRATE -> Icons.Rounded.Vibration
                            else -> Icons.Rounded.Notifications
                        },
                        contentDescription = "Ringer Mode",
                        isActive = currentRingerMode != AudioManager.RINGER_MODE_NORMAL,
                        colors = colors,
                        onClick = {
                            onInteraction()
                            currentRingerMode = cycleRingerMode(context, audioManager)
                        }
                    )
                    MagicOsActionChip(
                        icon = if (showSystemStreams) Icons.Rounded.Apps else Icons.Rounded.Tune,
                        contentDescription = if (showSystemStreams) "App Mixer" else "System Streams",
                        isActive = showSystemStreams,
                        colors = colors,
                        onClick = {
                            onInteraction()
                            showSystemStreams = !showSystemStreams
                        }
                    )
                    MagicOsActionChip(
                        icon = if (isCaptionActive) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionOff,
                        contentDescription = "Live Caption",
                        isActive = isCaptionActive,
                        colors = colors,
                        onClick = {
                            onInteraction()
                            LiveCaptionHelper.toggle(context) { newState -> isCaptionActive = newState }
                        }
                    )
                    MagicOsActionChip(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        isActive = false,
                        colors = colors,
                        onClick = { onSettingsClick() }
                    )
                }
            }
        }
    }
}

@Composable
private fun MagicOsActionChip(
    icon: ImageVector,
    contentDescription: String,
    isActive: Boolean,
    colors: MagicOsColors,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (isActive) colors.chipActiveSurface else colors.chipSurface)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isActive) colors.iconOnActive else colors.iconPrimary,
            modifier = Modifier.size(18.dp)
        )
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
    resolution: Int = 120,
    hapticLevel: Int = 1,
    hapticFeedbackManager: HapticFeedbackManager? = null
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(60.dp)
    ) {
        MagicOsVerticalPillSlider(
            value = value,
            onValueChange = onValueChange,
            onInteraction = onInteraction,
            colors = colors,
            vectorIcon = vectorIcon,
            appIcon = appIcon,
            contentDescription = label,
            width = 52.dp,
            height = 196.dp,
            cornerRadius = 26.dp,
            resolution = resolution,
            hapticLevel = hapticLevel,
            hapticFeedbackManager = hapticFeedbackManager
        )
        Spacer(modifier = Modifier.height(8.dp))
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
    width: Dp = 52.dp,
    height: Dp = 204.dp,
    cornerRadius: Dp = 26.dp,
    resolution: Int = 120,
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

    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(cornerRadius))
            .background(colors.trackInactive)
            .onGloballyPositioned { coordinates -> trackHeightPx = coordinates.size.height.toFloat() }
            .pointerInput(res, hapticLevel) {
                detectVerticalDragGestures(
                    onDragStart = { isDragging = true; onInteraction() },
                    onDragEnd = { isDragging = false; onInteraction() },
                    onDragCancel = { isDragging = false; onInteraction() }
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
    ) {
        if (trackHeightPx > 0f && animatedVolume > 0.002f) {
            val fillHeightDp = with(density) { (trackHeightPx * animatedVolume).toDp() }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(fillHeightDp)
                    .align(Alignment.BottomCenter)
                    .background(colors.activeFill)
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
        ) {
            if (appIcon != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.18f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                        .padding(2.dp)
                ) {
                    Image(
                        bitmap = appIcon,
                        contentDescription = contentDescription,
                        modifier = Modifier
                            .size(24.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                }
            } else {
                val iconTint = if (animatedVolume > 0.16f) colors.iconOnActive else colors.iconPrimary
                Icon(
                    imageVector = vectorIcon,
                    contentDescription = contentDescription,
                    tint = iconTint,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
