package com.timesync.autoclicker.model

enum class TargetApp(val displayName: String, val packageName: String, val singleTargetDefault: Boolean) {
    SHOPEE_LITE("Shopee Lite", "com.shopee.lite.id", true),
    SHOPEE("Shopee", "com.shopee.id", false),
    TOKOPEDIA("Tokopedia", "com.tokopedia.tkpd", false)
}

enum class WarMode(
    val displayName: String,
    val initialTargets: List<String>,
    val repeatingTargets: List<String>
) {
    MODE_1("Mode 1 • T1 satu kali", listOf("T1"), emptyList()),
    MODE_2("Mode 2 • T1 sekali → T2 berulang", listOf("T1"), listOf("T2")),
    MODE_3("Mode 3 • T1 sekali → T2/T3 bergantian", listOf("T1"), listOf("T2", "T3"));
}

data class TimesyncConfig(
    val mode: WarMode = WarMode.MODE_1,
    /** Legacy preference retained only to migrate existing installations. */
    @Deprecated("Use mode") val targetApp: TargetApp = TargetApp.SHOPEE_LITE,
    val targetTimeText: String = "12:00:00:000",
    val clockOffsetMs: Long = 0L,
    val t1CorrectionMs: Long = -35L,
    val t1ToT2DelayMs: Long = 120L,
    val repeatIntervalMs: Long = 100L,
    val mode1RepeatIntervalMs: Long = 100L,
    val mode2RepeatIntervalMs: Long = 100L,
    val mode3RepeatIntervalMs: Long = 100L,
    val puzzleEnabled: Boolean = true,
    val autoStopOnPayment: Boolean = true,
    val t1X: Int = 540,
    val t1Y: Int = 1850,
    val t2X: Int = 820,
    val t2Y: Int = 2100,
    val t3X: Int = 640,
    val t3Y: Int = 1900,
    val puzzleStartX: Int = 240,
    val puzzleEndX: Int = 780,
    val puzzleY: Int = 1280
)
