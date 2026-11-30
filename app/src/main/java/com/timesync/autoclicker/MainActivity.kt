package com.timesync.autoclicker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.timesync.autoclicker.databinding.ActivityMainBinding
import com.timesync.autoclicker.model.RunMode
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.service.OverlayHudService
import com.timesync.autoclicker.service.TimesyncAccessibilityService
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefsManager: PrefsManager
    private val uiHandler = Handler(Looper.getMainLooper())

    private val clockUpdater = object : Runnable {
        override fun run() {
            binding.tvLiveClock.text = TimeSyncManager.formatWib()
            uiHandler.postDelayed(this, 33L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefsManager = PrefsManager(this)
        val saved = prefsManager.loadConfig()
        TimeSyncManager.initializeWithOffset(saved.clockOffsetMs)

        populateUiFromConfig(saved)
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(clockUpdater)
        refreshCoordinateLabel()
    }

    override fun onPause() {
        uiHandler.removeCallbacks(clockUpdater)
        super.onPause()
    }

    private fun populateUiFromConfig(config: TimesyncConfig) {
        when (config.targetApp) {
            TargetApp.SHOPEE_LITE -> binding.chipShopeeLite.isChecked = true
            TargetApp.SHOPEE -> binding.chipShopee.isChecked = true
            TargetApp.TOKOPEDIA -> binding.chipTokopedia.isChecked = true
        }

        if (config.runMode == RunMode.GOTCHA) {
            binding.chipModeGotcha.isChecked = true
        } else {
            binding.chipModeWar.isChecked = true
        }

        binding.cbShopeePuzzle.isChecked = config.puzzleEnabled
        binding.cbAutoStopPayment.isChecked = true
        binding.cbAutoStopPayment.isEnabled = false
        binding.etTargetTime.setText(config.targetTimeText)
        binding.etT1Correction.setText(config.t1CorrectionMs.toString())
        binding.etT1ToT2Delay.setText(config.t1ToT2DelayMs.toString())
        binding.etRepeatInterval.setText(config.repeatIntervalMs.toString())
        binding.etGotchaMinutes.setText(config.gotchaMaxMinutes.toString())

        updateOffsetBadges(config.clockOffsetMs)
        updateModeHints()
    }

    private fun setupListeners() {
        binding.btnSyncTime.setOnClickListener {
            binding.btnSyncTime.isEnabled = false
            binding.btnSyncTime.text = "Syncing NTP + GNSS..."
            lifecycleScope.launch {
                val res = TimeSyncManager.syncWithBmkgNtp(this@MainActivity)
                binding.btnSyncTime.isEnabled = true
                binding.btnSyncTime.text = "Sync NTP / GNSS"
                res.onSuccess { offset ->
                    updateOffsetBadges(offset)
                    val updated = collectConfigFromUi().copy(clockOffsetMs = offset)
                    prefsManager.saveConfig(updated)
                    Toast.makeText(this@MainActivity, "Waktu tersinkron dari NTP; GNSS ikut memeriksa jika tersedia. Offset: ${formatOffset(offset)}", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    binding.tvSyncBadge.text = "SYNC GAGAL • NTP/GNSS"
                    binding.tvOffsetDetail.text = err.message ?: "Sumber NTP/GNSS tidak memenuhi pemeriksaan."
                    Toast.makeText(this@MainActivity, "Gagal sinkronisasi: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.chipGroupApp.setOnCheckedStateChangeListener { _, _ ->
            // Jangan timpa interval kustom saat pengguna mengganti aplikasi target.
            updateModeHints()
        }

        binding.chipGroupMode.setOnCheckedStateChangeListener { _, _ ->
            updateModeHints()
        }

        binding.btnPreset00.setOnClickListener { binding.etTargetTime.setText("00:00:00:000") }
        binding.btnPreset12.setOnClickListener { binding.etTargetTime.setText("12:00:00:000") }
        binding.btnPreset18.setOnClickListener { binding.etTargetTime.setText("18:00:00:000") }
        binding.btnPreset20.setOnClickListener { binding.etTargetTime.setText("20:00:00:000") }

        binding.btnPermOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnPermAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnAppInfoRestricted.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnLaunchHud.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Izinkan Overlay terlebih dahulu!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val config = collectConfigFromUi()
            if (!config.targetTimeText.matches(Regex("\\d{2}:\\d{2}:\\d{2}:\\d{3}"))) {
                Toast.makeText(this, "Format jam harus HH:mm:ss:SSS", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefsManager.saveConfig(config)
            refreshCoordinateLabel()

            val serviceIntent = Intent(this, OverlayHudService::class.java)
            startForegroundService(serviceIntent)
            Toast.makeText(this, "Floating HUD & Marker T1/T2 aktif", Toast.LENGTH_SHORT).show()
        }

        binding.btnEmergencyStopMain.setOnClickListener {
            TimesyncAccessibilityService.instance?.stopAutomation("STOP DARI MAIN UI")
            stopService(Intent(this, OverlayHudService::class.java))
            Toast.makeText(this, "Semua otomatisasi dihentikan & overlay ditutup", Toast.LENGTH_SHORT).show()
        }
    }

    private fun collectConfigFromUi(): TimesyncConfig {
        val current = prefsManager.loadConfig()
        val app = when {
            binding.chipShopee.isChecked -> TargetApp.SHOPEE
            binding.chipTokopedia.isChecked -> TargetApp.TOKOPEDIA
            else -> TargetApp.SHOPEE_LITE
        }
        val mode = if (binding.chipModeGotcha.isChecked) RunMode.GOTCHA else RunMode.WAR

        return current.copy(
            targetApp = app,
            runMode = mode,
            targetTimeText = binding.etTargetTime.text?.toString()?.trim().orEmpty().ifEmpty { "12:00:00:000" },
            clockOffsetMs = TimeSyncManager.lockedOffsetMs,
            t1CorrectionMs = binding.etT1Correction.text?.toString()?.toLongOrNull() ?: -35L,
            t1ToT2DelayMs = binding.etT1ToT2Delay.text?.toString()?.toLongOrNull() ?: 120L,
            // Interval berlaku untuk WAR dan GOTCHA pada semua target.
            // Batas bawah menjaga gesture tidak menumpuk; batas atas 2 detik.
            repeatIntervalMs = (binding.etRepeatInterval.text?.toString()?.toLongOrNull() ?: 180L)
                .coerceIn(80L, 2_000L),
            gotchaMaxMinutes = binding.etGotchaMinutes.text?.toString()?.toIntOrNull()?.coerceIn(1, 60) ?: 10,
            puzzleEnabled = binding.cbShopeePuzzle.isChecked,
            autoStopOnPayment = true
        )
    }

    private fun updateModeHints() {
        binding.tvAppModeHint.text = when {
            binding.chipShopeeLite.isChecked ->
                "Shopee Lite aktif: mode 1 target utama (T1 ORDER) dengan interval default 180 ms."
            binding.chipShopee.isChecked ->
                "Shopee aktif: mode multi-target (T1 → T2) dengan jeda terkalibrasi."
            else ->
                "Tokopedia aktif: mode multi-target (T1 → T2) dengan jeda terkalibrasi."
        }

        binding.tvRunModeInfo.text = if (binding.chipModeGotcha.isChecked) {
            "Gotcha memakai interval klik yang sama dengan pengaturan Interval WAR (default 180 ms), dan Auto-Stop sesuai batas menit."
        } else {
            "Mode WAR: Tembak tepat di jam target WIB. Interval klik dapat diatur dalam milidetik."
        }
    }

    private fun updateOffsetBadges(offsetMs: Long) {
        if (!TimeSyncManager.isSyncReady) {
            binding.tvSyncBadge.text = "BELUM SINKRON • NTP BMKG"
            binding.tvOffsetDetail.text = "Tekan Sync NTP BMKG sebelum ARM. Pembanding manual: time.is/id/Indonesia."
            return
        }
        val formatted = formatOffset(offsetMs)
        binding.tvSyncBadge.text = "BMKG NTP • WIB • OFFSET $formatted"
        binding.tvOffsetDetail.text =
            "NTP RTT terbaik: ${TimeSyncManager.lastRoundTripMs} ms • Jadwal memakai monotonic clock. Pembanding: time.is/id/Indonesia."
    }

    private fun formatOffset(offsetMs: Long): String =
        if (offsetMs >= 0) "+${offsetMs} ms" else "${offsetMs} ms"

    private fun refreshCoordinateLabel() {
        val cfg = prefsManager.loadConfig()
        binding.tvCoordinatesStatus.text =
            "Koordinat T1: (${cfg.t1X}, ${cfg.t1Y}) • T2: (${cfg.t2X}, ${cfg.t2Y})"
    }
}
