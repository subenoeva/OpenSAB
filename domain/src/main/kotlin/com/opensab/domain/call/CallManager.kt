package com.opensab.domain.call

import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.AudioFocusLease
import com.opensab.logging.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * Publishes the live call state and holds the call's audio focus, and that is all it owns: the
 * PHONE bit of the status bar is lit on the cluster side from [activeCall] (`CallIndicator`).
 */
interface CallManager {

    /** Watched by `CallInterruptSource` to decide when the call page claims the screen. */
    val activeCall: StateFlow<CallInfo?>

    /**
     * It does not listen to the handlebar and does not post a modal. An incoming call reaches the
     * rider as a page on the interrupt stack, and **that page owns the press** — `SELECT` answers
     * and `BACK` rejects through `CallPageProvider.onInput`, like every other page in the engine.
     * A collector here would be a second owner of the same press, which is what made the cluster
     * answer a call the mirror had labelled "dismiss".
     */
    fun start(scope: CoroutineScope)

    fun stop()

    /** The session closes, but its link may come back: goes on watching the calls, and takes no order meanwhile. */
    fun detach() = stop()

    /** The link came back. The calls that are still on are the ones they were, [CallInfo.id] included. */
    fun resume(scope: CoroutineScope) = start(scope)
}

/**
 * Single owner of the live call — its status, its identity, its timestamp and its audio focus. The
 * platform edge translates and posts; it never decides and never keeps state.
 *
 * It answers to two types on purpose. [CallManager] is what the engine watches and [TelecomAdapter]
 * is what the call page acts through, and they are the same object because the commands that came
 * with the notification live next to the state they act on: "which call is live" and "how to act on
 * it" cannot drift apart if nobody can hold one without the other.
 *
 * An answer is not taken as given because it was sent. While the same call goes on ringing the other way
 * of answering is tried, once, and then the rider is told through [CallInfo.answerFailed]. The same goes
 * for turning it down and [CallInfo.endFailed].
 *
 * **Two kinds of call.** The one of the phone is what the system says of its lines, see [PhoneCallTracker],
 * and the system acts on it. The one an app makes over the internet is what its notification says, and has
 * the buttons of that notification. A phone that does not tell its lines has its calls taken as the second.
 *
 * @param notifications one instance per graph, built by `NotificationModule`.
 * @param phone the lines of the phone, and the other way of answering for its own calls.
 * **Who hears and who decides.** What the phone tells is heard from [start] to [stop] and queued in
 * [Watch.pending]. One coroutine at a time takes it from there: on the thread of the session, like the
 * orders, or on [watchScope] while there is none. Changing it over loses nothing and mixes up no order.
 *
 * @param watchScope where the calls are watched while a lost link may still come back. Null watches them
 *   within the session only, and then [detach] is [stop].
 * @param nowMillis injected so the suite can move it and watch the timestamp not move.
 */
