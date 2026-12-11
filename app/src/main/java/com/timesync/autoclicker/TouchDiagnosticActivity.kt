package com.timesync.autoclicker

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.timesync.autoclicker.service.TimesyncAccessibilityService

/**
 * Diagnostic-only launcher. It launches the independent receiver first, then
 * dispatches exactly one gesture at the physical display center.
 * It never starts WAR, SPAM, schedules, or target sequences.
 */
class TouchDiagnosticActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var sendButton: Button
    private val handler = Handler(Looper.getMainLooper())

    private val statusTicker = object : Runnable {
        override fun run() {
            status.text = "ENGINE: ${TimesyncAccessibilityService.currentStatusText}"
            sendButton.isEnabled = !TimesyncAccessibilityService.isRunning
            handler.postDelayed(this, 250L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Timesync Touch Diagnostic"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 32, 24, 32)
            setBackgroundColor(0xFF101620.toInt())
        }
        val heading = TextView(this).apply {
            text = "UJI SENTUH TERISOLASI"
            textSize = 22f
            setTextColor(-1)
            gravity = Gravity.CENTER
        }
        val explanation = TextView(this).apply {
            text = "Pastikan Touch Receiver sudah terpasang dan Accessibility Timesync aktif. Tombol ini membuka aplikasi penerima, lalu mengirim tepat SATU gesture ke tengah layar. Tidak menjalankan WAR, SPAM, jadwal, atau loop."
            textSize = 14f
            setTextColor(0xFFD0D7E2.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 24)
        }
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF64DCDC.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 20)
        }
        sendButton = Button(this).apply {
            text = "BUKA RECEIVER + KIRIM 1 SENTUHAN"
            setOnClickListener { launchReceiverAndSendOneTap() }
        }
        root.addView(heading, LinearLayout.LayoutParams(-1, -2))
        root.addView(explanation, LinearLayout.LayoutParams(-1, -2))
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        root.addView(sendButton, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun launchReceiverAndSendOneTap() {
        val engine = TimesyncAccessibilityService.instance
        if (engine == null) {
            Toast.makeText(this, "Aktifkan Accessibility Service Timesync terlebih dahulu.", Toast.LENGTH_LONG).show()
            return
        }
        val receiverIntent = packageManager.getLaunchIntentForPackage("com.timesync.touchreceiver")
        if (receiverIntent == null) {
            Toast.makeText(this, "Touch Receiver belum terpasang.", Toast.LENGTH_LONG).show()
            return
        }

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val x = metrics.widthPixels / 2f
        val y = metrics.heightPixels / 2f

        sendButton.isEnabled = false
        status.text = "MEMBUKA RECEIVER • MENUNGGU 1,5 DETIK..."
        try {
            startActivity(receiverIntent)
        } catch (error: Exception) {
            sendButton.isEnabled = true
            status.text = "GAGAL MEMBUKA RECEIVER: ${error.javaClass.simpleName}"
            return
        }

        // Receiver must become the foreground window before Accessibility injects.
        handler.postDelayed({
            val activeEngine = TimesyncAccessibilityService.instance
            if (activeEngine == null) {
                status.text = "SERVICE ACCESSIBILITY TERPUTUS"
                sendButton.isEnabled = true
                return@postDelayed
            }
            status.text = "MENGIRIM SATU GESTURE @${x.toInt()},${y.toInt()}"
            activeEngine.startDiagnosticTap(x, y)
            handler.postDelayed({
                status.text = "HASIL ENGINE: ${TimesyncAccessibilityService.currentStatusText}\nPeriksa event di Touch Receiver."
                sendButton.isEnabled = true
            }, 1_200L)
        }, 1_500L)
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
