// Adapted from OpenSAB 200f5d7 (DefaultSessionPipeline, InputDispatcher, SabModeRetry)
// and the iOS Build 6 session. GPL-3.0-or-later.
package com.opensab.sab.session

import com.opensab.sab.protocol.assignment.AssignmentBuilder
import com.opensab.sab.protocol.assignment.AssignmentRecord
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.InputDecoder
import com.opensab.sab.protocol.projection.DisplayEncoder
import com.opensab.sab.protocol.projection.DisplayText
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.OperationKind.*
import com.opensab.sab.session.SessionPhase.*

private enum class Attempt { OPENING, ECHO, FINAL, MANUAL }
private const val DEMO_POPUP = "Testhinweis · Pause am See"

/**
 * One instance per link. The adapter serializes events, binds notifications to this instance,
 * and reconciles pending/deadline/prompt after each call. There are no background jobs.
 * Authentication and profile reads are native operations with their own per-GATT timeouts.
 */
class SabSession private constructor(
    diagnostic: Boolean,
    private val writeLimit: Int,
    resumeInHondaMenu: Boolean,
    private val ids: RequestIdGenerator,
    private var cockpit: DemoCockpit? = null,
    private var stand: StandCockpit? = null
) {
    constructor(diagnostic: Boolean, writeLimit: Int, resumeInHondaMenu: Boolean) :
        this(diagnostic, writeLimit, resumeInHondaMenu && !diagnostic, RequestIdGenerator())

    companion object {
        fun standTest(writeLimit: Int, resumeInHondaMenu: Boolean) =
            SabSession(false, writeLimit, resumeInHondaMenu, RequestIdGenerator(), stand = StandCockpit())

        fun standTestWithPages(writeLimit: Int, resumeInHondaMenu: Boolean, pages: List<StandItem>) =
            SabSession(false, writeLimit, resumeInHondaMenu, RequestIdGenerator(), stand = StandCockpit(pages))

        fun cockpitDemo(writeLimit: Int) = SabSession(false, writeLimit, false, RequestIdGenerator(), DemoCockpit())
    }

    private var standSnapshot: StandPage? = null
    private var submittedNotice: DemoNotice? = null
    private var displaySnapshot: CockpitSnapshot? = null
    private var refreshPending = false
    private val background get() = if (measured) 12 else 1

    var phase = if (diagnostic) DIAGNOSTIC else AUTHENTICATING
        private set
    var pending: SessionOperation? = if (diagnostic) null else SessionOperation(AUTHENTICATE)
        private set
    var deadline: SessionTimer? = null
        private set
    var prompt: SessionTimer? = null
        private set
    var hint: GrantHint? = null
        private set
    var failure: SessionFailure? = null
        private set
    var acceptedAssignments = 0
        private set
    var granted = false
        private set
    var inHondaMenu = resumeInHondaMenu
        private set
    var inputCount = 0
        private set
    var lastButton: FunctionId? = null
        private set
    var confirmation: PageConfirmation? = null
        private set
    val confirmedPage: String? get() = confirmation?.title
    val sosTest: SosTest? get() = cockpit?.sos?.active
    var sentPage: String? = null
        private set

    private val records = AssignmentBuilder.buildStandardAssignmentSequence()
    private var recordIndex = 0
    private var firstFailure: SessionFailure? = null
    private var awaiting: SessionOperation? = null
    private var measured = false
    private var attempt = Attempt.OPENING
    private var echo = false
    private var desiredPage = "Test A"
    private var resumed = false

    /** Never carry a grant, verification or pending write into a new link. */
    fun reconnected(writeLimit: Int): SabSession? {
        if (phase != LOST || resumed) return null
        resumed = true
        val next = SabSession(false, writeLimit, inHondaMenu, ids, cockpit, stand)
        stand = null
        cockpit = null // Stopping the old link must never roll back the new link's cursor.
        return next
    }

    fun linkLost() {
        when (phase) {
            FAILED, STOPPED, LOST -> return
            DIAGNOSTIC -> stop()
            else -> close(LOST)
        }
    }

    fun stop() {
        if (phase != FAILED) close(STOPPED)
    }

    private fun close(end: SessionPhase) {
        clearDisplay()
        stand?.update(null, null, null)
        if (end != LOST) sosTest?.let { cockpit?.sos?.cancel(it) }
        phase = end
    }

    private fun fail(error: SessionFailure) {
        failure = error
        close(FAILED)
    }

    fun operationFailed(operation: SessionOperation) {
        if (pending === operation) fail(SessionFailure(SessionError.TRANSPORT, operation.kind, operation.id))
    }

    fun authenticated(operation: SessionOperation) {
        if (pending !== operation || operation.kind != AUTHENTICATE) return
        phase = VEHICLE
        pending = SessionOperation(READ_PROFILE)
    }

    fun profileRead(operation: SessionOperation, series: String, firmware: String?, display: ByteArray) {
        if (pending !== operation || operation.kind != READ_PROFILE) return
        if (series.length != 4 || series.any { it.digitToIntOrNull(16) == null } || display.isEmpty()) {
            operationFailed(operation)
            return
        }
        measured = series == "0536" && firmware == "10.01" && display.contentEquals(byteArrayOf(7))
        phase = SUBSCRIBING
        queue(SUBSCRIBE_CONTROL)
    }

    private fun queue(kind: OperationKind, data: ByteArray? = null) {
        val op = SessionOperation(kind, data)
        if (data != null && data.size > writeLimit) {
            fail(SessionFailure(SessionError.WRITE_LIMIT, kind, op.id))
            return
        }
        pending = op
        deadline = SessionTimer(5000)
    }

    /** Called only when the subscription is armed or the write has actually left the queue. */
    fun completed(operation: SessionOperation) {
        if (pending !== operation || operation.kind == AUTHENTICATE || operation.kind == READ_PROFILE) return
        pending = null
        deadline = null
        when (operation.kind) {
            SUBSCRIBE_CONTROL -> queue(SUBSCRIBE_INPUT)
            SUBSCRIBE_INPUT -> queue(SUBSCRIBE_ASSIGNMENT)
            SUBSCRIBE_ASSIGNMENT -> {
                phase = ASSIGNING
                nextRecord()
            }
            END_ASSIGNMENT -> {
                val error = firstFailure
                when {
                    error != null -> fail(error)
                    !inHondaMenu -> request(Attempt.OPENING)
                    granted -> render()
                    else -> phase = HONDA_MENU
                }
            }
            WRITE_ASSIGNMENT, REQUEST_MODE, WRITE_PAGE, WRITE_POPUP, DISMISS_POPUP -> {
                awaiting = operation
                if (operation.kind == WRITE_PAGE) sentPage = desiredPage
                deadline = SessionTimer(if (operation.kind == WRITE_ASSIGNMENT) 300 else 2000)
            }
            AUTHENTICATE, READ_PROFILE -> return
        }
    }

    private fun nextRecord() {
        if (recordIndex < records.size) queue(WRITE_ASSIGNMENT, records[recordIndex].encode())
        else queue(END_ASSIGNMENT, AssignmentRecord.EndAssignment.encode())
    }

    private fun finishRecord(error: SessionFailure?) {
        if (error == null) acceptedAssignments++ else if (firstFailure == null) firstFailure = error
        recordIndex++
        nextRecord()
    }

    fun reply(channel: ReplyChannel, payload: ByteArray) {
        val op = awaiting ?: return
        val answer = op.match(channel, payload) ?: return
        val error = if (answer.accepted) null else
            SessionFailure(SessionError.REJECTED, op.kind, op.id, answer.status, answer.position)
        awaiting = null
        deadline = null
        when {
            op.kind == WRITE_ASSIGNMENT -> finishRecord(error)
            error != null -> fail(error)
            op.kind == REQUEST_MODE -> acknowledged()
            else -> {
                if (op.kind == WRITE_PAGE) {
                    cockpit?.accept()
                    stand?.accept()
                }
                if (op.kind == WRITE_POPUP) displaySnapshot = displaySnapshot?.withoutSpeech()
                val notice = submittedNotice.takeIf { op.kind == WRITE_POPUP }
                val popup = if (op.kind == WRITE_POPUP) notice?.text ?: DEMO_POPUP else null
                submittedNotice = null
                confirmation = PageConfirmation(desiredPage, displaySnapshot, popup, standSnapshot, notice)
                if (refreshPending && popup == null) render()
            }
        }
    }

    private fun request(reason: Attempt) {
        phase = REQUESTING
        attempt = reason
        queue(REQUEST_MODE, DisplayEncoder.request(ids.nextId()))
    }

    private fun acknowledged() {
        if (granted) return render()
        phase = WAITING
        when (attempt) {
            Attempt.OPENING -> {
                prompt = SessionTimer(3000)
                if (echo) return request(Attempt.ECHO)
            }
            Attempt.ECHO -> Unit // Preserve the prompt relative to the first ACK.
            Attempt.FINAL, Attempt.MANUAL -> prompt = SessionTimer(2000)
        }
        deadline = SessionTimer(if (lastAttempt) 10000 else 5000)
    }

    private val lastAttempt get() = attempt == Attempt.FINAL || attempt == Attempt.MANUAL

    fun retry() {
        if (phase != WAITING || hint != GrantHint.RETRY_AVAILABLE) return
        clearHint()
        request(Attempt.MANUAL)
    }

    fun elapsed(timer: SessionTimer) {
        if (timer === prompt) {
            prompt = null
            hint = if (lastAttempt) GrantHint.STEERING_PAD else GrantHint.AUTOMATIC
            return
        }
        if (timer !== deadline) return
        deadline = null
        val queued = pending
        val sent = awaiting
        when {
            queued != null -> fail(SessionFailure(SessionError.OPERATION_TIMEOUT, queued.kind, queued.id))
            sent != null -> {
                awaiting = null
                val error = SessionFailure(SessionError.MISSING_REPLY, sent.kind, sent.id)
                if (sent.kind == WRITE_ASSIGNMENT) finishRecord(error) else fail(error)
            }
            phase == WAITING -> {
                prompt = null
                if (lastAttempt) hint = GrantHint.RETRY_AVAILABLE else request(Attempt.FINAL)
            }
        }
    }

    fun input(payload: ByteArray): PressResult {
        val event = InputDecoder.decode(payload) ?: return PressResult.INVALID
        return when (event) {
            FunctionId.MODE_HU, FunctionId.MODE_SAB -> mode(event == FunctionId.MODE_SAB)
            else -> press(event)
        }
    }

    /** Called only for physical input when the user explicitly armed the current player.
     * A consumed key must never also turn the page. No player or credentials live here. */
    fun consumeMusicKey(payload: ByteArray, page: PageConfirmation): Boolean {
        if (stand == null || phase != RUNNING || !granted || page !== confirmation ||
            page.stand?.musicOpen != true || pending != null || awaiting != null) return false
        val key = InputDecoder.decode(payload) ?: return false
        if (key != FunctionId.PREVIOUS && key != FunctionId.NEXT && key != FunctionId.SELECT)
            return false
        inputCount++
        lastButton = key
        return true
    }

    /** A delayed mirror event belongs to the confirmed page on which it was made. */
    fun mirror(button: FunctionId, page: PageConfirmation?): PressResult = when {
        button.value !in 1..8 -> PressResult.INVALID
        page == null || page !== confirmation -> PressResult.IGNORED
        else -> press(button)
    }

    /** Empty samples restore fixtures. Empty menus leave the current order intact. */
    fun configureCockpit(
        menu: List<DemoFeature>, weather: List<DemoSample>, navigation: List<DemoSample>
    ): Boolean {
        val demo = cockpit ?: return false
        if (phase == FAILED || phase == STOPPED || phase == LOST) return false
        if (!demo.configure(menu, weather, navigation)) return false
        refreshDisplay()
        return true
    }

    fun updateStand(navigation: String?, weather: String?, music: String?): Boolean {
        val menu = stand ?: return false
        if (phase == FAILED || phase == STOPPED || phase == LOST) return false
        if (menu.update(navigation, weather, music)) refreshDisplay()
        return true
    }

    /** Only the adapter holding this *unsent* page may refresh it during its rate-limit delay. */
    fun refreshUnsentStand(operation: SessionOperation) {
        if (stand == null || operation !== pending || operation.kind != WRITE_PAGE || !refreshPending) return
        pending = null
        deadline = null
        render()
    }

    private fun refreshDisplay() {
        refreshPending = true
        if (phase == RUNNING && granted && pending == null && awaiting == null && confirmation?.popup == null)
            render()
    }

    /** Only the captured, confirmed question can be retired by the phone's 10 s timer. */
    fun expireGarage(page: PageConfirmation?): Boolean {
        if (page !== confirmation || page?.cockpit?.garageConfirming != true) return false
        if (cockpit?.garage?.expire() != true) return false
        refreshDisplay()
        return true
    }

    /** Local exercise independent of the simulated link, its grant and write queue. */
    fun advanceSosTest(test: SosTest, elapsedSeconds: Int): Boolean {
        val demo = cockpit ?: return false
        if (!demo.sos.advance(test, elapsedSeconds)) return false
        if (demo.showsSos) refreshDisplay()
        return true
    }

    fun cancelSosTest(test: SosTest): Boolean {
        val demo = cockpit ?: return false
        if (!demo.sos.cancel(test)) return false
        if (demo.showsSos) refreshDisplay()
        return true
    }

    private inline fun demoAction(page: PageConfirmation?, act: (DemoCockpit) -> Boolean): PressResult {
        val demo = cockpit ?: return PressResult.IGNORED
        if (phase != RUNNING || !granted || page == null || page !== confirmation || page.popup != null)
            return PressResult.IGNORED
        if (pending != null || awaiting != null) return PressResult.BUSY
        return if (act(demo)) PressResult.DELIVERED else PressResult.IGNORED
    }

    fun openDemo(feature: DemoFeature, page: PageConfirmation?) = demoAction(page) {
        if (!it.open(feature)) return@demoAction false
        render()
        true
    }

    fun stepSample(forward: Boolean, page: PageConfirmation?) = demoAction(page) {
        if (!it.step(forward)) return@demoAction false
        render()
        true
    }

    fun showPopup(page: PageConfirmation?) = demoAction(page) {
        if (it.garage.confirming || (it.showsSos && sosTest != null)) return@demoAction false
        queue(WRITE_POPUP, DisplayEncoder.popup(
            ids.nextId(), background, null, DisplayText(DEMO_POPUP, 0), null, null
        ))
        true
    }

    /** Only a more important hint can replace a confirmed timed hint. No backlog
     * of obsolete turns. An untimed manual test popup remains exclusive. */
    fun showNotice(notice: DemoNotice, page: PageConfirmation?): PressResult {
        val demo = cockpit ?: return PressResult.IGNORED
        if (phase != RUNNING || !granted || page == null || page !== confirmation ||
            demo.garage.confirming || sosTest != null) return PressResult.IGNORED
        if (pending != null || awaiting != null) return PressResult.BUSY
        if (page.popup != null && (page.notice == null || page.notice.priority >= notice.priority))
            return PressResult.IGNORED
        submittedNotice = notice
        queue(WRITE_POPUP, notice.encode(ids.nextId(), background))
        return PressResult.DELIVERED
    }

    /** The receipt is the timer token. Never turn expiry into a synthetic handlebar press. */
    fun expireNotice(page: PageConfirmation?): Boolean {
        if (cockpit == null || page?.notice == null || page !== confirmation || !granted ||
            phase != RUNNING || pending != null || awaiting != null) return false
        queue(DISMISS_POPUP, DisplayEncoder.dismiss(ids.nextId()))
        return true
    }

    private fun press(button: FunctionId): PressResult {
        if (phase != RUNNING || !granted) return PressResult.IGNORED
        inputCount++
        lastButton = button
        val test = sosTest
        val visible = confirmation?.cockpit
        if (button == FunctionId.BACK && test != null &&
            visible?.feature == DemoFeature.SOS_TEST && visible.opened && confirmation?.popup == null) {
            cancelSosTest(test)
            return PressResult.DELIVERED
        }
        if (pending != null || awaiting != null) return PressResult.BUSY
        val menu = stand
        if (menu != null) {
            if (confirmation?.stand == null || !menu.press(button)) return PressResult.IGNORED
            render()
            return PressResult.DELIVERED
        }
        val demo = cockpit
        if (demo != null && confirmation?.popup != null) {
            if (button != FunctionId.SELECT && button != FunctionId.BACK && button != FunctionId.MENU)
                return PressResult.IGNORED
            queue(DISMISS_POPUP, DisplayEncoder.dismiss(ids.nextId()))
        } else if (demo != null) {
            if (demo.press(button)) render()
        } else if (button == FunctionId.NEXT || button == FunctionId.PREVIOUS) {
            desiredPage = if (confirmedPage == "Test A") "Test B" else "Test A"
            render()
        }
        return PressResult.DELIVERED
    }

    private fun mode(sab: Boolean): PressResult {
        // Core Bluetooth can deliver a notification before it confirms the subscription.
        if (phase == ASSIGNING || phase == SUBSCRIBING) {
            if (!inHondaMenu) return PressResult.IGNORED
            granted = sab // A fresh grant during reconnect still waits for the entire batch.
            return PressResult.MODE
        }
        if (phase != REQUESTING && phase != WAITING && phase != HONDA_MENU && phase != RUNNING)
            return PressResult.IGNORED
        if (!sab) {
            if (granted) {
                clearDisplay()
                inHondaMenu = true
                phase = HONDA_MENU
            } else if (measured && attempt == Attempt.OPENING && awaiting?.kind == REQUEST_MODE) {
                echo = true
            }
        } else if (!granted) {
            if (phase == REQUESTING && pending != null) {
                if (attempt == Attempt.OPENING) return PressResult.IGNORED
                // The first request was acknowledged. Withdraw only an unsent retry.
                pending = null
            }
            granted = true
            clearHint()
            if (awaiting == null) render()
        }
        return PressResult.MODE
    }

    private fun clearHint() {
        prompt = null
        hint = null
    }

    private fun clearDisplay() {
        clearHint()
        pending = null
        awaiting = null
        deadline = null
        granted = false
        lastButton = null
        desiredPage = "Test A"
        confirmation = null
        displaySnapshot = null
        submittedNotice = null
        refreshPending = false
        standSnapshot = null
        stand?.revoke()
        cockpit?.revoke()
        sentPage = null
    }

    private fun render() {
        inHondaMenu = false
        phase = RUNNING
        refreshPending = false
        val menu = stand
        if (menu != null) {
            val page = menu.snapshot()
            val old = confirmation?.stand
            if (old != null && old.header == page.header && old.text == page.text) {
                // A real track can have the same title as the fallback. Replace the input
                // token when availability changes even though the TFT bytes are identical.
                if (old.musicOpen != page.musicOpen) {
                    standSnapshot = page
                    confirmation = PageConfirmation(desiredPage, stand = page)
                }
                return
            }
            standSnapshot = page
            desiredPage = "Cockpit"
            queue(WRITE_PAGE, page.encode(ids.nextId(), background))
            return
        }
        val demo = cockpit
        val snapshot = demo?.submit()
        val current = confirmation?.cockpit
        displaySnapshot = snapshot
        // Volume and spoken hints are local. Never resend an unchanged TFT frame.
        if (snapshot != null && current != null && snapshot.header == current.header &&
            snapshot.title == current.title && snapshot.detail == current.detail &&
            snapshot.icon == current.icon && snapshot.opened == current.opened &&
            (snapshot.opened || (snapshot.count > 1) == (current.count > 1))) {
            demo.accept()
            confirmation = PageConfirmation(snapshot.title, snapshot)
            return
        }
        if (snapshot != null) desiredPage = snapshot.title
        val id = ids.nextId()
        val frame = snapshot?.encode(id, background) ?: DisplayEncoder.live(
            id, background, DisplayText("OpenSAB iOS", 0), 1,
            null, null, 1, null, DisplayText(desiredPage, 0), null
        )
        queue(WRITE_PAGE, frame)
    }
}
