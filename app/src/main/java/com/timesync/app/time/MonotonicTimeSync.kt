package com.timesync.app.time

import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToLong

data class TimeSyncSnapshot(
    val clockOffsetMs: Long = 0L,
    val rttMs: Long = 0L,
    val lastSyncedElapsedMs: Long = -1L,
    val sourceUrl: String = "https://time.is/id/Jakarta",
    val isHealthy: Boolean = false,
    val isLocked: Boolean = false,
    val sampleCount: Int = 0,
    val postLockToleranceMs: Long = 5L
)

private data class SyncSample(
    val offsetMs: Long,
    val rttMs: Long,
    val monotonicNowMs: Long
)

class MonotonicTimeSync(
    private val sourceUrl: String = "https://time.is/id/Jakarta",
    private val convergenceToleranceMs: Long = 6L,
    private val requiredConsecutiveMatches: Int = 2,
    private val maxProbeAttempts: Int = 8,
    private val postLockToleranceMs: Long = 5L
) {
    private val offsetNs = AtomicLong(0L)
    private val snapshotRef = AtomicReference(
        TimeSyncSnapshot(
            sourceUrl = sourceUrl,
            postLockToleranceMs = postLockToleranceMs
        )
    )

    @Volatile
    private var lockedOffsetMs: Long? = null

    fun resetLock() {
        lockedOffsetMs = null
        val prev = snapshotRef.get()
        snapshotRef.set(
            prev.copy(
                isLocked = false,
                sampleCount = 0,
                postLockToleranceMs = postLockToleranceMs
            )
        )
    }

    /**
     * Melakukan beberapa kali probe ke time.is/id/Jakarta sampai offset konsisten
     * dalam batas `convergenceToleranceMs` (6 ms) secara beruntun sebelum dikunci.
     * Jika sudah terkunci dan dipanggil ulang, pergeseran dibatasi maksimal
     * `±postLockToleranceMs` (5 ms).
     */
    fun syncFromTimeIs(): TimeSyncSnapshot {
        val currentLocked = lockedOffsetMs
        if (currentLocked != null) {
            return applyPostLockCheck(currentLocked)
        }

        val samples = mutableListOf<SyncSample>()
        var streak = 0

        for (attempt in 1..maxProbeAttempts) {
            val sample = probeOnce()
            if (sample != null) {
                samples.add(sample)
                if (samples.size >= 2) {
                    val prev = samples[samples.size - 2]
                    val diff = abs(sample.offsetMs - prev.offsetMs)
                    if (diff <= convergenceToleranceMs) {
                        streak++
                    } else {
                        streak = 0
                    }
                }

                if (streak >= requiredConsecutiveMatches) {
                    val cluster = samples.takeLast(requiredConsecutiveMatches + 1)
                    val lockedValue = medianOffset(cluster.map { it.offsetMs })
                    val bestRtt = cluster.minOf { it.rttMs }
                    lockedOffsetMs = lockedValue
                    offsetNs.set(lockedValue * 1_000_000L)

                    val snap = TimeSyncSnapshot(
                        clockOffsetMs = lockedValue,
                        rttMs = bestRtt,
                        lastSyncedElapsedMs = sample.monotonicNowMs,
                        sourceUrl = sourceUrl,
                        isHealthy = true,
                        isLocked = true,
                        sampleCount = samples.size,
                        postLockToleranceMs = postLockToleranceMs
                    )
                    snapshotRef.set(snap)
                    return snap
                }
            }

            if (attempt < maxProbeAttempts) {
                runCatching { Thread.sleep(100L) }
            }
        }

        if (samples.isNotEmpty()) {
            val bestSample = samples.minByOrNull { it.rttMs }!!
            val fallbackOffset = medianOffset(samples.map { it.offsetMs })
            lockedOffsetMs = fallbackOffset
            offsetNs.set(fallbackOffset * 1_000_000L)

            val snap = TimeSyncSnapshot(
                clockOffsetMs = fallbackOffset,
                rttMs = bestSample.rttMs,
                lastSyncedElapsedMs = bestSample.monotonicNowMs,
                sourceUrl = sourceUrl,
                isHealthy = true,
                isLocked = true,
                sampleCount = samples.size,
                postLockToleranceMs = postLockToleranceMs
            )
            snapshotRef.set(snap)
            return snap
        }

        val degraded = snapshotRef.get().copy(
            isHealthy = false,
            isLocked = false,
            postLockToleranceMs = postLockToleranceMs
        )
        snapshotRef.set(degraded)
        return degraded
    }

    private fun applyPostLockCheck(lockedValue: Long): TimeSyncSnapshot {
        val sample = probeOnce()
        val nowMonotonicMs = SystemClock.elapsedRealtimeNanos() / 1_000_000L
        val prev = snapshotRef.get()

        if (sample == null) {
            offsetNs.set(lockedValue * 1_000_000L)
            val kept = prev.copy(
                clockOffsetMs = lockedValue,
                isHealthy = true,
                isLocked = true,
                postLockToleranceMs = postLockToleranceMs
            )
            snapshotRef.set(kept)
            return kept
        }

        val deltaFromLocked = sample.offsetMs - lockedValue
        val effectiveOffset = if (abs(deltaFromLocked) > postLockToleranceMs) {
            val clampedShift = deltaFromLocked.coerceIn(-postLockToleranceMs, postLockToleranceMs)
            val updated = lockedValue + clampedShift
            lockedOffsetMs = updated
            updated
        } else {
            lockedValue
        }

        offsetNs.set(effectiveOffset * 1_000_000L)
        val snap = TimeSyncSnapshot(
            clockOffsetMs = effectiveOffset,
            rttMs = sample.rttMs,
            lastSyncedElapsedMs = nowMonotonicMs,
            sourceUrl = sourceUrl,
            isHealthy = true,
            isLocked = true,
            sampleCount = prev.sampleCount + 1,
            postLockToleranceMs = postLockToleranceMs
        )
        snapshotRef.set(snap)
        return snap
    }

    private fun probeOnce(): SyncSample? {
        val startElapsedNs = SystemClock.elapsedRealtimeNanos()
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 2500
                readTimeout = 2500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Timesync-Android/1.0")
            }
            conn.connect()

            val serverDateHeader = conn.getHeaderField("Date")
            val endElapsedNs = SystemClock.elapsedRealtimeNanos()
            val rttMs = ((endElapsedNs - startElapsedNs) / 1_000_000L).coerceAtLeast(1L)

            val serverEpochMs = parseHttpDateToEpochMs(serverDateHeader) ?: return null
            val estimatedServerNowMs = serverEpochMs + (rttMs / 2L)
            val monotonicNowMs = endElapsedNs / 1_000_000L
            val computedOffsetMs = estimatedServerNowMs - monotonicNowMs

            SyncSample(
                offsetMs = computedOffsetMs,
                rttMs = rttMs,
                monotonicNowMs = monotonicNowMs
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun medianOffset(values: List<Long>): Long {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            ((sorted[mid - 1] + sorted[mid]) / 2.0).roundToLong()
        }
    }

    fun currentWibEpochMs(): Long {
        val nowMonotonicMs = SystemClock.elapsedRealtimeNanos() / 1_000_000L
        return nowMonotonicMs + (offsetNs.get() / 1_000_000L)
    }

    fun snapshot(): TimeSyncSnapshot = snapshotRef.get()

    fun computeNextWibTargetEpochMs(hour: Int, minute: Int, second: Int): Long {
        val wibZone = TimeZone.getTimeZone("Asia/Jakarta")
        val nowWib = currentWibEpochMs()
        val cal = Calendar.getInstance(wibZone).apply {
            timeInMillis = nowWib
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowWib) {
            cal.add(Calendar.DAY_OF_MONTH, 1)
        }
        return cal.timeInMillis
    }

    private fun parseHttpDateToEpochMs(dateHeader: String?): Long? {
        if (dateHeader.isNullOrBlank()) return null
        val parser = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.ENGLISH).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        return runCatching { parser.parse(dateHeader)?.time }.getOrNull()
    }
}
