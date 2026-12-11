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

    private fun tapNode(automation: UiAutomation, node: AccessibilityNodeInfo, stage: String) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        assertTrue("$stage: target node has empty screen bounds: $bounds", !bounds.isEmpty)

        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val upTime = downTime + 80L
        val up = MotionEvent.obtain(
            downTime, upTime, MotionEvent.ACTION_UP, x, y, 0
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

    private fun tapDiagnosticButton(
        automation: UiAutomation,
        buttonText: String,
        stage: String
    ) {
        val button = waitForNode(automation, 5_000L) { node ->
            node.text?.toString() == buttonText
        }
        assertTrue("$stage: diagnostic button not found: $buttonText", button != null)
        tapNode(automation, button!!, stage)

        val received = waitForNode(automation, 10_000L) { node ->
            node.contentDescription?.toString()?.contains("last=ACTION_UP") == true
        }
        assertTrue("$stage: Touch Receiver did not record ACTION_UP", received != null)

        val description = received!!.contentDescription.toString()
        val eventCount = Regex("events=(\\d+)")
            .find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue(
            "$stage: expected ACTION_DOWN and ACTION_UP; report=$description",
            eventCount >= 2
        )
    }

    @Test
    fun accessibilityService_rawCenter_and_savedT1_reachReceiver() {
        // Keep one UiAutomation session for the entire integration flow.
        // Disconnecting/recreating UiAutomation between JUnit methods can
        // unbind the app AccessibilityService on some Test Lab device images.
        val automation = diagnosticAutomation()
        prepareDiagnosticActivity(automation)

        // First prove the actual saved-T1 route end-to-end.
        tapDiagnosticButton(
            automation,
            "UJI T1 • KOORDINAT TERSIMPAN",
            "STAGE 3 SAVED T1"
        )

        // Return to the diagnostic launcher without tearing down the service
        // or creating a second UiAutomation session.
        shell(
            automation,
            "am start -W -n com.timesync.autoclicker/.TouchDiagnosticActivity"
        )
        val rawButton = waitForNode(automation, 5_000L) { node ->
            node.text?.toString() == "UJI RAW • TENGAH LAYAR"
        }
        assertTrue("STAGE 2 RAW CENTER: diagnostic activity did not return", rawButton != null)

        tapDiagnosticButton(
            automation,
            "UJI RAW • TENGAH LAYAR",
            "STAGE 2 RAW CENTER"
        )
    }
}
