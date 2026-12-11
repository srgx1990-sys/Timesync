package com.timesync.touchreceiver

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

class TouchReceiverActivity : Activity() {
    private lateinit var captureView: TouchCaptureView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureView = TouchCaptureView(this)
        setContentView(captureView)
        // WindowInsetsController is unavailable until the window decor view
        // has been created by setContentView().
        hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.windowInsetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    private inner class TouchCaptureView(context: Context) : View(context) {
        private val events = CopyOnWriteArrayList<String>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val startedAt = SystemClock.elapsedRealtime()
        private var lastAction = "Belum ada sentuhan"
        private var lastRawX = 0f
        private var lastRawY = 0f
        private var downCount = 0
        private var upCount = 0

        init {
            contentDescription = "events=0;last=none"
        }
        private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

        private fun deviceInfo(): String {
            val dm = resources.displayMetrics
            return listOf(
                "device=${Build.MANUFACTURER} ${Build.MODEL}",
                "android=${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                "screen_px=${dm.widthPixels}x${dm.heightPixels}",
                "density=${dm.density} dpi=${dm.densityDpi}"
            ).joinToString("\n")
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(0xFF142033.toInt())
            paint.color = 0xFFFFFFFF.toInt()
            paint.textSize = 22f
            paint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText("TOUCH RECEIVER", 28f, 48f, paint)
            paint.textSize = 15f
            paint.typeface = Typeface.DEFAULT
            canvas.drawText("Tap area ini untuk uji manual atau kirim dari Timesync.", 28f, 80f, paint)
            canvas.drawText("Sentuhan terakhir: $lastAction", 28f, 118f, paint)
            canvas.drawText("Raw pixel: ${lastRawX.toInt()}, ${lastRawY.toInt()}", 28f, 146f, paint)
            canvas.drawText("Jumlah event tercatat: ${events.size}", 28f, 174f, paint)
            paint.color = 0xFF8ED7FF.toInt()
            paint.textSize = 13f
            val lines = deviceInfo().split("\n")
            lines.forEachIndexed { index, line -> canvas.drawText(line, 28f, 210f + index * 22f, paint) }
            paint.color = 0xFF9BE7B0.toInt()
            canvas.drawText("SALIN LAPORAN: ketuk pojok kiri bawah", 28f, height - 32f, paint)
            paint.color = 0xFFB8C6D9.toInt()
            paint.textSize = 12f
            val recent = events.takeLast(8)
            recent.forEachIndexed { index, line ->
                canvas.drawText(line, 28f, height - 190f + index * 19f, paint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            lastRawX = event.rawX
            lastRawY = event.rawY
            val actionName = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> "ACTION_DOWN"
                MotionEvent.ACTION_MOVE -> "ACTION_MOVE"
                MotionEvent.ACTION_UP -> "ACTION_UP"
                MotionEvent.ACTION_CANCEL -> "ACTION_CANCEL"
                else -> "ACTION_${event.actionMasked}"
            }
            lastAction = actionName
            if (event.actionMasked == MotionEvent.ACTION_DOWN) downCount++
            if (event.actionMasked == MotionEvent.ACTION_UP) upCount++
            events.add(
                "${dateFormat.format(Date())},elapsed=${SystemClock.elapsedRealtime() - startedAt}ms," +
                    "action=$actionName,rawX=${event.rawX},rawY=${event.rawY}," +
                    "localX=${event.x},localY=${event.y},pressure=${event.pressure}"
            )
            contentDescription = "events=${events.size};last=$actionName;down=$downCount;up=$upCount;rawX=${event.rawX};rawY=${event.rawY}"
            Log.i(
                "TouchReceiver",
                "event=$actionName raw=(${event.rawX},${event.rawY}) local=(${event.x},${event.y}) count=${events.size}"
            )
            if (event.actionMasked == MotionEvent.ACTION_UP &&
                event.x < width * 0.72f && event.y > height - 90f
            ) {
                copyReport()
            }
            invalidate()
            return true
        }

        private fun copyReport() {
            val report = buildString {
                appendLine("TIMESYNC TOUCH RECEIVER REPORT")
                appendLine(deviceInfo())
                appendLine("view_px=${width}x${height}")
                appendLine("event_count=${events.size}")
                events.forEach { appendLine(it) }
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Touch diagnostic report", report))
            Toast.makeText(this@TouchReceiverActivity, "Laporan disalin ke clipboard", Toast.LENGTH_SHORT).show()
        }
    }
}
