package com.timesync.autoclicker

import android.content.ComponentName
import android.content.Intent
import android.content.ActivityNotFoundException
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
 * Diagnostic-only launcher. It opens the independent receiver first, then
 * dispatches one raw-center, saved-T1, or saved-T2 gesture.
 */
class TouchDiagnosticActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var actionButtons: List<Button>
    private val handler = Handler(Looper.getMainLooper())

    private val statusTicker = object : Runnable {
        override fun run() {
            status.text = "ENGINE: ${TimesyncAccessibilityService.currentStatusText}"
            actionButtons.forEach { it.isEnabled = !TimesyncAccessibilityService.isRunning }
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
            text = "Pilih satu pengujian. Timesync membuka Touch Receiver, menunggu receiver aktif, lalu mengirim SATU gesture. T1/T2 memakai koordinat tersimpan dan resolver marker yang sama seperti mesin utama. Tidak menjalankan WAR atau SPAM."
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
        val centerButton = Button(this).apply {
            text = "UJI RAW • TENGAH LAYAR"
            setOnClickListener { launchReceiverAndSendTap("CENTER") }
        }
        val t1Button = Button(this).apply {
            text = "UJI T1 • KOORDINAT TERSIMPAN"
            setOnClickListener { launchReceiverAndSendTap("T1") }
        }
        val t2Button = Button(this).apply {
            text = "UJI T2 • KOORDINAT TERSIMPAN"
            setOnClickListener { launchReceiverAndSendTap("T2") }
        }
        actionButtons = listOf(centerButton, t1Button, t2Button)
        root.addView(heading, LinearLayout.LayoutParams(-1, -2))
        root.addView(explanation, LinearLayout.LayoutParams(-1, -2))
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        actionButtons.forEach { button ->
            root.addView(button, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = 10
            })
        }
        setContentView(root)
    }

    private fun launchReceiverAndSendTap(mode: String) {
        if (TimesyncAccessibilityService.instance == null) {
            Toast.makeText(this, "Aktifkan Accessibility Service Timesync terlebih dahulu.", Toast.LENGTH_LONG).show()
            return
        }
        // Use an explicit component instead of getLaunchIntentForPackage().
        // Android 11+ package-visibility filtering can make that lookup return
        // null even when the separately installed receiver APK is present.
        val receiverIntent = Intent().setComponent(
            ComponentName(
                "com.timesync.touchreceiver",
                "com.timesync.touchreceiver.TouchReceiverActivity"
            )
        )

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val x = metrics.widthPixels / 2f
        val y = metrics.heightPixels / 2f

        actionButtons.forEach { it.isEnabled = false }
        status.text = "MEMBUKA RECEIVER • MENUNGGU 1,5 DETIK..."
        try {
            startActivity(receiverIntent)
        } catch (error: ActivityNotFoundException) {
            status.text = "RECEIVER TIDAK TERPASANG / ACTIVITY TIDAK DITEMUKAN"
            actionButtons.forEach { it.isEnabled = true }
            return
        } catch (error: Exception) {
            status.text = "GAGAL MEMBUKA RECEIVER: ${error.javaClass.simpleName}"
            actionButtons.forEach { it.isEnabled = true }
            return
        }

        handler.postDelayed({
            val activeEngine = TimesyncAccessibilityService.instance
            if (activeEngine == null) {
                status.text = "SERVICE ACCESSIBILITY TERPUTUS"
                actionButtons.forEach { it.isEnabled = true }
                return@postDelayed
            }
            status.text = "MENGIRIM $mode..."
            when (mode) {
                "T1" -> activeEngine.startDiagnosticTargetTap("T1")
                "T2" -> activeEngine.startDiagnosticTargetTap("T2")
                else -> activeEngine.startDiagnosticTap(x, y)
            }
            handler.postDelayed({
                status.text = "HASIL ENGINE: ${TimesyncAccessibilityService.currentStatusText}\nPeriksa ACTION_DOWN/ACTION_UP di Touch Receiver."
                actionButtons.forEach { it.isEnabled = true }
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
