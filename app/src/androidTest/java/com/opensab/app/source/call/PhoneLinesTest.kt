package com.opensab.app.source.call

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.opensab.domain.call.LineState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Needs a phone with a SIM and no call. */
@SdkSuppress(minSdkVersion = 31)
class PhoneLinesTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun allow() =
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_PHONE_STATE)

    /** The calls are followed from a background thread, where some versions refuse to make a listener. */
    @Test
    fun theLinesAreToldToABackgroundThread() {
        assumeTrue(context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY))
        val calls = AndroidPhoneCalls(context)
        assumeTrue(calls.linesNow() != null)
        val told = runBlocking(Dispatchers.Default) { withTimeout(5_000) { calls.lines.first() } }
        assertEquals(LineState.IDLE, told?.device)
        assertEquals(calls.linesNow(), told)
    }
}