class DefaultCallManager(
    private val notifications: CallNotificationBus,
    private val audioFocus: AudioFocus,
    private val phone: PhoneCalls = NoPhoneCalls,
    private val watchScope: CoroutineScope? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis
) : CallManager, TelecomAdapter {

    /**
     * Identity starts at the notification key, which the platform keeps stable across RINGING and
     * ACTIVE. A repost of the same call is a `copy(...)` of the very same [CallInfo] and never a new
     * one, so `CallInterruptSource` re-emits one page instance for the whole call and the engine
     * tells pages apart by reference. [LiveCall.reposted] tells when a key has gone on to another
     * call. The timestamp is stamped once, when the call first appears, so an identical repost
     * produces an **equal** value and this flow stays quiet.
     */
    private val _activeCall = MutableStateFlow<CallInfo?>(null)
    override val activeCall: StateFlow<CallInfo?> = _activeCall.asStateFlow()
    override val currentCall: StateFlow<CallInfo?> get() = activeCall

    private var currentKey: String? = null
    private var current: LiveCall? = null
    private var lastId = 0L

    /**
     * The other calls still live, by key, oldest first: a second call takes the screen, and when it
     * goes the one under it comes back instead of the manager forgetting a call that is still on.
     */
    private val heldCalls = LinkedHashMap<String, LiveCall>()

    /**
     * @property keyIsShared a call has come in over another under this key. From then on a repost may
     *   be about either, or about a third.
     * @property covered the call this one came in over under the same key. Kept to recognise it if it
     *   comes back, and never to act on it: its handles are not in the notification any more.
     */
    private class LiveCall(
        val call: CallInfo,
        val posted: CallNotificationEvent.Posted,
        val keyIsShared: Boolean = false,
        val covered: LiveCall? = null
    ) {
        val commands: CallCommands get() = posted.commands

        fun with(call: CallInfo) = LiveCall(call, posted, keyIsShared, covered)
    }

    /**
     * What this key is about now. **When in doubt, another call**: a press that gets lost can be made
     * again, and one that reaches somebody else cannot be taken back. Under a shared key another name or
     * number is another call, whatever its handles, and the same ones prove nothing: hidden callers
     * all look alike.
     */
    private fun LiveCall.reposted(parsed: CallInfo, event: CallNotificationEvent.Posted): LiveCall {
        val commands = event.commands
        val comesInOverIt = call.status == CallStatus.ACTIVE && parsed.status == CallStatus.RINGING
        val sameCaller = call.callerName == parsed.callerName && call.callerNumber == parsed.callerNumber
        val same = when {
            comesInOverIt -> null
            !keyIsShared -> this
            !sameCaller -> null
            // The covered one was up, and a call that is up does not go back to ringing.
            else -> listOfNotNull(this, covered.takeIf { parsed.status == CallStatus.ACTIVE })
                .singleOrNull { commands.hasSameHandlesAs(it.commands) }
        }
        return LiveCall(
            call = same?.call?.copy(
                callerName = parsed.callerName,
                callerNumber = parsed.callerNumber,
                status = parsed.status,
                answerFailed = same.call.answerFailed && parsed.status == CallStatus.RINGING &&
                    event.isTheCallOf(same.posted) != Sameness.ANOTHER,
                endFailed = same.call.endFailed && parsed.status == same.call.status
            ) ?: parsed.asNewCall(),
            posted = event,
            keyIsShared = keyIsShared || comesInOverIt,
            covered = when {
                comesInOverIt -> this
                parsed.status == CallStatus.RINGING -> covered
                else -> null
            }
        )
    }

    private fun CallInfo.asNewCall() = copy(timestamp = nowMillis(), id = ++lastId)

    /** Of the session, which is where the orders run. Null without one, and then no order is taken. */
    @Volatile
    private var scope: CoroutineScope? = null
    private var answering: Answering? = null

    private class Answering(val call: CallIdentity, val job: Job, val again: SendChannel<CallInfo>? = null)

    /** Whoever is being told if the call they turned down goes on. */
    private var ending: Answering? = null

    private val line = PhoneCallTracker(newId = { ++lastId }, nowMillis = nowMillis)

    /** What has been told and not dealt with yet. */
    private sealed interface Told {
        class Lines(val lines: PhoneLines?) : Told
        class Event(val event: CallNotificationEvent) : Told
    }

    /** One stretch of listening, from [start] to [stop]. */
    private class Watch {
        val pending = ArrayDeque<Told>()
        val news = Channel<Unit>(Channel.CONFLATED)
        var listening: Job? = null
    }

    /** Whoever decides now. The one before may still be running, and finds that it is not its turn. */
    private class Turn(val scope: CoroutineScope) {
        var deciding: Job? = null
        var focus: Job? = null

        fun cancel() {
            deciding?.cancel()
            focus?.cancel()
        }
    }

    /**
     * Everything the phone tells is dealt with under it, and so are the changes of [turn] and [watch]:
     * the end of a recovery comes on any thread. The orders do not need it, for they run on the thread
     * that decides as long as there is a session.
     */
    private val lock = Any()
    private var watch: Watch? = null
    private var turn: Turn? = null

    /**
     * The audio focus of the live call, held for the span of the call and not of the page that
     * shows it: the rider dismisses the page while the call goes on, and the call ends while he is
     * looking at something else. That span is this class's — it is the span of [activeCall], the
     * same one the cluster lights the PHONE bit for — so the focus lives next to the call instead of
     * acquiring a second owner.
     */
    private var focusLease: AudioFocusLease? = null

    /** Whether a call is live as far as the focus is concerned; a denied request still counts. */
    private var focusAsked = false

    override fun start(scope: CoroutineScope) = synchronized(lock) {
        stop()
        Log.i("Starting CallManager service")
        this.scope = scope
        val watch = Watch()
        this.watch = watch
        watch.listening = (watchScope ?: scope).launch { listen(watch, decides = watchScope == null) }
        takeTurn(watch, scope)
    }

    /**
     * If it is on the thread of the session it [decides] too: one more wait in the queue of that thread would
     * let a press made after the news go ahead of them, and act on a call that is over.
     */
    private fun CoroutineScope.listen(watch: Watch, decides: Boolean) {
        val linesTold = CompletableDeferred<Unit>()
        launch {
            phone.lines.collect {
                tell(watch, Told.Lines(it), decides)
                linesTold.complete(Unit)
            }
        }
        launch {
            // So that a call already there is not taken first for one of an app, and announced twice.
            withTimeoutOrNull(LINES_GRACE) { linesTold.await() }
            notifications.events.collect { tell(watch, Told.Event(it), decides) }
        }
    }

    private fun tell(watch: Watch, told: Told, decides: Boolean) {
        synchronized(lock) { watch.pending.addLast(told) }
        if (decides) catchUp() else watch.news.trySend(Unit)
    }

    /** On the thread that decides. */
    private fun catchUp(): Unit = synchronized(lock) {
        val watch = watch ?: return
        val mine = turn ?: return
        while (decideNext(watch, mine)) Unit
    }

    /** Under [lock]. */
    private fun takeTurn(watch: Watch, scope: CoroutineScope) {
        turn?.cancel()
        val mine = Turn(scope)
        turn = mine
        mine.deciding = scope.launch {
            // Before waiting for news: whoever was at it may have taken them and not got to them.
            while (true) {
                while (decideNext(watch, mine)) Unit
                watch.news.receive()
            }
        }
        // The music pauses for as long as a call is live. The cluster lights PHONE from this very
        // flow (`CallIndicator`), so the focus and the bit answer the same question and cannot
        // drift apart. `TRANSIENT` and not `MAY_DUCK`: a conversation the rider has to hold is not
        // something to talk over.
        mine.focus = scope.launch {
            _activeCall.collect { call ->
                synchronized(lock) { if (turn === mine) setCallAudioFocus(call != null) }
            }
        }
    }

    /** One at a time, so that the turn can change between any two. False when there is nothing left to do. */
    private fun decideNext(watch: Watch, mine: Turn): Boolean = synchronized(lock) {
        if (turn !== mine) return false
        when (val told = watch.pending.removeFirstOrNull() ?: return false) {
            is Told.Lines -> onLines(told.lines)
            is Told.Event -> onEvent(told.event)
        }
        true
    }

    override fun detach() {
        val watching = watchScope ?: return stop()
        synchronized(lock) {
            val watch = watch ?: return
            Log.i("The session is gone and its link may come back: still watching the calls")
            scope = null
            handOver(watch, watching)
        }
    }

    override fun resume(scope: CoroutineScope): Unit = synchronized(lock) {
        val watch = watch?.takeIf { watchScope != null } ?: return start(scope)
        this.scope = scope
        handOver(watch, scope)
    }

    /** Under [lock]. The orders under way die with the session that gave them, and the calls stay as they are. */
    private fun handOver(watch: Watch, to: CoroutineScope) {
        dropOrders()
        val waitedForName = nameless != null
        dropNameless()
        takeTurn(watch, to)
        if (waitedForName) showPhone()
    }

    private fun dropOrders() {
        answering?.job?.cancel()
        answering = null
        ending?.job?.cancel()
        ending = null
    }

    override fun stop() = synchronized(lock) {
        watch?.listening?.cancel()
        watch = null
        turn?.cancel()
        turn = null
        dropOrders()
        dropNameless()
        scope = null
        line.reset()
        forget()
        // The collector that owned the focus is gone, so the last release has to be explicit, and
        // without a coroutine: a manager that has stopped can never be asked to give the music back
        // later.
        setCallAudioFocus(false)
    }

    /** Idempotent on both edges: thirteen reposts of one call take the focus once. */
    private fun setCallAudioFocus(callIsLive: Boolean) {
        if (callIsLive == focusAsked) return
        focusAsked = callIsLive
        if (callIsLive) {
            focusLease = audioFocus.request(AudioFocusKind.TRANSIENT)
        } else {
            focusLease?.abandon()
            focusLease = null
        }
    }

    /** An order is given on what is known, so what has been told and not dealt with yet goes before it. */
    private fun takesOrders(): Boolean {
        if (scope == null) return false
        catchUp()
        return true
    }

    override fun acceptCall(shown: CallInfo) {
        if (!takesOrders()) return
        if (stillOn(shown, "Answering")?.call?.status != CallStatus.RINGING) return
        val ongoing = answering?.takeIf { it.job.isActive }
        if (ongoing?.call == shown.identity) return
        ongoing?.job?.cancel()
        if (ending?.call == shown.identity) ending?.job?.cancel()
        // Undispatched, so that the post compared is the one pressed.
        val job = scope?.launch(start = CoroutineStart.UNDISPATCHED) { if (shown.isKnownById) answerPhone(shown) else answer(shown) } ?: return
        answering = Answering(shown.identity, job)
    }

    /**
     * Each way of answering once, and only while it is certain that what rings is the call that was pressed.
     *
     * **Neither way names a call.** The phone answers whatever rings, and so does the button of Google Dialer,
     * which is the same one for every call. So before each try the notifications are read again, because the
     * event that ends this call may still be on its way here, and what is up is compared with the post that
     * was pressed and not with the last one seen, which may be the next call's. In doubt nothing is sent, and
     * the rider can press again on what is then on the screen.
     *
     * What is left is the instant between that reading and the order. Android has no way to answer one
     * given call, so a call that ends and another that rings within it cannot be told apart.
     */
    private suspend fun answer(shown: CallInfo) {
        mark(shown)
        val pressed = ringing(shown)?.posted ?: return
        val tried = mutableSetOf<AnswerRoute>()
        while (true) {
            val mayUsePhone = phone.mayActOnCallsOf(pressed.notification.packageName)
            val up = notifications.readShade()?.filter { CallNotificationParser.saysItIsACall(it.notification) }
            // Turning it down cancels this job; anything else that happened meanwhile shows here.
            if (ringing(shown) == null) return
            val same = when {
                up == null -> Sameness.UNKNOWN
                else -> up.find { it.notification.key == pressed.notification.key }?.isTheCallOf(pressed) ?: Sameness.ANOTHER
            }
            if (same == Sameness.ANOTHER) return
            if (up == null || same == Sameness.UNKNOWN) break
            val isAlone = up.none { it.notification.key != pressed.notification.key && it.mayRing }
            val route = routesFor(pressed, mayUsePhone && isAlone).firstOrNull { it !in tried } ?: break
            tried += route
            val sent = when (route) {
                AnswerRoute.NOTIFICATION -> pressed.commands.answer()
                AnswerRoute.PHONE -> phone.answerRingingCall()
            }
            Log.i("Answer through %s sent=%s", route, sent)
            if (sent) delay(ORDER_GRACE)
        }
        if (ringing(shown)?.posted?.isTheCallOf(pressed) in setOf(null, Sameness.ANOTHER)) return
        Log.w("The call still rings and was not answered")
        mark(shown, answerFailed = true)
    }

    /**
     * Best first. The notification's own button goes first, unless it has to open a screen: Android refuses
     * that to an app in the background and says nothing.
     */
    private fun routesFor(pressed: CallNotificationEvent.Posted, mayUsePhone: Boolean): List<AnswerRoute> = when {
        !mayUsePhone -> listOf(AnswerRoute.NOTIFICATION)
        pressed.commands.answerOpensScreen -> listOf(AnswerRoute.PHONE, AnswerRoute.NOTIFICATION)
        else -> listOf(AnswerRoute.NOTIFICATION, AnswerRoute.PHONE)
    }

    private enum class Sameness { SAME, UNKNOWN, ANOTHER }

    /**
     * Whether this post is about the ringing call of [pressed]. The very same post is; a later one only if
     * something says who calls and it is still them. Two hidden callers look alike, buttons included.
     */
    private fun CallNotificationEvent.Posted.isTheCallOf(pressed: CallNotificationEvent.Posted): Sameness {
        val before = CallNotificationParser.parse(pressed.notification)
        val now = CallNotificationParser.parse(notification)
        val caller = CallNotificationParser.callerOf(notification)
        val sameButtons = commands === pressed.commands || commands.hasSameHandlesAs(pressed.commands)
        return when {
            sameButtons && notification == pressed.notification -> Sameness.SAME
            now?.status != CallStatus.RINGING -> Sameness.ANOTHER
            now.callerName != before?.callerName || caller != CallNotificationParser.callerOf(pressed.notification) -> Sameness.ANOTHER
            caller != null && sameButtons -> Sameness.SAME
            caller != null || sameButtons -> Sameness.UNKNOWN
            else -> Sameness.ANOTHER
        }
    }

    /** Whatever does not say it is up already: a call without `CallStyle` does not say which it is. */
    private val CallNotificationEvent.Posted.mayRing: Boolean
        get() = CallNotificationParser.liveStatus(notification) != CallStatus.ACTIVE

    private enum class AnswerRoute { NOTIFICATION, PHONE }

    private fun ringing(shown: CallInfo): LiveCall? = find(shown)?.takeIf { it.call.status == CallStatus.RINGING }

    /** What is left of the call that was pressed. */
    private sealed interface Look {
        data object Over : Look

        /** It may be another one, so nothing is sent. */
        data object Unsure : Look
        class Same(val call: PhoneCallTracker.Current, val up: List<CallNotificationEvent.Posted>) : Look
    }

    /**
     * Whether the call of the phone that was pressed is still the one an order would reach. No order names a
     * call, so everything is asked again right before each one: its SIM is the only one with a call, it is
     * in the same state, and nobody else is named instead of [shown], which is who was on the screen.
     */
    private suspend fun lookAt(shown: CallInfo): Look {
        val up = notifications.readShade()?.filter { it.notification.isOfThePhone }
        val lines = notifications.askSystem { phone.linesNow() }
        val call = line.current?.takeIf { it.id == shown.id && find(shown) != null } ?: return Look.Over
        val isThere = lines != null && lines.busy == setOfNotNull(call.sim) && lines.statusAfter(call.status) == call.status
        return if (up != null && isThere && up.mayBeOf(shown, call)) Look.Same(call, up) else Look.Unsure
    }

    /**
     * Nobody else may be named in the place of [shown]. The only call there is needs no name; one of two does,
     * unless nobody but the other is named.
     */
    private fun List<CallNotificationEvent.Posted>.mayBeOf(shown: CallInfo, call: PhoneCallTracker.Current): Boolean {
        val named = filter { it.status != null }.ifEmpty { filter { CallNotificationParser.callerOf(it.notification) != null } }
        val people = named.filter { it.status == call.status }.ifEmpty { named }
            .filterNot { call.status == CallStatus.RINGING && labels(listOf(it)).any(call.known::contains) }
        val isNameless = shown.callerName.isEmpty() && shown.callerNumber.isEmpty()
        return when {
            isNameless -> call.isOnly || people.isEmpty()
            people.isEmpty() -> call.isOnly
            else -> people.all { it.isOf(shown) }
        }
    }

    private fun CallNotificationEvent.Posted.isOf(shown: CallInfo) = CallNotificationParser.isOf(shown, notification)

    /** Answers the call of the phone. The system takes the one that rings, so in doubt nothing is sent, as in [answer]. */
    private suspend fun answerPhone(shown: CallInfo) {
        mark(shown)
        for (route in listOf(AnswerRoute.PHONE, AnswerRoute.NOTIFICATION)) {
            val look = lookAt(shown)
            if (look == Look.Over || ringing(shown) == null) return
            if (look !is Look.Same) break
            val sent = when (route) {
                AnswerRoute.PHONE -> phone.mayAct && phone.answerRingingCall()
                AnswerRoute.NOTIFICATION -> look.buttonsFor(shown, CallStatus.RINGING)?.answer() == true
            }
            Log.i("Answer the phone through %s sent=%s", route, sent)
            if (sent) delay(ORDER_GRACE)
        }
        if (ringing(shown) == null) return
        Log.w("The phone still rings and was not answered")
        mark(shown, answerFailed = true)
    }

    /** Those of the one notification that says [status], if it can only be about [shown]. */
    private fun Look.Same.buttonsFor(shown: CallInfo, status: CallStatus): CallCommands? =
        up.singleOrNull { it.status == status }?.takeIf { call.isOnly || it.isOf(shown) }?.commands

    /** Only the last press counts, so that one failure takes the place of the other. */
    private fun mark(shown: CallInfo, answerFailed: Boolean = false, endFailed: Boolean = false) {
        val live = find(shown) ?: return
        if (live.call.answerFailed == answerFailed && live.call.endFailed == endFailed) return
        val marked = live.with(live.call.copy(answerFailed = answerFailed, endFailed = endFailed))
        val key = currentKey
        if (live === current && key != null) {
            show(key, marked)
        } else {
            heldCalls.entries.firstOrNull { it.value === live }?.setValue(marked)
        }
    }

    /** Whoever turns a call down no longer wants it answered. */
    private fun stopAnswering(shown: CallInfo) {
        if (answering?.call == shown.identity) answering?.job?.cancel()
    }

    override fun rejectCall(shown: CallInfo) {
        if (!takesOrders()) return
        stopAnswering(shown)
        val found = stillOn(shown, "Rejecting") ?: return
        // The notification of a call that is up no longer carries the means to decline it.
        if (shown.isKnownById) endPhone(shown) else turnDown(shown, found, hangsUp = found.call.status == CallStatus.ACTIVE)
    }

    override fun endCall(shown: CallInfo) {
        if (!takesOrders()) return
        stopAnswering(shown)
        val found = stillOn(shown, "Hanging up") ?: return
        if (shown.isKnownById) endPhone(shown) else turnDown(shown, found, hangsUp = true)
    }

    /** With the button of the notification, at once. Whoever pressed is told if there is none or the call goes on. */
    private fun turnDown(shown: CallInfo, found: LiveCall, hangsUp: Boolean) {
        ending?.job?.cancel()
        mark(shown)
        val pressed = found.posted
        val sent = if (hangsUp) pressed.commands.disconnect() else pressed.commands.reject()
        val job = scope?.launch(start = CoroutineStart.UNDISPATCHED) {
            if (sent) delay(ORDER_GRACE)
            if (find(shown)?.posted?.isTheCallOf(pressed) in setOf(null, Sameness.ANOTHER)) return@launch
            Log.w("The call goes on and was not ended")
            mark(shown, endFailed = true)
        } ?: return
        ending = Answering(shown.identity, job)
    }

    /** Pressed again while the last press is being checked, it tries again without starting the wait over. */
    private fun endPhone(shown: CallInfo) {
        if (ending?.takeIf { it.job.isActive && it.call == shown.identity }?.again?.trySend(shown)?.isSuccess == true) return
        ending?.job?.cancel()
        mark(shown)
        val again = Channel<CallInfo>(Channel.CONFLATED)
        val job = scope?.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!endPhoneChecking(shown, again)) return@launch
            Log.w("The call of the phone goes on and was not ended")
            mark(shown, endFailed = true)
        } ?: return
        ending = Answering(shown.identity, job, again)
    }

    private enum class Order { SENT, NOT_SENT, UNSURE, OVER }

    /**
     * Each way of ending once, and Telecom once more for each press [again]. That an order was sent proves
     * nothing: some phones bring a hang up button that does not end a call that rings. Only the lines tell.
     *
     * @return whether that call is still there.
     */
    private suspend fun endPhoneChecking(shown: CallInfo, again: ReceiveChannel<CallInfo>): Boolean {
        var pressed = shown
        for (route in listOf(AnswerRoute.PHONE, AnswerRoute.NOTIFICATION)) {
            when (orderToEnd(pressed, route)) {
                Order.OVER -> return false
                Order.UNSURE -> return true
                Order.NOT_SENT -> continue
                Order.SENT -> withTimeoutOrNull(ORDER_GRACE) {
                    for (press in again) {
                        pressed = press
                        orderToEnd(press, AnswerRoute.PHONE)
                    }
                }
            }
        }
        return find(shown) != null
    }

    /**
     * The system ends the call that is up before the one that rings, whichever is on the screen. So it is only
     * asked when it is known to be the only one. Otherwise there is the button of its notification.
     */
    private suspend fun orderToEnd(shown: CallInfo, route: AnswerRoute): Order {
        val look = when (val look = lookAt(shown)) {
            Look.Over -> return Order.OVER
            Look.Unsure -> return Order.UNSURE
            is Look.Same -> look
        }
        val sent = when (route) {
            AnswerRoute.PHONE -> phone.mayAct && look.call.isOnly && phone.endCall()
            AnswerRoute.NOTIFICATION -> look.pressToEnd(shown)
        }
        Log.i("End the call of the phone through %s sent=%s", route, sent)
        return if (sent) Order.SENT else Order.NOT_SENT
    }

    private fun Look.Same.pressToEnd(shown: CallInfo): Boolean = when {
        call.status == CallStatus.ACTIVE -> buttonsFor(shown, CallStatus.ACTIVE)?.disconnect() == true
        up.any { it.status == CallStatus.RINGING } -> buttonsFor(shown, CallStatus.RINGING)?.reject() == true
        // The only call there is, and its notification takes it to be up.
        else -> call.isOnly && buttonsFor(shown, CallStatus.ACTIVE)?.disconnect() == true
    }

    /** That very call as it is now, in front or under another one, or null if it is over. */
    private fun stillOn(shown: CallInfo, what: String): LiveCall? {
        val found = find(shown)
        if (found == null) Log.i("%s dropped: that call is over", what) else Log.i("%s the call", what)
        return found
    }

    private fun allLive(): List<LiveCall> = listOfNotNull(current) + heldCalls.values

    private fun find(shown: CallInfo): LiveCall? = allLive().firstOrNull { it.call.isSameCallAs(shown) }

    private fun onEvent(event: CallNotificationEvent) = when (event) {
        is CallNotificationEvent.Posted -> onPosted(event)
        is CallNotificationEvent.Removed -> onRemoved(event.key)
        CallNotificationEvent.ListenerDisconnected -> {
            Log.w("Notification listener disconnected, dropping the live calls it told of")
            line.forgetNotices()
            (heldCalls.keys + listOfNotNull(currentKey)).filter { it != PHONE_KEY }.forEach(::onGone)
        }
    }

    private fun onLines(lines: PhoneLines?) {
        val before = line.current
        when {
            lines == null && line.isListening -> {
                val left = line.noticesOfWhatGoesOn()
                line.onLines(null)
                fromLinesToNotices(left)
            }
            lines != null && !line.isListening -> fromNoticesToLines(lines)
            else -> line.onLines(lines)
        }
        val now = line.current
        if (now?.status != before?.status || now?.id != before?.id) Log.i("The phone is %s (only call=%s)", now?.status, now?.isOnly)
        if (line.isListening) showPhone()
    }

    /** From here on the system tells. The call the notifications told of is that one, and is not shown as new. */
    private fun fromNoticesToLines(lines: PhoneLines) {
        val told = allLive().filter { it.posted.notification.isOfThePhone }
        told.drop(1).forEach { onGone(it.posted.notification.key) }
        val first = told.firstOrNull() ?: return line.onLines(lines)
        val key = first.posted.notification.key
        line.onLines(lines, told = first.call.id)
        if (line.current == null) onGone(key) else rekey(key, PHONE_KEY, first.with(first.call.copy(isKnownById = true)))
    }

    /** The system tells no more, as when it takes the permission away: what the notifications say is what there is. */
    private fun fromLinesToNotices(left: List<CallNotificationEvent.Posted>) {
        dropNameless()
        val calls = left.mapNotNull { post -> CallNotificationParser.parse(post.notification)?.let { it to post } }
        val page = (if (currentKey == PHONE_KEY) current else heldCalls[PHONE_KEY]) ?: return calls.forEach { onPosted(it.second) }
        val same = calls.firstOrNull { it.second.isOf(page.call) } ?: calls.lastOrNull() ?: return onGone(PHONE_KEY)
        for ((info, post) in calls - same) heldCalls[post.notification.key] = LiveCall(info.asNewCall(), post)
        val (info, post) = same
        rekey(PHONE_KEY, post.notification.key, LiveCall(info.copy(timestamp = page.call.timestamp, id = page.call.id), post))
    }

    private fun rekey(from: String, to: String, live: LiveCall) {
        if (from == currentKey) return show(to, live)
        heldCalls.remove(from)
        heldCalls[to] = live
    }

    /** The call the page waits for a name to show. */
    private var nameless: Pair<Long, Job>? = null

    private fun dropNameless() {
        nameless?.second?.cancel()
        nameless = null
    }

    /**
     * One page for the call of the phone, however many notifications there are of it. The system is ahead of
     * them, so a call with no name yet waits [NAME_GRACE] for it, or it would be shown and announced twice.
     * The one it takes the place of stays meanwhile, and a press on it does nothing: it has another id.
     */
    private fun showPhone(waits: Boolean = true) {
        val call = line.settled()
        if (nameless?.first != call?.id) dropNameless()
        if (call == null) return onGone(PHONE_KEY)
        val before = allLive().map { it.call }.firstOrNull { it.isKnownById && it.id == call.id }
        val notices = line.noticesOfCurrent().map { it.notification }
        val (name, number) = CallNotificationParser.callerAmong(notices)
        val isNamed = name.isNotEmpty() || number.isNotEmpty()
        if (before == null && !isNamed && waits) {
            if (nameless == null) {
                val mine = turn
                nameless = mine?.scope?.launch {
                    delay(NAME_GRACE)
                    synchronized(lock) { if (turn === mine) showPhone(waits = false) }
                }?.let { call.id to it }
            }
            return
        }
        val info = (before ?: CallInfo("", "", timestamp = nowMillis(), id = call.id, isKnownById = true)).copy(
            callerName = if (before == null || isNamed) name else before.callerName,
            callerNumber = if (before == null || isNamed) number else before.callerNumber,
            status = call.status,
            answerFailed = before != null && before.answerFailed && call.status == CallStatus.RINGING,
            endFailed = before != null && before.endFailed && call.status == before.status
        )
        val posted = CallNotificationEvent.Posted(CallNotification(PHONE_KEY, "", null, null, null, null, null, null), NoButtons)
        val updated = LiveCall(info, posted)
        if (heldCalls.containsKey(PHONE_KEY) && before != null) {
            heldCalls[PHONE_KEY] = updated
        } else {
            heldCalls.remove(PHONE_KEY)
            bringToFront(PHONE_KEY, updated)
        }
    }

    private object NoButtons : CallCommands {
        override fun answer() = false
        override fun reject() = false
        override fun disconnect() = false
    }

    private fun bringToFront(key: String, live: LiveCall) {
        val previousKey = currentKey
        val previous = current
        if (previousKey != null && previousKey != key && previous != null) heldCalls[previousKey] = previous
        show(key, live)
    }

    private fun onPosted(event: CallNotificationEvent.Posted) {
        val key = event.notification.key
        if (event.notification.isOfThePhone) {
            line.onPosted(event)
            if (line.isListening) return showPhone()
        }
        val parsed = CallNotificationParser.parse(event.notification) ?: return onGone(key)

        heldCalls[key]?.let { held ->
            heldCalls[key] = held.reposted(parsed, event)
            return
        }

        // The commands are refreshed on every repost even when the call did not move: `CallStyle`
        // swaps answer/decline for hangUp the moment the call is answered, so the newest
        // notification is the only one holding intents that still work.
        val previousKey = currentKey
        val previous = current
        if (key == previousKey && previous != null) {
            show(key, previous.reposted(parsed, event))
        } else {
            Log.d("Call from [redacted] (%s)", parsed.status)
            bringToFront(key, LiveCall(parsed.asNewCall(), event))
        }
    }

    private fun show(key: String, live: LiveCall) {
        currentKey = key
        current = live
        _activeCall.value = live.call
    }

    private fun onRemoved(key: String) {
        line.onRemoved(key)
        onGone(key)
        // Of two that named the call, the other one is left.
        if (line.isListening) showPhone()
    }

    private fun onGone(key: String) {
        if (heldCalls.remove(key) != null) return
        if (key != currentKey) return
        Log.d("Call [redacted] is gone")
        val underneath = heldCalls.keys.lastOrNull() ?: return forget()
        val held = heldCalls.getValue(underneath)
        heldCalls.remove(underneath)
        show(underneath, held)
    }

    private fun forget() {
        currentKey = null
        current = null
        heldCalls.clear()
        _activeCall.value = null
    }

    private companion object {
        /** Google Dialer takes up to a second and a half to say it was answered. */
        val ORDER_GRACE = 2500.milliseconds

        /** Google Dialer posts about half a second after the system says that it rings. */
        val NAME_GRACE = 1000.milliseconds

        /** The system tells the state of the lines as soon as it is asked. */
        val LINES_GRACE = 500.milliseconds

        /** Of the one page there is for the call of the phone. No notification has a key like it. */
        const val PHONE_KEY = "phone"
    }
}
