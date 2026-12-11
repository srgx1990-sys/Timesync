package com.timesync.autoclicker.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.res.Configuration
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
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import android.app.AlertDialog
import androidx.core.app.NotificationCompat
import com.timesync.autoclicker.R
import com.timesync.autoclicker.model.WarMode
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.ScreenCoordinateMapper
import com.timesync.autoclicker.util.TimeSyncManager

class OverlayHudService : Service() {

    companion object {
        @Volatile private var activeInstance: OverlayHudService? = null

        /** Temporarily lets synthetic taps pass through every Timesync overlay window. */
        fun setGesturePassThrough(enabled: Boolean): Boolean =
            activeInstance?.setGesturePassThroughInternal(enabled) ?: false

        /** Uses the live marker center so the gesture and visible target cannot drift apart. */
        fun resolveTargetCenter(marker: String, fallbackX: Float, fallbackY: Float): Pair<Float, Float> =
            activeInstance?.resolveMarkerCenter(marker, fallbackX, fallbackY) ?: (fallbackX to fallbackY)
    }

    private var gesturePassThroughEnabled = false
    @Volatile private var overlaysReady = false
    private lateinit var windowManager: WindowManager
    private lateinit var prefsManager: PrefsManager
    private var hudView: View? = null
    private var markerT1View: View? = null
    private var markerT2View: View? = null
    private var markerT3View: View? = null
    private var miniButtonView: Button? = null
    private lateinit var miniButtonParams: WindowManager.LayoutParams

