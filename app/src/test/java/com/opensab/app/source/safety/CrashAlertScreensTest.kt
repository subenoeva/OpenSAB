package com.opensab.app.source.safety

import com.opensab.cluster.safety.AlertRunId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrashAlertScreensTest {

    private val run = AlertRunId("first")

    @Test
    fun aWindowCountsOnlyWhileItIsInFront() = runTest {
        val screens = CrashAlertScreens(backgroundScope)
        screens.show("app", null)
        screens.show("app", run)
        assertEquals(mapOf<Any, AlertRunId?>("app" to run), screens.inFront.value)
        screens.leave("app")
        assertEquals(emptyMap<Any, AlertRunId?>(), screens.inFront.value)
    }

    @Test
    fun oneWindowLeavingDoesNotTakeTheOtherWithIt() = runTest {
        val screens = CrashAlertScreens(backgroundScope)
        screens.show("app", run)
        screens.show("lock screen", run)
        screens.leave("app")
        assertEquals(mapOf<Any, AlertRunId?>("lock screen" to run), screens.inFront.value)
    }

    @Test
    fun aRotationIsNotLeaving() = runTest {
        val screens = CrashAlertScreens(backgroundScope)
        screens.show("before", run)
        screens.turn("before")
        assertEquals(listOf(run), screens.inFront.value.values.toList())
        screens.show("after", null)
        assertEquals("Until the new one has it", listOf(run, null), screens.inFront.value.values.toList())
        screens.show("after", run)
        advanceTimeBy(CrashAlertScreens.TURN_MILLIS + 1)
        runCurrent()
        assertEquals(mapOf<Any, AlertRunId?>("after" to run), screens.inFront.value)
    }

    @Test
    fun aRotationThatNobodyTakesOverIsLeaving() = runTest {
        val screens = CrashAlertScreens(backgroundScope)
        screens.show("before", run)
        screens.turn("before")
        advanceTimeBy(CrashAlertScreens.TURN_MILLIS + 1)
        runCurrent()
        assertEquals(emptyMap<Any, AlertRunId?>(), screens.inFront.value)
    }

    @Test
    fun leavingRightAfterARotationIsNotHiddenByIt() = runTest {
        val screens = CrashAlertScreens(backgroundScope)
        screens.show("before", run)
        screens.turn("before")
        screens.show("after", run)
        screens.leave("after")
        assertEquals(emptyMap<Any, AlertRunId?>(), screens.inFront.value)
    }
}
