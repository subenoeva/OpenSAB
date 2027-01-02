package com.opensab.cluster

import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.input.InputSource
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.withTrailingSpace
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.IndicatorOwner
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.ProjectionTimeoutException
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.projection.UnsupportedByClusterException
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.EnumMap
import kotlin.time.Duration.Companion.seconds

/** Offered a press made with this very popup confirmed on the cluster. True takes it. Any thread; must not block. */
fun interface PopUpPress {
    fun take(press: HandlebarEvent.ButtonPressed): Boolean
}

/** [keys] of the handlebar are kept from the page while [isActive]. Read on any thread; must not block. */
class KeyClaim(val keys: Set<FunctionId>, val isActive: () -> Boolean)

/**
 * The band under the page, for whoever has something to say in it. Each function has one place, a newer
 * content takes it from the older one, and the cluster shows the most urgent of them.
 */
interface PopUpBand {

    /**
     * [onPress] is part of what this popup is: the same text with another one is another popup, and has to
     * reach the cluster before it is offered a press.
     */
    fun show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress? = null)

    fun withdraw(function: PopUpFunction)

    /** Null gives the keys back. It says nothing about what is shown. */
    fun claimKeys(function: PopUpFunction, claim: KeyClaim?)
}

/** What covers the page. The [id] is of this appearance: the same call shown twice has two. */
class ShownPopUp(val id: String, val function: PopUpFunction, val content: PopUpContent)

/** What the cluster has confirmed in the band without covering the page. */
data class ShownStrip(val function: PopUpFunction, val content: PopUpContent)

/** The owner of the page under the band. */
interface PopUpHost {

    /** Returns once the page has nothing left to write. */
    suspend fun pageWritten()

    fun onCovered(popUp: ShownPopUp)
    fun onUncovered()

    /** The hold an idle strip may be written in, or null when the cluster has the screen or may have it. */
    fun idleHold(): ScreenHold? = null

    /** Null when there is none, or something covers the page. */
    fun onStrip(strip: ShownStrip?) = Unit
}

/**
 * The one writer of the band. Everybody else says what they want seen, and [settle] brings the cluster to
 * the most urgent of it, one write at a time and never the same popup twice.
 *
 * On a cluster with no popups each function lights its indicator instead.
 */
