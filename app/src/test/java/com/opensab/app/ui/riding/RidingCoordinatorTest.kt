package com.opensab.app.ui.riding

import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.sab.session.projection.PopUpPriority
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallStatus
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RidingCoordinatorTest {

    /** One process, with a motorcycle and an app that may be in front. */
    private class Phone(private val scope: TestScope, offered: Boolean = true, autoOpen: Boolean = true) {
        val session = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        val mirror = ProjectionMirror()
        val settings = MutableStateFlow(AppSettings(autoOpenRiding = autoOpen))
        val crash = CrashAlertController(
            alertScope = scope.backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = NoCuePlayer,
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "000", countdownSeconds = 60) },
            clockMillis = { scope.testScheduler.currentTime },
        )
        val coordinator = RidingCoordinator(
            object : SabSessions {
                override val state = session
            },
            mirror,
            object : SettingsRepository {
                override val settingsFlow = settings
                override suspend fun getSettings() = settings.value
                override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = settings.update(transform)
                override suspend fun resetToDefaults() = Unit
            },
            crash,
            offered,
        )
        var opened = 0
        val app = RidingCoordinator.Host { opened++ }

        init {
            scope.backgroundScope.launch { coordinator.run() }
            scope.runCurrent()
        }

        fun link() = step { session.value = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1) }
        fun lose() = step {
            session.value = SabSessionState.Disconnected
            mirror.clear()
        }
        fun draw(delivery: MirrorDelivery) = step { mirror.publishDelivery(mirror.publishPage(PAGE, emptyList()), delivery) }
        fun step(what: () -> Unit) {
            what()
            scope.runCurrent()
        }
    }

    private fun TestScope.inFront(offered: Boolean = true, autoOpen: Boolean = true) =
        Phone(this, offered, autoOpen).apply { coordinator.onFront(app) }

    @Test
    fun itOpensAtTheFirstPageTheMotorcycleConfirmsAndNoMore() = runTest {
        val phone = inFront()
        phone.link()
        phone.draw(MirrorDelivery.InFlight)
        phone.draw(MirrorDelivery.TimedOut)
        phone.draw(MirrorDelivery.HandoverUnconfirmed)
        assertEquals("nothing confirmed yet", 0, phone.opened)
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(1, phone.opened)
        phone.draw(MirrorDelivery.Confirmed)
        phone.step { phone.mirror.publishClusterOwnsScreen() }
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals("not when the screen is given back either", 1, phone.opened)
    }

    @Test
    fun whatHappenedWithTheAppAwayIsNotMadeUpForLater() = runTest {
        val phone = Phone(this)
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        phone.coordinator.onFront(phone.app)
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(0, phone.opened)
    }

    @Test
    fun anAppThatWentAwayIsNotAsked() = runTest {
        val phone = inFront()
        phone.coordinator.onBehind(phone.app)
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(0, phone.opened)
    }

    /** On a rotation the new activity may be in front before the old one says it is not. */
    @Test
    fun theOldActivityDoesNotTakeTheNewOneAway() = runTest {
        val phone = Phone(this)
        val old = RidingCoordinator.Host { throw AssertionError("it is gone") }
        phone.coordinator.onFront(old)
        phone.coordinator.onFront(phone.app)
        phone.coordinator.onBehind(old)
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(1, phone.opened)
        phone.coordinator.show(old, riding = true)
        phone.coordinator.show(phone.app, riding = true)
        phone.coordinator.hide(old)
        assertTrue(phone.coordinator.isRidingVisible.value)
        phone.coordinator.hide(phone.app)
        assertFalse(phone.coordinator.isRidingVisible.value)
    }

    @Test
    fun anotherSessionOpensItAgain() = runTest {
        val phone = inFront()
        repeat(2) {
            phone.link()
            phone.draw(MirrorDelivery.Confirmed)
            phone.lose()
            phone.step { phone.session.value = SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU) }
        }
        assertEquals(2, phone.opened)
    }

    @Test
    fun anAlertUsesItUp() = runTest {
        val phone = inFront()
        phone.link()
        phone.crash.startCountdown()
        phone.draw(MirrorDelivery.Confirmed)
        phone.crash.cancelIfCurrent(phone.crash.alert.value.runId!!, simulationOnly = false)
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(0, phone.opened)
    }

    @Test
    fun aCallOrAnythingElseThatInterruptsUsesItUp() = runTest {
        val garage = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY, purpose = MirrorPurpose.TriggerGarage(null))
        fun popUp(priority: PopUpPriority) = MirrorPopUp("id", "Hi", priority, emptyList())
        val interruptions = listOf<Pair<MirrorPage, MirrorPopUp?>>(
            PAGE.copy(content = MirrorContent.Call("Alice", "1", CallStatus.RINGING)) to null,
            PAGE.copy(content = MirrorContent.Call("Alice", "1", CallStatus.ACTIVE)) to null,
            PAGE.copy(content = MirrorContent.Message("Bob", "Chat", null)) to null,
            PAGE.copy(content = MirrorContent.Lines, actions = listOf(garage)) to null,
            PAGE.copy(content = MirrorContent.Busy, actions = listOf(garage.copy(enabled = false))) to null,
        ) + PopUpPriority.entries.map { PAGE to popUp(it) }
        for ((page, over) in interruptions) {
            val phone = inFront()
            phone.link()
            phone.step {
                val token = phone.mirror.publishPage(page, emptyList())
                phone.mirror.publishPopUp(over)
                phone.mirror.publishDelivery(token, MirrorDelivery.Confirmed)
            }
            assertEquals("${page.content} under $over", 0, phone.opened)
            phone.step { phone.mirror.publishPopUp(null) }
            phone.draw(MirrorDelivery.Confirmed)
            assertEquals("nor when it is over", 0, phone.opened)
        }
    }

    @Test
    fun turningItOnHalfwayWaitsForTheNextSession() = runTest {
        val phone = inFront(autoOpen = false)
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        phone.step { phone.settings.value = AppSettings(autoOpenRiding = true) }
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(0, phone.opened)
        phone.lose()
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(1, phone.opened)
    }

    @Test
    fun itNeverOpensWhereRidingModeIsNotOffered() = runTest {
        val phone = inFront(offered = false)
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(0, phone.opened)
    }

    // region The death of the process, which takes the session with it

    @Test
    fun theSessionThatComesBackAfterTheProcessDiedIsTheSameOne() = runTest {
        val before = inFront()
        assertNull(before.coordinator.sessionMark.value)
        before.link()
        before.draw(MirrorDelivery.Confirmed)
        val mark = before.coordinator.sessionMark.value
        assertNotNull(mark)

        val after = inFront()
        after.coordinator.resumeFrom(mark)
        assertNotNull("dying again before the link is back changes nothing", after.coordinator.sessionMark.value)
        after.link()
        after.draw(MirrorDelivery.Confirmed)
        assertEquals(0, after.opened)
        after.lose()
        assertNull(after.coordinator.sessionMark.value)
        after.link()
        after.draw(MirrorDelivery.Confirmed)
        assertEquals("the next one is another", 1, after.opened)
    }

    /** What the activity saved as it stopped cannot tell what happened afterwards. */
    @Test
    fun aScreenSavedBeforeTheFirstPageBringsNoChanceBack() = runTest {
        val before = inFront()
        before.link()
        val saved = before.coordinator.sessionMark.value

        val after = inFront()
        after.coordinator.resumeFrom(saved)
        after.link()
        after.draw(MirrorDelivery.Confirmed)
        assertEquals(0, after.opened)
    }

    @Test
    fun aScreenRestoredInTheSameProcessBringsNothingBack() = runTest {
        val phone = inFront()
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        val mark = phone.coordinator.sessionMark.value
        phone.lose()
        phone.coordinator.resumeFrom(mark)
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(2, phone.opened)
    }

    @Test
    fun aScreenRestoredAfterThatSessionEndedIsTooLate() = runTest {
        val phone = inFront()
        phone.link()
        phone.lose()
        phone.coordinator.resumeFrom("another process")
        phone.link()
        phone.draw(MirrorDelivery.Confirmed)
        assertEquals(1, phone.opened)
    }

    // endregion

    private companion object {
        val PAGE = MirrorPage("RootMenu", "Menu", emptyList(), ColorId.BLUE, actions = emptyList(), content = MirrorContent.Items(emptyList(), 0))
    }
}
