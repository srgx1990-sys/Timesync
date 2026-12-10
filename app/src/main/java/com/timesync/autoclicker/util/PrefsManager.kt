package com.timesync.autoclicker.util

import android.content.Context
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig

/**
 * Stores target positions as normalized screen coordinates (0f..1f).
 * Pixel coordinates in TimesyncConfig are derived from the current display
 * metrics each time the config is loaded.
 */
class PrefsManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("timesync_v3_prefs", Context.MODE_PRIVATE)

    private data class DisplaySize(val width: Int, val height: Int)

    private fun displaySize(): DisplaySize {
        val dm = appContext.resources.displayMetrics
        return DisplaySize(dm.widthPixels.coerceAtLeast(2), dm.heightPixels.coerceAtLeast(2))
    }

    private fun normalizedX(key: String, legacyKey: String, fallback: Float, size: DisplaySize): Float {
        if (prefs.contains(key)) return prefs.getFloat(key, fallback).coerceIn(0f, 1f)
        // One-time migration: preserve existing pixel positions on the current display.
        val legacy = prefs.getInt(legacyKey, (fallback * size.width).toInt())
        return (legacy.toFloat() / size.width).coerceIn(0f, 1f)
    }

    private fun normalizedY(key: String, legacyKey: String, fallback: Float, size: DisplaySize): Float {
        if (prefs.contains(key)) return prefs.getFloat(key, fallback).coerceIn(0f, 1f)
        val legacy = prefs.getInt(legacyKey, (fallback * size.height).toInt())
        return (legacy.toFloat() / size.height).coerceIn(0f, 1f)
    }

    private fun saveNormalizedCoordinates(
        editor: android.content.SharedPreferences.Editor,
        t1X: Int, t1Y: Int, t2X: Int, t2Y: Int,
        size: DisplaySize
    ) {
        editor
            .putFloat("t1NormX", (t1X.toFloat() / size.width).coerceIn(0f, 1f))
            .putFloat("t1NormY", (t1Y.toFloat() / size.height).coerceIn(0f, 1f))
            .putFloat("t2NormX", (t2X.toFloat() / size.width).coerceIn(0f, 1f))
            .putFloat("t2NormY", (t2Y.toFloat() / size.height).coerceIn(0f, 1f))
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

        val t1NormX = normalizedX("t1NormX", "t1X", 0.50f, size)
        val t1NormY = normalizedY("t1NormY", "t1Y", 0.78f, size)
        val t2NormX = normalizedX("t2NormX", "t2X", 0.76f, size)
        val t2NormY = normalizedY("t2NormY", "t2Y", 0.85f, size)

        // Persist migrated values once so future resolution/DPI changes scale correctly.
        if (!prefs.contains("t1NormX") || !prefs.contains("t1NormY") ||
            !prefs.contains("t2NormX") || !prefs.contains("t2NormY")) {
            prefs.edit()
                .putFloat("t1NormX", t1NormX).putFloat("t1NormY", t1NormY)
                .putFloat("t2NormX", t2NormX).putFloat("t2NormY", t2NormY)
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
            t1X = (t1NormX * (size.width - 1)).toInt().coerceIn(1, size.width - 1),
            t1Y = (t1NormY * (size.height - 1)).toInt().coerceIn(1, size.height - 1),
            t2X = (t2NormX * (size.width - 1)).toInt().coerceIn(1, size.width - 1),
            t2Y = (t2NormY * (size.height - 1)).toInt().coerceIn(1, size.height - 1),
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
