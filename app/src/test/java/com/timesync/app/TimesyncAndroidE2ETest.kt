package com.timesync.autoclicker

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.autoclicker.engine.PuzzleSolverEngine
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.model.WarMode
import com.timesync.autoclicker.service.TimesyncAccessibilityService
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.ScreenCoordinateMapper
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
    fun `all coordinate operations are independent of selected target package`() {
        assertFalse(TimesyncAccessibilityService.shouldEnforceTargetPackage("TEST"))
        assertFalse(TimesyncAccessibilityService.shouldEnforceTargetPackage("SPAM"))
        assertFalse(TimesyncAccessibilityService.shouldEnforceTargetPackage("WAR"))
        assertFalse(TimesyncAccessibilityService.shouldEnforceTargetPackage("IDLE"))
    }

    @Test
    fun `saved clock offset is not trusted after process initialization`() {
        TimeSyncManager.initializeWithOffset(1234L)
        assertFalse(TimeSyncManager.isSyncReady)
        assertEquals(0L, TimeSyncManager.lockedOffsetMs)
    }

    @Test
    fun `WAR time lock cannot be acquired without a fresh NTP sync`() {
        TimeSyncManager.initializeWithOffset(1234L)
        assertFalse(TimeSyncManager.isWarTimeLocked)
        assertFalse(TimeSyncManager.beginWarTimeLock())
        assertFalse(TimeSyncManager.isWarTimeLocked)
    }

    @Test
    fun `WAR time lock can always be released safely`() {
        TimeSyncManager.initializeWithOffset(0L)
        TimeSyncManager.endWarTimeLock()
        assertFalse(TimeSyncManager.isWarTimeLocked)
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
        assertEquals(100L, actual.repeatIntervalMs)
        assertTrue(actual.puzzleEnabled)
        assertTrue(actual.autoStopOnPayment)
    }


    @Test
    fun `normalized target maps consistently when physical display resolution changes`() {
        val normalized = ScreenCoordinateMapper.normalize(900, 1440)
        val remapped = ScreenCoordinateMapper.toPixel(normalized, 2880)
        assertEquals(1800, remapped)
    }

    @Test
    fun `DPI-sized marker changes keep its center at the same screen pixel`() {
        val savedClickX = 900
        val topLeftAtLowerDensity = ScreenCoordinateMapper.overlayTopLeft(savedClickX, 92, 1440)
        val topLeftAtHigherDensity = ScreenCoordinateMapper.overlayTopLeft(savedClickX, 138, 1440)

        assertEquals(savedClickX, ScreenCoordinateMapper.overlayCenter(topLeftAtLowerDensity, 92))
        assertEquals(savedClickX, ScreenCoordinateMapper.overlayCenter(topLeftAtHigherDensity, 138))
    }

    @Test
    fun `target center is clamped so marker center and click coordinate cannot diverge at edges`() {
        val safeCenter = ScreenCoordinateMapper.clampCenter(2, 120, 1440)
        val markerTopLeft = ScreenCoordinateMapper.overlayTopLeft(safeCenter, 120, 1440)

        assertEquals(60, safeCenter)
        assertEquals(safeCenter, ScreenCoordinateMapper.overlayCenter(markerTopLeft, 120))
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

    @Test
    fun `WAR single target plans exactly one T1 and no follow-up`() {
        val plan = com.timesync.autoclicker.service.WarTapPlan.forTarget(singleTargetDefault = true)
        assertEquals("T1", plan.initialMarker)
        assertEquals(null, plan.followUpMarker)
    }

    @Test
    fun `WAR multi target plans T1 once then T2 as follow-up`() {
        val plan = com.timesync.autoclicker.service.WarTapPlan.forTarget(singleTargetDefault = false)
        assertEquals("T1", plan.initialMarker)
        assertEquals("T2", plan.followUpMarker)
    }

    @Test
    fun `WAR delay and repeat interval respect safe minimums`() {
        assertEquals(30L, com.timesync.autoclicker.service.WarTapPlan.normalizedT1ToT2Delay(0L))
        assertEquals(120L, com.timesync.autoclicker.service.WarTapPlan.normalizedT1ToT2Delay(120L))
        assertEquals(50L, com.timesync.autoclicker.service.WarTapPlan.normalizedRepeatInterval(20L))
        assertEquals(250L, com.timesync.autoclicker.service.WarTapPlan.normalizedRepeatInterval(250L))
        assertEquals(1_000L, com.timesync.autoclicker.service.WarTapPlan.normalizedRepeatInterval(5_000L))
    }


    @Test
    fun `mode one sends T1 exactly once and has no repeating target`() {
        assertEquals(listOf("T1"), WarMode.MODE_1.initialTargets)
        assertTrue(WarMode.MODE_1.repeatingTargets.isEmpty())
    }

    @Test
    fun `mode two sends T1 once then repeats only T2`() {
        assertEquals(listOf("T1"), WarMode.MODE_2.initialTargets)
        assertEquals(listOf("T2"), WarMode.MODE_2.repeatingTargets)
    }

    @Test
    fun `mode three sends T1 once then alternates T2 and T3`() {
        assertEquals(listOf("T1"), WarMode.MODE_3.initialTargets)
        assertEquals(listOf("T2", "T3"), WarMode.MODE_3.repeatingTargets)
    }

    @Test
    fun `mode and T3 coordinates round trip through preferences`() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("timesync_v3_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val prefs = PrefsManager(context)
        val expected = TimesyncConfig(
            mode = WarMode.MODE_3,
            t3X = 700,
            t3Y = 1700
        )
        prefs.saveConfig(expected)
        val actual = prefs.loadConfig()
        assertEquals(WarMode.MODE_3, actual.mode)
        assertEquals(expected.t3X, actual.t3X)
        assertEquals(expected.t3Y, actual.t3Y)
    }


    @Test
    fun `each mode keeps its own repeat interval`() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("timesync_v3_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val prefs = PrefsManager(context)
        prefs.saveConfig(
            TimesyncConfig(
                mode = WarMode.MODE_3,
                repeatIntervalMs = 300L,
                mode1RepeatIntervalMs = 100L,
                mode2RepeatIntervalMs = 175L,
                mode3RepeatIntervalMs = 300L
            )
        )
        val actual = prefs.loadConfig()
        assertEquals(100L, actual.mode1RepeatIntervalMs)
        assertEquals(175L, actual.mode2RepeatIntervalMs)
        assertEquals(300L, actual.mode3RepeatIntervalMs)
        assertEquals(300L, actual.repeatIntervalMs)
    }

}
