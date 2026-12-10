package com.timesync.autoclicker

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.timesync.autoclicker.service.TimesyncAccessibilityService

/**
 * A separate screen for proving whether an AccessibilityService gesture reaches
 * a real clickable Android view. It deliberately does not start WAR or SPAM.
 */
class TouchDiagnosticActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var target: TextView
    private lateinit var sendButton: Button
    private var receivedCount = 0
    private val handler = Handler(Looper.getMainLooper())
    private val statusTicker = object : Runnable {
        override fun run() {
            val engineStatus = TimesyncAccessibilityService.currentStatusText
            status.text = "ENGINE: $engineStatus\nSENTUHAN DITERIMA TARGET: $receivedCount"
            sendButton.isEnabled = !TimesyncAccessibilityService.isRunning
            handler.postDelayed(this, 200L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Timesync Touch Diagnostic"
        window.statusBarColor = Color.rgb(16, 22, 32)
        window.navigationBarColor = Color.rgb(16, 22, 32)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 28, 24, 24)
            setBackgroundColor(Color.rgb(16, 22, 32))
        }
        val heading = TextView(this).apply {
            text = "UJI SENTUH TERISOLASI"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val explanation = TextView(this).apply {
            text = "Tekan tombol di bawah. Timesync akan mengirim SATU gesture ke area target. Tidak menjalankan jadwal, WAR, T1/T2, atau SPAM."
            textSize = 14f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 24)
        }
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.rgb(100, 220, 220))
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 20)
        }
        target = TextView(this).apply {
            text = "AREA TARGET\nBELUM MENERIMA SENTUHAN"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(65, 78, 95))
            isClickable = true
            isFocusable = true
            setPadding(12, 36, 12, 36)
            setOnClickListener {
                receivedCount++
                text = "SENTUHAN DITERIMA\n#$receivedCount"
                setBackgroundColor(Color.rgb(24, 130, 78))
            }
        }
        sendButton = Button(this).apply {
            text = "KIRIM 1 SENTUHAN"
            setOnClickListener {
                val engine = TimesyncAccessibilityService.instance
                if (engine == null) {
                    Toast.makeText(this@TouchDiagnosticActivity, "Accessibility Service Timesync belum aktif.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val location = IntArray(2)
                target.getLocationOnScreen(location)
                val x = location[0] + target.width / 2f
                val y = location[1] + target.height / 2f
                text = "MENGIRIM..."
                engine.startDiagnosticTap(x, y)
            }
        }
        val resetButton = Button(this).apply {
            text = "RESET HASIL"
            setOnClickListener {
                receivedCount = 0
                target.text = "AREA TARGET\nBELUM MENERIMA SENTUHAN"
                target.setBackgroundColor(Color.rgb(65, 78, 95))
            }
        }
        root.addView(heading, LinearLayout.LayoutParams(-1, -2))
        root.addView(explanation, LinearLayout.LayoutParams(-1, -2))
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        root.addView(target, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(sendButton, LinearLayout.LayoutParams(-1, -2))
        root.addView(resetButton, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        handler.post(statusTicker)
    }

    override fun onPause() {
        handler.removeCallbacks(statusTicker)
        super.onPause()
    }
}
