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
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.model.WarMode
import com.timesync.autoclicker.service.OverlayHudService
import com.timesync.autoclicker.service.TimesyncAccessibilityService
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import kotlinx.coroutines.launch

class EngineSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefsManager: PrefsManager
    private val repeatIntervals = mutableMapOf<WarMode, Long>()
    private var lastSelectedMode: WarMode = WarMode.MODE_1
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
        when (config.mode) {
            WarMode.MODE_1 -> binding.chipMode1.isChecked = true
            WarMode.MODE_2 -> binding.chipMode2.isChecked = true
            WarMode.MODE_3 -> binding.chipMode3.isChecked = true
        }

        binding.cbShopeePuzzle.isChecked = config.puzzleEnabled
        binding.cbAutoStopPayment.isChecked = true
        binding.cbAutoStopPayment.isEnabled = false
        binding.etTargetTime.setText(config.targetTimeText)
        binding.etT1Correction.setText(config.t1CorrectionMs.toString())
        binding.etT1ToT2Delay.setText(config.t1ToT2DelayMs.toString())
        repeatIntervals[WarMode.MODE_1] = config.mode1RepeatIntervalMs
        repeatIntervals[WarMode.MODE_2] = config.mode2RepeatIntervalMs
        repeatIntervals[WarMode.MODE_3] = config.mode3RepeatIntervalMs
        lastSelectedMode = config.mode
        binding.etRepeatInterval.setText(config.repeatIntervalMs.toString())

        updateOffsetBadges(config.clockOffsetMs)
        updateModeHints()
    }

    private fun setupListeners() {
        binding.btnSyncTime.setOnClickListener {
            binding.btnSyncTime.isEnabled = false
            binding.btnSyncTime.text = "Syncing NTP quorum..."
            lifecycleScope.launch {
                val res = TimeSyncManager.syncWithNtpQuorum(this@EngineSettingsActivity)
                binding.btnSyncTime.isEnabled = true
                binding.btnSyncTime.text = "Sync NTP Quorum"
                res.onSuccess { offset ->
                    updateOffsetBadges(offset)
                    val updated = collectConfigFromUi().copy(clockOffsetMs = offset)
                    prefsManager.saveConfig(updated)
                    Toast.makeText(this@EngineSettingsActivity, "Waktu tersinkron dari NTP; GNSS ikut memeriksa jika tersedia. Offset: ${formatOffset(offset)}", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    binding.tvSyncBadge.text = "SYNC GAGAL • NTP/GNSS"
                    binding.tvOffsetDetail.text = err.message ?: "Sumber NTP/GNSS tidak memenuhi pemeriksaan."
                    Toast.makeText(this@EngineSettingsActivity, "Gagal sinkronisasi: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.chipGroupMode.setOnCheckedStateChangeListener { _, _ ->
            val enteredInterval = binding.etRepeatInterval.text?.toString()?.toLongOrNull()
                ?.coerceIn(50L, 1_000L) ?: 100L
            repeatIntervals[lastSelectedMode] = enteredInterval
            val selectedMode = selectedModeFromUi()
            binding.etRepeatInterval.setText((repeatIntervals[selectedMode] ?: 100L).toString())
            lastSelectedMode = selectedMode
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
            Toast.makeText(this, "Floating HUD & Marker T1/T2/T3 aktif", Toast.LENGTH_SHORT).show()
        }

        binding.btnEmergencyStopMain.setOnClickListener {
            TimesyncAccessibilityService.instance?.stopAutomation("STOP DARI MAIN UI")
            stopService(Intent(this, OverlayHudService::class.java))
            Toast.makeText(this, "Semua otomatisasi dihentikan & overlay ditutup", Toast.LENGTH_SHORT).show()
        }
    }

    private fun collectConfigFromUi(): TimesyncConfig {
        val current = prefsManager.loadConfig()
        val mode = selectedModeFromUi()
        val interval = (binding.etRepeatInterval.text?.toString()?.toLongOrNull() ?: 100L)
            .coerceIn(50L, 1_000L)
        repeatIntervals[mode] = interval

        return current.copy(
            mode = mode,
            repeatIntervalMs = interval,
            mode1RepeatIntervalMs = repeatIntervals[WarMode.MODE_1] ?: current.mode1RepeatIntervalMs,
            mode2RepeatIntervalMs = repeatIntervals[WarMode.MODE_2] ?: current.mode2RepeatIntervalMs,
            mode3RepeatIntervalMs = repeatIntervals[WarMode.MODE_3] ?: current.mode3RepeatIntervalMs,
            targetTimeText = binding.etTargetTime.text?.toString()?.trim().orEmpty().ifEmpty { "12:00:00:000" },
            clockOffsetMs = TimeSyncManager.lockedOffsetMs,
            t1CorrectionMs = binding.etT1Correction.text?.toString()?.toLongOrNull() ?: -35L,
            t1ToT2DelayMs = binding.etT1ToT2Delay.text?.toString()?.toLongOrNull() ?: 120L,
            repeatIntervalMs = (binding.etRepeatInterval.text?.toString()?.toLongOrNull() ?: 100L).coerceIn(50L, 1_000L),
            puzzleEnabled = binding.cbShopeePuzzle.isChecked,
            autoStopOnPayment = true
        )
    }

    private fun selectedModeFromUi(): WarMode = when {
        binding.chipMode2.isChecked -> WarMode.MODE_2
        binding.chipMode3.isChecked -> WarMode.MODE_3
        else -> WarMode.MODE_1
    }

    private fun updateModeHints() {
        binding.tvAppModeHint.text = when {
            binding.chipMode1.isChecked ->
                "Mode 1: T1 satu kali pada waktu target."
            binding.chipMode2.isChecked ->
                "Mode 2: T1 satu kali, lalu T2 berulang setelah jeda."
            else ->
                "Mode 3: T1 satu kali, lalu T2 dan T3 bergantian."
        }


    }

    private fun updateOffsetBadges(offsetMs: Long) {
        if (!TimeSyncManager.isSyncReady) {
            binding.tvSyncBadge.text = "BELUM SINKRON • NTP QUORUM"
            binding.tvOffsetDetail.text = "Tekan Sync NTP QUORUM sebelum ARM. Pembanding manual: time.is/id/Indonesia."
            return
        }
        val formatted = formatOffset(offsetMs)
        binding.tvSyncBadge.text = "NTP QUORUM • WIB • OFFSET $formatted"
        binding.tvOffsetDetail.text =
            "NTP RTT terbaik: ${TimeSyncManager.lastRoundTripMs} ms • Jadwal memakai monotonic clock. Pembanding: time.is/id/Indonesia."
    }

    private fun formatOffset(offsetMs: Long): String =
        if (offsetMs >= 0) "+${offsetMs} ms" else "${offsetMs} ms"

    private fun refreshCoordinateLabel() {
        val cfg = prefsManager.loadConfig()
        binding.tvCoordinatesStatus.text =
            "Koordinat T1: (${cfg.t1X}, ${cfg.t1Y}) • T2: (${cfg.t2X}, ${cfg.t2Y}) • T3: (${cfg.t3X}, ${cfg.t3Y})"
    }
}
