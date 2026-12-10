package com.timesync.autoclicker.util

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig

/**
 * Screen coordinates are stored relative to the physical display pixel bounds.
 * Display density (DPI) is deliberately not used for target coordinates.
 */
data class ScreenSize(val width: Int, val height: Int)

object ScreenCoordinateMapper {
    fun realDisplaySize(context: Context): ScreenSize {
        val metrics = DisplayMetrics()
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return ScreenSize(metrics.widthPixels.coerceAtLeast(2), metrics.heightPixels.coerceAtLeast(2))
    }

    fun normalize(pixel: Int, extent: Int): Float {
        val safeExtent = extent.coerceAtLeast(2)
        return (pixel.toFloat() / (safeExtent - 1)).coerceIn(0f, 1f)
    }

    fun toPixel(normalized: Float, extent: Int): Int {
        val safeExtent = extent.coerceAtLeast(2)
        return (normalized.coerceIn(0f, 1f) * (safeExtent - 1))
            .toInt().coerceIn(0, safeExtent - 1)
    }

    fun overlayTopLeft(center: Int, markerSize: Int, extent: Int): Int {
        val safeExtent = extent.coerceAtLeast(1)
        val safeMarker = markerSize.coerceAtLeast(1).coerceAtMost(safeExtent)
        return (center - safeMarker / 2).coerceIn(0, safeExtent - safeMarker)
    }

    fun overlayCenter(topLeft: Int, markerSize: Int): Int =
        topLeft + markerSize.coerceAtLeast(1) / 2
}

class PrefsManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("timesync_v3_prefs", Context.MODE_PRIVATE)

    private fun displaySize(): ScreenSize = ScreenCoordinateMapper.realDisplaySize(appContext)

    private fun normalized(
        newKey: String,
        legacyPixelKey: String,
        fallback: Float,
        extent: Int
    ): Float {
        if (prefs.contains(newKey)) return prefs.getFloat(newKey, fallback).coerceIn(0f, 1f)
        // Migrate the last saved pixel coordinate into the physical-display coordinate space.
        val legacyPixel = prefs.getInt(legacyPixelKey, ScreenCoordinateMapper.toPixel(fallback, extent))
        return ScreenCoordinateMapper.normalize(legacyPixel, extent)
    }

    private fun saveNormalizedCoordinates(
        editor: android.content.SharedPreferences.Editor,
        t1X: Int, t1Y: Int, t2X: Int, t2Y: Int,
        size: ScreenSize
    ) {
        editor
            .putFloat("t1ScreenNormX", ScreenCoordinateMapper.normalize(t1X, size.width))
            .putFloat("t1ScreenNormY", ScreenCoordinateMapper.normalize(t1Y, size.height))
            .putFloat("t2ScreenNormX", ScreenCoordinateMapper.normalize(t2X, size.width))
            .putFloat("t2ScreenNormY", ScreenCoordinateMapper.normalize(t2Y, size.height))
            // Keep legacy pixel keys for compatibility with older app versions.
            .putInt("t1X", t1X).putInt("t1Y", t1Y)
            .putInt("t2X", t2X).putInt("t2Y", t2Y)
    }

    fun saveConfig(config: TimesyncConfig) {
        val size = displaySize()
        val editor = prefs.edit()
            .putString("targetApp", config.targetApp.name)
            .putString("targetTimeText", config.targetTimeText)
            .putLong("clockOffsetMs", config.clockOffsetMs)
            .putLong("t1CorrectionMs", config.t1CorrectionMs)
            .putLong("t1ToT2DelayMs", config.t1ToT2DelayMs)
            .putLong("repeatIntervalMs", config.repeatIntervalMs)
            .putBoolean("puzzleEnabled", config.puzzleEnabled)
            .putBoolean("autoStopOnPayment", config.autoStopOnPayment)
            .putInt("puzzleStartX", config.puzzleStartX)
            .putInt("puzzleEndX", config.puzzleEndX)
            .putInt("puzzleY", config.puzzleY)
        saveNormalizedCoordinates(editor, config.t1X, config.t1Y, config.t2X, config.t2Y, size)
        editor.apply()
    }

    fun loadConfig(): TimesyncConfig {
        val appName = prefs.getString("targetApp", TargetApp.SHOPEE_LITE.name) ?: TargetApp.SHOPEE_LITE.name
        val targetApp = runCatching { TargetApp.valueOf(appName) }.getOrDefault(TargetApp.SHOPEE_LITE)
        val size = displaySize()

        // Use new physical-screen keys. Old density-dependent normalized keys are
        // intentionally bypassed; their original reference dimensions were not saved.
        val t1NormX = normalized("t1ScreenNormX", "t1X", 0.50f, size.width)
        val t1NormY = normalized("t1ScreenNormY", "t1Y", 0.78f, size.height)
        val t2NormX = normalized("t2ScreenNormX", "t2X", 0.76f, size.width)
        val t2NormY = normalized("t2ScreenNormY", "t2Y", 0.85f, size.height)

        if (!prefs.contains("t1ScreenNormX") || !prefs.contains("t1ScreenNormY") ||
            !prefs.contains("t2ScreenNormX") || !prefs.contains("t2ScreenNormY")) {
            prefs.edit()
                .putFloat("t1ScreenNormX", t1NormX).putFloat("t1ScreenNormY", t1NormY)
                .putFloat("t2ScreenNormX", t2NormX).putFloat("t2ScreenNormY", t2NormY)
                .apply()
        }

        return TimesyncConfig(
            targetApp = targetApp,
            targetTimeText = prefs.getString("targetTimeText", "12:00:00:000") ?: "12:00:00:000",
            clockOffsetMs = prefs.getLong("clockOffsetMs", 0L),
            t1CorrectionMs = prefs.getLong("t1CorrectionMs", -35L),
            t1ToT2DelayMs = prefs.getLong("t1ToT2DelayMs", 120L),
            repeatIntervalMs = prefs.getLong("repeatIntervalMs", 180L),
            puzzleEnabled = prefs.getBoolean("puzzleEnabled", true),
            autoStopOnPayment = prefs.getBoolean("autoStopOnPayment", true),
            t1X = ScreenCoordinateMapper.toPixel(t1NormX, size.width).coerceIn(1, size.width - 1),
            t1Y = ScreenCoordinateMapper.toPixel(t1NormY, size.height).coerceIn(1, size.height - 1),
            t2X = ScreenCoordinateMapper.toPixel(t2NormX, size.width).coerceIn(1, size.width - 1),
            t2Y = ScreenCoordinateMapper.toPixel(t2NormY, size.height).coerceIn(1, size.height - 1),
            puzzleStartX = prefs.getInt("puzzleStartX", (size.width * 0.22f).toInt()).coerceIn(1, size.width - 1),
            puzzleEndX = prefs.getInt("puzzleEndX", (size.width * 0.78f).toInt()).coerceIn(1, size.width - 1),
            puzzleY = prefs.getInt("puzzleY", (size.height * 0.58f).toInt()).coerceIn(1, size.height - 1)
        )
    }

    fun updateCoordinates(t1X: Int, t1Y: Int, t2X: Int, t2Y: Int) {
        val size = displaySize()
        saveNormalizedCoordinates(prefs.edit(), t1X, t1Y, t2X, t2Y, size).apply()
    }
}
