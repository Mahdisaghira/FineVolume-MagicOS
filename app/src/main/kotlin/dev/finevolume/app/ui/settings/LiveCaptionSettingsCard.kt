package dev.finevolume.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.finevolume.app.caption.GeminiCaptionClient
import dev.finevolume.app.data.AppSettings
import dev.finevolume.app.data.CaptionAudioSource
import dev.finevolume.app.data.CaptionFontSize
import dev.finevolume.app.data.CaptionOutputMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun LiveCaptionSettingsCard(
    settings: AppSettings,
    onApiKeyChange: (String) -> Unit,
    onOutputModeChange: (CaptionOutputMode) -> Unit,
    onAudioSourceChange: (CaptionAudioSource) -> Unit,
    onFontSizeChange: (CaptionFontSize) -> Unit,
    onModelChange: (String) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onChunkSecondsChange: (Float) -> Unit
) {
    var apiKeyText by remember { mutableStateOf(settings.geminiApiKey) }
    var modelText by remember { mutableStateOf(settings.geminiModel) }
    var baseUrlText by remember { mutableStateOf(settings.geminiBaseUrl) }

    // Sync initial DataStore values once when loaded without clobbering user typing
    var initializedKey by remember { mutableStateOf(false) }
    LaunchedEffect(settings.geminiApiKey) {
        if (!initializedKey && settings.geminiApiKey.isNotEmpty() && apiKeyText.isEmpty()) {
            apiKeyText = settings.geminiApiKey
            initializedKey = true
        }
    }
    var initializedModel by remember { mutableStateOf(false) }
    LaunchedEffect(settings.geminiModel) {
        if (!initializedModel && settings.geminiModel.isNotEmpty()) {
            modelText = settings.geminiModel
            initializedModel = true
        }
    }
    var initializedUrl by remember { mutableStateOf(false) }
    LaunchedEffect(settings.geminiBaseUrl) {
        if (!initializedUrl && settings.geminiBaseUrl.isNotEmpty()) {
            baseUrlText = settings.geminiBaseUrl
            initializedUrl = true
        }
    }

    var showApiKey by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var chunkSlider by remember(settings.captionChunkSeconds) { mutableFloatStateOf(settings.captionChunkSeconds) }
    var fontSlider by remember(settings.captionFontSize) {
        mutableFloatStateOf(
            when (settings.captionFontSize) {
                CaptionFontSize.SMALL -> 0f
                CaptionFontSize.MEDIUM -> 1f
                CaptionFontSize.LARGE -> 2f
            }
        )
    }

    val coroutineScope = rememberCoroutineScope()
    var isTesting by remember { mutableStateOf(false) }
    var testSuccess by remember { mutableStateOf<Boolean?>(null) }
    var testMessage by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ClosedCaption,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Live Caption & Translation (CC)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Real-time audio transcription and translation powered by the Gemini REST API.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Gemini API Key (password-masked)
            OutlinedTextField(
                value = apiKeyText,
                onValueChange = {
                    apiKeyText = it
                    onApiKeyChange(it)
                    testSuccess = null
                    testMessage = null
                },
                label = { Text("Gemini API Key") },
                placeholder = { Text("AIza...") },
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showApiKey = !showApiKey }) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showApiKey) "Hide API key" else "Show API key"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Test Connection Button + Live Status Result
            Button(
                onClick = {
                    if (!isTesting) {
                        isTesting = true
                        testSuccess = null
                        testMessage = null
                        val currentKey = apiKeyText
                        val currentUrl = baseUrlText
                        val currentModel = modelText
                        coroutineScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                GeminiCaptionClient.testConnection(
                                    apiKey = currentKey,
                                    baseUrl = currentUrl,
                                    model = currentModel
                                )
                            }
                            isTesting = false
                            result.onSuccess { msg ->
                                testSuccess = true
                                testMessage = msg
                            }.onFailure { err ->
                                testSuccess = false
                                testMessage = err.message ?: "Connection failed"
                            }
                        }
                    }
                },
                enabled = !isTesting,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Testing Connection...")
                } else {
                    Text("Test Connection")
                }
            }

            if (testMessage != null) {
                Spacer(modifier = Modifier.height(8.dp))
                val isOk = testSuccess == true
                val statusColor = if (isOk) Color(0xFF34C759) else Color(0xFFFF453A)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(statusColor.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = if (isOk) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = testMessage ?: "",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = statusColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Output Mode
            Text(
                text = "Output Mode",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SelectableOptionChip(
                    label = "Original",
                    selected = settings.captionOutputMode == CaptionOutputMode.ORIGINAL,
                    onClick = { onOutputModeChange(CaptionOutputMode.ORIGINAL) },
                    modifier = Modifier.weight(1f)
                )
                SelectableOptionChip(
                    label = "Persian",
                    selected = settings.captionOutputMode == CaptionOutputMode.PERSIAN,
                    onClick = { onOutputModeChange(CaptionOutputMode.PERSIAN) },
                    modifier = Modifier.weight(1f)
                )
                SelectableOptionChip(
                    label = "English",
                    selected = settings.captionOutputMode == CaptionOutputMode.ENGLISH,
                    onClick = { onOutputModeChange(CaptionOutputMode.ENGLISH) },
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Audio Source
            Text(
                text = "Audio Source",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SelectableOptionChip(
                    label = "Internal Media Audio",
                    selected = settings.captionAudioSource == CaptionAudioSource.INTERNAL_MEDIA,
                    onClick = { onAudioSourceChange(CaptionAudioSource.INTERNAL_MEDIA) },
                    modifier = Modifier.weight(1f)
                )
                SelectableOptionChip(
                    label = "Microphone",
                    selected = settings.captionAudioSource == CaptionAudioSource.MICROPHONE,
                    onClick = { onAudioSourceChange(CaptionAudioSource.MICROPHONE) },
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Subtitle Font Size
            val fontLabel = when (fontSlider.roundToInt()) {
                0 -> "Small"
                2 -> "Large"
                else -> "Medium"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Subtitle Font Size",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = fontLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }
            Slider(
                value = fontSlider,
                onValueChange = { fontSlider = it },
                onValueChangeFinished = {
                    val chosen = when (fontSlider.roundToInt()) {
                        0 -> CaptionFontSize.SMALL
                        2 -> CaptionFontSize.LARGE
                        else -> CaptionFontSize.MEDIUM
                    }
                    onFontSizeChange(chosen)
                },
                valueRange = 0f..2f,
                steps = 1
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Expandable Advanced Settings
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Advanced Settings",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    imageVector = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = "Toggle Advanced Settings",
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(
                        value = modelText,
                        onValueChange = {
                            modelText = it
                            onModelChange(it)
                            testSuccess = null
                            testMessage = null
                        },
                        label = { Text("Model Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = baseUrlText,
                        onValueChange = {
                            baseUrlText = it
                            onBaseUrlChange(it)
                            testSuccess = null
                            testMessage = null
                        },
                        label = { Text("API Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Chunk Interval",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = String.format(Locale.US, "%.1fs", chunkSlider),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = chunkSlider,
                        onValueChange = { chunkSlider = (it * 2f).roundToInt() / 2f },
                        onValueChangeFinished = { onChunkSecondsChange(chunkSlider) },
                        valueRange = 2.5f..5.0f,
                        steps = 4
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectableOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1
        )
    }
}
