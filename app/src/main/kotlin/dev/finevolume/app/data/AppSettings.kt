package dev.finevolume.app.data

enum class AccelerationMode {
    LINEAR, EXPONENTIAL, ADAPTIVE
}

enum class AppThemeStyle {
    MAGIC_OS, NORDIC_AURORA
}


enum class CaptionOutputMode {
    ORIGINAL, PERSIAN, ENGLISH
}

enum class CaptionAudioSource {
    INTERNAL_MEDIA, MICROPHONE
}

enum class CaptionFontSize(val spValue: Int) {
    SMALL(13), MEDIUM(16), LARGE(20)
}

data class AppSettings(
    val mediaResolution: Int = 500,
    val mediaIncrement: Int = 32,
    val longPressRepeatIntervalMs: Int = 49,
    val bitPerfectProtection: Boolean = true,
    val hapticLevel: Int = 1,
    val accelerationMode: AccelerationMode = AccelerationMode.EXPONENTIAL,
    val shizukuEnabled: Boolean = true,
    val isEnabled: Boolean = true,
    val themeStyle: AppThemeStyle = AppThemeStyle.MAGIC_OS,
    val geminiApiKey: String = "",
    val captionOutputMode: CaptionOutputMode = CaptionOutputMode.PERSIAN,
    val captionAudioSource: CaptionAudioSource = CaptionAudioSource.INTERNAL_MEDIA,
    val captionFontSize: CaptionFontSize = CaptionFontSize.MEDIUM,
    val geminiModel: String = "gemini-4-live-translate",
    val geminiBaseUrl: String = "https://generativelanguage.googleapis.com",
    val captionChunkSeconds: Float = 2.0f,
    val isLoaded: Boolean = false
)
