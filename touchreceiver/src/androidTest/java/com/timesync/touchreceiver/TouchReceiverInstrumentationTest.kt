package com.timesync.touchreceiver

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchReceiverInstrumentationTest {
    private fun launchReceiver(device: UiDevice): android.content.Context {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: error("Touch Receiver launcher activity not found")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        assertTrue(
            "Receiver did not become ready",
            device.wait(Until.hasObject(By.desc("events=0;last=none")), 5_000)
        )
        return context
    }

    @Test
    fun physicalUiTapProducesDownAndUpEvents() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        launchReceiver(device)

        device.click(device.displayWidth / 2, device.displayHeight / 2)
        val hasUpEvent = device.wait(Until.hasObject(By.descContains("last=ACTION_UP")), 3_000)
        assertTrue("Receiver did not record ACTION_UP", hasUpEvent)
        val description = device.findObject(By.descContains("last=ACTION_UP")).contentDescription
        val eventCount = Regex("events=(\\d+)").find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("Receiver should record at least ACTION_DOWN and ACTION_UP", eventCount >= 2)
    }

    @Test
    fun timesyncAccessibilityServiceT1ReachesIndependentReceiver() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = launchReceiver(device)

        // Test Lab starts from a clean device. Enable only the diagnostic service
        // through the shell identity exposed by UiAutomation.
        device.executeShellCommand(
            "settings put secure enabled_accessibility_services " +
                "com.timesync.autoclicker/com.timesync.autoclicker.service.TimesyncAccessibilityService"
        )
        device.executeShellCommand("settings put secure accessibility_enabled 1")
        device.waitForIdle()

        val diagnosticIntent = Intent().setClassName(
            "com.timesync.autoclicker",
            "com.timesync.autoclicker.TouchDiagnosticActivity"
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        context.startActivity(diagnosticIntent)

        // Diagnostic Activity opens this receiver, waits 1.5 seconds, then sends
        // exactly one T1 gesture through AccessibilityService using saved defaults.
        val received = device.wait(Until.hasObject(By.descContains("last=ACTION_UP")), 8_000)
        assertTrue(
            "T1 was not received by Touch Receiver. AccessibilityService may not have connected or dispatchGesture was rejected.",
            received
        )
        val description = device.findObject(By.descContains("last=ACTION_UP")).contentDescription
        val eventCount = Regex("events=(\\d+)").find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("T1 should deliver ACTION_DOWN and ACTION_UP; receiver report: $description", eventCount >= 2)
    }
}
