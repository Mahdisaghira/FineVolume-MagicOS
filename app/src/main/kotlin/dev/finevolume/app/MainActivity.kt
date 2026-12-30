package dev.finevolume.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dagger.hilt.android.AndroidEntryPoint
import dev.finevolume.app.caption.LiveCaptionState
import dev.finevolume.app.data.AppThemeStyle
import dev.finevolume.app.data.CaptionAudioSource
import dev.finevolume.app.data.CaptionFontSize
import dev.finevolume.app.data.CaptionOutputMode
import dev.finevolume.app.domain.model.BackendType
import dev.finevolume.app.domain.model.VolumeCapabilities
import dev.finevolume.app.ui.settings.LiveCaptionSettingsCard
import dev.finevolume.app.ui.theme.FineVolumeTheme
import dev.finevolume.app.ui.theme.NordicAuroraPalette
import dev.finevolume.app.ui.viewmodel.MainViewModel

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val openCaptionSettings = intent?.getBooleanExtra(LiveCaptionState.EXTRA_OPEN_CAPTION_SETTINGS, false) == true
        setContent {
            val settings by viewModel.settings.collectAsState()
            val capabilities by viewModel.activeBackendCapabilities.collectAsState()
            val shizukuConnected by viewModel.isShizukuConnected.collectAsState()
            val shizukuPermission by viewModel.hasShizukuPermission.collectAsState()

            FineVolumeTheme(themeStyle = settings.themeStyle) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainScreen(
                        settings = settings,
                        capabilities = capabilities,
                        shizukuConnected = shizukuConnected,
                        shizukuPermission = shizukuPermission,
                        openCaptionSettings = openCaptionSettings,
                        onToggleEnabled = viewModel::updateIsEnabled,
                        onThemeStyleChange = viewModel::updateThemeStyle,
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onRequestShizuku = { viewModel.requestShizukuPermission() },
                        onResolutionChange = viewModel::updateMediaResolution,
                        onIncrementChange = viewModel::updateMediaIncrement,
                        onLongPressIntervalChange = viewModel::updateLongPressRepeatInterval,
                        onToggleHaptic = viewModel::updateHapticEnabled,
                        onGeminiApiKeyChange = viewModel::updateGeminiApiKey,
                        onCaptionOutputModeChange = viewModel::updateCaptionOutputMode,
                        onCaptionAudioSourceChange = viewModel::updateCaptionAudioSource,
                        onCaptionFontSizeChange = viewModel::updateCaptionFontSize,
                        onGeminiModelChange = viewModel::updateGeminiModel,
                        onGeminiBaseUrlChange = viewModel::updateGeminiBaseUrl,
                        onCaptionChunkSecondsChange = viewModel::updateCaptionChunkSeconds,
                        onSaveLiveCaptionSettings = viewModel::saveLiveCaptionSettings
                    )
                }
            }
        }
    }
}

