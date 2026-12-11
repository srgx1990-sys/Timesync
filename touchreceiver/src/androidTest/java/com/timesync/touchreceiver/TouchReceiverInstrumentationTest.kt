package com.timesync.touchreceiver

import androidx.test.platform.app.InstrumentationRegistry
import android.app.UiAutomation
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Three isolated checks:
 * 1) Accessibility service is enabled and actually connects.
 * 2) The diagnostic raw-center gesture reaches the independent receiver.
 * 3) The saved-T1 path (PrefsManager -> marker resolver -> dispatchGesture)
 *    reaches the independent receiver.
 *
 * Firebase uses a clean device, so stage 3 validates the stored/default T1
 * coordinate path, not the user's separately saved Xiaomi-device coordinate.
 */
class TouchReceiverInstrumentationTest {
    /**
     * UiAutomation suppresses other accessibility services by default.
     * Timesync itself is the service under test, so explicitly keep it enabled.
     */
    private fun diagnosticDevice(): UiDevice {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(
            UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        )
        return UiDevice.getInstance(automation)
    }

    private val serviceComponent =
        "com.timesync.autoclicker/com.timesync.autoclicker.service.TimesyncAccessibilityService"

    private fun prepareDiagnosticActivity(device: UiDevice) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext

        // Test Lab starts clean. Enable the service using shell identity, then
        // verify the setting before waiting for the framework connection.
        device.executeShellCommand(
            "settings put secure enabled_accessibility_services $serviceComponent"
        )
        device.executeShellCommand("settings put secure accessibility_enabled 1")
        val enabled = device.executeShellCommand(
            "settings get secure enabled_accessibility_services"
        )
        assertTrue(
            "AccessibilityService is not present in enabled_accessibility_services: $enabled",
            enabled.contains(serviceComponent)
        )

        device.executeShellCommand(
            "am start -W -n com.timesync.autoclicker/.TouchDiagnosticActivity"
        )

        // This status is published only from onServiceConnected(), not merely
        // because the secure setting contains the component name.
        assertTrue(
            "AccessibilityService was enabled in settings but did not connect",
            device.wait(Until.hasObject(By.textContains("ENGINE: ENGINE SIAP")), 12_000)
        )
    }

    private fun tapDiagnosticButton(device: UiDevice, buttonText: String, stage: String) {
        val button = device.wait(Until.findObject(By.text(buttonText)), 5_000)
        assertTrue("$stage: diagnostic button not found: $buttonText", button != null)
        button!!.click()

        val received = device.wait(
            Until.hasObject(By.descContains("last=ACTION_UP")),
            8_000
        )
        assertTrue("$stage: Touch Receiver did not record ACTION_UP", received)
        val description = device.findObject(By.descContains("last=ACTION_UP")).contentDescription
        val eventCount = Regex("events=(\\d+)")
            .find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("$stage: expected ACTION_DOWN and ACTION_UP; report=$description", eventCount >= 2)
    }

    @Test
    fun stage1_accessibilityServiceIsEnabledAndConnected() {
        val device = diagnosticDevice()
        prepareDiagnosticActivity(device)
    }

    @Test
    fun stage2_rawCenterDispatchGestureReachesReceiver() {
        val device = diagnosticDevice()
        prepareDiagnosticActivity(device)
        tapDiagnosticButton(device, "UJI RAW • TENGAH LAYAR", "STAGE 2 RAW CENTER")
    }

    @Test
    fun stage3_savedT1CoordinateDispatchGestureReachesReceiver() {
        val device = diagnosticDevice()
        prepareDiagnosticActivity(device)
        tapDiagnosticButton(device, "UJI T1 • KOORDINAT TERSIMPAN", "STAGE 3 SAVED T1")
    }
}
