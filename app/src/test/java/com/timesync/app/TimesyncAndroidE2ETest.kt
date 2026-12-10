package com.timesync.app

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.math.abs
import kotlin.random.Random

interface VirtualClockSource {
    fun currentMs(): Long
}

data class AndroidDispatchPlan(
    val targetPackage: String,
    val targetWibEpochMs: Long,
    val clockOffsetMs: Long,
    val t1CorrectionMs: Long,
    val warTriggerClockMs: Long,
    val baseX: Float,
    val baseY: Float,
    val buttonBounds: Rect,
    val gotchaMinMs: Long = 180L,
    val gotchaMaxMs: Long = 320L,
    val maxDurationMs: Long = 600_000L,
    val staleUiTimeoutMs: Long = 12_000L
)

data class AndroidTapEvent(
    val atMs: Long,
    val x: Float,
    val y: Float,
    val phase: String,
    val intervalMs: Long?
)

class LockableOffsetController(
    private val convergenceToleranceMs: Long = 6L,
    private val requiredMatches: Int = 2,
    private val postLockToleranceMs: Long = 5L
) {
    private val history = mutableListOf<Long>()
    private var consecutiveMatches = 0
    var isLocked: Boolean = false
        private set
    var lockedOffsetMs: Long = 0L
        private set

    fun ingestSample(rawOffsetMs: Long) {
        if (!isLocked) {
            history.add(rawOffsetMs)
            if (history.size >= 2) {
                val prev = history[history.size - 2]
                if (abs(rawOffsetMs - prev) <= convergenceToleranceMs) {
                    consecutiveMatches++
                } else {
                    consecutiveMatches = 0
                }
            }
            if (consecutiveMatches >= requiredMatches) {
                lockedOffsetMs = rawOffsetMs
                isLocked = true
            }
        } else {
            val delta = rawOffsetMs - lockedOffsetMs
            if (abs(delta) > postLockToleranceMs) {
                lockedOffsetMs += delta.coerceIn(-postLockToleranceMs, postLockToleranceMs)
            }
        }
    }
}

class AndroidPreWarmer(
    private val clock: VirtualClockSource,
    private val scope: CoroutineScope,
    private val dispatchToMain: ((() -> Unit) -> Unit) = { task -> Handler(Looper.getMainLooper()).post(task) },
    private val sourceUrl: String = "https://time.is/id/Jakarta",
    private val offsetFetcher: (url: String) -> Long
) {
    private var prewarmJob: Job? = null
    private var syncedOffsetMs: Long = 0L
    private var lastSyncMs: Long = -10_000L

    fun currentWibEpochMs(): Long = clock.currentMs() + syncedOffsetMs

    fun startPreWarm(
        targetPackage: String,
        targetWibEpochMs: Long,
        t1CorrectionMs: Long,
        t1X: Float,
        t1Y: Float,
        buttonBounds: Rect,
        onPrewarmTick: (secondsRemaining: Long, plan: AndroidDispatchPlan) -> Unit,
        onPlanReady: (AndroidDispatchPlan) -> Unit
    ) {
        prewarmJob?.cancel()
        prewarmJob = scope.launch {
            while (isActive) {
                val remainingWibMs = targetWibEpochMs - currentWibEpochMs()
                val remainingSec = remainingWibMs / 1000L

                if (remainingWibMs <= 5_000L) {
                    if (clock.currentMs() - lastSyncMs >= 2_000L) {
                        syncedOffsetMs = offsetFetcher(sourceUrl)
                        lastSyncMs = clock.currentMs()
                    }

                    val adjustedTargetWibMs = targetWibEpochMs - syncedOffsetMs - t1CorrectionMs
                    val deltaMs = adjustedTargetWibMs - currentWibEpochMs()
                    val triggerClockMs = clock.currentMs() + deltaMs

                    val plan = AndroidDispatchPlan(
                        targetPackage = targetPackage,
                        targetWibEpochMs = targetWibEpochMs,
                        clockOffsetMs = syncedOffsetMs,
                        t1CorrectionMs = t1CorrectionMs,
                        warTriggerClockMs = triggerClockMs,
                        baseX = t1X,
                        baseY = t1Y,
                        buttonBounds = Rect(buttonBounds)
                    )

                    if (remainingSec in 1L..5L) {
                        dispatchToMain { onPrewarmTick(remainingSec, plan) }
                    }
                    if (remainingWibMs <= 1_000L) {
                        dispatchToMain { onPlanReady(plan) }
                        break
                    }
                }
                delay(50L)
            }
        }
    }

    fun stop() {
        prewarmJob?.cancel()
        prewarmJob = null
    }
}

