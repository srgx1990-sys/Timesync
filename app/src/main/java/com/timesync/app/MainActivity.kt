package com.timesync.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.timesync.app.overlay.FloatingOverlayManager
import com.timesync.app.time.MonotonicTimeSync
import com.timesync.app.ui.TimesyncSettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private val timeSync = MonotonicTimeSync("https://time.is/id/Jakarta")
    private lateinit var overlayManager: FloatingOverlayManager
    private var syncInfo by androidx.compose.runtime.mutableStateOf(
        "Sumber waktu: time.is/id/Jakarta • Menunggu sinkronisasi..."
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        overlayManager = FloatingOverlayManager(this, timeSync)

        setContent {
            TimesyncSettingsScreen(
                syncInfo = syncInfo,
                onSync = { performTimeSync(forceRelock = true) },
                onOverlayPermission = {
                    if (!Settings.canDrawOverlays(this)) {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    } else {
                        Toast.makeText(this, "Izin Overlay sudah aktif", Toast.LENGTH_SHORT).show()
                    }
                },
                onShowClock = {
                    if (!Settings.canDrawOverlays(this)) {
                        Toast.makeText(this, "Aktifkan izin Overlay terlebih dahulu", Toast.LENGTH_SHORT).show()
                    } else {
                        overlayManager.show()
                    }
                }
            )
        }

        performTimeSync(forceRelock = true)
    }

    private fun performTimeSync(forceRelock: Boolean = false) {
        lifecycleScope.launch {
            val snap = withContext(Dispatchers.IO) {
                if (forceRelock) timeSync.resetLock()
                timeSync.syncFromTimeIs()
            }
            syncInfo = if (snap.isHealthy) {
                val lockLabel = if (snap.isLocked) "TERKUNCI (±${snap.postLockToleranceMs}ms)" else "PROSES"
                "Sumber: ${snap.sourceUrl} | $lockLabel | Offset: ${snap.clockOffsetMs} ms | RTT: ${snap.rttMs} ms | Sampel: ${snap.sampleCount}"
            } else {
                "Sumber: ${snap.sourceUrl} | Status: Sinkronisasi gagal, coba ulang"
            }
        }
    }

    override fun onDestroy() {
        if (::overlayManager.isInitialized) overlayManager.hide()
        super.onDestroy()
    }
}
