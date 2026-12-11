package com.timesync.autoclicker.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.autoclicker.engine.PuzzleSolverEngine
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager

class TimesyncAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "TimesyncA11y"
        @Volatile
        var instance: TimesyncAccessibilityService? = null
            private set

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var currentStatusText: String = "IDLE"
            private set

        @Volatile
        var currentOperationLabel: String = "IDLE"
            private set

        fun publishExternalStatus(message: String) {
            currentStatusText = message
        }

        /** TEST is a universal coordinate check; WAR/SPAM remain bound to the selected app. */
        internal fun shouldEnforceTargetPackage(operation: String): Boolean =
            operation != "TEST" && operation != "SPAM"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var activeSessionToken: Long = 0L
    private var lastPuzzleAttemptMs: Long = 0L
    private enum class Operation { IDLE, WAR, TEST, SPAM, DIAGNOSTIC }
    @Volatile private var activeOperation: Operation = Operation.IDLE
    private var consecutiveFailedDispatches: Int = 0
    private var completedTapCount: Int = 0
    private var gestureInFlight: Boolean = false
    private var activeGestureId: Long = 0L
    private var nextGestureId: Long = 0L
    private data class PendingTap(
        val x: Float,
        val y: Float,
        val sessionToken: Long,
        val marker: String,
        val onFinished: (() -> Unit)?
    )
    private val pendingTaps = ArrayDeque<PendingTap>()
    @Volatile private var activeTargetPackage: String? = null
    @Volatile private var activeConfig: TimesyncConfig? = null

    // Penanda halaman pembayaran akhir (bukan halaman checkout "Buat Pesanan").
    // Gunakan kombinasi beberapa penanda agar tidak berhenti pada ringkasan checkout.
    // High-confidence markers are sufficient on their own. More generic labels
    // require a combination so checkout summaries do not trigger a false stop.
    private val strongPaymentScreenMarkers = listOf(
        "bayar dalam",
        "virtual account",
        "no. rekening",
        "nomor rekening",
        "jatuh tempo",
        "kode pembayaran",
        "payment code",
        "payment due",
        "batas waktu pembayaran"
    )
    private val supportingPaymentScreenMarkers = listOf(
        "transfer bank",
        "metode pembayaran",
        "rincian pembayaran",
        "payment method"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        currentStatusText = "ENGINE SIAP"
        Log.i(TAG, "SERVICE_CONNECTED component=${componentName.flattenToShortString()}")
    }

    override fun onDestroy() {
        stopAutomation("SERVICE MATI")
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
        stopAutomation("INTERUPSI SISTEM")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (!isRunning) return
        val config = activeConfig ?: return
        // TEST only validates a raw screen coordinate. It must not be cancelled
        // because a WebView, game, or system surface exposes no accessibility root.
        if (activeOperation == Operation.TEST || activeOperation == Operation.DIAGNOSTIC) return
        val root = rootInActiveWindow ?: run {
            Log.w(TAG, "GESTURE_GUARD_BLOCKED reason=ROOT_WINDOW_NULL operation=${activeOperation.name}")
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return
        }
        val foregroundPackage = root.packageName?.toString()
        if (shouldEnforceTargetPackage(activeOperation.name) &&
            foregroundPackage != activeTargetPackage
        ) {
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return
        }

        // TEST is intentionally app-agnostic. Shopee-specific guards only run
        // during WAR/SPAM sessions on the actual Shopee package.
        if (activeOperation != Operation.TEST &&
            config.puzzleEnabled && isShopeePackage(foregroundPackage)
        ) {
            handlePuzzleMonitoring(root)
            if (!isRunning) return
        }

        // Payment page is a hard stop for automation sessions, never for universal TEST.
        if (activeOperation != Operation.TEST &&
            config.autoStopOnPayment &&
            isShopeePackage(foregroundPackage) && detectPaymentScreen(root)
        ) {
            triggerVibration(shortPulse = true)
            stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
            return
        }




    }

    fun startWarSession(config: TimesyncConfig) {
        Log.i(TAG, "WAR_START target=${config.targetApp.packageName} singleTarget=${config.targetApp.singleTargetDefault} t1=(${config.t1X},${config.t1Y}) ntpReady=${TimeSyncManager.isSyncReady}")
        stopAutomation("RESET")
        if (!TimeSyncManager.isSyncReady) {
            currentStatusText = "SYNC NTP BMKG TERLEBIH DAHULU"
            Log.w(TAG, "WAR_BLOCKED reason=NTP_NOT_READY")
            return
        }
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            Log.w(TAG, "WAR_BLOCKED reason=TARGET_NOT_FOREGROUND expected=${config.targetApp.packageName} actual=${rootInActiveWindow?.packageName}")
            return
        }
        val targetEpochMs = try {
            TimeSyncManager.computeTargetEpochMs(config.targetTimeText, config.t1CorrectionMs)
        } catch (error: IllegalArgumentException) {
            currentStatusText = error.message ?: "FORMAT JAM TIDAK VALID"
            return
        }

        activeTargetPackage = config.targetApp.packageName
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        isRunning = true
        activeOperation = Operation.WAR
        consecutiveFailedDispatches = 0
        completedTapCount = 0
        val token = activeSessionToken
        activeOperation = Operation.WAR
        currentOperationLabel = "WAR"
        currentStatusText = "WAR TERJADWAL → ${config.targetTimeText}"

        if (config.targetApp.singleTargetDefault) {
            scheduleShopeeWarWindow(config, token, targetEpochMs)
        } else {
            val scheduler = object : Runnable {
                override fun run() {
                    if (!isRunning || token != activeSessionToken) return
                    if (!isTargetStillForeground()) return
                    val remaining = targetEpochMs - TimeSyncManager.currentWibEpochMs()
                    when {
                        remaining > 50L -> handler.postDelayed(this, if (remaining > 500L) 100L else 10L)
                        remaining > 0L -> handler.postDelayed(this, 1L)
                        else -> {
                            currentStatusText = "WAR EXECUTING!"
                            runWarClickLoop(config, token)
                        }
                    }
                }
            }
            handler.post(scheduler)
        }
    }

    /**
     * Single-target mode performs exactly one T1 gesture at the scheduled time.
     * It must not repeat T1 during the following seconds.
     */
    private fun scheduleShopeeWarWindow(
        config: TimesyncConfig,
        token: Long,
        targetEpochMs: Long,
    ) {
        val delayUntilTarget = (targetEpochMs - TimeSyncManager.currentWibEpochMs()).coerceAtLeast(0L)
        Log.i(TAG, "T1_SCHEDULED delayMs=$delayUntilTarget targetEpochMs=$targetEpochMs point=(${config.t1X},${config.t1Y})")

        handler.postDelayed({
            if (!isRunning || token != activeSessionToken) {
                Log.w(TAG, "T1_ABORT reason=SESSION_CHANGED")
                return@postDelayed
            }
            if (!isTargetStillForeground()) {
                Log.w(TAG, "T1_ABORT reason=TARGET_NOT_FOREGROUND")
                return@postDelayed
            }
            currentStatusText = "WAR • T1 EXECUTING"
            Log.i(TAG, "T1_TRIGGER point=(${config.t1X},${config.t1Y})")
            dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat(), "T1") {
                if (isRunning && token == activeSessionToken) {
                    stopAutomation("WAR SELESAI • T1 ANDROID CALLBACK COMPLETED")
                }
            }
        }, delayUntilTarget)
    }

    /** One-shot coordinate verification: T1 once, then T2 once after configured delay. */
    fun startTest(config: TimesyncConfig) {
        stopAutomation("RESET TEST")
        // Unlike WAR/SPAM, TEST validates raw screen coordinates on the
        // currently visible app/site (for example touchscreentest.org).
        // It must not require the selected shopping app to be foreground.
        activeTargetPackage = null
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        val token = activeSessionToken
        isRunning = true
        activeOperation = Operation.TEST
        currentOperationLabel = "TEST"
        consecutiveFailedDispatches = 0
        completedTapCount = 0
        currentStatusText = "TEST UNIVERSAL • T1"
        dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat(), "T1") {
            if (!isRunning || token != activeSessionToken) return@dispatchTap
            if (config.targetApp.singleTargetDefault) {
                stopAutomation("TEST T1 GESTURE SELESAI • T2 TIDAK TERSEDIA")
            } else {
                handler.postDelayed({
                    if (!isRunning || token != activeSessionToken) return@postDelayed
                    currentStatusText = "TEST • T2"
                    dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat(), "T2") {
                        if (isRunning && token == activeSessionToken) {
                            stopAutomation("TEST GESTURE T1/T2 SELESAI")
                        }
                    }
                }, config.t1ToT2DelayMs.coerceAtLeast(30L))
            }
        }
    }

    /**
     * Isolated one-shot touch diagnostic. Coordinates are supplied in physical
     * screen pixels by the diagnostic Activity; no schedule, target-package,
     * puzzle, payment, T1/T2 sequence, or repeat loop is involved.
     */
    fun startDiagnosticTap(x: Float, y: Float) {
        beginDiagnosticTap(x, y, "DIAG")
    }

    /** Diagnostic-only route that exercises the same saved-coordinate and live-marker resolver as T1/T2. */
    fun startDiagnosticTargetTap(marker: String) {
        val config = PrefsManager(applicationContext).loadConfig()
        val point = when (marker) {
            "T1" -> config.t1X.toFloat() to config.t1Y.toFloat()
            "T2" -> config.t2X.toFloat() to config.t2Y.toFloat()
            else -> {
                currentStatusText = "DIAG DITOLAK • MARKER TIDAK VALID"
                return
            }
        }
        beginDiagnosticTap(point.first, point.second, marker)
    }

    private fun beginDiagnosticTap(x: Float, y: Float, marker: String) {
        stopAutomation("RESET DIAGNOSTIC")
        val config = PrefsManager(applicationContext).loadConfig()
        activeTargetPackage = null
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        val token = activeSessionToken
        isRunning = true
        activeOperation = Operation.DIAGNOSTIC
        currentOperationLabel = "DIAGNOSTIC"
        consecutiveFailedDispatches = 0
        completedTapCount = 0
        currentStatusText = "DIAG • REQUEST $marker @${x.toInt()},${y.toInt()}"
        dispatchTap(x, y, marker) {
            if (isRunning && token == activeSessionToken) {
                stopAutomation("DIAG CALLBACK COMPLETED • $marker • PERIKSA RECEIVER")
            }
        }
    }

    /** Repeated T2-only clicks, fixed at 500 ms; independent from WAR interval. */
    fun startSpam(config: TimesyncConfig) {
        stopAutomation("RESET SPAM")
        if (config.targetApp.singleTargetDefault) {
            currentStatusText = "SPAM T2 TIDAK TERSEDIA UNTUK TARGET 1 TOMBOL"
            return
        }
        // SPAM T2 is universal: it uses the saved T2 screen coordinate on
        // whichever app/site is currently visible, without launching Shopee.
        activeTargetPackage = null
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        val token = activeSessionToken
        isRunning = true
        activeOperation = Operation.SPAM
        currentOperationLabel = "SPAM"
        consecutiveFailedDispatches = 0
        completedTapCount = 0
        currentStatusText = "SPAM T2 UNIVERSAL • 500 ms"
        val loop = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken || activeOperation != Operation.SPAM) return
                dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat(), "T2") {
                    if (isRunning && token == activeSessionToken) handler.postDelayed(this, 500L)
                }
            }
        }
        loop.run()
    }

    private fun runWarClickLoop(config: TimesyncConfig, token: Long) {
        // Start the stale-UI window when execution begins, not while waiting for
        // a target time that may be minutes or hours in the future.
        val intervalMs = config.repeatIntervalMs.coerceAtLeast(80L)
        val warLoop = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken) return
                if (!isTargetStillForeground()) return
                val cycleStartedAt = SystemClock.elapsedRealtime()
                executeTargetSequence(config, token) {
                    if (!isRunning || token != activeSessionToken) return@executeTargetSequence
                    val remaining = intervalMs - (SystemClock.elapsedRealtime() - cycleStartedAt)
                    handler.postDelayed(this, remaining.coerceAtLeast(0L))
                }
            }
        }
        handler.post(warLoop)
    }

    private fun executeTargetSequence(
        config: TimesyncConfig,
        token: Long,
        onComplete: () -> Unit
    ) {
        if (!isRunning || token != activeSessionToken) return
        // T1 harus selesai sebelum jeda T1→T2 dihitung.
        dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat(), "T1") {
            if (!isRunning || token != activeSessionToken) return@dispatchTap
            if (config.targetApp.singleTargetDefault) {
                onComplete()
            } else {
                handler.postDelayed({
                    if (!isRunning || token != activeSessionToken) return@postDelayed
                    dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat(), "T2") {
                        if (isRunning && token == activeSessionToken) onComplete()
                    }
                }, config.t1ToT2DelayMs.coerceAtLeast(30L))
            }
        }
    }

    private fun handlePuzzleMonitoring(root: AccessibilityNodeInfo) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPuzzleAttemptMs < 250L) return

        val scan = PuzzleSolverEngine.scanWindowForPuzzle(
            rootNode = root,
            fallbackStartX = 0f,
            fallbackEndX = 0f,
            fallbackY = 0f
        )
        if (!scan.detected) return

        lastPuzzleAttemptMs = now
        // STOP TOTAL: remove semua runnable dan aksi tertunda; CAPTCHA diselesaikan manual.
        triggerVibration(shortPulse = false)
        stopAutomation("PUZZLE SHOPEE TERDETEKSI - STOP TOTAL")
    }

    private fun isShopeePackage(packageName: String?): Boolean =
        packageName == "com.shopee.id" || packageName == "com.shopee.lite.id"

    private fun detectPaymentScreen(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val visibleText = StringBuilder()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16) return
            node.text?.toString()?.let { visibleText.append(' ').append(it.lowercase()) }
            node.contentDescription?.toString()?.let { visibleText.append(' ').append(it.lowercase()) }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    child.recycle()
                }
            }
        }
        walk(root, 0)
        val screenText = visibleText.toString()
        val hasStrongPaymentMarker = strongPaymentScreenMarkers.any { screenText.contains(it) }
        val supportingMarkerCount = supportingPaymentScreenMarkers.count { screenText.contains(it) }

        // Legacy Shopee payment destination shown in the user's screenshot:
        // the payment WebView may fail to load and show this error page instead
        // of the usual payment instructions. Treat it as payment reached only
        // when the distinctive message and its page/action labels appear together.
        val hasLegacyShopeePaymentErrorTitle = screenText.contains("terjadi kesalahan")
        val hasLegacyShopeePaymentErrorMessage =
            screenText.contains("maaf terjadi kesalahan saat memuat halaman ini")
        val hasReloadAction = screenText.contains("muat ulang")
        val hasReportAction = screenText.contains("laporkan masalah ini")
        val isLegacyShopeePaymentErrorPage =
            isShopeePackage(root.packageName?.toString()) &&
                hasLegacyShopeePaymentErrorTitle &&
                hasLegacyShopeePaymentErrorMessage &&
                (hasReloadAction || hasReportAction)

        // A single high-confidence payment instruction stops immediately;
        // generic checkout/payment labels need at least two signals.
        // "Buat Pesanan" or price text alone never triggers STOP.
        return hasStrongPaymentMarker ||
            supportingMarkerCount >= 2 ||
            isLegacyShopeePaymentErrorPage
    }

    /**
     * Re-check the active screen immediately before EVERY dispatched gesture.
     * Scheduled T2 callbacks must not rely only on a previously delivered
     * accessibility event: the checkout/payment/puzzle screen may have changed
     * between two scheduled taps.
     */
    private fun guardBeforeGesture(): Boolean {
        if (!isRunning) return false
        val config = activeConfig ?: run {
            stopAutomation("AUTO-STOP: KONFIGURASI SESI HILANG")
            return false
        }
        // TEST hanya mengirim koordinat; tidak perlu membaca hierarki UI aplikasi.
        // Beberapa game/WebView/layar sistem memang tidak menyediakan root node.
        if (activeOperation == Operation.TEST || activeOperation == Operation.DIAGNOSTIC) return true
        val root = rootInActiveWindow ?: run {
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return false
        }
        val foregroundPackage = root.packageName?.toString()
        if (shouldEnforceTargetPackage(activeOperation.name) &&
            foregroundPackage != activeTargetPackage
        ) {
            Log.w(TAG, "GESTURE_GUARD_BLOCKED reason=PACKAGE_MISMATCH expected=$activeTargetPackage actual=$foregroundPackage operation=${activeOperation.name}")
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return false
        }
        if (activeOperation != Operation.TEST &&
            config.autoStopOnPayment &&
            isShopeePackage(foregroundPackage) && detectPaymentScreen(root)
        ) {
            triggerVibration(shortPulse = true)
            stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
            return false
        }
        if (activeOperation != Operation.TEST &&
            config.puzzleEnabled && isShopeePackage(foregroundPackage) &&
            PuzzleSolverEngine.scanWindowForPuzzle(
                rootNode = root,
                fallbackStartX = 0f,
                fallbackEndX = 0f,
                fallbackY = 0f
            ).detected
        ) {
            triggerVibration(shortPulse = false)
            stopAutomation("PUZZLE SHOPEE TERDETEKSI - STOP TOTAL")
            return false
        }
        return true
    }

    private fun recordGestureDispatch(accepted: Boolean) {
        if (accepted) {
            consecutiveFailedDispatches = 0
            return
        }
        consecutiveFailedDispatches++
        currentStatusText = "GESTUR DITOLAK • $consecutiveFailedDispatches/4"
        if (consecutiveFailedDispatches >= 4) {
            stopAutomation("AUTO-STOP: SISTEM MENOLAK 4 GESTUR")
        }
    }

    /**
     * Queue taps so a new dispatchGesture() never interrupts an unfinished tap.
     * Android reports gesture completion, not whether the target app handled ACTION_UP.
     */
    private fun dispatchTap(x: Float, y: Float, marker: String, onFinished: (() -> Unit)? = null) {
        if (!isRunning) {
            Log.w(TAG, "TAP_DROP reason=NOT_RUNNING marker=$marker")
            return
        }
        Log.i(TAG, "TAP_ENQUEUE marker=$marker raw=(${x.toInt()},${y.toInt()}) operation=${activeOperation.name} session=$activeSessionToken")
        pendingTaps.addLast(PendingTap(x, y, activeSessionToken, marker, onFinished))
        dispatchNextTap()
    }

    private fun dispatchNextTap() {
        if (gestureInFlight || pendingTaps.isEmpty() || !isRunning) return
        val tap = pendingTaps.removeFirst()
        if (tap.sessionToken != activeSessionToken) {
            dispatchNextTap()
            return
        }
        if (!guardBeforeGesture()) {
            Log.w(TAG, "TAP_BLOCKED marker=${tap.marker} reason=GUARD")
            return
        }

        // Resolve against the marker actual screen center at dispatch time.
        // This prevents stale persisted pixels/window offsets from making the
        // injected point diverge from the center the user positioned visually.
        val targetPoint = if (tap.marker == "T1" || tap.marker == "T2") {
            OverlayHudService.resolveTargetCenter(tap.marker, tap.x, tap.y)
        } else tap.x to tap.y
        val tapX = targetPoint.first
        val tapY = targetPoint.second
        Log.i(TAG, "TAP_RESOLVED marker=${tap.marker} stored=(${tap.x.toInt()},${tap.y.toInt()}) actual=(${tapX.toInt()},${tapY.toInt()})")

        // Android defines a zero-length stroke (moveTo only) as a stationary tap.
        val path = Path().apply { moveTo(tapX, tapY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()

        // Never send a gesture if any overlay failed to become genuinely
        // touch-transparent. A swallowed WindowManager exception is unsafe.
        if (!OverlayHudService.setGesturePassThrough(true)) {
            Log.e(TAG, "OVERLAY_PASSTHROUGH_FAILED marker=${tap.marker}")
            stopAutomation("AUTO-STOP: OVERLAY GAGAL PASS-THROUGH")
            return
        }
        gestureInFlight = true
        val gestureId = ++nextGestureId
        activeGestureId = gestureId
        val callback = object : GestureResultCallback() {
            private fun finish(completed: Boolean) {
                // Ignore a late callback from a session that has already stopped/reset.
                if (activeGestureId != gestureId) return
                gestureInFlight = false
                val overlayRestored = OverlayHudService.setGesturePassThrough(false)
                Log.i(TAG, "GESTURE_CALLBACK marker=${tap.marker} completed=$completed point=(${tapX.toInt()},${tapY.toInt()}) session=${tap.sessionToken} activeSession=$activeSessionToken overlayRestored=$overlayRestored")
                if (tap.sessionToken == activeSessionToken && isRunning) {
                    if (completed) {
                        completedTapCount++
                        consecutiveFailedDispatches = 0
                        currentStatusText =
                            "${activeOperation.name} • ANDROID CALLBACK COMPLETED #$completedTapCount @${tapX.toInt()},${tapY.toInt()} • TARGET BELUM TERVERIFIKASI"
                    } else {
                        consecutiveFailedDispatches++
                        currentStatusText =
                            "${activeOperation.name} • ANDROID CALLBACK CANCELLED @${tapX.toInt()},${tapY.toInt()}"
                        stopAutomation("AUTO-STOP: ANDROID MEMBATALKAN GESTURE ${tap.marker}")
                    }
                    if (!overlayRestored && isRunning) {
                        stopAutomation("AUTO-STOP: OVERLAY GAGAL DIPULIHKAN")
                    } else if (completed && isRunning) {
                        // Continue to T2 / next interval only after Android confirms
                        // the gesture sequence completed. Cancellation is a hard stop.
                        tap.onFinished?.invoke()
                    }
                }
                dispatchNextTap()
            }

            override fun onCompleted(gestureDescription: GestureDescription?) = finish(true)
            override fun onCancelled(gestureDescription: GestureDescription?) = finish(false)
        }

        // dispatchGesture() can reject a request synchronously or throw on an
        // OEM/framework edge case. Neither case may be reported as a completed
        // TEST, and the completion continuation must never run on rejection.
        val accepted = try {
            dispatchGesture(gesture, callback, handler)
        } catch (error: RuntimeException) {
            Log.e(TAG, "DISPATCH_EXCEPTION marker=${tap.marker} point=(${tapX.toInt()},${tapY.toInt()})", error)
            gestureInFlight = false
            OverlayHudService.setGesturePassThrough(false)
            stopAutomation("AUTO-STOP: DISPATCH EXCEPTION • ${error.javaClass.simpleName}")
            return
        }

        Log.i(TAG, "DISPATCH_RESULT marker=${tap.marker} accepted=$accepted point=(${tapX.toInt()},${tapY.toInt()})")
        recordGestureDispatch(accepted)
        if (!accepted) {
            gestureInFlight = false
            OverlayHudService.setGesturePassThrough(false)
            stopAutomation("AUTO-STOP: ANDROID MENOLAK GESTURE ${tap.marker} @${tapX.toInt()},${tapY.toInt()}")
            return
        }

        // Fail safe if an OEM accessibility implementation never returns
        // its completion callback: restore touchability and stop cleanly.
        handler.postDelayed({
            if (activeGestureId == gestureId && gestureInFlight) {
                stopAutomation("AUTO-STOP: CALLBACK GESTURE TIMEOUT")
            }
        }, 1_000L)
    }

    private fun dispatchSwipePath(path: Path, durationMs: Long) {
        if (!guardBeforeGesture()) return
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        recordGestureDispatch(dispatchGesture(gesture, null, null))
    }

    private fun isConfiguredTargetForeground(config: TimesyncConfig): Boolean {
        val actual = rootInActiveWindow?.packageName?.toString()
        val matches = actual == config.targetApp.packageName
        Log.i(TAG, "TARGET_FOREGROUND expected=${config.targetApp.packageName} actual=$actual matches=$matches")
        return matches
    }

    private fun isTargetStillForeground(): Boolean {
        if (!isRunning) return false
        val expected = activeTargetPackage
        val actual = rootInActiveWindow?.packageName?.toString()
        if (expected == null || actual != expected) {
            Log.w(TAG, "TARGET_FOREGROUND_LOST expected=$expected actual=$actual")
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return false
        }
        return true
    }

    fun stopAutomation(reason: String = "STOPPED") {
        Log.i(TAG, "STOP operation=${activeOperation.name} reason=$reason")
        isRunning = false
        activeOperation = Operation.IDLE
        currentOperationLabel = "IDLE"
        activeTargetPackage = null
        activeConfig = null
        activeSessionToken = -1L
        handler.removeCallbacksAndMessages(null)
        pendingTaps.clear()
        // A gesture already handed to Android cannot be recalled; invalidate its
        // callback so it cannot block or overwrite the next session.
        activeGestureId = ++nextGestureId
        gestureInFlight = false
        OverlayHudService.setGesturePassThrough(false)
        currentStatusText = reason
    }

    fun triggerVibration(shortPulse: Boolean) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return

        if (shortPulse) {
            vibrator.vibrate(VibrationEffect.createOneShot(250L, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            // Getaran ganda tegas saat Puzzle Fallback menyerahkan kendali ke pengguna
            val timings = longArrayOf(0L, 300L, 120L, 450L)
            val amplitudes = intArrayOf(0, 255, 0, 255)
            vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
        }
    }
}
