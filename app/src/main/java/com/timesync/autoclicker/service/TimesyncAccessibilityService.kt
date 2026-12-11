package com.timesync.autoclicker.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.autoclicker.engine.PuzzleSolverEngine
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager

class TimesyncAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "TimesyncWAR"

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
    private enum class Operation { IDLE, WAR, TEST, SPAM }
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
        if (activeOperation == Operation.TEST) return
        val root = rootInActiveWindow ?: run {
            Log.w(TAG, "ACCESSIBILITY_EVENT_BLOCKED reason=ROOT_NULL operation=${activeOperation.name} eventPackage=${event.packageName}")
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return
        }
        val foregroundPackage = root.packageName?.toString()
        if (shouldEnforceTargetPackage(activeOperation.name) &&
            foregroundPackage != activeTargetPackage
        ) {
            Log.w(TAG, "ACCESSIBILITY_EVENT_BLOCKED reason=PACKAGE_MISMATCH expected=$activeTargetPackage actual=$foregroundPackage operation=${activeOperation.name}")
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
        stopAutomation("RESET")
        if (!TimeSyncManager.isSyncReady) {
            Log.w(TAG, "WAR_START_REJECTED reason=TIME_SYNC_NOT_READY")
            currentStatusText = "SYNC NTP BMKG TERLEBIH DAHULU"
            return
        }
        if (!isConfiguredTargetForeground(config)) {
            Log.w(TAG, "WAR_START_REJECTED reason=TARGET_NOT_FOREGROUND expected=${config.targetApp.packageName}")
            currentStatusText = "BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            return
        }
        val targetEpochMs = try {
            TimeSyncManager.computeTargetEpochMs(config.targetTimeText, config.t1CorrectionMs)
        } catch (error: IllegalArgumentException) {
            currentStatusText = error.message ?: "FORMAT JAM TIDAK VALID"
            return
        }

        Log.i(TAG, "WAR_START_ACCEPTED target=${config.targetApp.packageName} singleTarget=${config.targetApp.singleTargetDefault} t1=(${config.t1X},${config.t1Y}) t2=(${config.t2X},${config.t2Y}) targetEpochMs=$targetEpochMs")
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
     * Mode 1-target: T1 hanya dikirim satu kali pada jadwal. Tidak ada
     * pengulangan T1 karena T1 adalah pemicu awal, bukan target spam.
     */
    private fun scheduleShopeeWarWindow(
        config: TimesyncConfig,
        token: Long,
        targetEpochMs: Long,
    ) {
        val delayUntilTarget = (targetEpochMs - TimeSyncManager.currentWibEpochMs()).coerceAtLeast(0L)
        handler.postDelayed({
            if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return@postDelayed
            currentStatusText = "WAR • T1 FIRST TAP"
            Log.i(TAG, "WAR_T1_TRIGGER session=$token target=${config.targetApp.packageName} stored=(${config.t1X},${config.t1Y})")
            dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat(), "T1") {
                if (isRunning && token == activeSessionToken) {
                    stopAutomation("WAR SELESAI • T1 SATU KALI")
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

    /**
     * WAR sends T1 once at the scheduled instant. For multi-target apps,
     * T2 starts after the configured delay and is the only repeating target.
     */
    private fun runWarClickLoop(config: TimesyncConfig, token: Long) {
        if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return
        val plan = WarTapPlan.forTarget(config.targetApp.singleTargetDefault)
        currentStatusText = "WAR • ${plan.initialMarker} FIRST TAP"
        dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat(), plan.initialMarker) {
            if (!isRunning || token != activeSessionToken) return@dispatchTap
            val followUp = plan.followUpMarker
            if (followUp == null) {
                stopAutomation("WAR SELESAI • T1 SATU KALI")
                return@dispatchTap
            }
            currentStatusText = "WAR • T1 SELESAI, MENUNGGU T2"
            handler.postDelayed({
                if (!isRunning || token != activeSessionToken) return@postDelayed
                repeatWarFollowUp(config, token, followUp)
            }, WarTapPlan.normalizedT1ToT2Delay(config.t1ToT2DelayMs))
        }
    }

    /** T2-only continuation; each next tap waits for the previous gesture callback. */
    private fun repeatWarFollowUp(config: TimesyncConfig, token: Long, marker: String) {
        val intervalMs = WarTapPlan.normalizedRepeatInterval(config.repeatIntervalMs)
        val loop = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return
                val cycleStartedAt = SystemClock.elapsedRealtime()
                dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat(), marker) {
                    if (!isRunning || token != activeSessionToken) return@dispatchTap
                    val remaining = intervalMs - (SystemClock.elapsedRealtime() - cycleStartedAt)
                    handler.postDelayed(this, remaining.coerceAtLeast(0L))
                }
            }
        }
        loop.run()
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
        if (activeOperation == Operation.TEST) return true
        val root = rootInActiveWindow ?: run {
            Log.w(TAG, "GESTURE_GUARD_BLOCKED reason=ROOT_NULL operation=${activeOperation.name}")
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
            Log.w(TAG, "TAP_DROPPED reason=NOT_RUNNING marker=$marker")
            return
        }
        Log.i(TAG, "TAP_ENQUEUED marker=$marker operation=${activeOperation.name} session=$activeSessionToken stored=(${x.toInt()},${y.toInt()})")
        pendingTaps.addLast(PendingTap(x, y, activeSessionToken, marker, onFinished))
        dispatchNextTap()
    }

    private fun dispatchNextTap() {
        if (gestureInFlight || pendingTaps.isEmpty() || !isRunning) return
        val tap = pendingTaps.removeFirst()
        if (tap.sessionToken != activeSessionToken) {
            Log.w(TAG, "TAP_DROPPED reason=STALE_SESSION marker=${tap.marker} tapSession=${tap.sessionToken} activeSession=$activeSessionToken")
            dispatchNextTap()
            return
        }
        if (!guardBeforeGesture()) {
            Log.w(TAG, "TAP_BLOCKED reason=GUARD marker=${tap.marker} operation=${activeOperation.name} status=$currentStatusText")
            return
        }

        // Resolve against the marker actual screen center at dispatch time.
        // This prevents stale persisted pixels/window offsets from making the
        // injected point diverge from the center the user positioned visually.
        val targetPoint = OverlayHudService.resolveTargetCenter(tap.marker, tap.x, tap.y)
        val tapX = targetPoint.first
        val tapY = targetPoint.second
        Log.i(TAG, "TAP_RESOLVED marker=${tap.marker} operation=${activeOperation.name} stored=(${tap.x.toInt()},${tap.y.toInt()}) actual=(${tapX.toInt()},${tapY.toInt()})")

        // Android defines a zero-length stroke (moveTo only) as a stationary tap.
        val path = Path().apply { moveTo(tapX, tapY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()

        // Never send a gesture if any overlay failed to become genuinely
        // touch-transparent. A swallowed WindowManager exception is unsafe.
        if (!OverlayHudService.setGesturePassThrough(true)) {
            stopAutomation("AUTO-STOP: OVERLAY GAGAL PASS-THROUGH")
            return
        }
        gestureInFlight = true
        val gestureId = ++nextGestureId
        activeGestureId = gestureId
        val callback = object : GestureResultCallback() {
            private fun finish(completed: Boolean) {
                // Ignore a late callback from a session that has already stopped/reset.
                if (activeGestureId != gestureId) {
                    Log.w(TAG, "GESTURE_CALLBACK_IGNORED reason=STALE_CALLBACK gestureId=$gestureId activeGestureId=$activeGestureId")
                    return
                }
                Log.i(TAG, "GESTURE_CALLBACK marker=${tap.marker} completed=$completed gestureId=$gestureId point=(${tapX.toInt()},${tapY.toInt()})")
                gestureInFlight = false
                val overlayRestored = OverlayHudService.setGesturePassThrough(false)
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
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return false
        }
        return true
    }

    fun stopAutomation(reason: String = "STOPPED") {
        Log.i(TAG, "SESSION_STOP reason=$reason operation=${activeOperation.name} session=$activeSessionToken completedTaps=$completedTapCount gestureInFlight=$gestureInFlight")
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
