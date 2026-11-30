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
import android.view.accessibility.AccessibilityEvent
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.autoclicker.engine.PuzzleSolverEngine
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import java.util.ArrayDeque

class TimesyncAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TimesyncAccessibilityService? = null
            private set

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var currentStatusText: String = "IDLE"
            private set

        fun publishExternalStatus(message: String) {
            currentStatusText = message
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var activeSessionToken: Long = 0L
    private var sessionSequence: Long = 0L
    private var puzzleAttempts: Int = 0
    private var lastPuzzleAttemptMs: Long = 0L
    private var gotchaDeadlineElapsedMs: Long = 0L
    private var consecutiveFailedDispatches: Int = 0
    private var completedTapCount: Int = 0
    // Semua tap diserialkan: Android membatalkan gesture yang masih berjalan
    // bila gesture baru dikirim sebelum gesture sebelumnya selesai.
    private val pendingTapQueue = ArrayDeque<Pair<Float, Float>>()
    private var tapGestureInFlight: Boolean = false
    @Volatile private var activeTargetPackage: String? = null
    @Volatile private var activeConfig: TimesyncConfig? = null
    // Toleransi singkat untuk frame transisi ketika Android sementara tidak menyediakan root window.
    private var lastVerifiedTargetElapsedMs: Long = 0L
    private val rootWindowGraceMs = 1_200L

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

    private val priceChangedKeywords = listOf(
        "harga berubah", "harga telah berubah", "perubahan harga",
        "harga produk berubah", "price changed", "price has changed"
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
        val eventPackage = event.packageName?.toString()
        if (eventPackage == activeTargetPackage) {
            lastVerifiedTargetElapsedMs = SystemClock.elapsedRealtime()
        }

        // Android dapat mengembalikan root=null sesaat saat halaman/overlay berganti.
        // Jangan mematikan WAR hanya karena satu event tidak memiliki root.
        val root = rootInActiveWindow ?: run {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                eventPackage != null &&
                eventPackage != activeTargetPackage
            ) {
                stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            }
            return
        }
        val foregroundPackage = root.packageName?.toString()
        if (foregroundPackage != activeTargetPackage) {
            if (foregroundPackage != null) {
                stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            }
            return
        }
        lastVerifiedTargetElapsedMs = SystemClock.elapsedRealtime()

        // Puzzle guard only applies to regular Shopee and only when enabled.
        if (config.puzzleEnabled && isShopeePackage(foregroundPackage)) {
            handlePuzzleMonitoring(root)
            if (!isRunning) return
        }

        // Payment page is always a hard stop. No payment action is automated.
        if (detectPaymentScreen(root)) {
            triggerVibration(shortPulse = true)
            stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
        }
    }

    fun startWarSession(config: TimesyncConfig, startGotchaAfterWar: Boolean = false) {
        stopAutomation("RESET")
        if (!TimeSyncManager.isSyncReady) {
            currentStatusText = "SYNC NTP BMKG TERLEBIH DAHULU"
            return
        }
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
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
        activeSessionToken = ++sessionSequence
        lastVerifiedTargetElapsedMs = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        consecutiveFailedDispatches = 0
        completedTapCount = 0
        val token = activeSessionToken
        currentStatusText = if (startGotchaAfterWar) "WAR TERJADWAL → GOTCHA AKTIF" else "START → ${config.targetTimeText}"

        if (config.targetApp.singleTargetDefault) {
            scheduleShopeeWarWindow(config, token, targetEpochMs, startGotchaAfterWar)
        } else {
            val scheduler = object : Runnable {
                override fun run() {
                    if (!isRunning || token != activeSessionToken) return
                    // Jangan auto-stop saat root sementara null ketika menunggu target time.
                    val waitingRoot = rootInActiveWindow
                    if (waitingRoot != null && waitingRoot.packageName?.toString() != activeTargetPackage) {
                        stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
                        return
                    }
                    val remaining = targetEpochMs - TimeSyncManager.currentWibEpochMs()
                    when {
                        remaining > 50L -> handler.postDelayed(this, if (remaining > 500L) 100L else 10L)
                        remaining > 0L -> handler.postDelayed(this, 1L)
                        else -> {
                            currentStatusText = "TARGET TIME TERCAPAI • VERIFIKASI LAYAR"
                            verifyTargetBeforeScheduledStart(token) {
                                if (!isRunning || token != activeSessionToken) return@verifyTargetBeforeScheduledStart
                                currentStatusText = "WAR EXECUTING!"
                                runWarClickLoop(config, token)
                            }
                        }
                    }
                }
            }
            handler.post(scheduler)
        }
    }

    fun startGotchaSession(config: TimesyncConfig) {
        stopAutomation("RESET")
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            return
        }
        activeTargetPackage = config.targetApp.packageName
        activeConfig = config
        activeSessionToken = ++sessionSequence
        lastVerifiedTargetElapsedMs = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        consecutiveFailedDispatches = 0
        val token = activeSessionToken
        val maxDurationMs = config.gotchaMaxMinutes.coerceIn(1, 60) * 60_000L
        gotchaDeadlineElapsedMs = SystemClock.elapsedRealtime() + maxDurationMs
        currentStatusText = "GOTCHA! (${config.gotchaMaxMinutes}m)"

        val gotchaLoop = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken) return
                if (!isTargetStillForeground()) return
                if (SystemClock.elapsedRealtime() >= gotchaDeadlineElapsedMs) {
                    triggerVibration(shortPulse = true)
                    stopAutomation("GOTCHA AUTO-STOP (${config.gotchaMaxMinutes}m)")
                    return
                }

                executeTargetSequence(config, token)
                // Gunakan interval yang dipilih pengguna secara konsisten pada WAR dan GOTCHA.
                // Untuk T1+T2, satu siklus tidak boleh dimulai sebelum jeda T1->T2 selesai
                // ditambah ruang aman agar gesture T2 sempat diproses Android.
                val configuredInterval = config.repeatIntervalMs.coerceIn(50L, 1_000L)
                val sequenceMinimum = if (config.targetApp.singleTargetDefault) 80L
                    else config.t1ToT2DelayMs.coerceAtLeast(30L) + 80L
                val cycleInterval = maxOf(configuredInterval, sequenceMinimum)
                handler.postDelayed(this, cycleInterval)
            }
        }
        handler.post(gotchaLoop)
    }

    /**
     * Mode 1-target (Shopee Lite): pada detik 00 tekan T1 sebagai refresh,
     * lalu spam T1 pada tombol/koordinat yang sama sesuai repeatIntervalMs
     * sampai akhir detik 05. Tidak ada deteksi popup dan tidak ada T2.
     */
    private fun scheduleShopeeWarWindow(
        config: TimesyncConfig,
        token: Long,
        targetEpochMs: Long,
        startGotchaAfterWar: Boolean
    ) {
        val delayUntilTarget = (targetEpochMs - TimeSyncManager.currentWibEpochMs()).coerceAtLeast(0L)
        val targetElapsedMs = SystemClock.elapsedRealtime() + delayUntilTarget
        val endElapsedMs = targetElapsedMs + 6_000L
        val intervalMs = config.repeatIntervalMs.coerceIn(50L, 1_000L)

        // Jadwal berbasis elapsedRealtime agar tidak terpengaruh perubahan jam sistem
        // setelah NTP mengunci offset. Polling dipercepat mendekati waktu tembak.
        val startScheduler = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken) return
                // Root aksesibilitas dapat null sementara selama menunggu jadwal.
                // Jangan batalkan sesi karena itu; perpindahan aplikasi tetap dihentikan oleh event/guard.
                val waitingRoot = rootInActiveWindow
                if (waitingRoot != null && waitingRoot.packageName?.toString() != activeTargetPackage) {
                    stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
                    return
                }
                val remaining = targetElapsedMs - SystemClock.elapsedRealtime()
                if (remaining > 0L) {
                    handler.postDelayed(this, when {
                        remaining > 500L -> 20L
                        remaining > 100L -> 5L
                        else -> 1L
                    })
                    return
                }

                currentStatusText = "TARGET TIME TERCAPAI • VERIFIKASI LAYAR"
                verifyTargetBeforeScheduledStart(token) {
                    if (!isRunning || token != activeSessionToken) return@verifyTargetBeforeScheduledStart
                    currentStatusText = "WAR • T1 REFRESH / SPAM 00–05"
                    val repeatT1 = object : Runnable {
                    override fun run() {
                        if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return
                        if (SystemClock.elapsedRealtime() >= endElapsedMs) {
                            if (startGotchaAfterWar) {
                                currentStatusText = "WAR SELESAI • MEMULAI GOTCHA"
                                startGotchaSession(config.copy(runMode = com.timesync.autoclicker.model.RunMode.GOTCHA))
                            } else {
                                stopAutomation("WAR SELESAI • $completedTapCount GESTUR SELESAI (TARGET BELUM TERVERIFIKASI)")
                            }
                            return
                        }
                        // Mode 1-target: seluruh tap hanya pada T1; tidak ada T2/popup detector.
                        dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat())
                        handler.postDelayed(this, intervalMs)
                    }
                    }
                    repeatT1.run()
                }
            }
        }
        handler.post(startScheduler)
    }

    /**
     * Saat menunggu target time, root Accessibility kadang sementara null.
     * Jangan langsung mengirim tap berdasarkan root lama: tunggu sampai target
     * terverifikasi kembali, maksimal 3 detik setelah jadwal, lalu fail-safe STOP.
     */
    private fun verifyTargetBeforeScheduledStart(token: Long, onVerified: () -> Unit) {
        if (!isRunning || token != activeSessionToken) return
        val expected = activeTargetPackage
        val root = rootInActiveWindow
        if (root != null) {
            val actual = root.packageName?.toString()
            if (actual != expected) {
                stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
                return
            }
            lastVerifiedTargetElapsedMs = SystemClock.elapsedRealtime()
            scheduledRootRetryDeadline.remove(token)
            onVerified()
            return
        }
        val deadline = scheduledRootRetryDeadline[token]
            ?: (SystemClock.elapsedRealtime() + 3_000L).also { scheduledRootRetryDeadline[token] = it }
        if (SystemClock.elapsedRealtime() < deadline) {
            handler.postDelayed({ verifyTargetBeforeScheduledStart(token, onVerified) }, 25L)
        } else {
            scheduledRootRetryDeadline.remove(token)
            stopAutomation("AUTO-STOP: TARGET TIDAK TERKONFIRMASI SAAT WAKTU WAR")
        }
    }

    private val scheduledRootRetryDeadline = mutableMapOf<Long, Long>()

    private fun runWarClickLoop(config: TimesyncConfig, token: Long) {
        // Start the stale-UI window when execution begins, not while waiting for
        // a target time that may be minutes or hours in the future.
        val configuredIntervalMs = config.repeatIntervalMs.coerceIn(50L, 1_000L)
        val intervalMs = if (config.targetApp.singleTargetDefault) configuredIntervalMs
            else maxOf(configuredIntervalMs, config.t1ToT2DelayMs.coerceAtLeast(30L) + 80L)
        val warLoop = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken) return
                if (!isTargetStillForeground()) return
                executeTargetSequence(config, token)
                handler.postDelayed(this, intervalMs)
            }
        }
        handler.post(warLoop)
    }

    private fun executeTargetSequence(config: TimesyncConfig, token: Long) {
        if (!isRunning || token != activeSessionToken) return
        // Klik T1 utama (Shopee Lite maupun multi-target selalu mulai dari T1)
        dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat())

        // Jika bukan mode 1-target Shopee Lite, lanjutkan klik T2 setelah jeda T1 -> T2
        if (!config.targetApp.singleTargetDefault) {
            val delayT2 = config.t1ToT2DelayMs.coerceAtLeast(30L)
            handler.postDelayed({
                if (isRunning && token == activeSessionToken) {
                    dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat())
                }
            }, delayT2)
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
        puzzleAttempts++
        // STOP TOTAL: remove semua runnable dan aksi tertunda; CAPTCHA diselesaikan manual.
        triggerVibration(shortPulse = false)
        stopAutomation("PUZZLE SHOPEE TERDETEKSI - STOP TOTAL")
    }

    private fun isShopeePackage(packageName: String?): Boolean =
        packageName == "com.shopee.id"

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
        // A single high-confidence payment instruction stops immediately;
        // generic checkout/payment labels need at least two supporting signals.
        // "Buat Pesanan" or price text alone never triggers STOP.
        return hasStrongPaymentMarker || supportingMarkerCount >= 2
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
        val root = rootInActiveWindow
        if (root == null) {
            // Izinkan hanya transisi singkat setelah target terakhir terverifikasi.
            val age = SystemClock.elapsedRealtime() - lastVerifiedTargetElapsedMs
            if (age !in 0..rootWindowGraceMs) {
                stopAutomation("AUTO-STOP: TARGET TIDAK TERKONFIRMASI")
                return false
            }
            return true
        }
        val foregroundPackage = root.packageName?.toString()
        if (foregroundPackage != activeTargetPackage) {
            if (foregroundPackage != null) {
                stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            }
            return false
        }
        lastVerifiedTargetElapsedMs = SystemClock.elapsedRealtime()
        if (detectPaymentScreen(root)) {
            triggerVibration(shortPulse = true)
            stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
            return false
        }
        if (config.puzzleEnabled && isShopeePackage(foregroundPackage) &&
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

    private fun dispatchTap(x: Float, y: Float) {
        if (!guardBeforeGesture()) return
        pendingTapQueue.addLast(x to y)
        dispatchNextQueuedTap()
    }

    /**
     * Hanya satu GestureDescription boleh aktif pada satu waktu.
     * Tap T1/T2 berikutnya menunggu callback tap sebelumnya agar Android
     * tidak membatalkan gesture yang sedang berjalan.
     */
    private fun dispatchNextQueuedTap() {
        if (!isRunning || tapGestureInFlight || pendingTapQueue.isEmpty()) return
        if (!guardBeforeGesture()) {
            pendingTapQueue.clear()
            return
        }

        val (x, y) = pendingTapQueue.removeFirst()
        val sessionToken = activeSessionToken
        // Koordinat T1/T2 berasal dari pusat marker pada layar absolut.
        // Pakai ukuran layar penuh agar posisi dekat status/navigation bar tidak
        // bergeser akibat displayMetrics aplikasi yang terpotong inset sistem.
        val displayMetrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(displayMetrics)
        val tapX = x.coerceIn(0f, (displayMetrics.widthPixels - 1).coerceAtLeast(0).toFloat())
        val tapY = y.coerceIn(0f, (displayMetrics.heightPixels - 1).coerceAtLeast(0).toFloat())
        val path = Path().apply { moveTo(tapX, tapY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        tapGestureInFlight = true
        try {
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    tapGestureInFlight = false
                    if (isRunning) {
                        if (sessionToken == activeSessionToken) {
                            completedTapCount++
                            currentStatusText = "WAR • GESTUR SELESAI #$completedTapCount"
                        }
                        dispatchNextQueuedTap()
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    tapGestureInFlight = false
                    if (isRunning) {
                        if (sessionToken == activeSessionToken) {
                            currentStatusText = "WAR • GESTUR DIBATALKAN"
                        }
                        recordGestureDispatch(false)
                        dispatchNextQueuedTap()
                    }
                }
            }, handler)
            recordGestureDispatch(accepted)
            if (!accepted) {
                tapGestureInFlight = false
                dispatchNextQueuedTap()
            }
        } catch (_: Exception) {
            tapGestureInFlight = false
            recordGestureDispatch(false)
            dispatchNextQueuedTap()
        }
    }

    private fun dispatchSwipePath(path: Path, durationMs: Long) {
        if (!guardBeforeGesture()) return
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        recordGestureDispatch(dispatchGesture(gesture, null, null))
    }

    private fun isConfiguredTargetForeground(config: TimesyncConfig): Boolean =
        rootInActiveWindow?.packageName?.toString() == config.targetApp.packageName

    private fun isTargetStillForeground(): Boolean {
        if (!isRunning) return false
        val expected = activeTargetPackage
        if (expected == null) {
            stopAutomation("AUTO-STOP: TARGET SESI HILANG")
            return false
        }
        val root = rootInActiveWindow
        if (root != null) {
            val actual = root.packageName?.toString()
            if (actual != expected) {
                if (actual != null) {
                    stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
                }
                return false
            }
            lastVerifiedTargetElapsedMs = SystemClock.elapsedRealtime()
            return true
        }
        val age = SystemClock.elapsedRealtime() - lastVerifiedTargetElapsedMs
        if (age in 0..rootWindowGraceMs) return true
        stopAutomation("AUTO-STOP: TARGET TIDAK TERKONFIRMASI")
        return false
    }

    fun stopAutomation(reason: String = "STOPPED") {
        isRunning = false
        activeTargetPackage = null
        activeConfig = null
        activeSessionToken = -1L
        handler.removeCallbacksAndMessages(null)
        pendingTapQueue.clear()
        scheduledRootRetryDeadline.clear()
        tapGestureInFlight = false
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