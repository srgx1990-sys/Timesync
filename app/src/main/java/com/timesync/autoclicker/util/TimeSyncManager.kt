package com.timesync.autoclicker.util

import android.os.SystemClock
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** Shared WIB clock. NTP quorum uses independent pool, Google, Cloudflare, Microsoft, and NIST sources; time.is remains the comparison reference. */
object TimeSyncManager {
    const val COMPARISON_REFERENCE_URL = "https://time.is/id/Indonesia"
    private val ntpHosts = listOf("id.pool.ntp.org", "time.google.com", "time.cloudflare.com", "time.windows.com", "time.nist.gov")
    private const val NTP_PORT = 123
    private const val PACKET_SIZE = 48
    private const val NTP_EPOCH_OFFSET_SECONDS = 2_208_988_800L
    private const val MAX_ACCEPTED_RTT_MS = 2_000L
    private const val MAX_OFFSET_SPREAD_MS = 100L
    private const val MAX_GNSS_FIX_AGE_MS = 30_000L
    private const val MAX_NTP_GNSS_OFFSET_DELTA_MS = 500L
    private const val MAX_SYNC_AGE_MS = 15L * 60L * 1_000L
    private val wibZone = TimeZone.getTimeZone("Asia/Jakarta")

    private data class Sample(val offsetMs: Long, val roundTripMs: Long, val networkDelayMs: Long)
    private data class Probe(val host: String, val sample: Sample?, val error: String?)

    @Volatile private var baseServerEpochMs = System.currentTimeMillis()
    @Volatile private var baseElapsedRealtimeMs = SystemClock.elapsedRealtime()

    @Volatile var lockedOffsetMs: Long = 0L
        private set
    @Volatile var lastRoundTripMs: Long = -1L
        private set
    @Volatile private var syncReadyFlag: Boolean = false
    @Volatile private var lastSuccessfulSyncElapsedMs: Long = 0L
    @Volatile private var warTimeLocked: Boolean = false

    /** True while a WAR session owns an immutable NTP offset/time anchor. */
    val isWarTimeLocked: Boolean
        get() = warTimeLocked

    /**
     * Freeze the current NTP-derived clock before calculating the WAR deadline.
     * A new sync is rejected until the session ends.
     */
    @Synchronized
    fun beginWarTimeLock(): Boolean {
        if (!isSyncReady || warTimeLocked) return false
        warTimeLocked = true
        return true
    }

    @Synchronized
    fun endWarTimeLock() {
        warTimeLocked = false
    }

    /** A successful sync expires after 15 minutes; stale offsets cannot arm WAR. */
    val isSyncReady: Boolean
        get() {
            if (syncReadyFlag &&
                SystemClock.elapsedRealtime() - lastSuccessfulSyncElapsedMs > MAX_SYNC_AGE_MS
            ) {
                syncReadyFlag = false
            }
            return syncReadyFlag
        }

    fun initializeWithOffset(@Suppress("UNUSED_PARAMETER") savedOffsetMs: Long) {
        // Never trust a persisted offset after process/device restart.
        syncReadyFlag = false
        lastSuccessfulSyncElapsedMs = 0L
        warTimeLocked = false
        lockedOffsetMs = 0L
        lastRoundTripMs = -1L
        baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
        baseServerEpochMs = System.currentTimeMillis()
    }

    fun currentWibEpochMs(): Long =
        baseServerEpochMs + (SystemClock.elapsedRealtime() - baseElapsedRealtimeMs)

    fun formatWib(epochMs: Long = currentWibEpochMs()): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply { timeZone = wibZone }.format(epochMs)

