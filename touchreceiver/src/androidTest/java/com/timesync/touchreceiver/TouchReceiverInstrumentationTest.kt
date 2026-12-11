package com.timesync.touchreceiver

import android.app.UiAutomation
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Three isolated checks:
 * 1) Accessibility service is enabled and actually connects.
 * 2) The diagnostic raw-center gesture reaches the independent receiver.
 * 3) The saved-T1 path reaches the independent receiver.
 *
 * UiAutomation is created with FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES.
 * We deliberately avoid UiDevice because its factory accepts Instrumentation
 * and internally requests the default (service-suppressing) UiAutomation.
 */
class TouchReceiverInstrumentationTest {
    private val serviceComponent =
        "com.timesync.autoclicker/com.timesync.autoclicker.service.TimesyncAccessibilityService"

    private fun diagnosticAutomation(): UiAutomation {
        return InstrumentationRegistry.getInstrumentation().getUiAutomation(
            UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        )
    }

    private fun shell(automation: UiAutomation, command: String): String {
        val descriptor = automation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader()
            .use { it.readText() }
    }

    private fun findNode(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        if (predicate(node)) return node
        for (index in 0 until node.childCount) {
            val match = findNode(node.getChild(index), predicate)
            if (match != null) return match
        }
        return null
    }

