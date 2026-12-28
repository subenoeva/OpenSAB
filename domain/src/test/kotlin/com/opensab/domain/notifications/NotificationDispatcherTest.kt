package com.opensab.domain.notifications

import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallNotificationEvent
import com.opensab.domain.message.MessageNotificationBus
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.domain.nav.ArrowBits
import com.opensab.domain.nav.ArrowMatch
import com.opensab.domain.nav.ArrowRecognition
import com.opensab.domain.nav.DefaultNavigationManager
import com.opensab.domain.nav.IconPixels
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.NavigationAppView
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.notifications.ListenedNotification.Companion.EXTRA_CALL_TYPE
import com.opensab.domain.notifications.ListenedNotification.Companion.EXTRA_SUB_TEXT
import com.opensab.domain.notifications.ListenedNotification.Companion.EXTRA_TEXT
import com.opensab.domain.notifications.ListenedNotification.Companion.EXTRA_TITLE
import com.opensab.domain.notifications.NotificationAction.Companion.SEMANTIC_ACTION_MARK_AS_READ
import com.opensab.domain.notifications.NotificationAction.Companion.SEMANTIC_ACTION_REPLY
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the listener does with each notification, on the real buses. Packages and extras are the
 * ones the phone posted in the field (Google Dialer, Teams, WhatsApp, Telegram, Maps, Firefox), and the route rules are `NotificationRouter`'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationDispatcherTest {

    private val callBus = CallNotificationBus()
    private val messageBus = MessageNotificationBus()
    private val navigationBus = NavigationNotificationBus()

    private val sentIntents = mutableListOf<String>()
    private val sentStops = mutableListOf<String>()
    private val sentReplies = mutableListOf<Triple<String, String, String>>()

    private val departArrow = ArrowBits.of(4, 4, IntArray(16) { if (it % 4 == 1) OPAQUE else 0 })!!
    private val unknownArrow = ArrowBits.of(4, 4, IntArray(16) { if (it < 4) OPAQUE else 0 })!!

    private var intercept = true
    private var phoneApp: String? = null
    private var audio = "normal"

    private val guidanceOrder = GuidanceOrder()
    private val dispatcher = newDispatcher()

    private fun newDispatcher() = NotificationDispatcher<String, String>(
        callBus = callBus,
        messageBus = messageBus,
        navigationBus = navigationBus,
        arrowReferences = { pkg ->
            val name = if (pkg == "app.organicmaps") "ic_turn_right" else "maneuver_depart"
            mapOf(name to departArrow)
        },
        interceptNavigation = { intercept },
        sendIntent = { sentIntents += it },
        opensScreen = { it == "answer" },
        isOfThePhone = { it == phoneApp },
        callAudio = { audio },
        guidanceOrder = guidanceOrder,
        fireStop = { sentStops += it },
        sendReply = { packageName, action, text -> sentReplies += Triple(packageName, action, text); true }
    )

    private class Collected(
        val calls: MutableList<CallNotificationEvent> = mutableListOf(),
        val messages: MutableList<MessageNotificationEvent> = mutableListOf(),
        val instructions: MutableList<NavInstruction?> = mutableListOf()
    )

    private fun TestScope.collectAll(): Collected {
        val collected = Collected()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        backgroundScope.launch(dispatcher) { callBus.events.collect { collected.calls += it } }
        backgroundScope.launch(dispatcher) { messageBus.events.collect { collected.messages += it } }
        backgroundScope.launch(dispatcher) { navigationBus.instructions.collect { collected.instructions += it } }
        return collected
    }

    private var arrowDraws = 0
    private fun drawing(bits: ArrowBits?): () -> ArrowBits? = {
        arrowDraws++
        bits
    }

    private fun dialer(callType: Int) = ListenedNotification<String, String>(
        key = DIALER_KEY,
        packageName = "com.google.android.dialer",
        category = "call",
        template = CALL_STYLE,
        texts = mapOf(EXTRA_TITLE to "Mama"),
        ints = mapOf(EXTRA_CALL_TYPE to callType),
        answerIntent = "answer",
        declineIntent = "decline",
        hangUpIntent = "hang-up"
    )

    private fun whatsAppMessage() = ListenedNotification<String, String>(
        key = WHATSAPP_KEY,
        packageName = "com.whatsapp",
        category = "msg",
        template = "android.app.Notification\$MessagingStyle",
        texts = mapOf(EXTRA_TITLE to "Tania", EXTRA_TEXT to "¿Llegas?"),
        actions = listOf(
            NotificationAction("mark-as-read", SEMANTIC_ACTION_MARK_AS_READ, acceptsFreeFormInput = false, hasIntent = true),
            NotificationAction("reply", SEMANTIC_ACTION_REPLY, acceptsFreeFormInput = true, hasIntent = true)
        )
    )

    private fun maps(category: String? = "navigation", title: String = "Dirígete hacia Rúa do Castro") =
        ListenedNotification<String, String>(
            key = MAPS_KEY,
            packageName = "com.google.android.apps.maps",
            category = category,
            texts = mapOf(EXTRA_TITLE to title, EXTRA_SUB_TEXT to "Llegada: 13:10")
        )

    @Test
    fun reconnectRestoresLiveCallsWithoutReplayingOldMessages() = runTest {
        val seen = collectAll()
        dispatcher.onListenerDisconnected()
        dispatcher.onListenerConnected(sequenceOf(whatsAppMessage(), dialer(2)))
        assertEquals(2, (seen.calls.last() as CallNotificationEvent.Posted).notification.callType)
        assertEquals(listOf(MessageNotificationEvent.ListenerDisconnected), seen.messages)
    }

    @Test
    fun reconnectRestoresTheNewestGuidanceWithItsArrowAndItsAge() = runTest {
        val seen = collectAll()
        val older = maps(title = "Old").copy(key = "older", postTimeMillis = 1_000)
        val newer = maps().copy(postTimeMillis = 2_000)
        dispatcher.onListenerConnected(sequenceOf(newer, older)) { departArrow }
        val restored = seen.instructions.last()!!
        assertEquals("Dirígete hacia Rúa do Castro", restored.title)
        assertEquals(ManeuverType.DEPART, restored.maneuver)
        assertEquals(2_000L, restored.timestamp)
        dispatcher.onRemoved(older)
        assertEquals(restored, seen.instructions.last())
    }

    @Test
    fun screeningWithdrawsTheOngoingCall() = runTest {
        val seen = collectAll()
        dispatcher.onPosted(dialer(2)) { null }
        dispatcher.onPosted(dialer(3)) { null }
        assertEquals(CallNotificationEvent.Removed(DIALER_KEY), seen.calls.last())
    }

    @Test
    fun aMapsNotificationIsDroppedAndItsArrowNeverDrawnWhileInterceptionIsOff() = runTest {
        val collected = collectAll()
        intercept = false

        val outcome = dispatcher.onPosted(maps(), drawing(departArrow))

        assertEquals(PostedOutcome.Ignored, outcome)
        assertEquals(0, arrowDraws)
        assertEquals(listOf<NavInstruction?>(null), collected.instructions)
    }

    @Test
    fun turningInterceptionOffMidRouteRetiresTheManeuver() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(maps(), drawing(departArrow))
        intercept = false

        dispatcher.onPosted(maps(title = "Gira a la derecha"), drawing(departArrow))

        assertNull(collected.instructions.last())
    }

    /** Whoever answers needs to know of any other that may ring, `CallStyle` or not. */
    @Test
    fun theCallsInTheShadeAreReadWithTheirCommandsAndWithoutPostingAnything() = runTest {
        val collected = collectAll()
        val ringing = dialer(callType = 1).copy(postTimeMillis = 7)
        val unstyled = dialer(callType = 1).copy(key = "voip", packageName = "org.example", template = null, ints = emptyMap())
        val missed = dialer(callType = 1).copy(key = "missed", category = "missed_call", template = null)

        val calls = dispatcher.callsIn(sequenceOf(whatsAppMessage(), ringing, maps(), missed, unstyled))

        assertEquals(listOf(ringing.toCallNotification(), unstyled.toCallNotification()), calls.map { it.notification })
        assertEquals(7L, calls.first().notification.postTimeMillis)
        calls.first().commands.answer()
        assertEquals(listOf("answer"), sentIntents)
        assertEquals(emptyList<CallNotificationEvent>(), collected.calls)
    }

    @Test
    fun aRingingDialerCallIsPostedWithCommandsThatFireItsOwnIntents() = runTest {
        val collected = collectAll()

        val outcome = dispatcher.onPosted(dialer(callType = 1), drawing(null))

        val posted = collected.calls.single() as CallNotificationEvent.Posted
        assertEquals(dialer(1).toCallNotification(), posted.notification)
        assertEquals(PostedOutcome.Call, outcome)
        posted.commands.answer()
        posted.commands.reject()
        posted.commands.disconnect()
        assertEquals(listOf("answer", "decline", "hang-up"), sentIntents)
        assertEquals(emptyList<MessageNotificationEvent>(), collected.messages)
    }

    @Test
    fun aCallSaysWhetherItIsOfThePhone() = runTest {
        val collected = collectAll()
        phoneApp = dialer(1).packageName

        dispatcher.onPosted(dialer(2), drawing(null))

        val posted = (collected.calls.single() as CallNotificationEvent.Posted).notification
        assertTrue(posted.isOfThePhone)
    }

    /** The system says whether there is a call; that notification may still say whose. */
    @Test
    fun whateverThePhoneAppKeepsUpIsPostedWithoutLookingLikeACall() = runTest {
        phoneApp = dialer(1).packageName
        val bare = dialer(1).copy(category = null, template = null, isOngoing = true)
        val missed = dialer(1).copy(category = "missed_call", template = null)
        val collected = collectAll()

        dispatcher.onPosted(bare, drawing(null))
        dispatcher.onPosted(missed, drawing(null))
        dispatcher.onPosted(bare.copy(packageName = "com.whatsapp"), drawing(null))

        assertTrue(collected.calls[0] is CallNotificationEvent.Posted)
        assertEquals(List(2) { CallNotificationEvent.Removed(bare.key) }, collected.calls.drop(1))
        assertEquals(1, dispatcher.callsIn(sequenceOf(bare, missed, bare.copy(packageName = "com.whatsapp"))).size)
    }

    @Test
    fun theLogOfACallHasWhatItBringsAndNothingOfWhoCalls() {
        phoneApp = "system.call.screen"
        audio = "ringtone"

        assertEquals(
            "callType=1, category=true, callStyle=true, answer=screen, decline=yes, hangUp=yes, actions=0, ofThePhone=false, audio=ringtone",
            dispatcher.describeCall(dialer(1))
        )
        assertEquals(
            "callType=2, category=false, callStyle=true, answer=no, decline=no, hangUp=yes, actions=0, ofThePhone=true, audio=ringtone",
            dispatcher.describeCall(
                dialer(2).copy(packageName = "system.call.screen", category = null, answerIntent = null, declineIntent = null)
            )
        )
        assertEquals(
            "callType=2, category=true, callStyle=false, answer=screen, decline=yes, hangUp=yes, actions=0, ofThePhone=false, audio=ringtone",
            dispatcher.describeCall(dialer(2).copy(template = null))
        )
        assertNull(dispatcher.describeCall(whatsAppMessage()))
    }

    /** `NotificationRouter`: CALL before MESSAGE, or a WhatsApp call reads as a message. */
    @Test
    fun aWhatsAppCallGoesToTheCallBusAndNotToTheMessageBus() = runTest {
        val collected = collectAll()

        dispatcher.onPosted(dialer(1).copy(key = WHATSAPP_KEY, packageName = "com.whatsapp"), drawing(null))

        assertTrue(collected.calls.single() is CallNotificationEvent.Posted)
        assertEquals(emptyList<MessageNotificationEvent>(), collected.messages)
    }

    /**
     * Every notification that is not a call retires its key from the call bus: Google Dialer answers
     * a rejection by re-posting the same key without `CallStyle` (`CallNotificationEvent.Removed`).
     */
    @Test
    fun aDialerRepostWithoutCallStyleRetiresTheCall() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(dialer(1), drawing(null))

        val outcome = dispatcher.onPosted(dialer(1).copy(category = "status", template = null), drawing(null))

        assertEquals(PostedOutcome.Ignored, outcome)
        assertEquals(CallNotificationEvent.Removed(DIALER_KEY), collected.calls.last())
    }

    @Test
    fun aWhatsAppMessageIsPostedWithItsReplyThroughTheReplyAction() = runTest {
        val collected = collectAll()

        val outcome = dispatcher.onPosted(whatsAppMessage(), drawing(null))

        assertEquals(PostedOutcome.Message, outcome)
        assertEquals(listOf(CallNotificationEvent.Removed(WHATSAPP_KEY)), collected.calls)
        val posted = collected.messages.single() as MessageNotificationEvent.Posted
        assertEquals(whatsAppMessage().toMessageNotification(), posted.notification)
        assertEquals(true, posted.reply!!.reply("En 10 min"))
        assertEquals(listOf(Triple("com.whatsapp", "reply", "En 10 min")), sentReplies)
    }

    /** No reply action is still a reply handle: it answers `false`, and the page offers the retry. */
    @Test
    fun aMessageWithoutReplyActionRepliesNotSent() = runTest {
        val collected = collectAll()

        dispatcher.onPosted(whatsAppMessage().copy(actions = emptyList()), drawing(null))

        val posted = collected.messages.single() as MessageNotificationEvent.Posted
        assertEquals(false, posted.reply!!.reply("En 10 min"))
        assertEquals(emptyList<Triple<String, String, String>>(), sentReplies)
    }

    @Test
    fun aMapsNavigationNotificationPostsTheManeuverReadFromItsArrow() = runTest {
        val collected = collectAll()

        val outcome = dispatcher.onPosted(maps(), drawing(departArrow))

        val instruction = collected.instructions.single()!!
        assertEquals(ManeuverType.DEPART, instruction.maneuver)
        assertEquals("Dirígete hacia Rúa do Castro", instruction.title)
        assertEquals("13:10", instruction.etaFormatted)
        assertEquals(PostedOutcome.Navigation(ArrowRecognition.Known(ArrowMatch("maneuver_depart", 0)), instruction), outcome)
        assertEquals(1, arrowDraws)
        assertEquals(listOf(CallNotificationEvent.Removed(MAPS_KEY)), collected.calls)
    }

    @Test
    fun anUnknownArrowStillPostsTheInstructionAsUnknownManeuver() = runTest {
        val collected = collectAll()

        val outcome = dispatcher.onPosted(maps(), drawing(unknownArrow)) as PostedOutcome.Navigation
        assertEquals("com.google.android.apps.maps", outcome.instruction.sourcePackage)

        assertEquals(ManeuverType.UNKNOWN, collected.instructions.single()!!.maneuver)
        assertTrue(outcome.arrow is ArrowRecognition.Unknown)
    }

    /**
     * Maps is navigation only with `category=navigation`. Its other notifications
     * (location sharing, traffic) are ignored, and the package alone never decides.
     */
    @Test
    fun aMapsNotificationWithoutNavigationCategoryIsIgnoredAndItsArrowNeverDrawn() = runTest {
        val collected = collectAll()

        val outcome = dispatcher.onPosted(maps(category = null), drawing(departArrow))

        assertEquals(PostedOutcome.Ignored, outcome)
        assertEquals(emptyList<NavInstruction?>(), collected.instructions)
        assertEquals(0, arrowDraws)
    }

    /** The category alone does not decide either: Waze has no reader. */
    @Test
    fun aNavigationCategoryFromAnAppWithoutReaderIsIgnored() = runTest {
        val collected = collectAll()

        val outcome = dispatcher.onPosted(maps().copy(packageName = "com.waze"), drawing(departArrow))

        assertEquals(PostedOutcome.Ignored, outcome)
        assertEquals(emptyList<NavInstruction?>(), collected.instructions)
        assertEquals(0, arrowDraws)
    }

    /**
     * A navigation notification the reader cannot read posts nothing, so the cluster keeps the
     * previous maneuver; the outcome says so, for the listener to leave a trace.
     */
    @Test
    fun anUnreadableNavigationNotificationPostsNothingAndSaysSo() = runTest {
        val collected = collectAll()

        val outcome = dispatcher.onPosted(maps(title = ""), drawing(departArrow))

        assertEquals(
            PostedOutcome.UnreadableNavigation(ArrowRecognition.Known(ArrowMatch("maneuver_depart", 0)), firstForKey = true),
            outcome
        )
        assertEquals(emptyList<NavInstruction?>(), collected.instructions)
    }

    /** Once per key: Maps reposts the same key every few seconds while it guides. */
    @Test
    fun anUnreadableNavigationKeyIsFirstOnlyOnce() = runTest {
        dispatcher.onPosted(maps(title = ""), drawing(departArrow))

        val repeated = dispatcher.onPosted(maps(title = ""), drawing(departArrow)) as PostedOutcome.UnreadableNavigation
        val otherKey = dispatcher.onPosted(maps(title = "").copy(key = "$MAPS_KEY-2"), drawing(departArrow))
            as PostedOutcome.UnreadableNavigation

        assertEquals(false, repeated.firstForKey)
        assertEquals(true, otherKey.firstForKey)
    }

    /** Removing the notification ends it: the next trip under the same key is reported again. */
    @Test
    fun anUnreadableKeyIsFirstAgainAfterItsRemoval() = runTest {
        dispatcher.onPosted(maps(title = ""), drawing(departArrow))
        dispatcher.onRemoved(maps(title = ""))

        val again = dispatcher.onPosted(maps(title = ""), drawing(departArrow)) as PostedOutcome.UnreadableNavigation

        assertEquals(true, again.firstForKey)
    }

    @Test
    fun anIgnoredAppOnlyRetiresItsKeyFromTheCallBus() = runTest {
        val collected = collectAll()
        val firefox = ListenedNotification<String, String>(key = "0|org.mozilla.firefox|1|null|10180", packageName = "org.mozilla.firefox")

        val outcome = dispatcher.onPosted(firefox, drawing(null))

        assertEquals(PostedOutcome.Ignored, outcome)
        assertEquals(listOf(CallNotificationEvent.Removed(firefox.key)), collected.calls)
        assertEquals(emptyList<MessageNotificationEvent>(), collected.messages)
        assertEquals(emptyList<NavInstruction?>(), collected.instructions)
    }

    @Test
    fun removingAMessageRetiresItsKeyOnTheMessageAndCallBuses() = runTest {
        val collected = collectAll()

        val route = dispatcher.onRemoved(whatsAppMessage().copy(key = TELEGRAM_KEY, packageName = "org.telegram.messenger"))

        assertEquals(NotificationRoute.MESSAGE, route)
        assertEquals(listOf(CallNotificationEvent.Removed(TELEGRAM_KEY)), collected.calls)
        assertEquals(listOf<MessageNotificationEvent>(MessageNotificationEvent.Removed(TELEGRAM_KEY)), collected.messages)
    }

    @Test
    fun removingTheMapsNavigationNotificationClearsTheInstruction() = runTest {
        val collected = collectAll()

        val route = dispatcher.onRemoved(maps())

        assertEquals(NotificationRoute.NAVIGATION, route)
        assertEquals(listOf<NavInstruction?>(null), collected.instructions)
        assertEquals(listOf(CallNotificationEvent.Removed(MAPS_KEY)), collected.calls)
    }

    @Test
    fun organicMapsGuidanceSurvivesRemovalOfAnOlderGoogleMapsNotification() = runTest {
        val collected = collectAll()
        val organic = ListenedNotification<String, String>(
            key = "organic",
            packageName = "app.organicmaps",
            category = "navigation",
            texts = mapOf(EXTRA_TITLE to "200\u00A0m", EXTRA_TEXT to "Calle Mayor")
        )
        dispatcher.onPosted(maps(), drawing(departArrow))
        val outcome = dispatcher.onPosted(organic, drawing(departArrow)) as PostedOutcome.Navigation

        assertEquals(ManeuverType.TURN_RIGHT, outcome.instruction.maneuver)
        assertEquals("Calle Mayor", outcome.instruction.streetName)
        dispatcher.onRemoved(maps())
        assertEquals(outcome.instruction, collected.instructions.last())
        assertEquals("app.organicmaps", outcome.instruction.sourcePackage)
        dispatcher.onRemoved(organic)
        assertNull(collected.instructions.last())
    }

    private fun calimoto(title: String, text: String) = ListenedNotification<String, String>(
        key = "calimoto",
        packageName = "com.calimoto.calimoto",
        isForegroundService = true,
        texts = mapOf(EXTRA_TITLE to title, EXTRA_TEXT to text)
    )

    /** calimoto gives its guidance no category, unlike the other navigation apps. */
    @Test
    fun calimotoGuidanceIsReadWithoutACategory() = runTest {
        val collected = collectAll()

        dispatcher.onPosted(calimoto("in 2 kilometers Turn right", "Turn right onto Kerkstraat"), drawing(null))

        assertEquals(ManeuverType.TURN_RIGHT, collected.instructions.single()?.maneuver)
        assertEquals("com.calimoto.calimoto", collected.instructions.single()?.sourcePackage)
    }

    @Test
    fun whatCalimotoPostsWithoutGuidingTouchesNoOtherAppsManeuver() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(maps(), drawing(departArrow))

        val outcome = dispatcher.onPosted(calimoto("Recording", "12 km"), drawing(null))
        dispatcher.onRemoved(calimoto("Recording", "12 km"))

        assertEquals(PostedOutcome.Ignored, outcome)
        assertEquals(1, collected.instructions.size)
    }

    @Test
    fun whatStraysFromTheFormSeenIsNotEnoughToTakeOverFromMapsNorToKeepCalimotosTurn() = runTest {
        val collected = collectAll()
        for ((title, text) in listOf(
            "2 min Turn right" to "Turn right onto Kerkstraat",
            "Navigation paused in 2 kilometers Turn right" to "Turn right onto Kerkstraat",
            "12 km Recording ride" to "Recording ride",
            "15 minutes Paused" to "Paused",
            "in 2 kilometers Turn right" to "Turn right — Navigation paused",
            "in 700 meters At the roundabout, take exit 2" to "At the roundabout, take exit 2. Navigation paused"
        )) {
            dispatcher.onPosted(maps(), drawing(departArrow))
            dispatcher.onPosted(calimoto(title, text), drawing(null))
            assertEquals(title, "com.google.android.apps.maps", collected.instructions.last()?.sourcePackage)

            dispatcher.onPosted(calimoto("in 2 kilometers Turn right", "Turn right onto Kerkstraat"), drawing(null))
            dispatcher.onPosted(calimoto(title, text), drawing(null))
            assertNull(title, collected.instructions.last())
        }
    }

    @Test
    fun calimotosManeuverGoesWhenItsNotificationStopsGuiding() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(calimoto("in 2 kilometers Turn right", "Turn right onto Kerkstraat"), drawing(null))

        dispatcher.onPosted(calimoto("Recording", "12 km"), drawing(null))

        assertNull(collected.instructions.last())
    }

    private fun osmAnd(title: String, postTimeMillis: Long = 0, summary: Boolean = true) =
        ListenedNotification<String, String>(
            key = if (summary) "osmand" else "osmand-watch",
            packageName = "net.osmand.plus",
            category = "navigation",
            isGroupSummary = summary,
            postTimeMillis = postTimeMillis,
            texts = mapOf(EXTRA_TITLE to title)
        )

    @Test
    fun pausingOsmAndRetiresItsManeuver() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(osmAnd("200 m • Head"), drawing(null))
        assertEquals("200 m", collected.instructions.last()?.distanceFormatted)

        assertEquals(PostedOutcome.Ignored, dispatcher.onPosted(osmAnd("Navigation"), drawing(null)))

        assertNull(collected.instructions.last())
        assertEquals("OsmAnd has no drawing to compare", 0, arrowDraws)
    }

    @Test
    fun osmAndsCopyForWatchesNeitherShowsNorRetiresAnything() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(osmAnd("200 m • Head"), drawing(null))
        dispatcher.onPosted(osmAnd("180 m • Head", summary = false), drawing(null))
        dispatcher.onPosted(osmAnd("Navigation", summary = false), drawing(null))
        dispatcher.onRemoved(osmAnd("Navigation", summary = false))

        assertEquals(listOf("200 m"), collected.instructions.map { it?.distanceFormatted })
    }

    /** OsmAnd's service keeps one notification: when the guidance ends and a recording goes on, it changes in place. */
    @Test
    fun aGuidanceNotificationThatStopsBeingOneRetiresTheManeuver() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(osmAnd("200 m • Head"), drawing(null))

        dispatcher.onPosted(osmAnd("Recording").copy(category = null), drawing(null))

        assertNull(collected.instructions.last())
    }

    @Test
    fun ofTwoAppsGuidingAtOnceTheOneThatStartedLastStays() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(maps(), drawing(departArrow))
        dispatcher.onPosted(osmAnd("200 m • Head"), drawing(null))
        assertEquals(PostedOutcome.Ignored, dispatcher.onPosted(maps(title = "Gira"), drawing(departArrow)))
        dispatcher.onPosted(osmAnd("180 m • Head"), drawing(null))

        assertEquals(listOf("", "200 m", "180 m"), collected.instructions.map { it?.distanceFormatted })

        dispatcher.onPosted(osmAnd("Navigation"), drawing(null))
        dispatcher.onPosted(maps(title = "Gira"), drawing(departArrow))
        assertEquals("Gira", collected.instructions.last()?.title)
    }

    /** Only the notification that guides counts: dismissing another of the same app restarts nothing. */
    @Test
    fun removingOsmAndsCopyForWatchesDoesNotLetItTakeOverFromMaps() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(osmAnd("200 m • Head", postTimeMillis = 1000), drawing(null))
        dispatcher.onPosted(maps().copy(postTimeMillis = 2000), drawing(departArrow))
        dispatcher.onPosted(osmAnd("190 m • Head", postTimeMillis = 3000), drawing(null))

        dispatcher.onRemoved(osmAnd("190 m • Head", postTimeMillis = 3000, summary = false))
        dispatcher.onPosted(osmAnd("170 m • Head", postTimeMillis = 4000), drawing(null))
        assertEquals("com.google.android.apps.maps", collected.instructions.last()?.sourcePackage)

        dispatcher.onRemoved(osmAnd("170 m • Head", postTimeMillis = 4000))
        dispatcher.onPosted(osmAnd("900 m • Head", postTimeMillis = 5000), drawing(null))
        assertEquals("a new route does take over", "900 m", collected.instructions.last()?.distanceFormatted)
    }

    /** The phone app's notification names the call without looking like one, and is no guidance of anybody. */
    @Test
    fun aCallOfThePhoneAndTheGuidanceOfOsmAndLeaveEachOtherAlone() = runTest {
        phoneApp = "com.google.android.dialer"
        val call = dialer(2).copy(category = null, template = null, isOngoing = true)
        val guidance = osmAnd("200 m • Head", postTimeMillis = 1000)
        val collected = collectAll()

        dispatcher.onPosted(guidance, drawing(null))
        dispatcher.onPosted(call, drawing(null))
        assertEquals(DIALER_KEY, (collected.calls.last() as CallNotificationEvent.Posted).notification.key)
        assertEquals("200 m", collected.instructions.last()?.distanceFormatted)

        dispatcher.onListenerDisconnected()
        dispatcher.onListenerConnected(sequenceOf(guidance, call))
        assertEquals(DIALER_KEY, collected.calls.filterIsInstance<CallNotificationEvent.Posted>().last().notification.key)
        assertEquals("200 m", collected.instructions.last()?.distanceFormatted)

        dispatcher.onRemoved(call)
        assertEquals(CallNotificationEvent.Removed(DIALER_KEY), collected.calls.last())
        assertEquals("200 m", collected.instructions.last()?.distanceFormatted)
    }

    private fun button(handle: String, title: String?, hasIntent: Boolean = true) = NotificationAction(
        handle, NotificationAction.SEMANTIC_ACTION_NONE, acceptsFreeFormInput = false, hasIntent = hasIntent, title = title
    )

    private fun textsOf(languages: () -> List<Map<String, String>>) = object : NavigationAppView {
        override val languages get() = languages()
        override val offRoute = ""
        override fun icon(): IconPixels? = null
    }

    private val mapsTexts = listOf(mapOf("EXIT_NAVIGATION" to "Exit navigation"), mapOf("EXIT_NAVIGATION" to "Salir de la navegación"))

    @Test
    fun theExitButtonOfMapsStopsItInAnyOfItsLanguages() {
        for (title in listOf("Exit navigation", "Salir de la navegación")) {
            sentStops.clear()
            dispatcher.onPosted(maps().copy(actions = listOf(button("exit", title)), navigationApp = textsOf { mapsTexts }), drawing(null))

            assertEquals("com.google.android.apps.maps", navigationBus.stop.value?.sourcePackage)
            assertTrue(navigationBus.stop.value!!.send())
            assertEquals(listOf("exit"), sentStops)
        }
    }

    @Test
    fun osmAndIsStoppedAndNotPaused() {
        val texts = listOf(mapOf("shared_string_control_stop" to "Stop"))
        val buttons = listOf(button("stop", "Stop"), button("pause", "Pause"))
        dispatcher.onPosted(osmAnd("200 m • Head").copy(actions = buttons, navigationApp = textsOf { texts }), drawing(null))

        navigationBus.stop.value!!.send()

        assertEquals(listOf("stop"), sentStops)
    }

    @Test
    fun withoutAButtonThatIsSurelyTheOneToStopThereIsNoneToPress() {
        val unsure = mapOf(
            "no button" to emptyList(),
            "another button" to listOf(button("mute", "Mute")),
            "no title" to listOf(button("exit", null)),
            "nothing behind it" to listOf(button("exit", "Exit navigation", hasIntent = false)),
            "two that match" to listOf(button("exit", "Exit navigation"), button("other", "Salir de la navegación"))
        )
        for ((why, buttons) in unsure) {
            dispatcher.onPosted(maps().copy(actions = buttons, navigationApp = textsOf { mapsTexts }), drawing(null))
            assertNull(why, navigationBus.stop.value)
        }
    }

    @Test
    fun theButtonIsFoundWhenTheTextsOfTheAppArriveLate() {
        var texts = emptyList<Map<String, String>>()
        dispatcher.onPosted(maps().copy(actions = listOf(button("exit", "Exit navigation")), navigationApp = textsOf { texts }), drawing(null))
        assertNull(navigationBus.stop.value)

        texts = mapsTexts
        dispatcher.readAgain("com.google.android.apps.maps")

        assertEquals("com.google.android.apps.maps", navigationBus.stop.value?.sourcePackage)
    }

    @Test
    fun theButtonGoesWithTheGuidance() {
        val guiding = maps().copy(actions = listOf(button("exit", "Exit navigation")), navigationApp = textsOf { mapsTexts })
        dispatcher.onPosted(guiding, drawing(null))
        dispatcher.onRemoved(guiding)
        assertNull(navigationBus.stop.value)

        dispatcher.onPosted(guiding, drawing(null))
        navigationBus.setAccepting(false)
        assertNull(navigationBus.stop.value)
    }

    @Test
    fun ofTwoAppsGuidingTheButtonIsTheOneOfTheAppOnTheCluster() {
        val google = maps().copy(actions = listOf(button("exit", "Exit navigation")), navigationApp = textsOf { mapsTexts })
        val osmAndWords = listOf(mapOf("shared_string_control_stop" to "Stop"))
        fun osmAndWithStop(title: String) =
            osmAnd(title).copy(actions = listOf(button("stop", "Stop")), navigationApp = textsOf { osmAndWords })

        dispatcher.onPosted(google, drawing(null))
        dispatcher.onPosted(osmAndWithStop("200 m • Head"), drawing(null))
        dispatcher.onPosted(google, drawing(null))
        assertEquals("net.osmand.plus", navigationBus.stop.value?.sourcePackage)

        dispatcher.onListenerDisconnected()
        assertNull(navigationBus.stop.value)
        newDispatcher().onListenerConnected(sequenceOf(osmAndWithStop("200 m • Head"), google))
        assertEquals("the order outlives the listener", "net.osmand.plus", navigationBus.stop.value?.sourcePackage)

        navigationBus.stop.value!!.send()
        assertEquals(listOf("stop"), sentStops)
    }

    @Test
    fun organicMapsAndCoMapsAreStoppedWithTheirButtonAndCalimotoHasNoneKnown() {
        val words = listOf(mapOf("navigation_stop_button" to "Stop"))
        for ((app, expected) in mapOf("app.organicmaps" to true, "app.comaps.fdroid" to true, "com.calimoto.calimoto" to false)) {
            val posted = maps().copy(packageName = app, actions = listOf(button("stop", "Stop")), navigationApp = textsOf { words })
            assertEquals(app, "stop".takeIf { expected }, posted.stopAction())
        }
    }

    private var osmAndTexts = emptyList<Map<String, String>>()

    /** As the phone does it: the texts of the app arrive after its first notification was read. */
    private fun turningRight(distance: String) = osmAnd("$distance • Turn right").copy(
        navigationApp = object : NavigationAppView {
            override val languages get() = osmAndTexts
            override val offRoute = ""
            override fun icon(): IconPixels? = null
        }
    )

    @Test
    fun textsThatArriveLateNameTheTurnOnTheCluster() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(turningRight("200 m"), drawing(null))
        dispatcher.onPosted(turningRight("180 m"), drawing(null))
        assertEquals(ManeuverType.UNKNOWN, collected.instructions.last()?.maneuver)

        osmAndTexts = listOf(mapOf("route_tr" to "Turn right"))
        dispatcher.readAgain("net.osmand.plus")

        assertEquals(ManeuverType.TURN_RIGHT, collected.instructions.last()?.maneuver)
        assertEquals("180 m", collected.instructions.last()?.distanceFormatted)
        assertEquals("net.osmand.plus", collected.instructions.last()?.sourcePackage)
    }

    @Test
    fun textsThatArriveLateBringBackNoGuidanceThatIsOverNorReplaceAnotherApps() = runTest {
        val collected = collectAll()
        osmAndTexts = listOf(mapOf("route_tr" to "Turn right"))
        fun nothingChanges(why: String) {
            val before = collected.instructions.toList()
            dispatcher.readAgain("net.osmand.plus")
            assertEquals(why, before, collected.instructions)
        }

        dispatcher.onPosted(turningRight("200 m"), drawing(null))
        dispatcher.onRemoved(turningRight("200 m"))
        nothingChanges("removed")

        dispatcher.onPosted(turningRight("200 m"), drawing(null))
        dispatcher.onPosted(osmAnd("Navigation"), drawing(null))
        nothingChanges("paused")

        dispatcher.onPosted(turningRight("200 m"), drawing(null))
        dispatcher.onPosted(maps(), drawing(departArrow))
        nothingChanges("Maps started after it")

        dispatcher.onRemoved(maps())
        dispatcher.onPosted(turningRight("200 m"), drawing(null))
        navigationBus.setAccepting(false)
        navigationBus.setAccepting(true)
        nothingChanges("the rider turned it off and on again")

        dispatcher.onListenerDisconnected()
        nothingChanges("the listener is gone")
    }

    @Test
    fun anAppThatGoesSilentGivesWayToTheOtherOne() = runTest {
        val collected = collectAll()
        val silent = DefaultNavigationManager.APP_SILENT_MILLIS
        dispatcher.onPosted(maps(), drawing(departArrow))
        dispatcher.onPosted(osmAnd("200 m • Head"), drawing(null))
        dispatcher.onPosted(maps(title = "Pronto").copy(postTimeMillis = silent - 1), drawing(departArrow))
        assertEquals("200 m", collected.instructions.last()?.distanceFormatted)

        dispatcher.onPosted(maps(title = "Gira").copy(postTimeMillis = silent), drawing(departArrow))

        assertEquals("Gira", collected.instructions.last()?.title)
    }

    /** Maps spoke last, but OsmAnd started last: losing the listener for a moment changes neither. */
    @Test
    fun reconnectingKeepsTheClusterWithTheAppThatStartedLast() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(maps().copy(postTimeMillis = 1000), drawing(departArrow))
        dispatcher.onPosted(osmAnd("200 m • Head", postTimeMillis = 2000), drawing(null))
        val latestOfMaps = maps(title = "Gira").copy(postTimeMillis = 3000)
        assertEquals(PostedOutcome.Ignored, dispatcher.onPosted(latestOfMaps, drawing(departArrow)))

        repeat(2) {
            dispatcher.onListenerDisconnected()
            assertNull(collected.instructions.last())
            dispatcher.onListenerConnected(sequenceOf(latestOfMaps, osmAnd("200 m • Head", postTimeMillis = 2000))) { departArrow }
            assertEquals("200 m", collected.instructions.last()?.distanceFormatted)
        }

        dispatcher.onPosted(osmAnd("180 m • Head", postTimeMillis = 4000), drawing(null))
        assertEquals("180 m", collected.instructions.last()?.distanceFormatted)
        assertEquals(PostedOutcome.Ignored, dispatcher.onPosted(maps(title = "Sigue").copy(postTimeMillis = 5000), drawing(departArrow)))
    }

    /** Android may bring the listener back as another instance, and the old one say goodbye after it is in. */
    @Test
    fun anotherListenerInstanceKeepsTheOrderToo() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(maps().copy(postTimeMillis = 1000), drawing(departArrow))
        dispatcher.onPosted(osmAnd("200 m • Head", postTimeMillis = 2000), drawing(null))

        val another = newDispatcher()
        another.onListenerConnected(sequenceOf(maps().copy(postTimeMillis = 3000), osmAnd("200 m • Head", postTimeMillis = 2000))) { departArrow }
        assertEquals("200 m", collected.instructions.last()?.distanceFormatted)

        dispatcher.onListenerDisconnected()
        assertEquals(PostedOutcome.Ignored, another.onPosted(maps().copy(postTimeMillis = 4000), drawing(departArrow)))
        another.onPosted(osmAnd("180 m • Head", postTimeMillis = 5000), drawing(null))
        assertEquals("180 m", collected.instructions.last()?.distanceFormatted)
    }

    @Test
    fun anAppGoneWhileDisconnectedLosesItsPlace() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(maps().copy(postTimeMillis = 1000), drawing(departArrow))
        dispatcher.onPosted(osmAnd("200 m • Head", postTimeMillis = 2000), drawing(null))

        dispatcher.onListenerDisconnected()
        dispatcher.onListenerConnected(sequenceOf(maps(title = "Gira").copy(postTimeMillis = 3000))) { departArrow }
        assertEquals("Gira", collected.instructions.last()?.title)
        assertTrue(dispatcher.onPosted(maps(title = "Sigue").copy(postTimeMillis = 4000), drawing(departArrow)) is PostedOutcome.Navigation)

        dispatcher.onPosted(osmAnd("900 m • Head", postTimeMillis = 5000), drawing(null))
        dispatcher.onPosted(maps().copy(postTimeMillis = 6000), drawing(departArrow))
        assertEquals("it starts again, and last", "900 m", collected.instructions.last()?.distanceFormatted)
    }

    @Test
    fun anAppThatStartedWhileDisconnectedComesAfterTheKnownOnes() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(maps().copy(postTimeMillis = 1000), drawing(departArrow))

        dispatcher.onListenerDisconnected()
        val active = sequenceOf(maps(title = "Gira").copy(postTimeMillis = 3000), osmAnd("200 m • Head", postTimeMillis = 2000))
        dispatcher.onListenerConnected(active) { departArrow }

        assertEquals("200 m", collected.instructions.last()?.distanceFormatted)
    }

    @Test
    fun anAppSilentForTooLongDoesNotKeepItsPlaceOnReconnecting() = runTest {
        val silent = DefaultNavigationManager.APP_SILENT_MILLIS
        for ((age, winner) in listOf(silent - 1 to "net.osmand.plus", silent to "com.google.android.apps.maps")) {
            val collected = collectAll()
            dispatcher.onPosted(maps().copy(postTimeMillis = 1000), drawing(departArrow))
            dispatcher.onPosted(osmAnd("200 m • Head", postTimeMillis = 2000), drawing(null))

            dispatcher.onListenerDisconnected()
            val active = sequenceOf(osmAnd("200 m • Head", postTimeMillis = 2000), maps().copy(postTimeMillis = 2000 + age))
            dispatcher.onListenerConnected(active) { departArrow }

            assertEquals(winner, collected.instructions.last()?.sourcePackage)
            dispatcher.onRemoved(maps())
            dispatcher.onRemoved(osmAnd("200 m • Head"))
        }
    }

    /** With nothing known of before, the time of the last post is all there is to tell who started last. */
    @Test
    fun connectingForTheFirstTimeTakesTheLastToSpeakForTheLastToStart() = runTest {
        val collected = collectAll()
        val active = sequenceOf(maps().copy(postTimeMillis = 3000), osmAnd("200 m • Head", postTimeMillis = 2000))
        dispatcher.onListenerConnected(active) { departArrow }

        assertEquals("com.google.android.apps.maps", collected.instructions.last()?.sourcePackage)
    }

    @Test
    fun removingACallRetiresOnlyTheCall() = runTest {
        val collected = collectAll()
        dispatcher.onPosted(dialer(callType = 2), drawing(null))

        val route = dispatcher.onRemoved(dialer(callType = 2))

        assertEquals(NotificationRoute.CALL, route)
        assertEquals(CallNotificationEvent.Removed(DIALER_KEY), collected.calls.last())
        assertEquals(emptyList<MessageNotificationEvent>(), collected.messages)
        assertEquals(emptyList<NavInstruction?>(), collected.instructions)
    }

    @Test
    fun losingTheListenerTellsAllThreeBuses() = runTest {
        val collected = collectAll()

        dispatcher.onListenerDisconnected()

        assertEquals(listOf<CallNotificationEvent>(CallNotificationEvent.ListenerDisconnected), collected.calls)
        assertEquals(listOf<MessageNotificationEvent>(MessageNotificationEvent.ListenerDisconnected), collected.messages)
        assertEquals(listOf<NavInstruction?>(null), collected.instructions)
    }

    private companion object {
        const val OPAQUE = 0xFF000000.toInt()
        const val CALL_STYLE = "android.app.Notification\$CallStyle"
        const val DIALER_KEY = "0|com.google.android.dialer|1|null|10133"
        const val WHATSAPP_KEY = "0|com.whatsapp|1|abc@" + "s.whatsapp.net|10150"
        const val TELEGRAM_KEY = "0|org.telegram.messenger|1|42|10160"
        const val MAPS_KEY = "0|com.google.android.apps.maps|1|null|10170"
    }
}
