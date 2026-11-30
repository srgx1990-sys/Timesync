package com.timesync.autoclicker.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewConfiguration
import android.util.DisplayMetrics
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import android.app.AlertDialog
import androidx.core.app.NotificationCompat
import com.timesync.autoclicker.R
import com.timesync.autoclicker.model.RunMode
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager

class OverlayHudService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefsManager: PrefsManager
    private var hudView: View? = null
    private var markerT1View: View? = null
    private var markerT2View: View? = null
    private var miniButtonView: Button? = null
    private lateinit var miniButtonParams: WindowManager.LayoutParams

    private lateinit var hudParams: WindowManager.LayoutParams
    private lateinit var t1Params: WindowManager.LayoutParams
    private lateinit var t2Params: WindowManager.LayoutParams
    private var hudMinimized = false
    private var lastObservedRunning = false

    private val handler = Handler(Looper.getMainLooper())
    private val clockTicker = object : Runnable {
        override fun run() {
            hudView?.findViewById<TextView>(R.id.tvHudClock)?.text = TimeSyncManager.formatWib()
            hudView?.findViewById<TextView>(R.id.tvHudStatus)?.text =
                TimesyncAccessibilityService.currentStatusText
            syncWarUiState()
            handler.postDelayed(this, 100L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefsManager = PrefsManager(this)
        startForegroundNotification()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        try {
            setupOverlays()
            handler.post(clockTicker)
        } catch (_: SecurityException) {
            removeOverlays()
            stopSelf()
        } catch (_: WindowManager.BadTokenException) {
            removeOverlays()
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(clockTicker)
        // Hiding uses GONE and keeps this service alive. If the service is actually
        // destroyed, stop automation so no invisible WAR/GOTCHA can continue.
        if (TimesyncAccessibilityService.isRunning) {
            TimesyncAccessibilityService.instance?.stopAutomation("HUD DITUTUP • OTOMASI DIHENTIKAN")
        }
        removeOverlays()
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val channelId = "timesync_hud_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            "Timesync Floating HUD",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_timesync_logo)
            .setContentTitle("Timesync HUD Aktif")
            .setContentText("Siap untuk Mode WAR, Gotcha!, & Puzzle Shopee")
            .setOngoing(true)
            .build()

        startForeground(1001, notification)
    }

    private fun setupOverlays() {
        val config = prefsManager.loadConfig()
        val overlayType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        // 1. Floating HUD Pill
        hudView = LayoutInflater.from(this).inflate(R.layout.overlay_hud, null)
        hudParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 140
        }

        val dragHandle = hudView!!.findViewById<View>(R.id.hudDragHandle)
        attachDragListener(dragHandle, hudView!!, hudParams, onTap = { showTargetTimeEditor() }) {}

        hudView!!.findViewById<Button>(R.id.btnHudTimeAdjust).setOnClickListener {
            showTargetTimeEditor()
        }

        val gotchaSwitch = hudView!!.findViewById<android.widget.Switch>(R.id.switchHudGotcha)
        gotchaSwitch.isChecked = config.runMode == RunMode.GOTCHA
        gotchaSwitch.setOnCheckedChangeListener { _, checked ->
            val latest = prefsManager.loadConfig()
            prefsManager.saveConfig(latest.copy(runMode = if (checked) RunMode.GOTCHA else RunMode.WAR))
        }

        hudView!!.findViewById<Button>(R.id.btnHudStartStop).setOnClickListener {
            val engine = TimesyncAccessibilityService.instance
            if (TimesyncAccessibilityService.isRunning) {
                engine?.stopAutomation("STOP MANUAL (KILL-SWITCH)")
                syncWarUiState()
                return@setOnClickListener
            }
            if (engine == null) {
                Toast.makeText(this, "Aktifkan Accessibility Service Timesync terlebih dahulu!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val latestConfig = prefsManager.loadConfig()
            if (!TimeSyncManager.isSyncReady) {
                val message = "START DITOLAK • SINKRONISASI NTP BELUM BERHASIL"
                TimesyncAccessibilityService.publishExternalStatus(message)
                Toast.makeText(this, "Sinkronkan waktu WIB terlebih dahulu dari aplikasi utama.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (packageManager.getLaunchIntentForPackage(latestConfig.targetApp.packageName) == null) {
                Toast.makeText(this, "Aplikasi target belum terpasang.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (latestConfig.runMode == RunMode.GOTCHA && latestConfig.targetApp.name != "SHOPEE") {
                Toast.makeText(this, "Gotcha setelah WAR saat ini hanya didukung untuk alur Shopee T1/T2.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            engine.startWarSession(latestConfig.copy(runMode = RunMode.WAR),
                startGotchaAfterWar = latestConfig.runMode == RunMode.GOTCHA)
            // startWarSession validates synchronously; only accepted sessions lock markers.
            syncWarUiState()
        }

        hudView!!.findViewById<Button>(R.id.btnHudClose).setOnClickListener {
            TimesyncAccessibilityService.instance?.stopAutomation("HUD DITUTUP • OTOMASI DIHENTIKAN")
            stopSelf()
        }

        hudView!!.findViewById<Button>(R.id.btnHudHide).setOnClickListener {
            hideHudAndMarkers()
        }

        windowManager.addView(hudView, hudParams)

        // Mini launcher: keeps the service alive while the full HUD and target markers are hidden.
        miniButtonView = Button(this).apply {
            text = "TS"
            textSize = 11f
            setTextColor(android.graphics.Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.rgb(32, 116, 190))
            setOnClickListener { showHudAndMarkers() }
        }
        miniButtonParams = WindowManager.LayoutParams(
            dpToPx(44),
            dpToPx(44),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 12
            y = 220
        }
        windowManager.addView(miniButtonView, miniButtonParams)
        miniButtonView?.visibility = View.GONE

        // 2. Marker T1 (disembunyikan selama sesi WAR aktif)
        markerT1View = LayoutInflater.from(this).inflate(R.layout.overlay_marker, null).apply {
            findViewById<TextView>(R.id.tvMarkerLabel).text =
                if (config.targetApp.singleTargetDefault) "T1*" else "T1"
        }
        t1Params = WindowManager.LayoutParams(
            dpToPx(46),
            dpToPx(46),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (config.t1X - dpToPx(23)).coerceIn(0, (resources.displayMetrics.widthPixels - dpToPx(46)).coerceAtLeast(0))
            y = (config.t1Y - dpToPx(23)).coerceIn(0, (resources.displayMetrics.heightPixels - dpToPx(46)).coerceAtLeast(0))
        }
        attachDragListener(markerT1View!!, markerT1View!!, t1Params) {
            saveCurrentMarkerCoordinates()
        }
        windowManager.addView(markerT1View, t1Params)
        // LayoutParams memakai koordinat window; Accessibility gesture memakai
        // koordinat layar. Kalibrasikan setelah view terpasang agar titik tap
        // tepat di tengah marker yang benar-benar terlihat.
        markerT1View!!.post {
            alignMarkerToScreenPoint(markerT1View!!, t1Params, config.t1X, config.t1Y)
        }

        // 3. Marker T2 (disembunyikan selama sesi WAR aktif)
        if (!config.targetApp.singleTargetDefault) {
            markerT2View = LayoutInflater.from(this).inflate(R.layout.overlay_marker, null).apply {
                setBackgroundResource(R.drawable.bg_marker_t2)
                findViewById<TextView>(R.id.tvMarkerLabel).text = "T2"
            }
            t2Params = WindowManager.LayoutParams(
                dpToPx(46),
                dpToPx(46),
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = config.t2X - dpToPx(23)
                y = config.t2Y - dpToPx(23)
            }
            attachDragListener(markerT2View!!, markerT2View!!, t2Params) {
                saveCurrentMarkerCoordinates()
            }
            windowManager.addView(markerT2View, t2Params)
            markerT2View!!.post {
                alignMarkerToScreenPoint(markerT2View!!, t2Params, config.t2X, config.t2Y)
            }
        }
        syncWarUiState()
    }

    /**
     * Marker coordinates are locked while WAR runs. When STOP is detected,
     * restore the last persisted positions before making markers visible.
     */
    private fun syncWarUiState() {
        val running = TimesyncAccessibilityService.isRunning
        hudView?.findViewById<Button>(R.id.btnHudStartStop)?.text =
            if (running) "STOP" else "START"
        hudView?.findViewById<Button>(R.id.btnHudTimeAdjust)?.visibility =
            if (running) View.GONE else View.VISIBLE
        hudView?.findViewById<android.widget.Switch>(R.id.switchHudGotcha)?.isEnabled = !running

        if (running) {
            markerT1View?.visibility = View.GONE
            markerT2View?.visibility = View.GONE
        } else {
            if (lastObservedRunning) restoreStoredMarkerCoordinates()
            val visibility = if (hudMinimized) View.GONE else View.VISIBLE
            markerT1View?.visibility = visibility
            markerT2View?.visibility = visibility
        }
        lastObservedRunning = running
    }

    private fun restoreStoredMarkerCoordinates() {
        if (!::t1Params.isInitialized) return
        val config = prefsManager.loadConfig()
        val half = dpToPx(23)
        markerT1View?.let { view ->
            alignMarkerToScreenPoint(view, t1Params, config.t1X, config.t1Y)
        }
        if (::t2Params.isInitialized) {
            markerT2View?.let { view ->
                alignMarkerToScreenPoint(view, t2Params, config.t2X, config.t2Y)
            }
        }
    }

    private fun showTargetTimeEditor() {
        if (TimesyncAccessibilityService.isRunning) {
            Toast.makeText(this, "STOP otomasi sebelum mengubah jam target.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val current = prefsManager.loadConfig()
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_TEXT
                hint = "HH:mm:ss:SSS"
                setSingleLine(true)
                setText(current.targetTimeText)
                setSelection(text.length)
                textSize = 20f
                isFocusableInTouchMode = true
            }
            // Use the platform dialog: this Service is themed with Material3, not
            // an AppCompatActivity. AppCompat AlertDialog here can crash on some devices.
            val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Atur Jam Target WAR (WIB)")
                .setMessage("Ubah jam target langsung dari Floating HUD. Format: HH:mm:ss:SSS")
                .setView(input)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Simpan", null)
                .create()

            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            dialog.setOnShowListener {
                dialog.window?.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                )
                input.requestFocus()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val value = input.text?.toString()?.trim().orEmpty()
                    val parts = value.split(":").mapNotNull { it.toIntOrNull() }
                    val valid = value.matches(Regex("\\d{2}:\\d{2}:\\d{2}:\\d{3}")) &&
                        parts.size == 4 && parts[0] in 0..23 && parts[1] in 0..59 &&
                        parts[2] in 0..59 && parts[3] in 0..999
                    if (!valid) {
                        input.error = "Gunakan format HH:mm:ss:SSS"
                        return@setOnClickListener
                    }
                    prefsManager.saveConfig(current.copy(targetTimeText = value))
                    Toast.makeText(this, "Jam target diperbarui: $value", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            dialog.show()
        } catch (error: Exception) {
            Toast.makeText(
                this,
                "Editor jam gagal dibuka: ${error.message ?: error.javaClass.simpleName}",
                Toast.LENGTH_LONG
            ).show()
            currentStatusForNotification("EDITOR JAM GAGAL • ${error.javaClass.simpleName}")
        }
    }

    private fun hideHudAndMarkers() {
        hudMinimized = true
        hudView?.visibility = View.GONE
        markerT1View?.visibility = View.GONE
        markerT2View?.visibility = View.GONE
        miniButtonView?.visibility = View.VISIBLE
        currentStatusForNotification("HUD DISEMBUNYIKAN • OTOMATISASI TETAP BERJALAN")
    }

    private fun showHudAndMarkers() {
        hudMinimized = false
        miniButtonView?.visibility = View.GONE
        hudView?.visibility = View.VISIBLE
        syncWarUiState()
    }

    private fun currentStatusForNotification(message: String) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, "timesync_hud_channel")
            .setSmallIcon(R.drawable.ic_timesync_logo)
            .setContentTitle("Timesync tetap aktif")
            .setContentText(message)
            .setOngoing(true)
            .build()
        notificationManager.notify(1001, notification)
    }

    /**
     * Convert desired absolute screen coordinates to WindowManager coordinates.
     * getLocationOnScreen includes any system-window inset/offset, unlike
     * LayoutParams.x/y, so the marker center and dispatched tap share one space.
     */
    private fun alignMarkerToScreenPoint(
        view: View,
        params: WindowManager.LayoutParams,
        screenCenterX: Int,
        screenCenterY: Int
    ) {
        val metrics = realDisplayMetrics()
        val halfWidth = (view.width.takeIf { it > 0 } ?: dpToPx(46)) / 2
        val halfHeight = (view.height.takeIf { it > 0 } ?: dpToPx(46)) / 2
        // Koordinat marker adalah piksel layar absolut; batas memakai layar penuh.
        val targetX = screenCenterX.coerceIn(halfWidth, (metrics.widthPixels - halfWidth).coerceAtLeast(halfWidth))
        val targetY = screenCenterY.coerceIn(halfHeight, (metrics.heightPixels - halfHeight).coerceAtLeast(halfHeight))
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val actualCenterX = location[0] + halfWidth
        val actualCenterY = location[1] + halfHeight
        params.x += targetX - actualCenterX
        params.y += targetY - actualCenterY
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun markerScreenCenter(view: View): Pair<Int, Int> {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return (location[0] + view.width / 2) to (location[1] + view.height / 2)
    }

    private fun saveCurrentMarkerCoordinates() {
        val current = prefsManager.loadConfig()
        val t1Center = markerT1View?.let { markerScreenCenter(it) } ?: (current.t1X to current.t1Y)
        val t2Center = markerT2View?.let { markerScreenCenter(it) } ?: (current.t2X to current.t2Y)
        prefsManager.updateCoordinates(t1Center.first, t1Center.second, t2Center.first, t2Center.second)
    }

    private fun attachDragListener(
        touchTarget: View,
        rootToMove: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)? = null,
        onDrop: () -> Unit
    ) {
        touchTarget.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var moved = false
            private val touchSlop = ViewConfiguration.get(this@OverlayHudService).scaledTouchSlop

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                // Hard guard: even if a marker receives a stale/in-flight touch
                // while WAR starts, it must never move or persist new coordinates.
                if (TimesyncAccessibilityService.isRunning) return true
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - initialTouchX
                        val deltaY = event.rawY - initialTouchY
                        if (!moved && (kotlin.math.abs(deltaX) > touchSlop || kotlin.math.abs(deltaY) > touchSlop)) {
                            moved = true
                        }
                        if (!moved) return true
                        val metrics = realDisplayMetrics()
                        val maxX = (metrics.widthPixels - rootToMove.width).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - rootToMove.height).coerceAtLeast(0)
                        params.x = (initialX + deltaX.toInt()).coerceIn(0, maxX)
                        params.y = (initialY + deltaY.toInt()).coerceIn(0, maxY)
                        runCatching { windowManager.updateViewLayout(rootToMove, params) }.onFailure { stopSelf() }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) onDrop() else onTap?.invoke()
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun removeOverlays() {
        hudView?.let { runCatching { windowManager.removeView(it) } }
        markerT1View?.let { runCatching { windowManager.removeView(it) } }
        markerT2View?.let { runCatching { windowManager.removeView(it) } }
        miniButtonView?.let { runCatching { windowManager.removeView(it) } }
        hudView = null
        markerT1View = null
        markerT2View = null
        miniButtonView = null
    }

    private fun realDisplayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()
}