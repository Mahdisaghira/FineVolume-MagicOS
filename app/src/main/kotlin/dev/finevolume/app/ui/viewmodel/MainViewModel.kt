package dev.finevolume.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.finevolume.app.backend.BackendSelector
import dev.finevolume.app.data.AppSettings
import dev.finevolume.app.data.AppThemeStyle
import dev.finevolume.app.data.CaptionAudioSource
import dev.finevolume.app.data.CaptionFontSize
import dev.finevolume.app.data.CaptionOutputMode
import dev.finevolume.app.data.SettingsRepository
import dev.finevolume.app.domain.model.BackendType
import dev.finevolume.app.domain.model.VolumeCapabilities
import dev.finevolume.app.shizuku.ShizukuManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val backendSelector: BackendSelector,
    private val shizukuManager: ShizukuManager
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Lazily, AppSettings())

    val activeBackendCapabilities: StateFlow<VolumeCapabilities> = backendSelector.activeBackend
        .map { it.capabilities() }
        .stateIn(
            viewModelScope,
            SharingStarted.Lazily,
            VolumeCapabilities(15, false, false, BackendType.NATIVE, null)
        )

    val isShizukuConnected: StateFlow<Boolean> = shizukuManager.isConnected
    val hasShizukuPermission: StateFlow<Boolean> = shizukuManager.permissionGranted

    fun updateIsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateIsEnabled(enabled)
        }
    }

    fun updateThemeStyle(style: AppThemeStyle) {
        viewModelScope.launch {
            settingsRepository.updateThemeStyle(style)
        }
    }

    fun updateMediaResolution(resolution: Float) {
        viewModelScope.launch {
            settingsRepository.updateMediaResolution(resolution.toInt())
        }
    }

    fun updateMediaIncrement(increment: Float) {
        viewModelScope.launch {
            settingsRepository.updateMediaIncrement(increment.toInt())
        }
    }

    fun updateLongPressRepeatInterval(ms: Float) {
        viewModelScope.launch {
            settingsRepository.updateLongPressRepeatInterval(ms.toInt())
        }
    }

    fun updateHapticEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateHapticLevel(if (enabled) 1 else 0)
        }
    }

    fun requestShizukuPermission() {
        shizukuManager.requestPermission()
    }

    fun updateGeminiApiKey(apiKey: String) {
        viewModelScope.launch { settingsRepository.updateGeminiApiKey(apiKey) }
    }

    fun updateCaptionOutputMode(mode: CaptionOutputMode) {
        viewModelScope.launch { settingsRepository.updateCaptionOutputMode(mode) }
    }

    fun updateCaptionAudioSource(source: CaptionAudioSource) {
        viewModelScope.launch { settingsRepository.updateCaptionAudioSource(source) }
    }

    fun updateCaptionFontSize(size: CaptionFontSize) {
        viewModelScope.launch { settingsRepository.updateCaptionFontSize(size) }
    }

    fun updateGeminiModel(model: String) {
        viewModelScope.launch { settingsRepository.updateGeminiModel(model) }
    }

    fun updateGeminiBaseUrl(url: String) {
        viewModelScope.launch { settingsRepository.updateGeminiBaseUrl(url) }
    }

    fun updateCaptionChunkSeconds(seconds: Float) {
        viewModelScope.launch { settingsRepository.updateCaptionChunkSeconds(seconds) }
    }

    fun saveLiveCaptionSettings(apiKey: String, baseUrl: String, model: String, chunkSeconds: Float) {
        viewModelScope.launch {
            settingsRepository.saveLiveCaptionSettings(apiKey, baseUrl, model, chunkSeconds)
        }
    }
}
