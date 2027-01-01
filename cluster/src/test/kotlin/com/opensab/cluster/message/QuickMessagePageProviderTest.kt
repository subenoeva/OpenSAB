package com.opensab.cluster.message

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.Cue
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.projection.AsciiFoldingTextSanitizer
import com.opensab.sab.session.projection.VehicleFramePolicy
import com.opensab.sab.session.vehicle.MeasuredCluster
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class QuickMessagePageProviderTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    private val ana = CallTarget("Ana", "600100100", PhoneKind.MOBILE)
    private val luis = CallTarget("Luis", "600200200", PhoneKind.WORK)

    /** The phone answers that the message did not go out. */
    private class FailingSender : SmsSender {
        override suspend fun send(recipientNumber: String, text: String): Boolean = false

        override suspend fun send(
            recipientNumber: String,
            text: String,
            tryCommit: () -> Boolean,
            onDispatchRejected: () -> Unit
        ): SmsSendResult = SmsSendResult.FAILED
    }

    private inner class Harness(
        val sender: SmsSender = MockSmsSender(),
        contacts: List<CallTarget> = listOf(ana, luis),
        phrases: List<String> = listOf("Leaving now", "Running late")
    ) {
        val sms get() = sender as MockSmsSender
        val volume = RecordingVolumeSource()
        val settings = MutableStateFlow(phrases)
        val page = QuickMessagePageProvider(
            contacts = contacts,
            quickMessages = settings,
            smsSender = sender,
            sentLinger = MutableStateFlow(2.seconds),
            copy = englishClusterText,
            volumeSource = volume
        )
        var outcome: NavigationAction? = null
        private var job: Job? = null

        fun mount(scope: CoroutineScope) {
            job = scope.launch { outcome = page.work() }
        }

        fun unmount() = job?.cancel()

        fun press(vararg keys: FunctionId) = keys.map { page.onInput(it) }.last()

        val lines: List<String> get() = page.mirror().lines
        val tokens: List<MirrorActionToken> get() = page.mirror().actions.map { it.token }
        val live get() = page.render(1) as ProjectionFrame.LiveScreen
        val menu get() = page.render(1) as ProjectionFrame.MenuScreen
    }

    @Test
    fun `contact, phrase, confirmation, and only then the send`() = testScope.runTest {
        val h = Harness()
        h.mount(backgroundScope)
        assertEquals(listOf("Ana", "Mobile"), h.lines)

        h.press(FunctionId.NEXT)
        assertEquals(listOf("Luis", "Work"), h.lines)
        assertEquals(IconId.MENU_ARROW_UP, h.menu.upActionIconId)
        assertEquals(IconId.IC_NONE, h.menu.downActionIconId)

        h.press(FunctionId.SELECT)
        assertEquals(listOf("Leaving now"), h.lines)

        h.press(FunctionId.NEXT, FunctionId.SELECT)
        assertEquals("recipient and text together", listOf("Luis", "Running late"), h.lines)
        assertEquals("no icon next to a second line", IconId.IC_NONE, h.live.contentIconId)
        assertEquals(IconId.LIVE_SEND, h.live.rightActionContentIconId)
        assertTrue(MirrorActionToken.SEND_MESSAGE in h.tokens)
        assertEquals("nothing has left yet", 0, h.sms.sendCount)

        h.press(FunctionId.SELECT)
        assertEquals(listOf(luis.number to "Running late"), h.sms.sentMessages)
        assertEquals(listOf("Sent"), h.lines)
        assertNull(h.outcome)

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(NavigationAction.Reset, h.outcome)
    }

    @Test
    fun `back undoes one step at a time and keeps the cursors`() {
        val h = Harness()
        h.press(FunctionId.NEXT, FunctionId.SELECT, FunctionId.NEXT, FunctionId.SELECT)

        h.press(FunctionId.BACK)
        assertEquals(listOf("Running late"), h.lines)
        h.press(FunctionId.BACK)
        assertEquals(listOf("Luis", "Work"), h.lines)
        assertEquals(NavigationAction.Pop, h.press(FunctionId.BACK))
    }

    @Test
    fun `hammering select while it sends and once it is sent sends once`() = testScope.runTest {
        val h = Harness()
        h.sms.inFlight = CompletableDeferred()
        h.mount(backgroundScope)

        repeat(10) { h.press(FunctionId.SELECT) }
        assertEquals(listOf("Sending..."), h.lines)
        assertEquals(1, h.sms.sendCount)

        h.sms.inFlight?.complete(Unit)
        runCurrent()
        repeat(10) { h.press(FunctionId.SELECT) }
        assertEquals(listOf("Sent"), h.lines)
        assertEquals(1, h.sms.sendCount)
    }

    /** What a timeout looks like: the phone took the message and never said what became of it. */
    @Test
    fun `an unconfirmed send offers no resend`() = testScope.runTest {
        val h = Harness(MockSmsSender(nextResult = false))
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT, FunctionId.SELECT)

        assertEquals(listOf("Not confirmed"), h.lines)
        assertEquals(IconId.IC_NONE, h.live.rightActionIconId)
        repeat(3) { h.press(FunctionId.SELECT) }
        assertEquals(1, h.sms.sendCount)

        h.press(FunctionId.BACK)
        assertEquals(listOf("Leaving now"), h.lines)
    }

    @Test
    fun `a message that failed is reviewed again, not resent on one press`() = testScope.runTest {
        val h = Harness(FailingSender())
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT, FunctionId.SELECT)
        assertEquals(listOf("Not sent"), h.lines)

        h.press(FunctionId.SELECT)
        assertEquals(listOf("Ana", "Leaving now"), h.lines)
    }

    @Test
    fun `a call over a send in flight comes back to an unconfirmed result, not to a second send`() =
        testScope.runTest {
            val h = Harness()
            assertEquals(ResumeBehavior.RETAIN, h.page.onResumeBehavior)
            h.sms.inFlight = CompletableDeferred()
            h.mount(backgroundScope)
            h.press(FunctionId.SELECT, FunctionId.SELECT, FunctionId.SELECT)

            h.unmount()
            h.mount(backgroundScope)
            runCurrent()

            assertEquals(listOf("Not confirmed"), h.lines)
            assertEquals(1, h.sms.sendCount)
        }

    @Test
    fun `reads out the recipient and the text before sending`() = testScope.runTest {
        val h = Harness()
        val spoken = mutableListOf<SpeechRequest>()
        backgroundScope.launch { h.page.speech.collect { spoken += it.filter { said -> said.token != SpeechToken.HELP_ONLY } } }

        h.press(FunctionId.SELECT, FunctionId.SELECT)

        assertEquals(
            listOf(
                SpeechRequest(SpeechToken.QUICK_MESSAGE_CONTACT, SpeechArg.Text("Ana")),
                SpeechRequest(SpeechToken.QUICK_MESSAGE_PHRASE, SpeechArg.Text("Leaving now")),
                SpeechRequest(
                    SpeechToken.QUICK_MESSAGE_CONFIRM,
                    SpeechArg.Text("Ana"),
                    SpeechArg.Text("Leaving now")
                )
            ),
            spoken
        )
    }

    @Test
    fun `up and down move the lists and turn the volume on the other faces`() = testScope.runTest {
        val h = Harness()
        val cues = mutableListOf<Cue>()
        backgroundScope.launch { h.page.cues.collect { cues += it } }

        h.press(FunctionId.PREVIOUS, FunctionId.VOLUME_DOWN)
        assertEquals(listOf(Cue.EDGE, Cue.MOVE), cues)
        assertEquals(0, h.volume.totalCalls)

        h.press(FunctionId.SELECT, FunctionId.SELECT, FunctionId.NEXT)
        assertEquals(1, h.volume.totalCalls)
        assertEquals(listOf("Luis", "Leaving now"), h.lines)
    }

    /** The engine compares what is rendered, so two people who render alike would pass for one. */
    @Test
    fun `favorites the cluster would show alike are told apart by their last digits`() {
        fun namesOf(vararg contacts: CallTarget): List<String> {
            val h = Harness(contacts = contacts.toList())
            return contacts.indices.map { index ->
                repeat(contacts.size) { h.press(FunctionId.PREVIOUS) }
                repeat(index) { h.press(FunctionId.NEXT) }
                h.press(FunctionId.SELECT, FunctionId.SELECT)
                h.lines.first().also { h.press(FunctionId.BACK, FunctionId.BACK) }
            }
        }

        assertEquals(
            listOf("Ana 0100", "Ana 0300", "Luis"),
            namesOf(ana, ana.copy(number = "600 100 300", kind = PhoneKind.WORK), luis)
        )
        assertEquals(
            "as many digits as it takes",
            listOf("Ana 10100", "Ana 20100"),
            namesOf(ana.copy(number = "600110100"), ana.copy(number = "600120100"))
        )
        val long = "a".repeat(30)
        assertEquals(
            "names that only differ past the end of the line",
            listOf("a".repeat(25) + " 0100", "a".repeat(25) + " 0200"),
            namesOf(ana.copy(displayName = long + "x"), luis.copy(displayName = long + "y"))
        )
    }

    @Test
    fun `no two favorites ever share a label`() {
        val long = "a".repeat(30)
        val lists = listOf(
            // The digits added to the first one spell the name of the third.
            listOf("Elena" to "600111222", "Elena" to "600333444", "Elena 1222" to "600555666"),
            listOf("Elena 1222" to "600555666", "Elena" to "600333444", "Elena" to "600111222"),
            // Every length is taken by somebody's name, or there are no digits to add.
            listOf("Elena" to "1222", "Elena" to "3444", "Elena 1222" to "600555666"),
            listOf("Elena" to "", "Elena" to "", "Elena (1)" to "600555666"),
            // The same collision, made by the cut at the end of the line.
            listOf(long to "600111222", long + "b" to "600333444", "a".repeat(25) + " 1222" to "600555666")
        )
        for (people in lists) {
            val h = Harness(contacts = people.map { (name, number) -> CallTarget(name, number, PhoneKind.MOBILE) })
            val labels = people.indices.map { index ->
                if (index > 0) h.press(FunctionId.NEXT)
                h.lines.first()
            }
            assertEquals("$labels", people.size, labels.toSet().size)
            assertTrue("$labels", labels.all { it.toByteArray().size <= 30 })
        }
    }

    /**
     * Read off the bytes of the confirmation, adapted to each kind of cluster and cut by the encoder:
     * whatever happens to a name on the way, that is what the rider has to tell apart.
     */
    @Test
    fun `no two confirmations are the same bytes on any cluster`() {
        val policy = VehicleFramePolicy(AsciiFoldingTextSanitizer())
        val clusters = mapOf(
            "colour" to VehicleCapabilities(),
            "segments" to VehicleCapabilities(segmentDisplay = true),
            "measured" to VehicleCapabilities(measured = MeasuredCluster.SERIES_0536_FW_10_01)
        )
        val alexandra = "Alexandra Maria de los Angeles"
        val tables = mapOf(
            "arabic digits" to listOf("$alexandra A" to "٠٦٠٠١١١٢٢١", "$alexandra B" to "٠٦٠٠١١١٢٢٢", "$alexandra C" to "٠٦٠٠١١١٢٢٣"),
            "the same digits in two scripts" to listOf("Elena" to "٦٠٠١١١٢٢٢", "Elena" to "600333222", "Elena" to "६००५५५२२२"),
            "the same number in two scripts" to listOf("Elena" to "٦٠٠١١١٢٢٢", "Elena" to "600111222", "Elena (1)" to "600111222"),
            "a name that spells the label of another" to listOf("Elena" to "600111222", "Elena" to "600333444", "Elena 1222" to "600555666"),
            "long names with accents" to listOf("Mª Ángeles Núñez Ibáñez-Muñiz A" to "600111222", "Mª Ángeles Núñez Ibáñez-Muñiz B" to "600333222"),
            "accents composed and not" to listOf("José" to "600111222", "Jose\u0301" to "600333444", "Jose" to "600555666"),
            "emoji" to listOf("Ana 😀" to "600111222", "Ana 😎" to "600333444", "Ana ?" to "600555666"),
            "nothing but emoji" to listOf("😀".repeat(9) to "٦٠٠١١١٢٢٢", "😀".repeat(8) to "600333222", "😎".repeat(9) to "600333222"),
            "characters that grow when folded" to listOf("…".repeat(9) + "A" to "600111222", "…".repeat(9) + "B" to "600333444"),
            "another script" to listOf("Анна" to "600111222", "Иван" to "600333444"),
            "spaces nobody can see" to listOf("Elena" to "600111222", "Elena " to "600333444", "Ele\u200Bna" to "600555666"),
            "no digits at all" to listOf("Elena" to "", "Elena" to "", "Elena (1)" to "", "" to "", "" to "")
        )
        val failures = mutableListOf<String>()
        for ((table, people) in tables) {
            val h = Harness(contacts = people.map { (name, number) -> CallTarget(name, number, PhoneKind.MOBILE) })
            val frames = people.indices.map { index ->
                repeat(index) { h.press(FunctionId.NEXT) }
                h.press(FunctionId.SELECT, FunctionId.SELECT)
                val frame = h.live
                h.press(FunctionId.BACK, FunctionId.BACK)
                repeat(index) { h.press(FunctionId.PREVIOUS) }
                frame
            }
            for ((cluster, capabilities) in clusters) {
                val bytes = frames.map { policy.adapt(it, capabilities).encode().toList() }
                if (bytes.toSet().size != people.size) failures += "$table, $cluster: ${frames.map { it.contentTextLine1 }}"
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun `the digits of a label are ascii whatever the address book holds`() {
        val h = Harness(contacts = listOf(ana.copy(number = "٦٠٠١١١٢٢١"), luis.copy(displayName = "Ana")))
        assertEquals("Ana 1221", h.lines.first())
    }

    private val Harness.subject get() = page.mirror().actions.single { it.token == MirrorActionToken.SEND_MESSAGE }.subject

    @Test
    fun `the send names the contact and the phrase it was drawn for`() {
        val h = Harness(contacts = listOf(ana, ana))
        h.press(FunctionId.SELECT, FunctionId.SELECT)
        val drawn = h.subject
        assertNotNull(drawn)
        assertEquals("the same for as long as nothing changes", drawn, h.subject)

        h.press(FunctionId.BACK, FunctionId.NEXT, FunctionId.SELECT)
        assertNotEquals("another phrase", drawn, h.subject)
        h.press(FunctionId.BACK, FunctionId.BACK, FunctionId.NEXT, FunctionId.SELECT, FunctionId.SELECT)
        assertNotEquals("another contact", drawn, h.subject)
    }

    /** Not mounted, so the page has not heard of the change yet: a press can get in before it does. */
    @Test
    fun `no confirmation stands for phrases that are no longer in Settings`() {
        val h = Harness()
        h.press(FunctionId.SELECT, FunctionId.SELECT)
        val drawn = h.subject

        h.settings.value = listOf("Leaving now")

        assertNotEquals(drawn, h.subject)
        assertNotEquals("nor for one drawn meanwhile", h.subject, h.subject)
    }

    @Test
    fun `phrases edited under a confirmation are asked for again`() = testScope.runTest {
        val h = Harness()
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT)

        // The phrase on screen is still among them, word for word.
        h.settings.value = listOf("Almost there", "Leaving now")
        assertEquals("the phrases as they are now", listOf("Almost there"), h.lines)

        h.press(FunctionId.NEXT, FunctionId.SELECT)
        assertEquals(listOf("Ana", "Leaving now"), h.lines)
        h.press(FunctionId.SELECT)
        assertEquals(listOf(ana.number to "Leaving now"), h.sms.sentMessages)
    }

    /** A message goes to another person, so a phrase that changed language is confirmed again. */
    @Test
    fun `phrases in another language are asked again before sending`() = testScope.runTest {
        val h = Harness()
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT)
        assertEquals(listOf("Ana", "Leaving now"), h.lines)
        val drawn = h.subject

        h.settings.value = listOf("Esco ora", "Sono in ritardo")
        assertTrue("a press on the old question finds nothing", h.page.mirror().actions.none { it.subject == drawn })
        assertEquals(emptyList<Pair<String, String>>(), h.sms.sentMessages)
        assertEquals(listOf("Esco ora"), h.lines)

        h.press(FunctionId.SELECT)
        assertEquals("only confirmed", emptyList<Pair<String, String>>(), h.sms.sentMessages)
        h.press(FunctionId.SELECT)
        assertEquals(listOf(ana.number to "Esco ora"), h.sms.sentMessages)
    }

    @Test
    fun `phrases edited under a result keep it on screen, and the retry asks again`() = testScope.runTest {
        val h = Harness(FailingSender())
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.NEXT, FunctionId.SELECT, FunctionId.SELECT)

        h.settings.value = listOf("Almost there")
        assertEquals(listOf("Not sent"), h.lines)

        h.press(FunctionId.SELECT)
        assertEquals(listOf("Almost there"), h.lines)
    }

    @Test
    fun `quick messages switched off leave the page`() = testScope.runTest {
        val h = Harness()
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT)

        h.settings.value = emptyList()

        assertEquals(NavigationAction.Pop, h.outcome)
        assertEquals(0, h.sms.sendCount)
    }

    /** A restored backup can hold a phrase the settings screen would have cut. */
    @Test
    fun `sends exactly what the confirmation can show`() = testScope.runTest {
        val h = Harness(phrases = listOf("ñ".repeat(20)))
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT)
        assertEquals(listOf("Ana", "ñ".repeat(15)), h.lines)

        h.press(FunctionId.SELECT)
        assertEquals("ñ".repeat(15), h.sms.sentMessages.single().second)
    }

    @Test
    fun `menu always leaves`() {
        assertEquals(NavigationAction.Reset, Harness().press(FunctionId.MENU))
    }

    @Test
    fun `each list says how to move and leave once, and only if there is where to move`() = testScope.runTest {
        for ((contacts, phrases, help) in listOf(
            Triple(listOf(ana, ana), listOf("On my way", "Leaving now"), SpeechHelp.LIST),
            Triple(listOf(ana), listOf("On my way"), SpeechHelp.LEAVE)
        )) {
            val h = Harness(contacts = contacts, phrases = phrases)
            val spoken = mutableListOf<List<SpeechRequest>>()
            backgroundScope.launch { h.page.speech.collect { spoken += it } }

            h.press(FunctionId.SELECT)
            assertEquals(listOf(help, help), spoken.map { it.last().help })

            if (help == SpeechHelp.LIST) {
                h.press(FunctionId.NEXT)
                assertEquals("moving does not repeat it", 1, spoken.last().size)
            }
        }
    }

    @Test
    fun `a failed message only offers the review while its phrases are still the ones in Settings`() = testScope.runTest {
        val h = Harness(FailingSender())
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT, FunctionId.SELECT)
        val request = h.page.speech.first().single()
        assertEquals(SpeechToken.QUICK_MESSAGE_NOT_SENT, request.token)
        assertEquals(null, h.page.helpNow(request).help)
        var redraws = 0
        backgroundScope.launch { h.page.invalidations.collect { redraws++ } }

        h.settings.value = listOf("Almost there")

        assertEquals(SpeechHelp.LEAVE, h.page.helpNow(request).help)
        assertEquals("the voice has to hear about it", 1, redraws)
    }

    @Test
    fun `an unconfirmed message says how to get out`() = testScope.runTest {
        val h = Harness(MockSmsSender(nextResult = false))
        h.mount(backgroundScope)
        h.press(FunctionId.SELECT, FunctionId.SELECT, FunctionId.SELECT)

        val request = h.page.speech.first().single()

        assertEquals(SpeechToken.QUICK_MESSAGE_UNCONFIRMED, request.token)
        assertEquals(SpeechHelp.LEAVE, request.help)
    }
}
