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
import com.timesync.app.time.MonotonicTimeSync
import com.timesync.app.ui.TimesyncSettingsScreen
import com.timesync.autoclicker.EngineSettingsActivity
import com.timesync.autoclicker.service.OverlayHudService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private val timeSync = MonotonicTimeSync("https://time.is/id/Jakarta")
    private var syncInfo by androidx.compose.runtime.mutableStateOf(
        "Sumber pembanding: time.is/id/Jakarta • Menunggu sinkronisasi..."
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
                        runCatching {
                            startForegroundService(Intent(this, OverlayHudService::class.java))
                        }.onFailure {
                            Toast.makeText(this, "HUD gagal dijalankan: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onOpenEngineSettings = {
                    startActivity(Intent(this, EngineSettingsActivity::class.java))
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
                val lockLabel = if (snap.isLocked) "STABIL (±${snap.postLockToleranceMs}ms)" else "PROSES"
                "Pembanding: ${snap.sourceUrl} | ${lockLabel} | Offset: ${snap.clockOffsetMs} ms | RTT: ${snap.rttMs} ms | Sampel: ${snap.sampleCount}"
            } else {
                "Pembanding: ${snap.sourceUrl} | Status: Sinkronisasi gagal, coba ulang"
            }
        }
    }
}
