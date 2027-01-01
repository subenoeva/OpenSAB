package com.opensab.cluster

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.input.InputSource
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.PopUpFunction.CALL
import com.opensab.sab.session.projection.PopUpFunction.MESSAGE_PREVIEW
import com.opensab.sab.session.projection.PopUpFunction.NAVIGATION
import com.opensab.sab.session.projection.PopUpFunction.NOW_PLAYING
import com.opensab.sab.session.projection.PopUpFunction.RIDE_SUMMARY
import com.opensab.sab.session.projection.PopUpFunction.VOICE_INPUT
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.ProjectionTimeoutException
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.ClusterQuirks
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PopUpBandTest {

    private val recorder = RecordingScreenProjector()

    /** Set to hold each write once it is out. It ends with the cause it is given, or is accepted. */
    private var gate: CompletableDeferred<Throwable?>? = null

    private val projector = object : ScreenProjector by recorder {
        override suspend fun showPopUp(function: PopUpFunction, content: PopUpContent): Result<Receipt> =
            answered(recorder.showPopUp(function, content))

        override suspend fun clearPopUp(): Result<Receipt> = answered(recorder.clearPopUp())

        private suspend fun answered(accepted: Result<Receipt>): Result<Receipt> =
            gate?.await()?.let { Result.failure(it) } ?: accepted
    }

    private val host = object : PopUpHost {
        var page: CompletableDeferred<Unit>? = null
        val covered = mutableListOf<ShownPopUp>()
        var uncovered = 0
        var hold: ScreenHold? = ScreenHold(ScreenGrant.CONFIRMED)

        override fun idleHold() = hold

        /** Every notice of a strip, in order. */
        val strips = mutableListOf<ShownStrip?>()

        override fun onStrip(strip: ShownStrip?) {
            strips += strip
        }

        override suspend fun pageWritten() {
            page?.await()
        }

        override fun onCovered(popUp: ShownPopUp) {
            covered += popUp
        }

        override fun onUncovered() {
            uncovered++
        }
    }

    private val capabilities = VehicleCapabilitiesHolder().apply { adopt(vehicle(0x07)) }
    private val indicators = ActiveIndicatorsPublisher(recorder)

    /** What [HandlebarEvent.ButtonPressed.pressedAt] is measured on. */
    private var now = 100L
    private val band = DefaultPopUpBand(projector, capabilities, indicators, host, nanoTime = { now })

    private val ana = PopUpContent("Ana", ColorId.GREY_LIGHT)
    private val leo = PopUpContent("Leo", ColorId.GREY_LIGHT)
    private val listening = PopUpContent("Listening", ColorId.GREY_LIGHT)
    private val turn = PopUpContent("200 m", ColorId.GREEN_DARK, IconId.DA_TURN_LEFT)
    private val nextTurn = turn.copy(text = "100 m")
    private val message = PopUpContent("Ana: see you", ColorId.BLUE, IconId.MESSAGE)
    private val song = PopUpContent("The Band - The Song", ColorId.ORANGE, IconId.MUSIC)
    private val ride = PopUpContent("42.3 km", ColorId.GREEN, IconId.DA_TURN_MYLOCATION)

    private class Heard : PopUpPress {
        val presses = mutableListOf<HandlebarEvent.ButtonPressed>()
        override fun take(press: HandlebarEvent.ButtonPressed): Boolean {
            presses += press
            return true
        }
    }

    private val onAna = Heard()

    private fun press(
        key: FunctionId = FunctionId.SELECT,
        at: Long = now + 1,
        source: InputSource = InputSource.HANDLEBAR
    ) = HandlebarEvent.ButtonPressed(key, source, pressedAt = at)

    private fun TestScope.start() {
        band.start(backgroundScope)
        runCurrent()
    }

    private fun TestScope.show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress? = null) {
        band.show(function, content, onPress)
        runCurrent()
    }

    private fun TestScope.withdraw(function: PopUpFunction) {
        band.withdraw(function)
        runCurrent()
    }

    /** The write on its way ends, and the ones after it are answered at once. */
    private fun TestScope.answer(cause: Throwable? = null) {
        val held = gate
        gate = null
        held?.complete(cause)
        runCurrent()
    }

    private fun hold() {
        gate = CompletableDeferred()
    }

    private val texts get() = recorder.shownPopUps.map { it?.second?.text }

    @Test
    fun theMostUrgentFunctionIsTheOneShown() = runTest {
        start()
        show(NAVIGATION, turn)
        show(VOICE_INPUT, listening)
        show(CALL, ana)
        withdraw(CALL)
        withdraw(VOICE_INPUT)
        withdraw(NAVIGATION)

        assertEquals(
            listOf(NAVIGATION, VOICE_INPUT, CALL, VOICE_INPUT, NAVIGATION, null),
            recorder.shownPopUps.map { it?.first }
        )
    }

    @Test
    fun aSecondOneOfTheSameFunctionReplacesTheFirst() = runTest {
        start()
        show(CALL, ana)
        show(CALL, leo)
        withdraw(CALL)

        assertEquals(listOf("Ana", "Leo", null), texts)
        assertEquals(2, host.covered.map { it.id }.toSet().size)
    }

    @Test
    fun theSameContentIsNotWrittenTwice() = runTest {
        start()
        show(CALL, ana, onAna)
        show(CALL, ana, onAna)
        show(CALL, ana.copy(), onAna)

        assertEquals(listOf("Ana"), texts)
    }

    @Test
    fun anotherCallerHandlerIsAnotherPopUp() = runTest {
        start()
        show(CALL, ana, onAna)
        show(CALL, ana, Heard())

        assertEquals(listOf("Ana", "Ana"), texts)
    }

    @Test
    fun thePageIsPaintedAgainWhenItIsUncovered() = runTest {
        start()
        show(CALL, ana)
        assertEquals(CALL, band.covering?.function)
        withdraw(CALL)
        assertEquals(1, host.uncovered)
        assertNull(band.covering)

        show(CALL, ana)
        show(NAVIGATION, turn)
        withdraw(CALL)
        assertEquals(2, host.uncovered)

        withdraw(NAVIGATION)
        assertEquals(2, host.uncovered)
        assertEquals(2, host.covered.size)
    }

    @Test
    fun aPopUpThatComesInDuringARemovalDoesNotShowThePageInBetween() = runTest {
        start()
        show(CALL, ana)
        hold()
        withdraw(CALL)
        val removal = gate
        gate = null
        band.show(CALL, leo)
        removal?.complete(ProjectionSupersededException("out of date"))
        runCurrent()

        assertEquals(listOf("Ana", null, "Leo"), texts)
        assertEquals(0, host.uncovered)
        assertEquals("Leo", band.covering?.content?.text)
    }

    @Test
    fun itWaitsForThePageBeforeWriting() = runTest {
        start()
        val page = CompletableDeferred<Unit>().also { host.page = it }
        show(CALL, ana)
        assertEquals(emptyList<String?>(), texts)

        page.complete(Unit)
        runCurrent()
        assertEquals(listOf("Ana"), texts)
    }

    @Test
    fun withoutAPopUpLayerEachFunctionLightsItsBit() = runTest {
        capabilities.adopt(vehicle(0x01))
        start()
        show(CALL, ana)
        show(VOICE_INPUT, listening)
        assertEquals(setOf(ActiveIndicator.PHONE, ActiveIndicator.MESSAGE), indicators.state.value)
        assertTrue(band.hasActiveOrPendingWork)

        withdraw(CALL)
        assertEquals(setOf(ActiveIndicator.MESSAGE), indicators.state.value)
        assertEquals(emptyList<String?>(), texts)
        assertEquals(0, host.covered.size)
    }

    @Test
    fun anIdleStripLightsNoIndicator() = runTest {
        capabilities.adopt(vehicle(0x01))
        start()
        show(MESSAGE_PREVIEW, message)
        show(NOW_PLAYING, song)
        show(RIDE_SUMMARY, ride)
        assertEquals(emptyList<Any>(), recorder.indicatorMasks)
        assertEquals(emptyList<String?>(), texts)

        band.stop()
        capabilities.adopt(vehicle(0x07))
        start()
        show(RIDE_SUMMARY, ride)
        capabilities.adopt(vehicle(0x01))
        runCurrent()
        assertEquals(emptyList<Any>(), recorder.indicatorMasks)
    }

    @Test
    fun itDoesNotPutOutAnIndicatorSomebodyElseLit() = runTest {
        capabilities.adopt(vehicle(0x01))
        start()
        indicators.set(ActiveIndicator.PHONE, enabled = true)
        show(CALL, ana)
        withdraw(CALL)

        assertEquals(setOf(ActiveIndicator.PHONE), indicators.state.value)
    }

    @Test
    fun aPressBeforeTheReceiptIsNotTaken() = runTest {
        start()
        hold()
        show(CALL, ana, onAna)
        val early = press()
        assertFalse(band.takePress(early))

        now = 200
        answer()
        assertFalse("made before the cluster had it", band.takePress(early))
        assertFalse(band.takePress(press(at = 200)))
        assertEquals(0, onAna.presses.size)
        val late = press(at = 201)
        assertTrue(band.takePress(late))
        assertEquals(listOf(late), onAna.presses)

        show(CALL, leo) { false }
        assertFalse(band.takePress(press()))
    }

    @Test
    fun onlyTheVisiblePopUpHearsPresses() = runTest {
        start()
        val onListening = Heard()
        show(VOICE_INPUT, listening, onListening)
        show(CALL, ana)
        assertFalse("covered, and the one on top hears nothing", band.takePress(press()))

        show(CALL, ana, onAna)
        assertFalse("from the phone", band.takePress(press(source = InputSource.MIRROR)))
        band.withdraw(CALL)
        assertFalse("before the writer gets to it", band.takePress(press()))
        runCurrent()

        band.setSuspended(true)
        assertFalse(band.takePress(press()))
        assertEquals(0, onAna.presses.size + onListening.presses.size)
    }

    @Test
    fun aPopUpTheClusterRefusedTakesNothing() = runTest {
        start()
        recorder.failPopUpWith = ProjectionRejectedException(0x0C)
        show(CALL, ana, onAna)
        advanceTimeBy(60.seconds)

        assertFalse(band.takePress(press()))
        assertEquals(1, texts.size)
    }

    @Test
    fun withdrawingSomethingElseKeepsTheCallAnswerable() = runTest {
        start()
        show(NAVIGATION, turn)
        show(VOICE_INPUT, listening)
        show(CALL, ana, onAna)
        val written = texts.size

        show(NAVIGATION, nextTurn)
        withdraw(NAVIGATION)
        withdraw(VOICE_INPUT)
        withdraw(VOICE_INPUT)

        assertEquals(written, texts.size)
        assertTrue(band.takePress(press()))
    }

    @Test
    fun aLateReceiptDoesNotArmAPopUpThatIsGone() = runTest {
        start()
        hold()
        show(CALL, ana, onAna)
        band.withdraw(CALL)
        answer()
        assertFalse(band.takePress(press()))

        hold()
        show(CALL, ana, onAna)
        val first = gate
        hold()
        band.show(CALL, leo, Heard())
        first?.complete(null)
        runCurrent()
        assertFalse(band.takePress(press()))
        assertEquals(0, onAna.presses.size)
    }

    @Test
    fun aLateReceiptDoesNotArmTheSamePopUpShownAgain() = runTest {
        start()
        hold()
        show(CALL, ana, onAna)
        val first = gate
        hold()
        band.withdraw(CALL)
        band.show(CALL, ana, onAna)
        first?.complete(null)
        runCurrent()
        assertFalse(band.takePress(press()))

        answer()
        assertTrue(band.takePress(press()))
        assertEquals(listOf("Ana", "Ana"), texts)
    }

    @Test
    fun aNavigationStripShownAgainUnchangedIsNotRewritten() = runTest {
        start()
        show(NAVIGATION, turn)
        band.withdraw(NAVIGATION)
        band.show(NAVIGATION, turn.copy())
        runCurrent()

        assertEquals(listOf("200 m"), texts)
    }

    @Test
    fun aLostRemovalLetsThePressesThroughAndIsTriedAgainOnTheNextChange() = runTest {
        start()
        show(CALL, ana, onAna)
        recorder.failPopUpWith = ProjectionTimeoutException("no Receipt")
        withdraw(CALL)
        recorder.failPopUpWith = null
        advanceTimeBy(60.seconds)

        assertFalse(band.takePress(press()))
        assertTrue(band.mayBeUpOn(MAC))
        assertEquals("the page is the rider's again", 1, host.uncovered)
        assertEquals(listOf("Ana", null), texts)

        band.show(CALL, leo)
        band.withdraw(CALL)
        runCurrent()
        assertEquals(listOf("Ana", null, null), texts)
        assertFalse(band.mayBeUpOn(MAC))
    }

    @Test
    fun aWriteThatFailedOnThePhoneIsTriedThreeTimes() = runTest {
        start()
        recorder.failPopUpWith = IllegalStateException("GATT refused the write")
        show(CALL, ana)
        assertEquals(1, texts.size)
        advanceTimeBy(1_000.milliseconds)
        runCurrent()
        assertEquals(2, texts.size)
        advanceTimeBy(60.seconds)
        assertEquals(3, texts.size)
        assertEquals("one appearance, however many writes", 1, host.covered.size)
    }

    @Test
    fun aNewerContentSupersedesTheOneInFlight() = runTest {
        start()
        hold()
        show(NAVIGATION, turn)
        show(NAVIGATION, turn.copy())
        assertEquals(0, recorder.supersededPopUps)
        show(NAVIGATION, nextTurn)
        assertEquals(1, recorder.supersededPopUps)
        answer(ProjectionSupersededException("out of date"))
        assertEquals(listOf("200 m", "100 m"), texts)

        hold()
        show(CALL, ana)
        show(NAVIGATION, turn)
        assertEquals("what changes behind it is nobody's hurry", 1, recorder.supersededPopUps)
    }

    @Test
    fun aRemovalSupersedesNothing() = runTest {
        start()
        hold()
        show(NAVIGATION, turn)
        show(CALL, ana)
        val superseded = recorder.supersededPopUps
        withdraw(CALL)
        withdraw(NAVIGATION)

        assertEquals(superseded, recorder.supersededPopUps)
    }

    @Test
    fun suspendingTakesItDownAndReleasingBringsItBack() = runTest {
        start()
        show(NAVIGATION, turn)
        band.setSuspended(true)
        band.settle()
        assertEquals(listOf("200 m", null), texts)

        show(NAVIGATION, nextTurn)
        assertEquals(2, texts.size)
        band.setSuspended(false)
        runCurrent()
        assertEquals(listOf("200 m", null, "100 m"), texts)
    }

    @Test
    fun claimedKeysAreKeptFromThePageUntilThePopUpIsConfirmed() = runTest {
        start()
        band.claimKeys(CALL, KeyClaim(KEYS) { true })
        assertTrue("with no popup", band.keepsFromPage(press()))
        assertTrue(band.keepsFromPage(press(FunctionId.BACK)))
        assertFalse(band.keepsFromPage(press(FunctionId.NEXT)))
        assertFalse(band.keepsFromPage(press(source = InputSource.MIRROR)))

        hold()
        show(CALL, ana, onAna)
        assertTrue("with its Receipt on the way", band.keepsFromPage(press()))
        answer(ProjectionRejectedException(0x0C))
        assertTrue("refused", band.keepsFromPage(press()))
    }

    @Test
    fun claimedKeysAreKeptUntilTheRemovalSettles() = runTest {
        for (cause in listOf(null, ProjectionTimeoutException("no Receipt"))) {
            var ringing = true
            start()
            band.claimKeys(CALL, KeyClaim(KEYS) { ringing })
            show(CALL, ana, onAna)
            ringing = false
            assertTrue(band.keepsFromPage(press()))
            hold()
            withdraw(CALL)
            assertTrue("$cause", band.keepsFromPage(press()))
            answer(cause)
            assertFalse("$cause", band.keepsFromPage(press()))
            band.stop()
        }
    }

    @Test
    fun withoutAClaimNothingIsKept() = runTest {
        start()
        show(CALL, ana, onAna)
        assertFalse(band.keepsFromPage(press()))
        band.claimKeys(CALL, KeyClaim(KEYS) { true })
        band.claimKeys(CALL, null)
        assertFalse(band.keepsFromPage(press()))
        band.claimKeys(CALL, KeyClaim(KEYS) { true })
        band.stop()
        assertFalse(band.keepsFromPage(press()))
    }

    @Test
    fun aBriefSuspensionDoesNotLeaveTheCallDeaf() = runTest {
        start()
        show(CALL, ana, onAna)
        band.setSuspended(true)
        band.setSuspended(false)
        assertFalse(band.takePress(press()))
        runCurrent()

        assertEquals(listOf("Ana", "Ana"), texts)
        assertTrue(band.takePress(press()))
    }

    @Test
    fun whatTheClusterMayHaveLostIsWrittenAgain() = runTest {
        start()
        show(CALL, ana, onAna)
        band.forgetShown()
        assertFalse(band.takePress(press()))
        runCurrent()

        assertEquals(listOf("Ana", "Ana"), texts)
        assertTrue(band.takePress(press()))
    }

    @Test
    fun onlyWhatCoversThePageCountsAsWork() = runTest {
        start()
        show(NAVIGATION, turn)
        assertFalse(band.hasActiveOrPendingWork)
        band.show(VOICE_INPUT, listening)
        assertTrue(band.hasActiveOrPendingWork)
        runCurrent()
        hold()
        withdraw(VOICE_INPUT)
        assertTrue("until it is off the cluster", band.hasActiveOrPendingWork)
        answer()
        assertFalse(band.hasActiveOrPendingWork)
    }

    @Test
    fun whatMayBeUpOutlivesTheSessionAndIsPerMotorcycle() = runTest {
        start()
        show(CALL, ana)
        band.stop()
        capabilities.adopt(vehicle(0x07, OTHER_MAC))
        start()
        assertEquals(listOf("Ana"), texts)
        assertTrue(band.mayBeUpOn(MAC))
        assertFalse(band.mayBeUpOn(OTHER_MAC))

        band.stop()
        capabilities.adopt(vehicle(0x07))
        start()
        assertEquals(listOf("Ana", null), texts)

        show(CALL, ana)
        band.onCleared(MAC)
        assertFalse(band.mayBeUpOn(MAC))
    }

    // --- What fills the band when nobody needs it -------------------------------------------------

    private fun TestScope.withdrawAll(functions: Set<PopUpFunction> = PopUpFunction.IDLE_STRIPS) {
        band.withdrawAll(functions)
        runCurrent()
    }

    @Test
    fun eachIdleStripGivesWayToTheOneAbove() = runTest {
        start()
        show(RIDE_SUMMARY, ride)
        show(NOW_PLAYING, song)
        show(MESSAGE_PREVIEW, message)
        show(NAVIGATION, turn)
        show(VOICE_INPUT, listening)
        show(CALL, ana)
        for (function in listOf(CALL, VOICE_INPUT, NAVIGATION, MESSAGE_PREVIEW, NOW_PLAYING)) withdraw(function)

        assertEquals(
            listOf(
                RIDE_SUMMARY, NOW_PLAYING, MESSAGE_PREVIEW, NAVIGATION, VOICE_INPUT, CALL,
                VOICE_INPUT, NAVIGATION, MESSAGE_PREVIEW, NOW_PLAYING, RIDE_SUMMARY
            ),
            recorder.shownPopUps.map { it?.first }
        )
    }

    @Test
    fun anExpiredStripIsReplacedWithoutClearing() = runTest {
        start()
        show(RIDE_SUMMARY, ride)
        show(MESSAGE_PREVIEW, message)
        withdraw(MESSAGE_PREVIEW)

        assertEquals(listOf(ride.text, message.text, ride.text), texts)
    }

    @Test
    fun withdrawingSeveralShowsNoneInBetween() = runTest {
        start()
        show(RIDE_SUMMARY, ride)
        show(NOW_PLAYING, song)
        show(MESSAGE_PREVIEW, message)
        withdrawAll()

        assertEquals(listOf(ride.text, song.text, message.text, null), texts)
    }

    @Test
    fun withdrawingWhatIsNotThereWritesNothing() = runTest {
        start()
        show(NAVIGATION, turn)
        recorder.failPopUpWith = ProjectionTimeoutException("no Receipt")
        withdraw(NAVIGATION)
        recorder.failPopUpWith = null
        withdrawAll()

        assertEquals("nothing wakes the writer", listOf(turn.text, null), texts)
    }

    // --- A cluster that drops the band on a press ------------------------------------------------

    /** Up and running on one of those. */
    private fun TestScope.startDropping() {
        capabilities.pretend(ClusterQuirks(repaintPopUpAfterPress = true))
        start()
    }

    private fun TestScope.pressed(key: FunctionId = FunctionId.NEXT) {
        band.onPress(press(key))
        runCurrent()
    }

    private fun TestScope.after(millis: Long) {
        advanceTimeBy(millis.milliseconds)
        runCurrent()
    }

    @Test
    fun aPressPaintsThePopUpAgainAfterThreeSeconds() = runTest {
        startDropping()
        show(NAVIGATION, turn)
        pressed()
        after(2_999)
        assertEquals(listOf("200 m"), texts)
        after(1)
        assertEquals(listOf("200 m", "200 m "), texts)
        assertEquals(turn.copy(text = "200 m "), recorder.shownPopUps.last()?.second)

        pressed()
        after(3_000)
        assertEquals("the same text would be ignored", listOf("200 m", "200 m ", "200 m"), texts)
        after(30_000)
        assertEquals(3, texts.size)
    }

    @Test
    fun anotherPressStartsTheWaitAgain() = runTest {
        startDropping()
        show(NAVIGATION, turn)
        pressed()
        after(2_000)
        pressed()
        after(1_000)
        assertEquals(1, texts.size)
        after(2_000)
        assertEquals(listOf("200 m", "200 m "), texts)
        after(3_000)
        assertEquals(2, texts.size)
    }

    @Test
    fun keysThatChangeTheScreenDoNot() = runTest {
        startDropping()
        show(NAVIGATION, turn)
        for (key in listOf(FunctionId.MODE_SAB, FunctionId.MODE_HU, FunctionId.MENU, FunctionId.VOLUME_MUTE)) {
            pressed(key)
            after(3_000)
            assertEquals("$key", 1, texts.size)
        }
        band.onPress(press(FunctionId.NEXT, source = InputSource.MIRROR))
        after(3_000)
        assertEquals("nothing was pressed on the motorcycle", 1, texts.size)
    }

    @Test
    fun noQuirkMeansNoRepaint() = runTest {
        start()
        show(NAVIGATION, turn)
        pressed()
        after(3_000)
        assertEquals(listOf("200 m"), texts)
    }

    @Test
    fun aPopUpThatIsGoneIsNotPaintedAgain() = runTest {
        startDropping()
        show(NAVIGATION, turn)
        pressed()
        withdraw(NAVIGATION)
        after(3_000)
        assertEquals(listOf("200 m", null), texts)

        show(NAVIGATION, turn)
        pressed()
        band.setSuspended(true)
        after(3_000)
        assertEquals(listOf("200 m", null, "200 m", null), texts)
    }

    @Test
    fun aPopUpThatTookItsPlaceIsNotPaintedAgain() {
        val changes = listOf<Pair<String, () -> Unit>>(
            "a call over the turn" to { band.show(CALL, ana, onAna) },
            "another turn" to { band.show(NAVIGATION, nextTurn) },
            "the same one again" to {
                band.withdraw(NAVIGATION)
                band.show(NAVIGATION, turn)
            }
        )
        for ((name, change) in changes) runTest {
            band.stop()
            recorder.shownPopUps.clear()
            startDropping()
            show(NAVIGATION, turn)
            pressed()
            after(1_000)
            change()
            runCurrent()
            val written = texts
            after(2_000)
            assertEquals(name, written, texts)

            pressed()
            after(1_000)
            assertEquals(name, written, texts)
            after(2_000)
            assertEquals("$name has a wait of its own", written.size + 1, texts.size)
        }
    }

    @Test
    fun aCallFromTheSamePersonDoesNotInheritTheWait() = runTest {
        startDropping()
        show(CALL, ana, onAna)
        pressed()
        after(1_000)
        show(CALL, ana, Heard())
        after(2_000)
        assertEquals(listOf("Ana", "Ana"), texts)
    }

    @Test
    fun aPopUpUncoveredAgainDoesNotInheritTheWait() = runTest {
        startDropping()
        show(NAVIGATION, turn)
        pressed()
        after(1_000)
        show(CALL, ana, onAna)
        after(1_000)
        withdraw(CALL)
        after(1_000)
        assertEquals(listOf("200 m", "Ana", "200 m"), texts)
    }

    @Test
    fun aChangeBehindThePopUpDoesNotStopTheRepaint() = runTest {
        startDropping()
        show(NAVIGATION, turn)
        show(CALL, ana, onAna)
        pressed()
        after(1_000)
        show(NAVIGATION, nextTurn)
        after(2_000)
        assertEquals(listOf("200 m", "Ana", "Ana "), texts)
    }

    @Test
    fun aRepaintDoesNotForgetWhatWasConfirmed() = runTest {
        startDropping()
        show(CALL, ana, onAna)
        pressed()
        // Between the first confirmation and the repaint.
        val made = press(at = now + 1)
        now += 10
        hold()
        after(3_000)
        assertEquals(listOf("Ana", "Ana "), texts)
        assertTrue("while it is written", band.takePress(made))
        answer()
        assertTrue("and once it is", band.takePress(made))
        show(NAVIGATION, turn)
        assertEquals("nothing else is written", 2, texts.size)
        assertTrue(band.takePress(made))
        assertEquals(1, host.covered.size)
    }

    @Test
    fun aRepaintThatFailsLeavesThePopUpToBeWrittenAgain() = runTest {
        startDropping()
        show(CALL, ana, onAna)
        pressed()
        hold()
        after(3_000)
        answer(ProjectionTimeoutException("no answer"))
        assertEquals(listOf("Ana", "Ana "), texts)

        // Anything that wakes the writer.
        show(NAVIGATION, turn)
        assertEquals(listOf("Ana", "Ana ", "Ana"), texts)
    }

    @Test
    fun whatIsWantedMeanwhileIsNotHeldUpByARepaint() = runTest {
        startDropping()
        show(CALL, ana, onAna)
        pressed()
        hold()
        after(3_000)
        val before = recorder.supersededPopUps
        band.show(CALL, leo, Heard())
        assertEquals(before + 1, recorder.supersededPopUps)
        answer(ProjectionSupersededException("out of date"))
        assertEquals(listOf("Ana", "Ana ", "Leo"), texts)
    }

    @Test
    fun aPressTakesATransientStripAway() = runTest {
        startDropping()
        show(MESSAGE_PREVIEW, message)
        pressed()
        after(30_000)
        assertEquals(listOf(message.text, null), texts)

        show(RIDE_SUMMARY, ride)
        show(MESSAGE_PREVIEW, message)
        recorder.shownPopUps.clear()
        pressed()
        assertEquals("what is under it comes at once", listOf(ride.text), texts)
        after(2_999)
        assertEquals(listOf(ride.text), texts)
        after(1)
        assertEquals("the cluster may have dropped that one too", listOf(ride.text, "${ride.text} "), texts)
    }

    @Test
    fun aPressLeavesATransientStripWhereTheClusterKeepsIt() = runTest {
        start()
        show(MESSAGE_PREVIEW, message)
        pressed()
        after(30_000)
        assertEquals(listOf(message.text), texts)
    }

    @Test
    fun aDismissedStripDoesNotComeBackAfterACall() = runTest {
        startDropping()
        show(MESSAGE_PREVIEW, message)
        pressed()
        show(CALL, ana, onAna)
        after(1_000)
        withdraw(CALL)
        after(30_000)
        assertEquals(1, texts.count { it == message.text })
    }

    @Test
    fun aPressDoesNotTakeTheNextMessage() = runTest {
        val next = message.copy(text = "Leo: on my way")
        startDropping()
        show(MESSAGE_PREVIEW, message)
        band.onPress(press(FunctionId.NEXT))
        band.show(MESSAGE_PREVIEW, next)
        runCurrent()
        assertEquals(next.text, texts.last())
        after(30_000)
        assertEquals(next.text, texts.last())
    }

    /** Two messages in a row read the same when only the sender is shown. */
    @Test
    fun aPressDoesNotTakeTheNextMessageWithTheSameText() {
        for (isInFlight in listOf(false, true)) runTest {
            val case = "in flight: $isInFlight"
            band.stop()
            band.onCleared(MAC)
            recorder.shownPopUps.clear()
            startDropping()
            if (isInFlight) hold()
            show(MESSAGE_PREVIEW, ana)
            band.onPress(press(FunctionId.NEXT))
            band.show(MESSAGE_PREVIEW, ana)
            if (isInFlight) answer(ProjectionSupersededException("out of date"))
            runCurrent()
            assertEquals("$case, the same text would be ignored", listOf("Ana", "Ana "), texts)
            assertEquals(case, ShownStrip(MESSAGE_PREVIEW, ana), host.strips.last())
            after(30_000)
            assertEquals(case, 2, texts.size)

            band.onPress(press(FunctionId.NEXT))
            band.show(MESSAGE_PREVIEW, ana)
            runCurrent()
            assertEquals(case, listOf("Ana", "Ana ", "Ana"), texts)
            pressed()
            assertNull("$case, a press of its own takes it", texts.last())
        }
    }

    @Test
    fun theNextMessageWithTheSameTextIsRetriedAsItWasWritten() = runTest {
        startDropping()
        show(MESSAGE_PREVIEW, ana)
        band.onPress(press(FunctionId.NEXT))
        band.show(MESSAGE_PREVIEW, ana)
        hold()
        runCurrent()
        answer(IllegalStateException("not sent"))
        after(1_000)
        assertEquals(listOf("Ana", "Ana ", "Ana "), texts)
    }

    /** It was written after the press, so the press did not drop it. */
    @Test
    fun aCallThatComesInBeforeTheStripGoesIsNotPaintedAgain() = runTest {
        startDropping()
        show(MESSAGE_PREVIEW, message)
        band.onPress(press(FunctionId.NEXT))
        show(CALL, ana, onAna)
        after(30_000)
        assertEquals(listOf(message.text, "Ana"), texts)
        withdraw(CALL)
        assertNull("the strip did go", texts.last())
    }

    @Test
    fun theRideSummaryIsPaintedAgain() = runTest {
        startDropping()
        show(RIDE_SUMMARY, ride)
        pressed()
        after(2_999)
        assertEquals(listOf(ride.text), texts)
        after(1)
        assertEquals(listOf(ride.text, "${ride.text} "), texts)
    }

    @Test
    fun aCoveredStripIsNotDismissed() = runTest {
        startDropping()
        show(MESSAGE_PREVIEW, message)
        show(CALL, ana, onAna)
        pressed()
        withdraw(CALL)
        assertEquals(listOf(message.text, "Ana", message.text), texts)
    }

    // --- A strip nobody wants any more -----------------------------------------------------------

    @Test
    fun aPressSupersedesTheStripInFlight() = runTest {
        startDropping()
        hold()
        show(MESSAGE_PREVIEW, message)
        pressed()
        assertEquals(1, recorder.supersededPopUps)
        answer(ProjectionSupersededException("out of date"))
        assertEquals(listOf(message.text, null), texts)
    }

    @Test
    fun onlyIdleStripsAreSupersededByTheirRemoval() {
        val removals = listOf<Pair<String, (PopUpFunction) -> Unit>>(
            "withdraw" to { band.withdraw(it) },
            "withdrawAll" to { band.withdrawAll(setOf(it)) },
            "suspend" to { band.setSuspended(true) }
        )
        for ((name, remove) in removals) for (function in PopUpFunction.entries) runTest {
            band.stop()
            start()
            hold()
            show(function, ana)
            val before = recorder.supersededPopUps
            remove(function)
            val expected = if (function in PopUpFunction.IDLE_STRIPS) before + 1 else before
            assertEquals("$name $function", expected, recorder.supersededPopUps)
            answer()
        }
    }

    // --- Only while the cluster gives its screen -------------------------------------------------

    @Test
    fun anIdleStripNeedsTheRealHold() = runTest {
        startDropping()
        host.hold = null
        show(RIDE_SUMMARY, ride)
        assertEquals(emptyList<String?>(), texts)
        show(NAVIGATION, turn)
        show(CALL, ana)
        assertEquals("the others do not ask", listOf(turn.text, "Ana"), texts)
        band.stop()
        recorder.shownPopUps.clear()
        band.onCleared(MAC)

        host.hold = ScreenHold(ScreenGrant.CONFIRMED)
        start()
        val page = CompletableDeferred<Unit>().also { host.page = it }
        show(RIDE_SUMMARY, ride)
        host.hold = null
        page.complete(Unit)
        runCurrent()
        assertEquals("lost while the page was being written", emptyList<String?>(), texts)

        host.hold = ScreenHold(ScreenGrant.CONFIRMED)
        band.forgetShown()
        runCurrent()
        pressed()
        after(1_000)
        host.hold = null
        after(30_000)
        assertEquals("lost while it waited to be painted again", listOf(ride.text), texts)
    }

    @Test
    fun aStripIsWrittenOnceTheHoldIsBack() = runTest {
        start()
        host.hold = null
        show(RIDE_SUMMARY, ride)
        host.hold = ScreenHold(ScreenGrant.CONFIRMED, losses = 1)
        band.forgetShown()
        runCurrent()
        assertEquals(listOf(ride.text), texts)
    }

    @Test
    fun aReceiptFromAnotherHoldConfirmsNothing() = runTest {
        start()
        hold()
        show(RIDE_SUMMARY, ride)
        host.hold = ScreenHold(ScreenGrant.CONFIRMED, losses = 1)
        answer()
        assertEquals(listOf(ride.text), texts)

        // Anything that wakes the writer, with nothing forgotten.
        withdraw(NAVIGATION)
        assertEquals("what the cluster shows is not known", listOf(ride.text, ride.text), texts)
        withdraw(NAVIGATION)
        assertEquals("and now it is", 2, texts.size)
        band.forgetShown()
        runCurrent()
        assertEquals(3, texts.size)
    }

    @Test
    fun aStripThatCannotBeWrittenStillUncoversThePage() = runTest {
        start()
        show(CALL, ana)
        show(RIDE_SUMMARY, ride)
        host.hold = null
        withdraw(CALL)

        assertEquals(1, host.uncovered)
        assertNull(band.covering)
        assertEquals(listOf("Ana"), texts)
    }

    // --- What the host is told of it ------------------------------------------------------------

    @Test
    fun theHostHearsOfTheConfirmedStrip() = runTest {
        startDropping()
        hold()
        show(RIDE_SUMMARY, ride)
        assertEquals(emptyList<ShownStrip?>(), host.strips)
        answer()
        assertEquals(listOf(ShownStrip(RIDE_SUMMARY, ride)), host.strips)

        pressed()
        after(3_000)
        assertEquals("${ride.text} ", texts.last())
        assertEquals("the space is for the cluster", listOf(ShownStrip(RIDE_SUMMARY, ride)), host.strips)
    }

    @Test
    fun theHostHearsAtOnceThatItIsGone() {
        val ends = listOf<Pair<String, () -> Unit>>(
            "withdrawn" to { band.withdraw(MESSAGE_PREVIEW) },
            "all withdrawn" to { band.withdrawAll(PopUpFunction.IDLE_STRIPS) },
            "suspended" to { band.setSuspended(true) },
            "forgotten" to { band.forgetShown() },
            "a call" to { band.show(CALL, ana) },
            "closed" to { band.stop() }
        )
        for ((name, end) in ends) runTest {
            band.stop()
            start()
            show(MESSAGE_PREVIEW, message)
            assertEquals(name, ShownStrip(MESSAGE_PREVIEW, message), host.strips.last())
            hold()
            end()
            assertNull("$name, before anything is written", host.strips.last())
            answer()
        }
    }

    @Test
    fun theHostHearsAtOnceThatAPressTookIt() = runTest {
        startDropping()
        show(MESSAGE_PREVIEW, message)
        hold()
        pressed()
        assertEquals(listOf(ShownStrip(MESSAGE_PREVIEW, message), null), host.strips)
    }

    @Test
    fun aRefreshOfTheRideDoesNotFlicker() = runTest {
        val further = ride.copy(text = "42.5 km")
        start()
        show(RIDE_SUMMARY, ride)
        hold()
        show(RIDE_SUMMARY, further)
        assertEquals(listOf(ShownStrip(RIDE_SUMMARY, ride)), host.strips)
        answer()
        assertEquals(listOf(ShownStrip(RIDE_SUMMARY, ride), ShownStrip(RIDE_SUMMARY, further)), host.strips)
    }

    @Test
    fun aFailedReplacementEmptiesTheMirror() {
        for (cause in listOf(ProjectionTimeoutException("no Receipt"), ProjectionRejectedException(0x0C))) {
            for (isRepaint in listOf(false, true)) runTest {
                val case = "$cause, repaint: $isRepaint"
                band.stop()
                startDropping()
                show(RIDE_SUMMARY, ride)
                assertEquals(case, ShownStrip(RIDE_SUMMARY, ride), host.strips.last())
                hold()
                if (isRepaint) {
                    pressed()
                    after(3_000)
                } else {
                    show(RIDE_SUMMARY, ride.copy(text = "42.5 km"))
                }
                answer(cause)
                assertNull(case, host.strips.last())

                // It is not known to be there just because something changed under it.
                hold()
                band.withdraw(NOW_PLAYING)
                assertNull(case, host.strips.last())
                answer()
            }
        }
    }

    @Test
    fun expiringAsTheReceiptArrivesLeavesNothingBehind() {
        for (isReceiptFirst in listOf(true, false)) runTest {
            band.stop()
            start()
            hold()
            show(MESSAGE_PREVIEW, message)
            val receipt = gate
            gate = null
            if (isReceiptFirst) receipt?.complete(null)
            band.withdraw(MESSAGE_PREVIEW)
            receipt?.complete(null)
            runCurrent()
            assertNull("receipt first: $isReceiptFirst", host.strips.lastOrNull())
            assertNull(texts.last())
        }
    }

    @Test
    fun aRefreshThatTookItsPlaceIsNotAFailure() = runTest {
        val second = ride.copy(text = "42.5 km")
        val third = ride.copy(text = "42.7 km")
        start()
        show(RIDE_SUMMARY, ride)
        hold()
        show(RIDE_SUMMARY, second)
        show(RIDE_SUMMARY, third)
        answer(ProjectionSupersededException("out of date"))
        assertEquals(listOf(ShownStrip(RIDE_SUMMARY, ride), ShownStrip(RIDE_SUMMARY, third)), host.strips)
    }

    @Test
    fun aStripThatNeverLeftTheClusterIsConfirmedAgain() {
        val changes = listOf<Triple<String, ShownStrip, () -> Unit>>(
            Triple("covered for a moment", ShownStrip(RIDE_SUMMARY, ride)) {
                band.show(MESSAGE_PREVIEW, message)
                band.withdraw(MESSAGE_PREVIEW)
            },
            Triple("the same ride again", ShownStrip(RIDE_SUMMARY, ride)) {
                band.withdraw(RIDE_SUMMARY)
                band.show(RIDE_SUMMARY, ride)
            },
            Triple("the same turn again", ShownStrip(NAVIGATION, turn)) {
                band.withdraw(NAVIGATION)
                band.show(NAVIGATION, turn)
            }
        )
        for ((name, strip, change) in changes) runTest {
            band.stop()
            band.onCleared(MAC)
            recorder.shownPopUps.clear()
            host.strips.clear()
            start()
            show(strip.function, strip.content)
            change()
            runCurrent()
            assertEquals(name, listOf(strip, null, strip), host.strips)
            assertEquals("$name, and is not written again", listOf(strip.content.text), texts)
        }
    }

    @Test
    fun aStripFromAnotherHoldIsNotConfirmedAgain() = runTest {
        start()
        show(RIDE_SUMMARY, ride)
        band.show(MESSAGE_PREVIEW, message)
        band.withdraw(MESSAGE_PREVIEW)
        host.hold = null
        runCurrent()
        assertNull("no screen to be seen on", host.strips.last())
        assertEquals(listOf(ride.text), texts)

        host.hold = ScreenHold(ScreenGrant.CONFIRMED, losses = 1)
        hold()
        withdraw(NAVIGATION)
        assertNull("the old Receipt does not count", host.strips.last())
        assertEquals(listOf(ride.text, ride.text), texts)
        answer()
        assertEquals(ShownStrip(RIDE_SUMMARY, ride), host.strips.last())
    }

    private fun vehicle(capability: Int, macAddress: String = MAC) = KnownVehicle(
        macAddress = macAddress,
        displayName = "test",
        vehicleInfo = VehicleInformation(
            vehicleType = 0x01,
            displayCapability = byteArrayOf(capability.toByte()),
            switchType = SwitchType.TYPE_B,
            categoryId = 0x01,
            seriesCode = "0583",
            destinationId = DestinationId.EU
        ),
        firmwareVersion = null,
        clusterDisplay = ClusterDisplay.COLOR
    )

    private companion object {
        const val MAC = "02:00:00:12:34:56"
        const val OTHER_MAC = "02:00:00:65:43:21"
        val KEYS = setOf(FunctionId.SELECT, FunctionId.BACK)
    }
}
