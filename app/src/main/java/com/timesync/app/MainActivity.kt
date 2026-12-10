package com.timesync.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.timesync.app.data.PresetConfig
import com.timesync.app.data.PresetRepository
import com.timesync.app.data.TargetAppPreset
import com.timesync.app.overlay.FloatingOverlayManager
import com.timesync.app.service.TimesyncAccessibilityService
import com.timesync.app.time.MonotonicTimeSync
import com.timesync.app.time.PreWarmer
import com.timesync.app.ui.TimesyncSettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var presetRepo: PresetRepository
    private val timeSync = MonotonicTimeSync("https://time.is/id/Jakarta")
    private lateinit var preWarmer: PreWarmer
    private lateinit var overlayManager: FloatingOverlayManager

    private var activeConfig by mutableStateOf<PresetConfig?>(null)
    private var syncInfo by mutableStateOf("Sumber waktu: time.is/id/Jakarta • Menunggu sinkronisasi...")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        presetRepo = PresetRepository(this)
        activeConfig = presetRepo.load(presetRepo.getSelectedPreset())
        preWarmer = PreWarmer(timeSync, lifecycleScope)

        overlayManager = FloatingOverlayManager(
            context = this,
            timeSync = timeSync,
            presetRepo = presetRepo,
            onStartWarClicked = { config -> armPreWarmerAndService(config) },
            onStopKillSwitchClicked = {
                preWarmer.stop()
                TimesyncAccessibilityService.instance?.triggerKillSwitch("MANUAL_KILL_SWITCH")
                overlayManager.updateHudStatus("STOPPED (KILL-SWITCH)")
            }
        )

        setContent {
            val config = activeConfig
            if (config != null) {
                TimesyncSettingsScreen(
                    config = config,
                    syncInfo = syncInfo,
                    onSync = { performInitialTimeIsSync(forceRelock = true) },
                    onSelectPreset = { preset ->
                        presetRepo.setSelectedPreset(preset)
                        activeConfig = presetRepo.load(preset)
                    },
                    onSave = { updated ->
                        presetRepo.save(updated)
                        activeConfig = updated
                        overlayManager.updateConfig(updated)
                        Toast.makeText(this, "Preset ${updated.preset.label} tersimpan", Toast.LENGTH_SHORT).show()
                    },
                    onOverlayPermission = {
                        if (!Settings.canDrawOverlays(this)) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        } else {
                            Toast.makeText(this, "Izin Overlay sudah aktif", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onAccessibilityPermission = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onShowHud = {
                        if (!Settings.canDrawOverlays(this)) {
                            Toast.makeText(this, "Aktifkan izin Overlay terlebih dahulu", Toast.LENGTH_SHORT).show()
                        } else {
                            activeConfig?.let { current ->
                                presetRepo.save(current)
                                overlayManager.show(current)
                            }
                        }
                    }
                )
            }
        }

        performInitialTimeIsSync(forceRelock = true)
    }

    private fun performInitialTimeIsSync(forceRelock: Boolean = false) {
        lifecycleScope.launch {
            val snap = withContext(Dispatchers.IO) {
                if (forceRelock) timeSync.resetLock()
                timeSync.syncFromTimeIs()
            }
            syncInfo = if (snap.isHealthy) {
                val lockLabel = if (snap.isLocked) "TERKUNCI (±${snap.postLockToleranceMs}ms)" else "PROSES"
                "Sumber: ${snap.sourceUrl} | $lockLabel | Offset: ${snap.clockOffsetMs} ms | RTT: ${snap.rttMs} ms | Sampel: ${snap.sampleCount}"
            } else {
                "Sumber: ${snap.sourceUrl} | Status: Perlu sinkronisasi ulang"
            }
        }
    }

    private fun armPreWarmerAndService(config: PresetConfig) {
        val service = TimesyncAccessibilityService.instance
        if (service == null) {
            Toast.makeText(this, "Aktifkan Accessibility Service Timesync dulu", Toast.LENGTH_SHORT).show()
            return
        }
        service.onStatusChanged = { phase, detail ->
            overlayManager.updateHudStatus("${phase.name} • $detail")
        }

        val targetWibEpochMs = timeSync.computeNextWibTargetEpochMs(
            hour = config.targetHour,
            minute = config.targetMinute,
            second = config.targetSecond
        )

        overlayManager.updateHudStatus("STANDBY -> Pre-warm H-5..H-1")
        preWarmer.startPreWarm(
            targetPackage = config.preset.packageName,
            targetEpochMs = targetWibEpochMs,
            t1CorrectionMs = config.t1CorrectionMs,
            t1X = config.t1X,
            t1Y = config.t1Y,
            onPrewarmTick = { secRem, _ ->
                overlayManager.updateHudStatus("PRE-WARM H-$secRem (${config.preset.label})")
            },
            onPlanReady = { plan ->
                service.startWarAndGotcha(
                    plan = plan,
                    buttonBounds = config.buttonBounds,
                    enableGotchaMicroJitter = config.enableGotchaMicroJitter
                )
            }
        )
    }

    override fun onDestroy() {
        preWarmer.stop()
        overlayManager.hide()
        super.onDestroy()
    }
}
