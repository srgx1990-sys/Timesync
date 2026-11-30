package com.timesync.autoclicker.model

enum class TargetApp(val displayName: String, val packageName: String, val singleTargetDefault: Boolean) {
    SHOPEE_LITE("Shopee Lite", "com.shopee.lite.id", true),
    SHOPEE("Shopee", "com.shopee.id", false),
    TOKOPEDIA("Tokopedia", "com.tokopedia.tkpd", false)
}

enum class RunMode {
    WAR,
    GOTCHA
}

data class TimesyncConfig(
    val targetApp: TargetApp = TargetApp.SHOPEE_LITE,
    val runMode: RunMode = RunMode.WAR,
    val targetTimeText: String = "12:00:00:000",
    val clockOffsetMs: Long = 0L,
    val t1CorrectionMs: Long = -35L,
    val t1ToT2DelayMs: Long = 120L,
    val repeatIntervalMs: Long = 100L,
    val gotchaMaxMinutes: Int = 10,
    val puzzleEnabled: Boolean = true,
    val autoStopOnPayment: Boolean = true,
    val t1X: Int = 540,
    val t1Y: Int = 1850,
    val t2X: Int = 820,
    val t2Y: Int = 2100,
    val puzzleStartX: Int = 240,
    val puzzleEndX: Int = 780,
    val puzzleY: Int = 1280
)