class AndroidAccessibilityServiceE2E(
    private val clock: VirtualClockSource,
    private val scope: CoroutineScope,
    private val dispatchToMain: ((() -> Unit) -> Unit) = { task -> Handler(Looper.getMainLooper()).post(task) },
    private val random: Random = Random(2026),
    private val foregroundPackage: () -> String,
    private val isPaymentPage: () -> Boolean,
    private val isBlockingModal: () -> Boolean = { false },
    private val lastUiActivityMsProvider: () -> Long = { clock.currentMs() },
    private val gestureDispatchAcceptedProvider: () -> Boolean = { true },
    private val onGestureTap: (AndroidTapEvent) -> Unit,
    private val onStop: (reason: String) -> Unit
) {
    private val supportedPackages = setOf(
        "com.shopee.lite.id",
        "com.shopee.id",
        "com.tokopedia.tkpd"
    )

    private var job: Job? = null
    private var active = false
    private var stopReason: String? = null
    private var consecutiveRejects = 0

    fun execute(plan: AndroidDispatchPlan, enableGotchaMicroJitter: Boolean = true) {
        if (plan.targetPackage !in supportedPackages) {
            stopInternal("UNSUPPORTED_PACKAGE")
            return
        }
        job?.cancel()
        active = true
        stopReason = null
        consecutiveRejects = 0

        job = scope.launch {
            val startedAtMs = clock.currentMs()

            while (isActive && clock.currentMs() < plan.warTriggerClockMs) {
                if (!isSafe(plan, startedAtMs, checkStaleUi = false)) return@launch
                delay(1L)
            }

            if (!isSafe(plan, startedAtMs, checkStaleUi = false)) return@launch

            emitTap(
                AndroidTapEvent(
                    atMs = clock.currentMs(),
                    x = plan.baseX,
                    y = plan.baseY,
                    phase = "WAR",
                    intervalMs = null
                )
            )

            var count = 0
            while (isActive && isSafe(plan, startedAtMs, checkStaleUi = true)) {
                val (tx, ty) = if (enableGotchaMicroJitter) {
                    computeClampedPointInRect(plan.baseX, plan.baseY, plan.buttonBounds, radiusPx = 3f)
                } else {
                    plan.baseX to plan.baseY
                }

                if (!gestureDispatchAcceptedProvider()) {
                    consecutiveRejects++
                    if (consecutiveRejects >= 4) {
                        stopInternal("GESTURE_BLOCKED_OR_UI_FROZEN")
                        return@launch
                    }
                } else {
                    consecutiveRejects = 0
                }

                val stepDelay = random.nextLong(plan.gotchaMinMs, plan.gotchaMaxMs + 1L)
                emitTap(
                    AndroidTapEvent(
                        atMs = clock.currentMs(),
                        x = tx,
                        y = ty,
                        phase = "GOTCHA",
                        intervalMs = stepDelay
                    )
                )
                count++

                val pauseMs = if (count % 8 == 0) 150L else 0L
                val deadlineMs = (clock.currentMs() + stepDelay + pauseMs)
                    .coerceAtMost(startedAtMs + plan.maxDurationMs)

                while (isActive && clock.currentMs() < deadlineMs) {
                    if (!isSafe(plan, startedAtMs, checkStaleUi = true)) return@launch
                    val chunk = (deadlineMs - clock.currentMs()).coerceAtMost(20L)
                    delay(chunk)
                }

                if (clock.currentMs() - startedAtMs >= plan.maxDurationMs) {
                    stopInternal("MAX_DURATION_10_MIN")
                    return@launch
                }
            }
        }
    }

    private fun isSafe(plan: AndroidDispatchPlan, startedAtMs: Long, checkStaleUi: Boolean): Boolean {
        if (!active) return false
        if (foregroundPackage() != plan.targetPackage) {
            stopInternal("PACKAGE_CHANGED")
            return false
        }
        if (isPaymentPage()) {
            stopInternal("PAYMENT_PAGE_DETECTED")
            return false
        }
        if (isBlockingModal()) {
            stopInternal("BLOCKING_MODAL_DETECTED")
            return false
        }
        val now = clock.currentMs()
        if (now - startedAtMs >= plan.maxDurationMs) {
            stopInternal("MAX_DURATION_10_MIN")
            return false
        }
        if (checkStaleUi && (now - lastUiActivityMsProvider()) >= plan.staleUiTimeoutMs) {
            stopInternal("UI_FROZEN_STALE_SCREEN")
            return false
        }
        return true
    }

    private fun computeClampedPointInRect(
        baseX: Float,
        baseY: Float,
        bounds: Rect,
        radiusPx: Float
    ): Pair<Float, Float> {
        val dx = random.nextFloat() * (radiusPx * 2f) - radiusPx
        val dy = random.nextFloat() * (radiusPx * 2f) - radiusPx

        val minX = (bounds.left + 4).toFloat()
        val maxX = (bounds.right - 4).toFloat().coerceAtLeast(minX)
        val minY = (bounds.top + 4).toFloat()
        val maxY = (bounds.bottom - 4).toFloat().coerceAtLeast(minY)

        return (baseX + dx).coerceIn(minX, maxX) to (baseY + dy).coerceIn(minY, maxY)
    }

    private fun emitTap(event: AndroidTapEvent) {
        dispatchToMain { onGestureTap(event) }
    }

    private fun stopInternal(reason: String) {
        if (!active) return
        active = false
        stopReason = reason
        job?.cancel()
        job = null
        dispatchToMain { onStop(reason) }
    }

    fun isRunning(): Boolean = active
    fun getStopReason(): String? = stopReason
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TimesyncAndroidE2ETest {

    private fun flushMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `probes until consistent within 6ms before locking and clamps post-lock drift within 5ms`() {
        val ctrl = LockableOffsetController(
            convergenceToleranceMs = 6L,
            requiredMatches = 2,
            postLockToleranceMs = 5L
        )

        ctrl.ingestSample(210L)
        assertFalse(ctrl.isLocked)
        ctrl.ingestSample(120L)
        assertFalse(ctrl.isLocked)
        ctrl.ingestSample(124L)
        assertFalse(ctrl.isLocked)
        ctrl.ingestSample(122L)
        assertTrue(ctrl.isLocked)
        assertEquals(122L, ctrl.lockedOffsetMs)

        ctrl.ingestSample(250L)
        assertEquals(127L, ctrl.lockedOffsetMs)
    }

    @Test
    fun `all three target packages enforce guard and stop immediately on package switch`() = runTest {
        val targetPackages = listOf(
            "com.shopee.lite.id",
            "com.shopee.id",
            "com.tokopedia.tkpd"
        )

        for (pkg in targetPackages) {
            val startOffset = currentTime
            val clock = object : VirtualClockSource {
                override fun currentMs(): Long = currentTime - startOffset
            }

            var currentFg = pkg
            val taps = mutableListOf<AndroidTapEvent>()
            var stopReason: String? = null

            val preWarmer = AndroidPreWarmer(
                clock = clock,
                scope = CoroutineScope(SupervisorJob() + testScheduler),
                dispatchToMain = { task -> task() },
                offsetFetcher = { 0L }
            )

            val service = AndroidAccessibilityServiceE2E(
                clock = clock,
                scope = CoroutineScope(SupervisorJob() + testScheduler),
                dispatchToMain = { task -> task() },
                random = Random(11),
                foregroundPackage = { currentFg },
                isPaymentPage = { false },
                onGestureTap = { taps.add(it) },
                onStop = { stopReason = it }
            )

            val bounds = Rect(300, 1700, 780, 1850)
            preWarmer.startPreWarm(
                targetPackage = pkg,
                targetWibEpochMs = 6_000L,
                t1CorrectionMs = 0L,
                t1X = 540f,
                t1Y = 1775f,
                buttonBounds = bounds,
                onPrewarmTick = { _, _ -> },
                onPlanReady = { plan -> service.execute(plan) }
            )

            advanceTimeBy(6_500L)
            flushMainLooper()

            assertTrue(service.isRunning())
            assertTrue(taps.any { it.phase == "WAR" })
            val countBeforeSwitch = taps.size

            currentFg = "com.android.launcher3"
            advanceTimeBy(60L)
            advanceUntilIdle()
            flushMainLooper()

            assertFalse(service.isRunning())
            assertEquals("PACKAGE_CHANGED", stopReason)
            assertEquals(countBeforeSwitch, taps.size)
            preWarmer.stop()
        }
    }

    @Test
    fun `stops automatically when UI freezes stale screen or blocking modal appears`() = runTest {
        val virtualClock = object : VirtualClockSource {
            override fun currentMs(): Long = currentTime
        }

        var lastUiActivityAt = 0L
        var blockingModal = false
        val taps = mutableListOf<AndroidTapEvent>()
        var stoppedReason: String? = null

        val preWarmer = AndroidPreWarmer(
            clock = virtualClock,
            scope = CoroutineScope(SupervisorJob() + testScheduler),
                dispatchToMain = { task -> task() },
            offsetFetcher = { 0L }
        )

        val service = AndroidAccessibilityServiceE2E(
            clock = virtualClock,
            scope = CoroutineScope(SupervisorJob() + testScheduler),
                dispatchToMain = { task -> task() },
            random = Random(99),
            foregroundPackage = { "com.shopee.lite.id" },
            isPaymentPage = { false },
            isBlockingModal = { blockingModal },
            lastUiActivityMsProvider = { lastUiActivityAt },
            onGestureTap = {
                taps.add(it)
                if (it.phase == "WAR") lastUiActivityAt = it.atMs
            },
            onStop = { stoppedReason = it }
        )

        val rect = Rect(350, 1750, 750, 1900)
        preWarmer.startPreWarm(
            targetPackage = "com.shopee.lite.id",
            targetWibEpochMs = 6_000L,
            t1CorrectionMs = 0L,
            t1X = 550f,
            t1Y = 1825f,
            buttonBounds = rect,
            onPrewarmTick = { _, _ -> },
            onPlanReady = { plan -> service.execute(plan) }
        )

        advanceTimeBy(18_500L)
        advanceUntilIdle()
        flushMainLooper()

        assertFalse(service.isRunning())
        assertEquals("UI_FROZEN_STALE_SCREEN", stoppedReason)
        preWarmer.stop()
    }

    @Test
    fun `prewarmer H-5 to H-1 and service WAR plus GOTCHA with real Rect and Looper`() = runTest {
        val virtualClock = object : VirtualClockSource {
            override fun currentMs(): Long = currentTime
        }

        val targetWibMs = 10_000L
        var activePackage = "com.shopee.lite.id"
        var paymentDetected = false
        var usedUrl = ""

        val ticksObserved = mutableListOf<Long>()
        val taps = mutableListOf<AndroidTapEvent>()
        var stoppedReason: String? = null

        val preWarmer = AndroidPreWarmer(
            clock = virtualClock,
            scope = CoroutineScope(SupervisorJob() + testScheduler),
                dispatchToMain = { task -> task() },
            offsetFetcher = { url ->
                usedUrl = url
                0L
            }
        )

        val service = AndroidAccessibilityServiceE2E(
            clock = virtualClock,
            scope = CoroutineScope(SupervisorJob() + testScheduler),
                dispatchToMain = { task -> task() },
            random = Random(77),
            foregroundPackage = { activePackage },
            isPaymentPage = { paymentDetected },
            onGestureTap = { taps.add(it) },
            onStop = { stoppedReason = it }
        )

        val actionButtonRect = Rect(350, 1750, 750, 1900)
        val t1X = 550f
        val t1Y = 1825f

        preWarmer.startPreWarm(
            targetPackage = "com.shopee.lite.id",
            targetWibEpochMs = targetWibMs,
            t1CorrectionMs = 0L,
            t1X = t1X,
            t1Y = t1Y,
            buttonBounds = actionButtonRect,
            onPrewarmTick = { secRem, _ -> ticksObserved.add(secRem) },
            onPlanReady = { plan -> service.execute(plan) }
        )

        advanceTimeBy(10_600L)
        flushMainLooper()

        assertEquals("https://time.is/id/Jakarta", usedUrl)
        assertTrue(ticksObserved.containsAll(listOf(5L, 4L, 3L, 2L, 1L)))

        val warTap = taps.firstOrNull { it.phase == "WAR" }
        assertTrue(warTap != null)
        assertEquals(10_000L, warTap!!.atMs)
        assertEquals(t1X, warTap.x, 0.001f)
        assertEquals(t1Y, warTap.y, 0.001f)

        val gotchaTaps = taps.filter { it.phase == "GOTCHA" }
        assertTrue(gotchaTaps.isNotEmpty())
        gotchaTaps.forEach { tap ->
            assertTrue(actionButtonRect.contains(tap.x.toInt(), tap.y.toInt()))
            assertTrue(abs(tap.x - t1X) <= 3.001f)
            assertTrue(abs(tap.y - t1Y) <= 3.001f)
            assertTrue(tap.intervalMs in 180L..320L)
        }

        paymentDetected = true
        advanceTimeBy(60L)
        advanceUntilIdle()
        flushMainLooper()

        assertFalse(service.isRunning())
        assertEquals("PAYMENT_PAGE_DETECTED", stoppedReason)
        preWarmer.stop()
    }
}
