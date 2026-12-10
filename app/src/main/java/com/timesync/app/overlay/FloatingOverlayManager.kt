package com.timesync.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.timesync.app.time.MonotonicTimeSync
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class FloatingOverlayManager(
    private val context: Context,
    private val timeSync: MonotonicTimeSync
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var hudContainer: LinearLayout? = null
    private var clockText: TextView? = null
    private var isShowing = false
    private var lastClockText = ""

    private val formatter = SimpleDateFormat("HH:mm:ss.SSS 'WIB'", Locale.ENGLISH).apply {
        timeZone = TimeZone.getTimeZone("Asia/Jakarta")
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isShowing) return
            val snap = timeSync.snapshot()
            val status = when {
                snap.isLocked && snap.isHealthy -> "LOCKED"
                snap.isHealthy -> "SYNC OK"
                else -> "NOT SYNCED"
            }
            val text = "${formatter.format(Date(timeSync.currentWibEpochMs()))}  |  $status"
            if (text != lastClockText) {
                lastClockText = text
                clockText?.text = text
            }
            mainHandler.postDelayed(this, 50L)
        }
    }

    fun show() {
        if (isShowing) return
        isShowing = true
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 12, 12, 12)
            elevation = 24f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB12161F"))
                cornerRadius = 20f
                setStroke(2, Color.parseColor("#38BDF8"))
            }
        }
        val clock = TextView(context).apply {
            text = "00:00:00.000 WIB | SYNCING"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 12, 0)
        }
        val close = Button(context).apply {
            text = "×"
            textSize = 16f
            minWidth = 48
            setOnClickListener { hide() }
        }
        root.addView(clock)
        root.addView(close)

        val params = buildLayoutParams()
        attachDragListener(root, params)
        windowManager.addView(root, params)
        hudContainer = root
        clockText = clock
        mainHandler.post(ticker)
    }

    fun hide() {
        isShowing = false
        mainHandler.removeCallbacks(ticker)
        hudContainer?.let { runCatching { windowManager.removeView(it) } }
        hudContainer = null
        clockText = null
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 120
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(view: View, params: WindowManager.LayoutParams) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (startX + event.rawX - touchX).toInt().coerceAtLeast(0)
                    params.y = (startY + event.rawY - touchY).toInt().coerceAtLeast(0)
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                else -> false
            }
        }
    }
}
