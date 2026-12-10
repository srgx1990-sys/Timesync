package com.timesync.autoclicker.engine

import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.random.Random

/**
 * Mesin pemindaian ringan lokal & generator gestur manusiawi untuk Mode Puzzle Shopee.
 */
object PuzzleSolverEngine {

    data class PuzzleScanResult(
        val detected: Boolean,
        val confidenceHigh: Boolean,
        val startX: Float = 0f,
        val startY: Float = 0f,
        val endX: Float = 0f,
        val endY: Float = 0f,
        val reason: String = ""
    )

    // Hindari kata generik seperti "verifikasi" atau "keamanan" yang
    // dapat muncul pada halaman akun/checkout biasa.
    private val puzzleKeywords = listOf(
        "geser untuk memverifikasi", "slide to verify",
        "verifikasi keamanan", "security verification",
        "puzzle", "teka-teki", "captcha",
        "geser untuk melanjutkan", "complete the puzzle"
    )

    fun scanWindowForPuzzle(
        rootNode: AccessibilityNodeInfo?,
        fallbackStartX: Float,
        fallbackEndX: Float,
        fallbackY: Float
    ): PuzzleScanResult {
        if (rootNode == null) {
            return PuzzleScanResult(detected = false, confidenceHigh = false)
        }

        var foundPuzzleKeyword = false
        var sliderNodeBounds: Rect? = null
        var trackContainerBounds: Rect? = null
        var complexCaptchaDetected = false

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14) return
            val text = (node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")
            val lower = text.lowercase()
            val viewId = (node.viewIdResourceName ?: "").lowercase()

            if (lower.contains("pilih semua") || lower.contains("select all") || lower.contains("putar") || lower.contains("rotate")) {
                complexCaptchaDetected = true
            }

            if (puzzleKeywords.any { lower.contains(it) || viewId.contains(it) }) {
                foundPuzzleKeyword = true
            }

            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                if (viewId.contains("slider") || viewId.contains("seek") || lower.contains("geser ke kanan")) {
                    if (rect.width() in 60..220 && rect.height() in 60..220) {
                        sliderNodeBounds = rect
                    } else if (rect.width() > 350 && rect.height() in 60..240) {
                        trackContainerBounds = rect
                    }
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try {
                    traverse(child, depth + 1)
                } finally {
                    child.recycle()
                }
            }
        }

        traverse(rootNode, 0)

        if (!foundPuzzleKeyword && sliderNodeBounds == null) {
            return PuzzleScanResult(detected = false, confidenceHigh = false)
        }

        if (complexCaptchaDetected) {
            return PuzzleScanResult(
                detected = true,
                confidenceHigh = false,
                reason = "Captcha non-slider / terlalu rumit"
            )
        }

        val sBounds = sliderNodeBounds
        val tBounds = trackContainerBounds

        return if (sBounds != null && tBounds != null && tBounds.width() > sBounds.width()) {
            val startX = sBounds.centerX().toFloat()
            val startY = sBounds.centerY().toFloat()
            // Estimasi jarak geser dinamis pada track dengan sedikit variasi manusiawi
            val travelRatio = Random.nextDouble(0.58, 0.84).toFloat()
            val endX = (tBounds.left + tBounds.width() * travelRatio).coerceAtMost(tBounds.right - 30f)
            val endY = startY + Random.nextInt(-6, 7)

            PuzzleScanResult(
                detected = true,
                confidenceHigh = true,
                startX = startX,
                startY = startY,
                endX = endX,
                endY = endY,
                reason = "Slider track terdeteksi"
            )
        } else if (foundPuzzleKeyword && fallbackEndX > fallbackStartX) {
            // Gunakan koordinat kalibrasi fallback jika keyword verifikasi muncul namun node spesifik tersembunyi
            val jitterY = Random.nextInt(-5, 6).toFloat()
            PuzzleScanResult(
                detected = true,
                confidenceHigh = true,
                startX = fallbackStartX,
                startY = fallbackY + jitterY,
                endX = fallbackEndX + Random.nextInt(-18, 19),
                endY = fallbackY + jitterY + Random.nextInt(-4, 5),
                reason = "Jendela verifikasi terdeteksi (jalur terkalibrasi)"
            )
        } else {
            PuzzleScanResult(
                detected = true,
                confidenceHigh = false,
                reason = "Pola slider gagal dikenali secara akurat"
            )
        }
    }

    /**
     * Membangun lintasan kurva Bezier menyerupai gerakan tangan manusia.
     */
    fun buildHumanSwipePath(startX: Float, startY: Float, endX: Float, endY: Float): Path {
        val path = Path()
        path.moveTo(startX, startY)
        val midX = (startX + endX) / 2f + Random.nextInt(-15, 16)
        val midY = (startY + endY) / 2f + Random.nextInt(-14, 15)
        path.quadTo(midX, midY, endX, endY)
        return path
    }

    /**
     * Menghasilkan jeda dinamis 100–300 ms dan total durasi alur 300–500 ms.
     */
    fun generateHumanTimings(): Pair<Long, Long> {
        val preDelayMs = Random.nextLong(100L, 301L)
        val swipeDurationMs = Random.nextLong(300L, 501L)
        return preDelayMs to swipeDurationMs
    }
}