class DefaultPopUpBand(
    private val screenProjector: ScreenProjector,
    private val capabilities: VehicleCapabilitiesHolder,
    private val activeIndicators: ActiveIndicatorsPublisher,
    private val host: PopUpHost,
    private val nanoTime: () -> Long = System::nanoTime
) : PopUpBand {

    /** Told apart by instance: showing the same again after withdrawing it is another appearance. */
    private class Slot(val function: PopUpFunction, val content: PopUpContent, val onPress: PopUpPress?) {

        /** A press took it: the cluster may have dropped it, and showing the same again is another one. */
        @Volatile
        var isDismissed = false

        fun isSame(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress?): Boolean =
            this.function == function && this.content == content && this.onPress === onPress
    }

    /** The cluster took [slot], and the first moment it was known to. */
    private class Confirmed(val slot: Slot, val since: Long)

    /** The cluster accepted [slot], which only says something of an idle strip while the [hold] is the same. */
    private class Shown(val slot: Slot, val hold: ScreenHold?)

    /** What is being written. A removal is one with no [slot]. Only an idle strip has a [hold]. */
    private class InFlight(val slot: Slot?, val hold: ScreenHold? = null)

    private val lock = Any()

    // Under [lock].
    private val slots = EnumMap<PopUpFunction, Slot>(PopUpFunction::class.java)
    private var suspended = false

    /** Moves when what the cluster shows stops being known. */
    private var epoch = 0

    /** Moves when [visible] does, even if it comes back to the same one. */
    private var appearance = 0

    /** The wait after a press for the popup that was visible then, and that one only. */
    private var repaintWait: Job? = null
    private var scope: CoroutineScope? = null

    /** The last notice the host had of a strip. */
    private var told: ShownStrip? = null

    /** Holds while its slot is the visible one, and is changed only under [lock]. */
    @Volatile
    private var confirmed: Confirmed? = null

    @Volatile
    private var claims: Map<PopUpFunction, KeyClaim> = emptyMap()

    @Volatile
    private var inFlight: InFlight? = null

    /** What covers the page, until its removal has settled. */
    @Volatile
    var covering: ShownPopUp? = null
        private set

    // Of the writer.
    private val writing = Mutex()

    /** Set while what the cluster shows of it has the space at its end. */
    private var padded: Slot? = null

    /** What the cluster accepted last, or null if that is nothing or not known. */
    @Volatile
    private var shown: Shown? = null

    /** The last popup written, accepted or not, until the cluster confirms that it has none. */
    @Volatile
    private var sent: Slot? = null
    private var coveringSlot: Slot? = null
    private var appearances = 0L
    private val lit = mutableSetOf<PopUpFunction>()

    private val changes = MutableStateFlow(0L)
    private var job: Job? = null

    /**
     * The motorcycles whose cluster may still have something up, by address. It outlives the session on
     * purpose: a link that drops takes the chance to clear it along, and the next session with that same
     * motorcycle has to do it.
     */
    private val mayBeUpOn = MutableStateFlow(emptySet<String?>())

    /** The next turn does not count: it is there for as long as the guidance. */
    val hasActiveOrPendingWork: Boolean
        get() = covering != null || synchronized(lock) { slots.keys.any { it.coversPage } }

    fun start(scope: CoroutineScope) {
        stop()
        synchronized(lock) { this.scope = scope }
        job = scope.launch {
            combine(changes, capabilities.state) { _, _ -> }.conflate().collect { settle() }
        }
    }

    /** Writes nothing: the link may be gone already. */
    fun stop() {
        job?.cancel()
        job = null
        claims = emptyMap()
        change {
            slots.clear()
            suspended = false
            scope = null
            forget()
        }
        afterChange()
        covering = null
        coveringSlot = null
        lit.clear()
    }

    override fun show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress?) {
        val isNew = synchronized(lock) {
            if (slots[function]?.let { !it.isDismissed && it.isSame(function, content, onPress) } == true) return
            change { slots[function] = Slot(function, content, onPress) }
            // By content and not by the mere change, because the writer may have picked the new one already.
            val current = inFlight
            val next = visible()
            current != null && next != null && !next.isAlready(current.slot)
        }
        if (isNew) {
            screenProjector.supersedePopUp()
            tellHost()
        } else {
            afterChange()
        }
    }

    /**
     * It supersedes nothing but an idle strip: what comes next may be nothing at all, and is waiting right
     * behind. With nothing to withdraw it still wakes the writer, whose last removal may have been lost.
     */
    override fun withdraw(function: PopUpFunction) {
        change { slots.remove(function) }
        afterChange()
    }

    /** All of them in one change, so that none is seen for a moment when the one above it goes. */
    fun withdrawAll(functions: Set<PopUpFunction>) {
        synchronized(lock) {
            if (functions.none { it in slots }) return
            change { slots.keys.removeAll(functions) }
        }
        afterChange()
    }

    override fun claimKeys(function: PopUpFunction, claim: KeyClaim?) = synchronized(lock) {
        claims = if (claim == null) claims - function else claims + (function to claim)
    }

    /** While suspended nothing is up. Whatever is still wanted afterwards has to reach the cluster anew. */
    fun setSuspended(suspended: Boolean) {
        synchronized(lock) {
            if (this.suspended == suspended) return
            change {
                this.suspended = suspended
                if (!suspended) slots.replaceAll { _, slot -> Slot(slot.function, slot.content, slot.onPress) }
            }
        }
        afterChange()
    }

    /** The cluster may have lost what it showed, so it is written again if it still has to be there. */
    fun forgetShown() {
        change { forget() }
        afterChange(keepsRide = false)
    }

    private fun forget() {
        shown = null
        sent = null
        confirmed = null
        epoch++
    }

    /** The one way to touch what is wanted: a confirmation does not outlive its popup, and the writer wakes. */
    private fun change(edit: () -> Unit) = synchronized(lock) {
        val before = visible()
        edit()
        val now = visible()
        if (confirmed?.slot !== now) confirmed = null
        if (before !== now) {
            appearance++
            repaintWait?.cancel()
        }
        changes.value++
    }

    /**
     * What a change leaves to do out of [lock]: others have locks of their own. An idle strip nobody wants
     * any more is not written a second time. The other functions keep their resends.
     */
    private fun afterChange(keepsRide: Boolean = true) {
        val isStale = synchronized(lock) {
            val writing = inFlight?.slot
            writing != null && writing.function in PopUpFunction.IDLE_STRIPS && visible()?.isAlready(writing) != true
        }
        if (isStale) screenProjector.supersedePopUp()
        tellHost(keepsRide)
    }

    /**
     * Tells the host which strip is up, out of [lock] and only if that has changed. None, as soon as it stops
     * being wanted or known. The ride is refreshed every few seconds, so with [keepsRide] its last figures
     * stand until the cluster has the new ones.
     */
    private fun tellHost(keepsRide: Boolean = true) {
        val strip = synchronized(lock) {
            val up = confirmed?.slot?.takeIf { !it.function.coversPage }?.let { ShownStrip(it.function, it.content) }
            val isRideStill = keepsRide && visible()?.function == PopUpFunction.RIDE_SUMMARY
            val now = up ?: told?.takeIf { isRideStill && it.function == PopUpFunction.RIDE_SUMMARY }
            if (now == told) return
            told = now
            now
        }
        host.onStrip(strip)
    }

    /** Under [lock]. */
    private fun visible(): Slot? =
        if (suspended || !capabilities.state.value.supportsModals) null else slots.values.minByOrNull { it.function.rank }

    /** With nobody to offer presses to, what it says is all there is to a popup. */
    private fun Slot.isAlready(other: Slot?): Boolean =
        this === other ||
            (onPress == null && other != null && !other.isDismissed && other.isSame(function, content, onPress = null))

    /**
     * Whether the popup on the cluster takes [press]. Only one that the cluster had confirmed before it was
     * made: nobody answers what they could not see.
     */
    fun takePress(press: HandlebarEvent.ButtonPressed): Boolean {
        val current = confirmed ?: return false
        if (press.source != InputSource.HANDLEBAR || press.pressedAt <= current.since) return false
        return current.slot.onPress?.take(press) ?: false
    }

    /**
     * Whether no page may hear [press], which [takePress] has already let through. The popup it was meant
     * for may be on its way, refused or on its way out, and the page behind it would act on another call.
     */
    fun keepsFromPage(press: HandlebarEvent.ButtonPressed): Boolean =
        press.source == InputSource.HANDLEBAR && claims.any { (function, claim) ->
            press.functionId in claim.keys && (claim.isActive() || covering?.function == function)
        }

    /**
     * The cluster has seen [press], taken by whoever it was. Where that makes it drop the band, the popup of
     * that moment is painted again [REPAINT_AFTER] the last press, unless anything has come or gone since.
     * One that is only there for a moment goes instead: the rider has seen it, and may have pressed for that.
     */
    fun onPress(press: HandlebarEvent.ButtonPressed) {
        if (!capabilities.state.value.quirks.repaintPopUpAfterPress) return
        if (press.source != InputSource.HANDLEBAR || press.functionId !in KEYS_THAT_DROP_IT) return
        synchronized(lock) {
            val slot = visible() ?: return
            if (slot.function.repaintsAfterPress) {
                waitToRepaint(slot)
            } else {
                val scope = scope ?: return
                slot.isDismissed = true
                // What the cluster has may be an earlier one that says the same.
                sent?.takeIf { it.function == slot.function }?.isDismissed = true
                // Not here: whoever received the press still has to offer it to the others.
                val _ = scope.launch { dismiss(slot) }
            }
        }
    }

    /** Takes down [slot] and no other that came after it. What was under it may have been dropped as well. */
    private fun dismiss(slot: Slot) {
        synchronized(lock) {
            if (slots[slot.function] !== slot) return
            val wasVisible = visible() === slot
            change { slots.remove(slot.function) }
            // One that had come up over it was written after the press.
            if (wasVisible) visible()?.takeIf { it.function.repaintsAfterPress }?.let(::waitToRepaint)
        }
        afterChange()
    }

    /** Under [lock], and with [slot] visible. */
    private fun waitToRepaint(slot: Slot) {
        val scope = scope ?: return
        val pressedOn = appearance
        repaintWait?.cancel()
        repaintWait = scope.launch {
            delay(REPAINT_AFTER)
            // Apart, because what cancels the wait must not cut a write halfway.
            scope.launch { repaint(slot, pressedOn) }
        }
    }

    private suspend fun repaint(slot: Slot, pressedOn: Int) = writing.withLock {
        val writtenIn: Int
        val sending: InFlight
        synchronized(lock) {
            if (visible() !== slot || appearance != pressedOn) return@withLock
            writtenIn = epoch
            sending = admit(slot, writtenIn) ?: return@withLock
        }
        // The cluster ignores the text it already has.
        val pads = padded !== slot
        val content = if (pads) slot.content.padded() else slot.content
        shown = null
        sent = slot
        inFlight(sending) { screenProjector.showPopUp(slot.function, content) }
            .onSuccess {
                onAccepted(slot, sending.hold, writtenIn)
                padded = slot.takeIf { pads }
            }
            .onFailure {
                Log.w(it, "Could not paint the %s popup again", slot.function)
                onFailed(slot, it)
            }
    }

    private fun PopUpContent.padded(): PopUpContent = copy(text = withTrailingSpace(text))

    /**
     * Whether [next] needs the space to be taken for another one: a press dropped one with its text, which the
     * cluster ignores if it comes again. Trying again repeats what was written the first time.
     */
    private fun needsPadding(next: Slot): Boolean {
        val last = sent ?: return false
        if (last === next) return padded === next
        return last.isDismissed && last.content == next.content && padded !== last
    }

    /** Whether the cluster of the motorcycle at [address] may still have something up. */
    fun mayBeUpOn(address: String): Boolean = address in mayBeUpOn.value

    /** Someone else took it down on that motorcycle, so its next session has nothing to clear. */
    fun onCleared(address: String) = mayBeUpOn.update { it - address }

    /**
     * Brings the cluster to what it should show. On return it has, or it did not take it, or the write has
     * failed [ATTEMPTS] times.
     */
    suspend fun settle() = writing.withLock {
        for (attempt in 1..ATTEMPTS) {
            if (attempt > 1) delay(RETRY_AFTER)
            // An alert goes out before the band it takes down.
            host.pageWritten()
            if (write(isLast = attempt == ATTEMPTS)) break
        }
    }

    /** Returns whether there is no point in trying again until something changes. */
    private suspend fun write(isLast: Boolean): Boolean {
        lightIndicators()
        val vehicle = capabilities.vehicleAddress
        val writtenIn: Int
        val next: Slot?
        val isThere: Boolean
        synchronized(lock) {
            writtenIn = epoch
            next = visible()
            isThere = next != null && isConfirmed(next)
        }
        if (isThere) {
            tellHost()
            return true
        }
        if (next == null) {
            if (vehicle !in mayBeUpOn.value || !capabilities.state.value.supportsModals) {
                uncover()
                return true
            }
            shown = null
            val result = inFlight(InFlight(slot = null)) { screenProjector.clearPopUp() }
                .onSuccess {
                    sent = null
                    mayBeUpOn.update { it - vehicle }
                }
                .onFailure { Log.w(it, "Could not clear the band under the page") }
            val isSettled = result.isSettled()
            // The page is the rider's again, even if the cluster never said so.
            if (isSettled || isLast) uncover()
            return isSettled
        }

        if (next.function.coversPage && next !== coveringSlot) cover(next)
        val sending = admit(next, writtenIn)
        if (sending == null) {
            // What kept it from being written wakes the writer as well, but the page may be still covered.
            uncover()
            return true
        }
        mayBeUpOn.update { it + vehicle }
        // Sent before it is confirmed: if the Receipt never comes, either of the two may be up.
        shown = null
        val pads = needsPadding(next)
        padded = next.takeIf { pads }
        sent = next
        val content = if (pads) next.content.padded() else next.content
        val result = inFlight(sending) { screenProjector.showPopUp(next.function, content) }
            .onSuccess { onAccepted(next, sending.hold, writtenIn) }
            .onFailure {
                Log.w(it, "Could not project the %s popup", next.function)
                onFailed(next, it)
            }
        val isSettled = result.isSettled()
        if (!next.function.coversPage && (isSettled || isLast)) uncover()
        return isSettled
    }

    /**
     * Under [lock], and with [next] visible. Whether the cluster has it, and so there is nothing to write. One
     * that lost its confirmation without leaving the cluster gets it back, if its Receipt still counts.
     */
    private fun isConfirmed(next: Slot): Boolean {
        if (confirmed?.slot === next) return next.isAlready(shown?.slot)
        val last = shown ?: return false
        if (next.onPress != null || !next.isAlready(last.slot)) return false
        if (next.function in PopUpFunction.IDLE_STRIPS && host.idleHold() != last.hold) return false
        confirmed = Confirmed(next, nanoTime())
        return true
    }

    /**
     * Marks [slot] as what is being written, unless it is an idle strip that may not be: one that is no
     * longer wanted, or with no screen to be seen on. Null then.
     */
    private fun admit(slot: Slot, writtenIn: Int): InFlight? = synchronized(lock) {
        val sending = if (slot.function in PopUpFunction.IDLE_STRIPS) {
            if (visible() !== slot || epoch != writtenIn) return null
            InFlight(slot, host.idleHold() ?: return null)
        } else {
            InFlight(slot)
        }
        inFlight = sending
        sending
    }

    /**
     * One that was confirmed already is still the one the rider has been looking at. Of an idle strip the
     * Receipt counts only while it is wanted and in the same [hold] it was written in.
     */
    private fun onAccepted(slot: Slot, hold: ScreenHold?, writtenIn: Int) {
        synchronized(lock) {
            if (writtenIn != epoch) return
            if (slot.function in PopUpFunction.IDLE_STRIPS && (visible() !== slot || host.idleHold() != hold)) return
            shown = Shown(slot, hold)
            if (visible() === slot && confirmed?.slot !== slot) confirmed = Confirmed(slot, nanoTime())
        }
        tellHost()
    }

    /**
     * What the cluster shows is not known, so of a strip the host is told that there is none. Not when the
     * ride gave way to its own next figures: those decide.
     */
    private fun onFailed(slot: Slot, cause: Throwable) {
        if (slot.function.coversPage) return
        val isRefreshed = synchronized(lock) {
            if (confirmed?.slot === slot) confirmed = null
            cause is ProjectionSupersededException && visible() !== slot
        }
        tellHost(keepsRide = isRefreshed)
    }

    private fun cover(slot: Slot) {
        coveringSlot = slot
        val popUp = ShownPopUp("popup-${++appearances}", slot.function, slot.content)
        covering = popUp
        host.onCovered(popUp)
    }

    private fun uncover() {
        // One that covers it as well is right behind, and the page would only be written to be hidden again.
        if (covering == null || synchronized(lock) { visible() }?.function?.coversPage == true) return
        coveringSlot = null
        covering = null
        host.onUncovered()
    }

    private suspend fun lightIndicators() {
        val wanted = synchronized(lock) {
            if (suspended || capabilities.state.value.supportsModals) emptySet() else slots.keys.toSet()
        }
        for (function in PopUpFunction.entries) {
            val indicator = function.indicator ?: continue
            val isWanted = function in wanted
            if (isWanted == function in lit) continue
            activeIndicators.set(indicator, isWanted, IndicatorOwner.POPUP)
            if (isWanted) lit += function else lit -= function
        }
    }

    private suspend fun inFlight(sending: InFlight, write: suspend () -> Result<Receipt>): Result<Receipt> {
        inFlight = sending
        return try {
            write()
        } finally {
            inFlight = null
        }
    }

    /** The gateway has asked again for what the cluster did not answer, and a refusal would be repeated. */
    private fun Result<Receipt>.isSettled(): Boolean = when (exceptionOrNull()) {
        null, is ProjectionRejectedException, is ProjectionTimeoutException, is ProjectionSupersededException,
        is UnsupportedByClusterException -> true
        else -> false
    }

    private companion object {
        const val ATTEMPTS = 3
        val RETRY_AFTER = 1.seconds
        val REPAINT_AFTER = 3.seconds

        /** The others change the screen or say nothing to it. */
        val KEYS_THAT_DROP_IT = setOf(
            FunctionId.PREVIOUS, FunctionId.NEXT, FunctionId.BACK, FunctionId.SELECT,
            FunctionId.VOLUME_UP, FunctionId.VOLUME_DOWN
        )
    }
}
