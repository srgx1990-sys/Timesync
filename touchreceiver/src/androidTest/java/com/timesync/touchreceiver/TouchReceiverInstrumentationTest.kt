package com.timesync.touchreceiver

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TouchReceiverInstrumentationTest {
    @Test
    fun physicalUiTapProducesDownAndUpEvents() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = instrumentation.targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: error("Touch Receiver launcher activity not found")
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)

        assertTrue("Receiver did not become ready", device.wait(Until.hasObject(By.desc("events=0;last=none")), 5_000))
        device.click(device.displayWidth / 2, device.displayHeight / 2)
        val received = device.wait(Until.hasObject(By.descContains("events=2;last=ACTION_UP")), 3_000)
        assertTrue("Receiver did not record ACTION_DOWN and ACTION_UP", received)
    }
}