@Composable
private fun settingsCardBorder(isNordic: Boolean): BorderStroke? {
    if (!isNordic) return null
    val isDark = isSystemInDarkTheme()
    return BorderStroke(
        1.dp,
        if (isDark) NordicAuroraPalette.DarkBorder else NordicAuroraPalette.LightBorder
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    settings: dev.finevolume.app.data.AppSettings,
    capabilities: VolumeCapabilities,
    shizukuConnected: Boolean,
    shizukuPermission: Boolean,
    openCaptionSettings: Boolean = false,
    onToggleEnabled: (Boolean) -> Unit,
    onThemeStyleChange: (AppThemeStyle) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestShizuku: () -> Unit,
    onResolutionChange: (Float) -> Unit,
    onIncrementChange: (Float) -> Unit,
    onLongPressIntervalChange: (Float) -> Unit,
    onToggleHaptic: (Boolean) -> Unit,
    onGeminiApiKeyChange: (String) -> Unit,
    onCaptionOutputModeChange: (CaptionOutputMode) -> Unit,
    onCaptionAudioSourceChange: (CaptionAudioSource) -> Unit,
    onCaptionFontSizeChange: (CaptionFontSize) -> Unit,
    onGeminiModelChange: (String) -> Unit,
    onGeminiBaseUrlChange: (String) -> Unit,
    onCaptionChunkSecondsChange: (Float) -> Unit,
    onSaveLiveCaptionSettings: (String, String, String, Float) -> Unit,
) {
    val scrollState = rememberScrollState()
    val isNordic = settings.themeStyle == AppThemeStyle.NORDIC_AURORA
    LaunchedEffect(openCaptionSettings) {
        if (openCaptionSettings) scrollState.animateScrollTo(scrollState.maxValue)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("FineVolume", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppToggleCard(
                isEnabled = settings.isEnabled,
                isNordic = isNordic,
                onToggle = onToggleEnabled
            )

            ThemeSelectorCard(
                selectedTheme = settings.themeStyle,
                onSelectTheme = onThemeStyleChange
            )

            BankingCompatibilityCard(isNordic = isNordic)

            StatusCard(
                shizukuConnected = shizukuConnected,
                shizukuPermission = shizukuPermission,
                capabilities = capabilities,
                isNordic = isNordic,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onRequestShizuku = onRequestShizuku
            )

            ConfigurationCard(
                title = "Volume Resolution",
                value = settings.mediaResolution.toFloat(),
                range = 15f..500f,
                effectiveValue = capabilities.effectiveResolution.coerceAtMost(settings.mediaResolution),
                description = "How many levels between 0 and Max.",
                isNordic = isNordic,
                onValueChange = onResolutionChange
            )

            ConfigurationCard(
                title = "Standard Increment",
                value = settings.mediaIncrement.toFloat(),
                range = 1f..50f,
                effectiveValue = null,
                description = "Steps applied per volume button press (and per tick while holding).",
                isNordic = isNordic,
                onValueChange = onIncrementChange
            )

            ConfigurationCard(
                title = "Long-Press Speed",
                value = settings.longPressRepeatIntervalMs.toFloat(),
                range = 20f..500f,
                effectiveValue = null,
                description = "Interval between volume steps while holding a button (ms). Lower = faster.",
                isNordic = isNordic,
                onValueChange = onLongPressIntervalChange,
                displayTransform = { ms -> ms.toInt().toString() + " ms" }
            )

            HapticFeedbackCard(
                hapticEnabled = settings.hapticLevel > 0,
                isNordic = isNordic,
                onToggle = onToggleHaptic
            )

            LiveCaptionSettingsCard(
                settings = settings,
                onApiKeyChange = onGeminiApiKeyChange,
                onOutputModeChange = onCaptionOutputModeChange,
                onAudioSourceChange = onCaptionAudioSourceChange,
                onFontSizeChange = onCaptionFontSizeChange,
                onModelChange = onGeminiModelChange,
                onBaseUrlChange = onGeminiBaseUrlChange,
                onChunkSecondsChange = onCaptionChunkSecondsChange,
                onSaveSettings = onSaveLiveCaptionSettings
            )
        }
    }
}

@Composable
fun ThemeSelectorCard(
    selectedTheme: AppThemeStyle,
    onSelectTheme: (AppThemeStyle) -> Unit
) {
    val isNordic = selectedTheme == AppThemeStyle.NORDIC_AURORA
    val isDark = isSystemInDarkTheme()
    val badgeBg = if (isNordic) {
        if (isDark) NordicAuroraPalette.VioletBgDark else NordicAuroraPalette.VioletBgLight
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    }
    val badgeFg = if (isNordic) {
        if (isDark) NordicAuroraPalette.VioletFgDark else NordicAuroraPalette.VioletFgLight
    } else {
        MaterialTheme.colorScheme.primary
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = settingsCardBorder(isNordic),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isNordic) 0.dp else 2.dp),
        shape = RoundedCornerShape(if (isNordic) 18.dp else 24.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(badgeBg)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Palette,
                        contentDescription = null,
                        tint = badgeFg,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "App & Overlay Theme",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Applies instantly to Settings, volume bar, and Live Caption.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ThemeOptionChip(
                    label = "MagicOS",
                    subtitle = "Default",
                    selected = selectedTheme == AppThemeStyle.MAGIC_OS,
                    isNordic = isNordic,
                    onClick = { onSelectTheme(AppThemeStyle.MAGIC_OS) },
                    modifier = Modifier.weight(1f)
                )
                ThemeOptionChip(
                    label = "Nordic Aurora",
                    subtitle = "Matte Emerald",
                    selected = selectedTheme == AppThemeStyle.NORDIC_AURORA,
                    isNordic = isNordic,
                    onClick = { onSelectTheme(AppThemeStyle.NORDIC_AURORA) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ThemeOptionChip(
    label: String,
    subtitle: String,
    selected: Boolean,
    isNordic: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val shape = RoundedCornerShape(12.dp)
    val bgColor = when {
        selected && isNordic -> NordicAuroraPalette.EmeraldPrimary
        selected -> MaterialTheme.colorScheme.primaryContainer
        isNordic -> if (isDark) NordicAuroraPalette.DarkTrackInactive else NordicAuroraPalette.LightTrackInactive
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val titleColor = when {
        selected && isNordic -> Color(0xFFE6F4F1)
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val subtitleColor = when {
        selected && isNordic -> Color(0xCC7EE8C8)
        selected -> MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = when {
        selected && isNordic -> NordicAuroraPalette.EmeraldLuminous.copy(alpha = 0.7f)
        isNordic -> if (isDark) NordicAuroraPalette.DarkBorder else NordicAuroraPalette.LightBorder
        else -> Color.Transparent
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(shape)
            .background(bgColor)
            .then(
                if (borderColor != Color.Transparent) {
                    Modifier.border(1.dp, borderColor, shape)
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 8.dp)
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = titleColor
        )
        Text(
            text = subtitle,
            fontSize = 11.sp,
            color = subtitleColor
        )
    }
}

@Composable
fun StatusCard(
    shizukuConnected: Boolean,
    shizukuPermission: Boolean,
    capabilities: VolumeCapabilities,
    isNordic: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestShizuku: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val goldBg = if (isDark) NordicAuroraPalette.GoldBgDark else NordicAuroraPalette.GoldBgLight
    val goldFg = if (isDark) NordicAuroraPalette.GoldFgDark else NordicAuroraPalette.GoldFgLight

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isNordic) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant
        ),
        border = settingsCardBorder(isNordic),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = RoundedCornerShape(if (isNordic) 18.dp else 24.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isNordic) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(goldBg)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = goldFg,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                }
                Text(
                    "System Status",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (isNordic) goldFg else MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.height(16.dp))

            // Backend Status
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (capabilities.backendType == BackendType.SHIZUKU_PLAYER) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (capabilities.backendType == BackendType.SHIZUKU_PLAYER) {
                        if (isNordic) NordicAuroraPalette.EmeraldLuminous else Color(0xFF4CAF50)
                    } else {
                        if (isNordic) goldFg else Color(0xFFFF9800)
                    },
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text("Active Backend", fontWeight = FontWeight.Medium)
                    Text(
                        text = capabilities.backendType.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
            Spacer(modifier = Modifier.height(12.dp))

            // Shizuku
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Shizuku Permission", fontWeight = FontWeight.Medium)
                    Text(
                        if (shizukuPermission) "Granted" else if (shizukuConnected) "Action Required" else "Not Connected",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!shizukuPermission && shizukuConnected) {
                    Button(onClick = onRequestShizuku, shape = RoundedCornerShape(12.dp)) {
                        Text("Grant")
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = onOpenAccessibilitySettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Enable Accessibility Service")
            }
        }
    }
}

@Composable
fun ConfigurationCard(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    effectiveValue: Int?,
    description: String,
    isNordic: Boolean,
    onValueChange: (Float) -> Unit,
    displayTransform: ((Float) -> String)? = null
) {
    var sliderValue by androidx.compose.runtime.remember(value) {
        androidx.compose.runtime.mutableFloatStateOf(value)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = settingsCardBorder(isNordic),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isNordic) 0.dp else 2.dp),
        shape = RoundedCornerShape(if (isNordic) 18.dp else 24.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = displayTransform?.invoke(sliderValue) ?: sliderValue.toInt().toString(),
                    style = MaterialTheme.typography.titleLarge,
                    color = if (isNordic && isSystemInDarkTheme()) NordicAuroraPalette.EmeraldLuminous else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Spacer(modifier = Modifier.height(16.dp))
            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                onValueChangeFinished = { onValueChange(sliderValue) },
                valueRange = range,
                steps = 0
            )

            AnimatedVisibility(visible = effectiveValue != null && effectiveValue < sliderValue.toInt()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(12.dp)
                ) {
                    Text(
                        "Hardware limited to $effectiveValue. Enable Shizuku for full resolution.",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
fun AppToggleCard(
    isEnabled: Boolean,
    isNordic: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isEnabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
        ),
        border = settingsCardBorder(isNordic),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = RoundedCornerShape(if (isNordic) 18.dp else 24.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isEnabled) "FineVolume Active" else "FineVolume Paused",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (isEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isEnabled) {
                        "Active - Intercepting volume keys and displaying overlay."
                    } else {
                        "Paused - Default Android volume in use. Volume keys and overlays are not intercepted (safe for banking apps)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isEnabled) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = isEnabled,
                onCheckedChange = onToggle
            )
        }
    }
}

@Composable
fun HapticFeedbackCard(
    hapticEnabled: Boolean,
    isNordic: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = settingsCardBorder(isNordic),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isNordic) 0.dp else 2.dp),
        shape = RoundedCornerShape(if (isNordic) 18.dp else 24.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Haptic Feedback",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (hapticEnabled) "Enabled - Tactile feedback on volume level changes" else "Disabled - Silent volume adjustment",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = hapticEnabled,
                onCheckedChange = onToggle
            )
        }
    }
}

@Composable
fun BankingCompatibilityCard(isNordic: Boolean) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val accent = if (isNordic) {
        if (isDark) NordicAuroraPalette.EmeraldLuminous else NordicAuroraPalette.EmeraldPrimary
    } else {
        Color(0xFF1A73E8)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isNordic) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        border = settingsCardBorder(isNordic),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = RoundedCornerShape(if (isNordic) 18.dp else 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "App Compatibility & Security",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "If banking or security apps prompt you to disable accessibility or stop working due to FineVolume, you can use the Pause toggle above, or use:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = accent.copy(alpha = 0.14f),
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/T31n/Geto")).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "GETO",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.5.sp,
                        color = accent
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = "Open Geto",
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
