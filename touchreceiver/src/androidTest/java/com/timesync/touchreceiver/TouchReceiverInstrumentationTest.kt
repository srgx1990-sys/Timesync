package com.timesync.touchreceiver

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchReceiverInstrumentationTest {
    @Test
    fun physicalUiTapProducesDownAndUpEvents() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = instrumentation.targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: error("Touch Receiver launcher activity not found")
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)

        assertTrue("Receiver did not become ready", device.wait(Until.hasObject(By.desc("events=0;last=none")), 5_000))
        device.click(device.displayWidth / 2, device.displayHeight / 2)
        val hasUpEvent = device.wait(Until.hasObject(By.descContains("last=ACTION_UP")), 3_000)
        assertTrue("Receiver did not record ACTION_UP", hasUpEvent)
        val description = device.findObject(By.descContains("last=ACTION_UP")).contentDescription
        val eventCount = Regex("events=(\\d+)").find(description)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("Receiver should record at least ACTION_DOWN and ACTION_UP", eventCount >= 2)
    }
}
