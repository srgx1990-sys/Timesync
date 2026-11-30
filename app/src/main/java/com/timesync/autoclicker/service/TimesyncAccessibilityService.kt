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
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.autoclicker.engine.PuzzleSolverEngine
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import kotlin.random.Random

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
    private var puzzleAttempts: Int = 0
    private var lastPuzzleAttemptMs: Long = 0L
    private var gotchaDeadlineElapsedMs: Long = 0L
    private var confirmTapElapsedMs: Long = 0L
    private var t2PopupRetryUsed: Boolean = false
    private var consecutiveFailedDispatches: Int = 0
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
        val root = rootInActiveWindow ?: run {
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return
        }
        val foregroundPackage = root.packageName?.toString()
        if (foregroundPackage != activeTargetPackage) {
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return
        }

        // Puzzle guard only applies to regular Shopee and only when enabled.
        if (config.puzzleEnabled && isShopeePackage(foregroundPackage)) {
            handlePuzzleMonitoring(root)
            if (!isRunning) return
        }

        // Payment page is always a hard stop. No payment action is automated.
        if (detectPaymentScreen(root)) {
            triggerVibration(shortPulse = true)
            stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
            return
        }

        // Close the price-change popup with one T2 retry only after its text is
        // actually present in the accessibility tree. This is independent of Puzzle.
        if (isShopeeWarFlow(config) && !t2PopupRetryUsed && confirmTapElapsedMs > 0L &&
            SystemClock.elapsedRealtime() - confirmTapElapsedMs <= 3_000L &&
            detectPriceChangedPopup(root)
        ) {
            // T2 hanya dipakai sekali bila popup harga benar-benar muncul setelah Konfirmasi.
            t2PopupRetryUsed = true
            currentStatusText = "POPUP HARGA TERDETEKSI • T2 SEKALI"
            dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat())
            return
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
        activeSessionToken = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        t2PopupRetryUsed = false
        confirmTapElapsedMs = 0L
        consecutiveFailedDispatches = 0
        val token = activeSessionToken
        currentStatusText = if (startGotchaAfterWar) "WAR TERJADWAL → GOTCHA AKTIF" else "START → ${config.targetTimeText}"

        if (isShopeeWarFlow(config)) {
            scheduleShopeeWarWindow(config, token, targetEpochMs, startGotchaAfterWar)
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

    fun startGotchaSession(config: TimesyncConfig) {
        stopAutomation("RESET")
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            return
        }
        activeTargetPackage = config.targetApp.packageName
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        t2PopupRetryUsed = false
        lastT2TapElapsedMs = 0L
        consecutiveFailedDispatches = 0
        val token = activeSessionToken
        val maxDurationMs = config.gotchaMaxMinutes.coerceIn(1, 60) * 60_000L
        gotchaDeadlineElapsedMs = SystemClock.elapsedRealtime() + maxDurationMs
        currentStatusText = "GOTCHA! (${config.gotchaMaxMinutes}m)"

        var cycleCount = 0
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
                cycleCount++

                // Ritme santai 180-320 ms + micro-pause berkala setiap 8 siklus
                val baseInterval = Random.nextLong(180L, 321L)
                val microPause = if (cycleCount % 8 == 0) Random.nextLong(220L, 420L) else 0L
                handler.postDelayed(this, baseInterval + microPause)
            }
        }
        handler.post(gotchaLoop)
    }

    private fun isShopeeWarFlow(config: TimesyncConfig): Boolean =
        config.targetApp.name == "SHOPEE"

    /**
     * Referensi video Shopee: pada waktu target, tekan tombol "Konfirmasi"
     * di halaman Opsi Pengiriman satu kali. Tidak ada rentetan klik T2.
     * T2 hanya boleh berjalan sekali bila popup perubahan harga benar-benar
     * terdeteksi setelah Konfirmasi.
     */
    private fun scheduleShopeeWarWindow(
        config: TimesyncConfig,
        token: Long,
        targetEpochMs: Long,
        startGotchaAfterWar: Boolean
    ) {
        val delayUntilTarget = (targetEpochMs - TimeSyncManager.currentWibEpochMs()).coerceAtLeast(0L)
        handler.postDelayed({
            if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return@postDelayed
            currentStatusText = "WAR • MENUNGGU KONFIRMASI PENGIRIMAN"
            attemptShopeeConfirm(config, token, attemptsRemaining = 10)
        }, delayUntilTarget)
    }

    private fun attemptShopeeConfirm(config: TimesyncConfig, token: Long, attemptsRemaining: Int) {
        if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return
        val root = rootInActiveWindow ?: run {
            stopAutomation("AUTO-STOP: HALAMAN SHOPEE TIDAK TERSEDIA")
            return
        }
        if (detectPaymentScreen(root)) {
            stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
            return
        }
        val pageText = collectVisibleText(root).lowercase()
        val shippingPage = pageText.contains("opsi pengiriman") ||
            pageText.contains("pilih jasa kirim") ||
            pageText.contains("pilih pengiriman")
        val clicked = shippingPage && clickVisibleText(root, "konfirmasi")
        if (clicked) {
            confirmTapElapsedMs = SystemClock.elapsedRealtime()
            currentStatusText = "KONFIRMASI PENGIRIMAN DIKLIK • MENUNGGU CHECKOUT"
            // Beri waktu singkat untuk mendeteksi popup harga yang benar-benar muncul.
            handler.postDelayed({
                if (!isRunning || token != activeSessionToken) return@postDelayed
                if (startGotchaAfterWar) {
                    currentStatusText = "KONFIRMASI SELESAI • GOTCHA DIMULAI"
                    startGotchaSession(config.copy(runMode = com.timesync.autoclicker.model.RunMode.GOTCHA))
                } else {
                    stopAutomation("WAR SELESAI • KONFIRMASI DIKLIK")
                }
            }, 3_200L)
            return
        }
        if (attemptsRemaining > 0) {
            handler.postDelayed({
                attemptShopeeConfirm(config, token, attemptsRemaining - 1)
            }, 100L)
        } else {
            stopAutomation("AUTO-STOP: TOMBOL KONFIRMASI TIDAK DITEMUKAN DI OPSI PENGIRIMAN")
        }
    }

    private fun collectVisibleText(root: AccessibilityNodeInfo): String {
        val result = StringBuilder()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16) return
            node.text?.toString()?.let { result.append(' ').append(it) }
            node.contentDescription?.toString()?.let { result.append(' ').append(it) }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { walk(child, depth + 1) } finally { child.recycle() }
            }
        }
        walk(root, 0)
        return result.toString()
    }

    private fun clickVisibleText(root: AccessibilityNodeInfo, target: String): Boolean {
        fun walk(node: AccessibilityNodeInfo?, depth: Int): Boolean {
            if (node == null || depth > 16) return false
            val label = ((node.text?.toString() ?: "") + " " +
                (node.contentDescription?.toString() ?: "")).trim().lowercase()
            if (label == target || label.contains(target)) {
                if (node.isEnabled && node.isVisibleToUser) {
                    if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    var parent = node.parent
                    var level = 0
                    while (parent != null && level < 4) {
                        val clicked = parent.isEnabled && parent.isVisibleToUser &&
                            parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        val next = parent.parent
                        parent.recycle()
                        if (clicked) {
                            next?.recycle()
                            return true
                        }
                        parent = next
                        level++
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try {
                    if (walk(child, depth + 1)) return true
                } finally {
                    child.recycle()
                }
            }
            return false
        }
        return walk(root, 0)
    }

    private fun detectPriceChangedPopup(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        var found = false
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || found) return
            val value = ((node.text?.toString() ?: "") + " " +
                (node.contentDescription?.toString() ?: "")).lowercase()
            if (priceChangedKeywords.any { value.contains(it) }) {
                found = true
                return
            }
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
        return found
    }

    private fun runWarClickLoop(config: TimesyncConfig, token: Long) {
        // Start the stale-UI window when execution begins, not while waiting for
        // a target time that may be minutes or hours in the future.
        val intervalMs = config.repeatIntervalMs.coerceAtLeast(80L)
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
        val root = rootInActiveWindow ?: run {
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return false
        }
        val foregroundPackage = root.packageName?.toString()
        if (foregroundPackage != activeTargetPackage) {
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return false
        }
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
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 18L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        recordGestureDispatch(dispatchGesture(gesture, null, null))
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
        val actual = rootInActiveWindow?.packageName?.toString()
        if (expected == null || actual != expected) {
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return false
        }
        return true
    }

    fun stopAutomation(reason: String = "STOPPED") {
        isRunning = false
        activeTargetPackage = null
        activeConfig = null
        activeSessionToken = -1L
        handler.removeCallbacksAndMessages(null)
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
