package com.timesync.autoclicker

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.autoclicker.engine.PuzzleSolverEngine
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimesyncCoreTest {

    @Test
    fun `saved clock offset is not trusted after process initialization`() {
        TimeSyncManager.initializeWithOffset(1234L)
        assertFalse(TimeSyncManager.isSyncReady)
        assertEquals(0L, TimeSyncManager.lockedOffsetMs)
    }

    @Test
    fun `target time parser rejects malformed and out of range values`() {
        TimeSyncManager.initializeWithOffset(0L)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TimeSyncManager.computeTargetEpochMs("25:61:00:000", 0L)
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            TimeSyncManager.computeTargetEpochMs("12:00:00", 0L)
        }
    }

    @Test
    fun `a corrected target that has already passed rolls to the next day`() {
        TimeSyncManager.initializeWithOffset(0L)
        val now = TimeSyncManager.currentWibEpochMs()
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jakarta")).apply {
            timeInMillis = now - 5_000L
        }
        val targetText = String.format(
            java.util.Locale.US,
            "%02d:%02d:%02d:%03d",
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND),
            calendar.get(Calendar.MILLISECOND)
        )

        val target = TimeSyncManager.computeTargetEpochMs(targetText, 0L)
        assertTrue("Past target must never trigger immediately", target > now + 23L * 60L * 60L * 1000L)
    }

    @Test
    fun `target calibration correction is applied in milliseconds`() {
        TimeSyncManager.initializeWithOffset(0L)
        val now = TimeSyncManager.currentWibEpochMs()
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jakarta")).apply {
            timeInMillis = now + 60L * 60L * 1000L
        }
        val targetText = String.format(
            java.util.Locale.US,
            "%02d:%02d:%02d:%03d",
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND),
            calendar.get(Calendar.MILLISECOND)
        )
        val expected = calendar.timeInMillis - 35L
        val actual = TimeSyncManager.computeTargetEpochMs(targetText, -35L)
        assertEquals(expected, actual)
    }

    @Test
    fun `configuration round trips through the active preference repository`() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("timesync_v3_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val prefs = PrefsManager(context)
        val expected = TimesyncConfig(
            targetApp = TargetApp.SHOPEE,
            targetTimeText = "19:30:05:125",
            t1CorrectionMs = -42L,
            t1ToT2DelayMs = 140L,
            puzzleEnabled = true,
            autoStopOnPayment = true
        )

        prefs.saveConfig(expected)
        val actual = prefs.loadConfig()
        assertEquals(expected.targetApp, actual.targetApp)
        assertEquals(expected.targetTimeText, actual.targetTimeText)
        assertEquals(expected.t1CorrectionMs, actual.t1CorrectionMs)
        assertEquals(expected.t1ToT2DelayMs, actual.t1ToT2DelayMs)
        assertTrue(actual.puzzleEnabled)
        assertTrue(actual.autoStopOnPayment)
    }

    @Test
    fun `puzzle keyword is detected for guard handoff without attempting a solve`() {
        val node = AccessibilityNodeInfo.obtain()
        try {
            node.contentDescription = "Puzzle CAPTCHA"
            val result = PuzzleSolverEngine.scanWindowForPuzzle(
                rootNode = node,
                fallbackStartX = 0f,
                fallbackEndX = 0f,
                fallbackY = 0f
            )
            assertTrue(result.detected)
            assertFalse(result.confidenceHigh)
        } finally {
            node.recycle()
        }
    }
}