    private lateinit var hudParams: WindowManager.LayoutParams
    private lateinit var t1Params: WindowManager.LayoutParams
    private lateinit var t2Params: WindowManager.LayoutParams
    private lateinit var t3Params: WindowManager.LayoutParams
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Recalculate marker placement after display density/size changes.
        // DPI changes affect dp-sized marker dimensions, not the screen-pixel
        // coordinate space used by AccessibilityService gestures.
        if (::windowManager.isInitialized && ::t1Params.isInitialized &&
            !TimesyncAccessibilityService.isRunning) {
            restoreStoredMarkerCoordinates()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefsManager = PrefsManager(this)
        startForegroundNotification()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        try {
            setupOverlays()
            overlaysReady = true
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
        if (activeInstance === this) activeInstance = null
        // Hiding uses GONE and keeps this service alive. If the service is actually
        // destroyed, stop any active automation session.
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
            .setContentText("Siap untuk WAR, Test, dan SPAM T2")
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

        hudView!!.findViewById<Button>(R.id.btnHudTest).setOnClickListener {
            if (TimesyncAccessibilityService.isRunning) {
                Toast.makeText(this, "STOP proses aktif sebelum TEST.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            TimesyncAccessibilityService.instance?.startTest(prefsManager.loadConfig())
                ?: Toast.makeText(this, "Aktifkan Accessibility Service terlebih dahulu.", Toast.LENGTH_LONG).show()
            syncWarUiState()
        }

        hudView!!.findViewById<Button>(R.id.btnHudSpam).setOnClickListener {
            val engine = TimesyncAccessibilityService.instance
            if (TimesyncAccessibilityService.currentOperationLabel == "SPAM") {
                engine?.stopAutomation("SPAM DIHENTIKAN MANUAL")
            } else if (TimesyncAccessibilityService.isRunning) {
                Toast.makeText(this, "Hentikan proses aktif sebelum SPAM.", Toast.LENGTH_SHORT).show()
            } else {
                engine?.startSpam(prefsManager.loadConfig())
                    ?: Toast.makeText(this, "Aktifkan Accessibility Service terlebih dahulu.", Toast.LENGTH_LONG).show()
            }
            syncWarUiState()
        }

        hudView!!.findViewById<Button>(R.id.btnHudStartStop).setOnClickListener {
            val engine = TimesyncAccessibilityService.instance
            if (TimesyncAccessibilityService.currentOperationLabel == "WAR") {
                engine?.stopAutomation("WAR DIHENTIKAN MANUAL")
                syncWarUiState()
                return@setOnClickListener
            }
            if (TimesyncAccessibilityService.isRunning) {
                Toast.makeText(this, "Hentikan TEST/SPAM sebelum memulai WAR.", Toast.LENGTH_SHORT).show()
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
            // Universal coordinate mode: selected app identity/install state is not a START gate.
            engine.startWarSession(latestConfig)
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
                "T1"
        }
        t1Params = WindowManager.LayoutParams(
            dpToPx(46),
            dpToPx(46),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val screen = ScreenCoordinateMapper.realDisplaySize(this@OverlayHudService)
            width = dpToPx(46)
            height = dpToPx(46)
            x = ScreenCoordinateMapper.overlayTopLeft(config.t1X, width, screen.width)
            y = ScreenCoordinateMapper.overlayTopLeft(config.t1Y, height, screen.height)
        }
        attachDragListener(markerT1View!!, markerT1View!!, t1Params) {
            saveCurrentMarkerCoordinates()
        }
        windowManager.addView(markerT1View, t1Params)
        // After WindowManager lays out the overlay, reconcile its actual on-screen
        // origin with the absolute display coordinates persisted by PrefsManager.
        markerT1View?.post { restoreStoredMarkerCoordinates() }

        // 3. Marker T2 (disembunyikan selama sesi WAR aktif)
        if (config.mode != WarMode.MODE_1) {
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
                val screen = ScreenCoordinateMapper.realDisplaySize(this@OverlayHudService)
                x = ScreenCoordinateMapper.overlayTopLeft(config.t2X, width, screen.width)
                y = ScreenCoordinateMapper.overlayTopLeft(config.t2Y, height, screen.height)
            }
            attachDragListener(markerT2View!!, markerT2View!!, t2Params) {
                saveCurrentMarkerCoordinates()
            }
            windowManager.addView(markerT2View, t2Params)
            markerT2View?.post { restoreStoredMarkerCoordinates() }
        }

        // 4. Marker T3 is available only in Mode 3.
        if (config.mode == WarMode.MODE_3) {
            markerT3View = LayoutInflater.from(this).inflate(R.layout.overlay_marker, null).apply {
                setBackgroundResource(R.drawable.bg_marker_t2)
                findViewById<TextView>(R.id.tvMarkerLabel).text = "T3"
            }
            t3Params = WindowManager.LayoutParams(
                dpToPx(46), dpToPx(46), overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                val screen = ScreenCoordinateMapper.realDisplaySize(this@OverlayHudService)
                x = ScreenCoordinateMapper.overlayTopLeft(config.t3X, width, screen.width)
                y = ScreenCoordinateMapper.overlayTopLeft(config.t3Y, height, screen.height)
            }
            attachDragListener(markerT3View!!, markerT3View!!, t3Params) { saveCurrentMarkerCoordinates() }
            windowManager.addView(markerT3View, t3Params)
            markerT3View?.post { restoreStoredMarkerCoordinates() }
        }
        syncWarUiState()
    }

    /**
     * Marker coordinates are locked while WAR runs. When STOP is detected,
     * restore the last persisted positions before making markers visible.
     */
    private fun syncWarUiState() {
        val running = TimesyncAccessibilityService.isRunning
        val operation = TimesyncAccessibilityService.currentOperationLabel
        hudView?.findViewById<Button>(R.id.btnHudStartStop)?.text =
            if (operation == "WAR") "STOP WAR" else "WAR"
        hudView?.findViewById<Button>(R.id.btnHudStartStop)?.isEnabled =
            !running || operation == "WAR"
        hudView?.findViewById<Button>(R.id.btnHudTest)?.isEnabled = !running
        hudView?.findViewById<Button>(R.id.btnHudSpam)?.apply {
            text = if (operation == "SPAM") "STOP SPAM" else "SPAM"
            isEnabled = !running || operation == "SPAM"
        }
        hudView?.findViewById<Button>(R.id.btnHudTimeAdjust)?.visibility =
            if (running) View.GONE else View.VISIBLE

        if (running) {
            markerT1View?.visibility = View.GONE
            markerT2View?.visibility = View.GONE
            markerT3View?.visibility = View.GONE
        } else {
            if (lastObservedRunning) restoreStoredMarkerCoordinates()
            val visibility = if (hudMinimized) View.GONE else View.VISIBLE
            markerT1View?.visibility = visibility
            markerT2View?.visibility = visibility
            markerT3View?.visibility = visibility
        }
        lastObservedRunning = running
    }

    private fun restoreStoredMarkerCoordinates() {
        if (!::t1Params.isInitialized) return
        val config = prefsManager.loadConfig()
        val markerSize = dpToPx(46)
        t1Params.width = markerSize
        t1Params.height = markerSize
        markerT1View?.let { view ->
            // getLocationOnScreen() exposes the actual screen origin of this overlay
            // window, including OEM-specific status/navigation inset behavior.
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            val windowOffsetX = location[0] - t1Params.x
            val windowOffsetY = location[1] - t1Params.y
            t1Params.x = config.t1X - markerSize / 2 - windowOffsetX
            t1Params.y = config.t1Y - markerSize / 2 - windowOffsetY
            runCatching { windowManager.updateViewLayout(view, t1Params) }
        }
        if (::t2Params.isInitialized) {
            t2Params.width = markerSize
            t2Params.height = markerSize
            markerT2View?.let { view ->
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                val windowOffsetX = location[0] - t2Params.x
                val windowOffsetY = location[1] - t2Params.y
                t2Params.x = config.t2X - markerSize / 2 - windowOffsetX
                t2Params.y = config.t2Y - markerSize / 2 - windowOffsetY
                runCatching { windowManager.updateViewLayout(view, t2Params) }
            }
        }
        if (::t3Params.isInitialized) {
            t3Params.width = markerSize
            t3Params.height = markerSize
            markerT3View?.let { view ->
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                val windowOffsetX = location[0] - t3Params.x
                val windowOffsetY = location[1] - t3Params.y
                t3Params.x = config.t3X - markerSize / 2 - windowOffsetX
                t3Params.y = config.t3Y - markerSize / 2 - windowOffsetY
                runCatching { windowManager.updateViewLayout(view, t3Params) }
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
        markerT3View?.visibility = View.GONE
        miniButtonView?.visibility = View.VISIBLE
        currentStatusForNotification("HUD DISEMBUNYIKAN • OTOMATISASI TETAP BERJALAN")
    }

    private fun showHudAndMarkers() {
        hudMinimized = false
        miniButtonView?.visibility = View.GONE
        hudView?.visibility = View.VISIBLE
        syncWarUiState()
    }

    /**
     * The HUD and target markers are touchable application overlays. While a tap
     * is being injected, they must not consume the same coordinate before the
     * underlying foreground app receives it.
     */
    private fun resolveMarkerCenter(marker: String, fallbackX: Float, fallbackY: Float): Pair<Float, Float> {
        val view = when (marker) { "T1" -> markerT1View; "T2" -> markerT2View; else -> markerT3View }

        // syncWarUiState() deliberately hides target markers as soon as any
        // automation starts, including TEST. A GONE view is not a reliable
        // source of screen coordinates: some Android/OEM layouts report its
        // detached/empty position rather than the last visible marker bounds.
        // In that state use the persisted screen-space center supplied by the
        // config. Only read live bounds while the marker is actually visible.
        if (view == null || !view.isShown ||
            view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0
        ) {
            return fallbackX to fallbackY
        }

        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val centerX = location[0] + view.width / 2f
        val centerY = location[1] + view.height / 2f

        // Reject invalid live bounds instead of injecting a tap at (0, 0).
        if (centerX < 0f || centerY < 0f ||
            centerX >= resources.displayMetrics.widthPixels ||
            centerY >= resources.displayMetrics.heightPixels
        ) {
            return fallbackX to fallbackY
        }
        return centerX to centerY
    }

    /**
     * Updates all overlay windows atomically from the engine point of view.
     * Previous flags/alpha are restored if even one WindowManager update fails.
     */
    private fun setGesturePassThroughInternal(enabled: Boolean): Boolean {
        if (!::windowManager.isInitialized) return false
        if (!overlaysReady) return !enabled
        if (gesturePassThroughEnabled == enabled) return true
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        data class PreviousState(
            val view: View,
            val params: WindowManager.LayoutParams,
            val flags: Int,
            val alpha: Float
        )
        val changed = mutableListOf<PreviousState>()

        fun update(view: View?, params: WindowManager.LayoutParams) {
            if (view == null) return
            changed.add(PreviousState(view, params, params.flags, params.alpha))
            params.flags = if (enabled) params.flags or flag else params.flags and flag.inv()
            // Android 12+ permits pass-through for a fully transparent overlay.
            params.alpha = if (enabled) 0f else 1f
            windowManager.updateViewLayout(view, params)
        }

        return try {
            if (::hudParams.isInitialized) update(hudView, hudParams)
            if (::miniButtonParams.isInitialized) update(miniButtonView, miniButtonParams)
            if (::t1Params.isInitialized) update(markerT1View, t1Params)
            if (::t2Params.isInitialized) update(markerT2View, t2Params)
            if (::t3Params.isInitialized) update(markerT3View, t3Params)
            gesturePassThroughEnabled = enabled
            true
        } catch (error: Exception) {
            changed.asReversed().forEach { previous ->
                previous.params.flags = previous.flags
                previous.params.alpha = previous.alpha
                runCatching { windowManager.updateViewLayout(previous.view, previous.params) }
            }
            gesturePassThroughEnabled = !enabled
            TimesyncAccessibilityService.publishExternalStatus(
                "OVERLAY UPDATE GAGAL • ${error.javaClass.simpleName}"
            )
            false
        }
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

    private fun saveCurrentMarkerCoordinates() {
        // Persist the marker's real screen-space center, not WindowManager's
        // local x/y. The latter can have OEM/system-bar offsets.
        fun screenCenter(view: View?, fallbackX: Int, fallbackY: Int, width: Int, height: Int): Pair<Int, Int> {
            if (view == null) return fallbackX to fallbackY
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            return (location[0] + width / 2) to (location[1] + height / 2)
        }
        val current = prefsManager.loadConfig()
        val t1 = screenCenter(markerT1View, current.t1X, current.t1Y, t1Params.width, t1Params.height)
        val t2 = if (::t2Params.isInitialized) {
            screenCenter(markerT2View, current.t2X, current.t2Y, t2Params.width, t2Params.height)
        } else current.t2X to current.t2Y
        val t3 = if (::t3Params.isInitialized) {
            screenCenter(markerT3View, current.t3X, current.t3Y, t3Params.width, t3Params.height)
        } else current.t3X to current.t3Y
        prefsManager.updateCoordinates(t1.first, t1.second, t2.first, t2.second)
        prefsManager.updateT3Coordinates(t3.first, t3.second)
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
                        val screen = ScreenCoordinateMapper.realDisplaySize(this@OverlayHudService)
                        val maxX = (screen.width - rootToMove.width).coerceAtLeast(0)
                        val maxY = (screen.height - rootToMove.height).coerceAtLeast(0)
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
        overlaysReady = false
        hudView?.let { runCatching { windowManager.removeView(it) } }
        markerT1View?.let { runCatching { windowManager.removeView(it) } }
        markerT2View?.let { runCatching { windowManager.removeView(it) } }
        markerT3View?.let { runCatching { windowManager.removeView(it) } }
        miniButtonView?.let { runCatching { windowManager.removeView(it) } }
        hudView = null
        markerT1View = null
        markerT2View = null
        markerT3View = null
        miniButtonView = null
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()
}