    fun computeTargetEpochMs(targetTimeText: String, correctionMs: Long): Long {
        val parts = targetTimeText.trim().split(":")
        require(parts.size == 4) { "Format jam harus HH:mm:ss:SSS" }
        val values = parts.map { it.toIntOrNull() ?: throw IllegalArgumentException("Format jam tidak valid") }
        val (hour, minute, second, millis) = values
        require(hour in 0..23 && minute in 0..59 && second in 0..59 && millis in 0..999) {
            "Jam harus berada dalam rentang HH 00-23, mm/ss 00-59, dan SSS 000-999"
        }
        val nowWib = currentWibEpochMs()
        val cal = Calendar.getInstance(wibZone).apply {
            timeInMillis = nowWib
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, millis)
        }
        // Never let a slightly-past target become an immediate unplanned WAR.
        // Apply calibration first, then roll forward if the corrected instant has passed.
        var targetEpochMs = cal.timeInMillis + correctionMs
        if (targetEpochMs <= nowWib) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
            targetEpochMs = cal.timeInMillis + correctionMs
        }
        return targetEpochMs
    }

     suspend fun syncWithNtpQuorum(context: Context? = null): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            check(!isWarTimeLocked) {
                "SYNC DITOLAK • WAKTU SEDANG DIKUNCI SELAMA WAR"
            }
            // Query independent providers. Retries improve resilience but do not
            // count as independent votes: quorum is based on distinct provider hosts.
            val probes = ntpHosts.map { queryNtp(it) }.toMutableList()
            val respondingHosts = probes.filter { it.sample != null }.map { it.host }.distinct()
            respondingHosts.forEach { host -> probes += queryNtp(host) }

            val validProbes = probes.filter {
                it.sample?.roundTripMs in 0L..MAX_ACCEPTED_RTT_MS
            }
            val independentHosts = validProbes.map { it.host }.distinct()
            if (independentHosts.size < 4) {
                val details = probes.filter { it.sample == null }
                    .joinToString("; ") { "${it.host}: ${it.error ?: "tidak merespons"}" }
                throw IllegalStateException(
                    "Quorum waktu gagal: hanya ${independentHosts.size}/5 sumber independen valid. " +
                        details.ifBlank { "Perlu minimal 4 sumber waktu yang berbeda." }
                )
            }

            // Median within each provider, then median across providers prevents
            // retries from one fast server dominating the consensus.
            val offsets = validProbes.groupBy { it.host }.mapValues { (_, providerSamples) ->
                val values = providerSamples.mapNotNull { it.sample?.offsetMs }.sorted()
                if (values.size % 2 == 0) {
                    (values[values.size / 2 - 1] + values[values.size / 2]) / 2L
                } else values[values.size / 2]
            }.values.sorted()
            if ((offsets.last() - offsets.first()) > MAX_OFFSET_SPREAD_MS) {
                throw IllegalStateException(
                    "Sumber waktu berbeda ${offsets.last() - offsets.first()} ms (batas ${MAX_OFFSET_SPREAD_MS} ms). " +
                        "Sinkronisasi ditolak agar jadwal WAR tidak berisiko."
                )
            }
            val median = if (offsets.size % 2 == 0) {
                (offsets[offsets.size / 2 - 1] + offsets[offsets.size / 2]) / 2L
            } else offsets[offsets.size / 2]
            if (abs(median) > 60_000L) {
                throw IllegalStateException("Selisih jam perangkat terlalu besar (${median} ms). Periksa jam sistem perangkat.")
            }
            // Optional independent GNSS cross-check. NTP remains usable when
            // location permission is absent or a fresh GPS fix is unavailable.
            val gnssOffset = context?.let { readFreshGnssOffsetMs(it) }
            if (gnssOffset != null && abs(gnssOffset - median) > MAX_NTP_GNSS_OFFSET_DELTA_MS) {
                throw IllegalStateException(
                    "Waktu NTP dan GNSS berbeda ${abs(gnssOffset - median)} ms " +
                        "(batas ${MAX_NTP_GNSS_OFFSET_DELTA_MS} ms). Sinkronisasi ditolak."
                )
            }

            // Commit atomically with beginWarTimeLock(): a sync that started
            // before WAR must never overwrite the frozen session clock afterward.
            synchronized(this@TimeSyncManager) {
                check(!warTimeLocked) {
                    "HASIL SYNC DIABAIKAN • WAR SUDAH MENGUNCI WAKTU"
                }
                lockedOffsetMs = median
                lastRoundTripMs = validProbes.mapNotNull { it.sample?.roundTripMs }.minOrNull() ?: -1L
                baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
                baseServerEpochMs = System.currentTimeMillis() + median
                lastSuccessfulSyncElapsedMs = SystemClock.elapsedRealtime()
                syncReadyFlag = true
            }
            median
        }
    }

    private fun readFreshGnssOffsetMs(context: Context): Long? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return null

        return runCatching {
            val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val fix = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: return null
            val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
            val fixElapsedNs = fix.elapsedRealtimeNanos
            if (fixElapsedNs <= 0L || nowElapsedNs < fixElapsedNs) return null
            val ageMs = (nowElapsedNs - fixElapsedNs) / 1_000_000L
            if (ageMs > MAX_GNSS_FIX_AGE_MS || fix.time <= 0L) return null
            val projectedGnssEpochMs = fix.time + ageMs
            projectedGnssEpochMs - System.currentTimeMillis()
        }.getOrNull()
    }

    private fun queryNtp(host: String): Probe {
        val result = runCatching {
            val address = InetAddress.getByName(host)
            val request = ByteArray(PACKET_SIZE)
            request[0] = 0x23 // LI=0, VN=4, client mode

            DatagramSocket().use { socket ->
                socket.soTimeout = 1_800
                val t1Wall = System.currentTimeMillis()
                val t1Mono = SystemClock.elapsedRealtime()
                writeTimestamp(request, 40, t1Wall)
                socket.send(DatagramPacket(request, request.size, address, NTP_PORT))
                val response = ByteArray(PACKET_SIZE)
                val responsePacket = DatagramPacket(response, response.size)
                socket.receive(responsePacket)
                require(responsePacket.length >= PACKET_SIZE) { "Paket NTP terlalu pendek dari $host" }
                val rtt = (SystemClock.elapsedRealtime() - t1Mono).coerceAtLeast(0L)
                require((0 until 8).all { response[24 + it] == request[40 + it] }) {
                    "Originate timestamp NTP tidak cocok dari $host"
                }
                // Derive receive wall time from monotonic RTT to avoid wall-clock jumps.
                val t4Wall = t1Wall + rtt
                val mode = response[0].toInt() and 0x7
                val leapIndicator = (response[0].toInt() ushr 6) and 0x3
                val stratum = response[1].toInt() and 0xff
                require(leapIndicator != 3) { "Server NTP belum tersinkron dari $host" }
                require(mode == 4 || mode == 5) { "Mode NTP tidak valid dari $host" }
                require(stratum in 1..15) { "Stratum NTP tidak valid dari $host" }
                val t2 = readTimestamp(response, 32)
                val t3 = readTimestamp(response, 40)
                require(t2 > 0L && t3 >= t2) { "Timestamp NTP tidak valid dari $host" }
                val serverProcessing = t3 - t2
                val networkDelay = (rtt - serverProcessing).coerceAtLeast(0L)
                val offset = ((t2 - t1Wall) + (t3 - t4Wall)) / 2L
                Sample(offset, rtt, networkDelay)
            }
        }
        return result.fold(
            onSuccess = { Probe(host, it, null) },
            onFailure = { Probe(host, null, it.message ?: it.javaClass.simpleName) }
        )
    }

    private fun readTimestamp(packet: ByteArray, offset: Int): Long {
        val seconds = ((packet[offset].toLong() and 0xffL) shl 24) or
            ((packet[offset + 1].toLong() and 0xffL) shl 16) or
            ((packet[offset + 2].toLong() and 0xffL) shl 8) or
            (packet[offset + 3].toLong() and 0xffL)
        val fraction = ((packet[offset + 4].toLong() and 0xffL) shl 24) or
            ((packet[offset + 5].toLong() and 0xffL) shl 16) or
            ((packet[offset + 6].toLong() and 0xffL) shl 8) or
            (packet[offset + 7].toLong() and 0xffL)
        return (seconds - NTP_EPOCH_OFFSET_SECONDS) * 1_000L + ((fraction * 1_000L) ushr 32)
    }

    private fun writeTimestamp(packet: ByteArray, offset: Int, epochMs: Long) {
        val seconds = epochMs / 1_000L + NTP_EPOCH_OFFSET_SECONDS
        val fraction = ((epochMs % 1_000L) * 0x1_0000_0000L) / 1_000L
        packet[offset] = (seconds ushr 24).toByte()
        packet[offset + 1] = (seconds ushr 16).toByte()
        packet[offset + 2] = (seconds ushr 8).toByte()
        packet[offset + 3] = seconds.toByte()
        packet[offset + 4] = (fraction ushr 24).toByte()
        packet[offset + 5] = (fraction ushr 16).toByte()
        packet[offset + 6] = (fraction ushr 8).toByte()
        packet[offset + 7] = fraction.toByte()
    }
}
