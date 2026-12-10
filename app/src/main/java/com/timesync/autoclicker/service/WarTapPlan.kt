package com.timesync.autoclicker.service

/**
 * Defines the one-time WAR opening tap and its optional follow-up target.
 * A single-target profile has no T2 continuation.
 */
internal data class WarTapPlan(
    val initialMarker: String,
    val followUpMarker: String?
) {
    companion object {
        fun forTarget(singleTargetDefault: Boolean): WarTapPlan =
            if (singleTargetDefault) WarTapPlan(initialMarker = "T1", followUpMarker = null)
            else WarTapPlan(initialMarker = "T1", followUpMarker = "T2")

        fun normalizedT1ToT2Delay(delayMs: Long): Long = delayMs.coerceAtLeast(30L)

        fun normalizedRepeatInterval(intervalMs: Long): Long = intervalMs.coerceIn(50L, 1_000L)
    }
}