    private fun waitForNode(
        automation: UiAutomation,
        timeoutMs: Long,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val match = findNode(automation.rootInActiveWindow, predicate)
            if (match != null) return match
            SystemClock.sleep(200L)
        }
        return null
    }

    private fun tapPoint(
        automation: UiAutomation,
        x: Float,
        y: Float,
        stage: String
    ) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val up = MotionEvent.obtain(
            downTime, downTime + 80L, MotionEvent.ACTION_UP, x, y, 0
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }

        try {
            assertTrue("$stage: UiAutomation rejected ACTION_DOWN injection",
                automation.injectInputEvent(down, true))
            assertTrue("$stage: UiAutomation rejected ACTION_UP injection",
                automation.injectInputEvent(up, true))
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun tapNode(automation: UiAutomation, node: AccessibilityNodeInfo, stage: String) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        assertTrue("$stage: target node has empty screen bounds: $bounds", !bounds.isEmpty)
        tapPoint(automation, bounds.exactCenterX(), bounds.exactCenterY(), stage)
    }

    private fun prepareDiagnosticActivity(automation: UiAutomation) {
        shell(
            automation,
            "settings put secure enabled_accessibility_services $serviceComponent"
        )
        shell(automation, "settings put secure accessibility_enabled 1")

        val enabled = shell(
            automation,
            "settings get secure enabled_accessibility_services"
        )
        assertTrue(
            "AccessibilityService is not present in enabled_accessibility_services: $enabled",
            enabled.contains(serviceComponent)
        )

        shell(
            automation,
            "am start -W -n com.timesync.autoclicker/.TouchDiagnosticActivity"
        )

        // This status is published only from onServiceConnected().
        val ready = waitForNode(automation, 15_000L) { node ->
            node.text?.toString()?.contains("ENGINE: ENGINE SIAP") == true
        }
        assertTrue(
            "AccessibilityService was enabled in settings but did not connect",
            ready != null
        )
    }

    private data class TouchObservation(
        val rawX: Float,
        val rawY: Float,
        val downCount: Int,
        val upCount: Int,
        val eventCount: Int
    )

    private fun awaitReceiverTouch(
        automation: UiAutomation,
        stage: String
    ): TouchObservation {
        val received = waitForNode(automation, 10_000L) { node ->
            node.contentDescription?.toString()?.contains("last=ACTION_UP") == true
        }
        assertTrue("$stage: Touch Receiver did not record ACTION_UP", received != null)

        val description = received!!.contentDescription.toString()
        fun value(pattern: String): Float? =
            Regex(pattern).find(description)?.groupValues?.get(1)?.toFloatOrNull()

        val eventCount = Regex("events=(\\d+)")
            .find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val downCount = Regex("down=(\\d+)")
            .find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val upCount = Regex("up=(\\d+)")
            .find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val rawX = value("rawX=([0-9.]+)")
        val rawY = value("rawY=([0-9.]+)")

        assertTrue(
            "$stage: ACTION_DOWN/ACTION_UP missing; report=$description",
            downCount >= 1 && upCount >= 1 && eventCount >= 2
        )
        assertTrue("$stage: raw X coordinate missing; report=$description", rawX != null)
        assertTrue("$stage: raw Y coordinate missing; report=$description", rawY != null)
        return TouchObservation(rawX!!, rawY!!, downCount, upCount, eventCount)
    }

    private fun tapDiagnosticButton(
        automation: UiAutomation,
        buttonText: String,
        stage: String
    ): TouchObservation {
        val button = waitForNode(automation, 5_000L) { node ->
            node.text?.toString() == buttonText
        }
        assertTrue("$stage: diagnostic button not found: $buttonText", button != null)
        tapNode(automation, button!!, stage)
        return awaitReceiverTouch(automation, stage)
    }

    @Test
    fun accessibilityService_rawCenter_and_savedT1_reachReceiver() {
        // Keep one UiAutomation session for the entire integration flow.
        // Disconnecting/recreating UiAutomation between JUnit methods can
        // unbind the app AccessibilityService on some Test Lab device images.
        val automation = diagnosticAutomation()
        prepareDiagnosticActivity(automation)

        // Save the RAW button bounds before the receiver takes focus. Reuse
        // these bounds after returning to the launcher; UiAutomation's active
        // accessibility root may lag the ActivityTaskManager focus transition.
        val rawButton = waitForNode(automation, 5_000L) { node ->
            node.text?.toString() == "UJI RAW • TENGAH LAYAR"
        }
        assertTrue("STAGE 2 RAW CENTER: button not present initially", rawButton != null)
        val rawBounds = Rect()
        rawButton!!.getBoundsInScreen(rawBounds)
        assertTrue("STAGE 2 RAW CENTER: invalid saved button bounds $rawBounds", !rawBounds.isEmpty)

        // First prove the actual saved-T1 route end-to-end.
        val t1Touch = tapDiagnosticButton(
            automation,
            "UJI T1 • KOORDINAT TERSIMPAN",
            "STAGE 3 SAVED T1"
        )

        // Read the exact engine-resolved T1 coordinate and receiver event from
        // logcat; this avoids relying on a stale accessibility root after focus
        // returns from the independent receiver Activity.
        val t1Logs = shell(automation, "logcat -d -s TimesyncA11y:I TouchReceiver:I")
        val resolvedLine = t1Logs.lineSequence()
            .lastOrNull { it.contains("TAP_RESOLVED marker=T1") }
        assertTrue("STAGE 3 SAVED T1: engine TAP_RESOLVED log missing", resolvedLine != null)
        val resolved = Regex("actual=\\((\\d+),(\\d+)\\)").find(resolvedLine!!)
        assertTrue("STAGE 3 SAVED T1: resolved coordinate missing: $resolvedLine", resolved != null)
        val expectedX = resolved!!.groupValues[1].toFloat()
        val expectedY = resolved.groupValues[2].toFloat()
        assertTrue(
            "STAGE 3 SAVED T1: receiver X=${t1Touch.rawX} differs from engine X=$expectedX",
            abs(t1Touch.rawX - expectedX) <= 2f
        )
        assertTrue(
            "STAGE 3 SAVED T1: receiver Y=${t1Touch.rawY} differs from engine Y=$expectedY",
            abs(t1Touch.rawY - expectedY) <= 2f
        )

        // Return to the diagnostic launcher without tearing down the service.
        shell(
            automation,
            "am start -W -n com.timesync.autoclicker/.TouchDiagnosticActivity"
        )
        SystemClock.sleep(750L)
        tapPoint(
            automation,
            rawBounds.exactCenterX(),
            rawBounds.exactCenterY(),
            "STAGE 2 RAW CENTER"
        )
        val rawTouch = awaitReceiverTouch(automation, "STAGE 2 RAW CENTER")
        val rawLogs = shell(automation, "logcat -d -s TimesyncA11y:I TouchReceiver:I")
        val rawResolvedLine = rawLogs.lineSequence()
            .lastOrNull { it.contains("TAP_RESOLVED marker=DIAG") }
        assertTrue("STAGE 2 RAW CENTER: engine TAP_RESOLVED log missing", rawResolvedLine != null)
        val rawResolved = Regex("actual=\\((\\d+),(\\d+)\\)").find(rawResolvedLine!!)
        assertTrue("STAGE 2 RAW CENTER: resolved coordinate missing: $rawResolvedLine", rawResolved != null)
        val centerX = rawResolved!!.groupValues[1].toFloat()
        val centerY = rawResolved.groupValues[2].toFloat()
        assertTrue(
            "STAGE 2 RAW CENTER: receiver X=${rawTouch.rawX} differs from engine X=$centerX",
            abs(rawTouch.rawX - centerX) <= 2f
        )
        assertTrue(
            "STAGE 2 RAW CENTER: receiver Y=${rawTouch.rawY} differs from engine Y=$centerY",
            abs(rawTouch.rawY - centerY) <= 2f
        )
    }
}
