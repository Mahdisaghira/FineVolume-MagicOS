package dev.finevolume.app.caption

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.finevolume.app.data.CaptionAudioSource
import dev.finevolume.app.data.SettingsRepository
import javax.inject.Inject

@AndroidEntryPoint
class LiveCaptionConsentActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository

    private val requestAudioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            proceedAfterRecordAudioPermission()
        } else {
            Toast.makeText(this, "Microphone permission is required for Live Caption", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, LiveCaptionService::class.java).apply {
                action = LiveCaptionService.ACTION_START_PROJECTION
                putExtra(LiveCaptionService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(LiveCaptionService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        } else {
            Toast.makeText(this, "Audio capture permission cancelled", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!hasRecordAudioPermission()) {
            tryGrantRecordAudioViaShizuku()
        }

        if (hasRecordAudioPermission()) {
            proceedAfterRecordAudioPermission()
        } else {
            requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun tryGrantRecordAudioViaShizuku() {
        try {
            if (rikka.shizuku.Shizuku.pingBinder() &&
                rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                val newProcMethod = rikka.shizuku.Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                newProcMethod.isAccessible = true
                val proc = newProcMethod.invoke(
                    null,
                    arrayOf("pm", "grant", packageName, Manifest.permission.RECORD_AUDIO),
                    null,
                    null
                ) as? Process
                proc?.waitFor()
            }
        } catch (_: Throwable) {}
    }

    private fun proceedAfterRecordAudioPermission() {
        val source = settingsRepository.cachedSettings.captionAudioSource
        if (source == CaptionAudioSource.MICROPHONE) {
            val serviceIntent = Intent(this, LiveCaptionService::class.java).apply {
                action = LiveCaptionService.ACTION_START_MIC
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            finish()
        } else {
            try {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
            } catch (_: Throwable) {
                Toast.makeText(this, "Unable to request internal audio capture", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }
}
