package com.timesync.touchreceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TouchReceiverActivityTest {
    @Test
    fun receiverLaunchesWithOneFullScreenCaptureSurface() {
        val activity = Robolectric.buildActivity(TouchReceiverActivity::class.java)
            .setup()
            .get()

        val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
        assertNotNull(content)
        assertEquals(1, content.childCount)
        assertNotNull(content.getChildAt(0))
    }
}
