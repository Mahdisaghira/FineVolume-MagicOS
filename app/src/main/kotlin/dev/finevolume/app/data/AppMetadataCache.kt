package dev.finevolume.app.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.finevolume.app.domain.model.AppMetadata
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppMetadataCache @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val cache = ConcurrentHashMap<String, AppMetadata>()
    private val packageManager: PackageManager = context.packageManager

    fun resolvePackageForUid(uid: Int): String? {
        if (uid <= 0) return null
        return try {
            val packages = packageManager.getPackagesForUid(uid) ?: return null
            if (packages.isEmpty()) return null
            if (packages.size == 1) return packages[0]
            packages.firstOrNull { pkg ->
                runCatching { packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
            } ?: packages[0]
        } catch (_: Throwable) {
            null
        }
    }

    fun getAppMetadata(
        packageName: String,
        shizukuLabelProvider: ((String) -> String?)? = null
    ): AppMetadata {
        cache[packageName]?.let { cached ->
            if (cached.icon != null) return cached
        }

        var resolvedLabel: String? = null
        var resolvedIcon: ImageBitmap? = null

        try {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            val pmLabel = appInfo.loadLabel(packageManager).toString().trim()
            if (pmLabel.isNotEmpty() && !looksLikeRawPackageName(pmLabel, packageName)) {
                resolvedLabel = pmLabel
            }
            val drawable = appInfo.loadIcon(packageManager)
            resolvedIcon = drawableToImageBitmap(drawable)
        } catch (_: Throwable) {}

        if (resolvedLabel.isNullOrBlank()) {
            val shizukuLabel = runCatching { shizukuLabelProvider?.invoke(packageName)?.trim() }.getOrNull()
            if (!shizukuLabel.isNullOrBlank() && !looksLikeRawPackageName(shizukuLabel, packageName)) {
                resolvedLabel = shizukuLabel
            }
        }

        val finalName = resolvedLabel?.takeIf { it.isNotBlank() } ?: formatReadablePackageName(packageName)
        val metadata = AppMetadata(
            packageName = packageName,
            appName = finalName,
            icon = resolvedIcon
        )

        if (resolvedIcon != null || !resolvedLabel.isNullOrBlank()) {
            cache[packageName] = metadata
        }
        return metadata
    }

    private fun looksLikeRawPackageName(label: String, packageName: String): Boolean {
        if (label.equals(packageName, ignoreCase = true)) return true
        return RAW_PACKAGE_REGEX.matches(label)
    }

    private fun formatReadablePackageName(packageName: String): String {
        val segments = packageName.split('.').filter { it.isNotBlank() }
        if (segments.isEmpty()) return "App"

        val meaningful = segments.dropWhile { it.lowercase(Locale.ROOT) in IGNORED_PREFIX_SEGMENTS }
            .ifEmpty { segments }

        val chosen = meaningful
            .lastOrNull { it.lowercase(Locale.ROOT) !in GENERIC_SUFFIX_SEGMENTS }
            ?: meaningful.last()

        val spaced = chosen
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(CAMEL_CASE_REGEX, "$1 $2")
            .trim()

        return spaced.split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            }
            .ifBlank { "App" }
    }

    private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap? {
        return try {
            if (drawable is BitmapDrawable && drawable.bitmap != null) {
                drawable.bitmap.asImageBitmap()
            } else {
                val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: 96
                val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: 96
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
                bitmap.asImageBitmap()
            }
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private val RAW_PACKAGE_REGEX = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+){2,}$")
        private val CAMEL_CASE_REGEX = Regex("([a-z])([A-Z])")
        private val IGNORED_PREFIX_SEGMENTS = setOf(
            "com", "org", "net", "io", "co", "app", "me", "tv", "de", "ru", "ir", "cn", "jp", "uk", "dev"
        )
        private val GENERIC_SUFFIX_SEGMENTS = setOf(
            "android", "app", "apps", "mobile", "client", "lite", "free", "pro",
            "global", "intl", "release", "beta", "music", "player", "video", "messenger"
        )
    }
}
