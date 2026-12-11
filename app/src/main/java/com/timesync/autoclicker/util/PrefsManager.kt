package com.timesync.autoclicker.util

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.model.WarMode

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

    fun clampCenter(center: Int, markerSize: Int, extent: Int): Int {
        val safeExtent = extent.coerceAtLeast(1)
        val safeMarker = markerSize.coerceAtLeast(1).coerceAtMost(safeExtent)
        val half = safeMarker / 2
        return center.coerceIn(half, safeExtent - (safeMarker - half))
    }
}

class PrefsManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("timesync_v3_prefs", Context.MODE_PRIVATE)

    private fun displaySize(): ScreenSize = ScreenCoordinateMapper.realDisplaySize(appContext)

    private fun markerSizePx(): Int =
        (46f * appContext.resources.displayMetrics.density).toInt().coerceAtLeast(1)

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
        t1X: Int, t1Y: Int, t2X: Int, t2Y: Int, t3X: Int, t3Y: Int,
        size: ScreenSize
    ) {
        val marker = markerSizePx()
        val safeT1X = ScreenCoordinateMapper.clampCenter(t1X, marker, size.width)
        val safeT1Y = ScreenCoordinateMapper.clampCenter(t1Y, marker, size.height)
        val safeT2X = ScreenCoordinateMapper.clampCenter(t2X, marker, size.width)
        val safeT2Y = ScreenCoordinateMapper.clampCenter(t2Y, marker, size.height)
        val safeT3X = ScreenCoordinateMapper.clampCenter(t3X, marker, size.width)
        val safeT3Y = ScreenCoordinateMapper.clampCenter(t3Y, marker, size.height)
        editor
            .putFloat("t1ScreenNormX", ScreenCoordinateMapper.normalize(safeT1X, size.width))
            .putFloat("t1ScreenNormY", ScreenCoordinateMapper.normalize(safeT1Y, size.height))
            .putFloat("t2ScreenNormX", ScreenCoordinateMapper.normalize(safeT2X, size.width))
            .putFloat("t2ScreenNormY", ScreenCoordinateMapper.normalize(safeT2Y, size.height))
            .putFloat("t3ScreenNormX", ScreenCoordinateMapper.normalize(safeT3X, size.width))
            .putFloat("t3ScreenNormY", ScreenCoordinateMapper.normalize(safeT3Y, size.height))
            // Keep legacy pixel keys for compatibility with older app versions.
            .putInt("t1X", safeT1X).putInt("t1Y", safeT1Y)
            .putInt("t2X", safeT2X).putInt("t2Y", safeT2Y)
            .putInt("t3X", safeT3X).putInt("t3Y", safeT3Y)
    }

    fun saveConfig(config: TimesyncConfig) {
        val size = displaySize()
        val editor = prefs.edit()
            .putString("targetApp", config.targetApp.name)
            .putString("warMode", config.mode.name)
            .putString("targetTimeText", config.targetTimeText)
            .putLong("clockOffsetMs", config.clockOffsetMs)
            .putLong("t1CorrectionMs", config.t1CorrectionMs)
            .putLong("t1ToT2DelayMs", config.t1ToT2DelayMs)
             .putLong("repeatIntervalMs", config.repeatIntervalMs.coerceIn(50L, 1_000L))
            .putLong("mode1RepeatIntervalMs", (if (config.mode == WarMode.MODE_1) config.repeatIntervalMs else config.mode1RepeatIntervalMs).coerceIn(50L, 1_000L))
            .putLong("mode2RepeatIntervalMs", (if (config.mode == WarMode.MODE_2) config.repeatIntervalMs else config.mode2RepeatIntervalMs).coerceIn(50L, 1_000L))
            .putLong("mode3RepeatIntervalMs", (if (config.mode == WarMode.MODE_3) config.repeatIntervalMs else config.mode3RepeatIntervalMs).coerceIn(50L, 1_000L))
            .putBoolean("puzzleEnabled", config.puzzleEnabled)
            .putBoolean("autoStopOnPayment", config.autoStopOnPayment)
            .putInt("puzzleStartX", config.puzzleStartX)
            .putInt("puzzleEndX", config.puzzleEndX)
            .putInt("puzzleY", config.puzzleY)
        saveNormalizedCoordinates(editor, config.t1X, config.t1Y, config.t2X, config.t2Y, config.t3X, config.t3Y, size)
        editor.apply()
    }

    fun loadConfig(): TimesyncConfig {
        val appName = prefs.getString("targetApp", TargetApp.SHOPEE_LITE.name) ?: TargetApp.SHOPEE_LITE.name
        val targetApp = runCatching { TargetApp.valueOf(appName) }.getOrDefault(TargetApp.SHOPEE_LITE)
        val legacyMode = if (targetApp.singleTargetDefault) WarMode.MODE_1 else WarMode.MODE_2
        val mode = runCatching { WarMode.valueOf(prefs.getString("warMode", legacyMode.name) ?: legacyMode.name) }
            .getOrDefault(legacyMode)
        val size = displaySize()

        // Use new physical-screen keys. Old density-dependent normalized keys are
        // intentionally bypassed; their original reference dimensions were not saved.
        val t1NormX = normalized("t1ScreenNormX", "t1X", 0.50f, size.width)
        val t1NormY = normalized("t1ScreenNormY", "t1Y", 0.78f, size.height)
        val t2NormX = normalized("t2ScreenNormX", "t2X", 0.76f, size.width)
        val t2NormY = normalized("t2ScreenNormY", "t2Y", 0.85f, size.height)
        val t3NormX = normalized("t3ScreenNormX", "t3X", 0.50f, size.width)
        val t3NormY = normalized("t3ScreenNormY", "t3Y", 0.68f, size.height)

        if (!prefs.contains("t1ScreenNormX") || !prefs.contains("t1ScreenNormY") ||
            !prefs.contains("t2ScreenNormX") || !prefs.contains("t2ScreenNormY") ||
            !prefs.contains("t3ScreenNormX") || !prefs.contains("t3ScreenNormY")) {
            prefs.edit()
                .putFloat("t1ScreenNormX", t1NormX).putFloat("t1ScreenNormY", t1NormY)
                .putFloat("t2ScreenNormX", t2NormX).putFloat("t2ScreenNormY", t2NormY)
                .putFloat("t3ScreenNormX", t3NormX).putFloat("t3ScreenNormY", t3NormY)
                .putString("warMode", mode.name)
                .apply()
        }

        val mode1Interval = prefs.getLong("mode1RepeatIntervalMs", prefs.getLong("repeatIntervalMs", 100L)).coerceIn(50L, 1_000L)
        val mode2Interval = prefs.getLong("mode2RepeatIntervalMs", prefs.getLong("repeatIntervalMs", 100L)).coerceIn(50L, 1_000L)
        val mode3Interval = prefs.getLong("mode3RepeatIntervalMs", prefs.getLong("repeatIntervalMs", 100L)).coerceIn(50L, 1_000L)
        val activeInterval = when (mode) {
            WarMode.MODE_1 -> mode1Interval
            WarMode.MODE_2 -> mode2Interval
            WarMode.MODE_3 -> mode3Interval
        }

        return TimesyncConfig(
            mode = mode,
            targetApp = targetApp,
            targetTimeText = prefs.getString("targetTimeText", "12:00:00:000") ?: "12:00:00:000",
            clockOffsetMs = prefs.getLong("clockOffsetMs", 0L),
            t1CorrectionMs = prefs.getLong("t1CorrectionMs", -35L),
            t1ToT2DelayMs = prefs.getLong("t1ToT2DelayMs", 120L),
            repeatIntervalMs = activeInterval,
            mode1RepeatIntervalMs = mode1Interval,
            mode2RepeatIntervalMs = mode2Interval,
            mode3RepeatIntervalMs = mode3Interval,
            puzzleEnabled = prefs.getBoolean("puzzleEnabled", true),
            autoStopOnPayment = prefs.getBoolean("autoStopOnPayment", true),
            t1X = ScreenCoordinateMapper.clampCenter(
                ScreenCoordinateMapper.toPixel(t1NormX, size.width), markerSizePx(), size.width
            ),
            t1Y = ScreenCoordinateMapper.clampCenter(
                ScreenCoordinateMapper.toPixel(t1NormY, size.height), markerSizePx(), size.height
            ),
            t2X = ScreenCoordinateMapper.clampCenter(
                ScreenCoordinateMapper.toPixel(t2NormX, size.width), markerSizePx(), size.width
            ),
            t2Y = ScreenCoordinateMapper.clampCenter(
                ScreenCoordinateMapper.toPixel(t2NormY, size.height), markerSizePx(), size.height
            ),
            t3X = ScreenCoordinateMapper.clampCenter(
                ScreenCoordinateMapper.toPixel(t3NormX, size.width), markerSizePx(), size.width
            ),
            t3Y = ScreenCoordinateMapper.clampCenter(
                ScreenCoordinateMapper.toPixel(t3NormY, size.height), markerSizePx(), size.height
            ),
            puzzleStartX = prefs.getInt("puzzleStartX", (size.width * 0.22f).toInt()).coerceIn(1, size.width - 1),
            puzzleEndX = prefs.getInt("puzzleEndX", (size.width * 0.78f).toInt()).coerceIn(1, size.width - 1),
            puzzleY = prefs.getInt("puzzleY", (size.height * 0.58f).toInt()).coerceIn(1, size.height - 1)
        )
    }

    fun updateCoordinates(t1X: Int, t1Y: Int, t2X: Int, t2Y: Int) {
        val size = displaySize()
        val current = loadConfig()
        val editor = prefs.edit()
        saveNormalizedCoordinates(editor, t1X, t1Y, t2X, t2Y, current.t3X, current.t3Y, size)
        editor.apply()
    }

    fun updateT3Coordinates(t3X: Int, t3Y: Int) {
        val current = loadConfig()
        val size = displaySize()
        val editor = prefs.edit()
        saveNormalizedCoordinates(editor, current.t1X, current.t1Y, current.t2X, current.t2Y, t3X, t3Y, size)
        editor.apply()
    }
}
