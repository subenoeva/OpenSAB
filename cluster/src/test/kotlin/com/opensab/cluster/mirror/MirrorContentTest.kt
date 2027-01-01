package com.opensab.cluster.mirror

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.allRootMenuEntries
import com.opensab.cluster.call.CallDialPageProvider
import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.message.MessageComposePageProvider
import com.opensab.cluster.message.MessageContactSelectPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessagePromptPageProvider
import com.opensab.cluster.message.MessageReplyPageProvider
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.cluster.text.englishWeatherCaptions
import com.opensab.cluster.weather.WeatherPageProvider
import com.opensab.domain.call.MockCallDialer
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.MockContactDirectory
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.speech.MockSpeechRecognizer
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WeatherForecastSegment
import com.opensab.domain.weather.WeatherInfo
import com.opensab.domain.weather.WmoCaption
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the phone is given beyond the two lines of the cluster, page by page. */
@OptIn(ExperimentalCoroutinesApi::class)
class MirrorContentTest {

    private val ana = CallTarget("Ana", "+34600000001", PhoneKind.MOBILE)
    private val anaWork = CallTarget("Ana", "+34600000002", PhoneKind.WORK)

    private fun PageProvider.items() = mirror().content as MirrorContent.Items

    @Test
    fun `the carousel carries every entry with its live lines and not only the active one`() {
        val page = RootMenuPageProvider(
            navigationStop = null,
            entries = allRootMenuEntries(),
            pageFactory = { StubPageProvider("stub", LiveScreenPresets.music(0, "Music", "a", "b", true)) },
            copy = englishClusterText,
            musicState = null,
            navInstruction = null,
            activeCall = null,
            currentWeather = MutableStateFlow(weather()),
            currentMessage = MutableStateFlow(MessageInfo(sender = "Ana", body = "On my way")),
            musicLoadingPageFactory = null,
            messageMenuPageFactory = null,
            routeWriter = englishRouteWriter
        )

        val byTitle = page.items().entries.associateBy { it.title }

        assertEquals(allRootMenuEntries().value.size, byTitle.size)
        assertEquals(listOf("14°C"), byTitle.getValue("Weather").lines)
        assertEquals(listOf("Ana", "On my way"), byTitle.getValue("Messages").lines)
    }

    @Test
    fun `the forecast drops the hours already gone`() {
        val source = MutableStateFlow<WeatherInfo?>(weather())
        val page = WeatherPageProvider(
            source, englishClusterText, englishWeatherCaptions, null, null, nowMillis = { 2_000 }
        )

        val content = page.mirror().content as MirrorContent.Weather

        assertEquals("Santiago", content.location)
        assertEquals("Rain", content.caption)
        assertEquals(
            listOf(MirrorForecastHour(3_000, 12, "Overcast", WeatherConditionType.CLOUDY)),
            content.hours
        )
    }

    @Test
    fun `navigation carries the arrival time and the instruction the frame leaves out`() {
        val page = NavigationPageProvider(
            MutableStateFlow(
                NavInstruction("Turn right", "Main Street", "300 m", ManeuverType.TURN_RIGHT, etaFormatted = "18:42")
            ),
            englishClusterText, null, null,
            navigationStop = null,
            routeWriter = englishRouteWriter
        )

        assertEquals(
            MirrorContent.Navigation(ManeuverType.TURN_RIGHT, "300 m", "Turn right", "Main Street", "18:42"),
            page.mirror().content
        )
    }

    @Test
    fun `a page with nothing to show falls back to the lines`() {
        val page = NavigationPageProvider(MutableStateFlow(null), englishClusterText, null, null, navigationStop = null, routeWriter = englishRouteWriter)

        assertEquals(MirrorContent.Lines, page.mirror().content)
    }

    @Test
    fun `the message body reaches the phone only once the rider opens it`() {
        val message = MutableStateFlow<MessageInfo?>(MessageInfo("Ana", "On my way", "WhatsApp"))
        val prompt = MessagePromptPageProvider(message, englishClusterText, null, null) { error("not opened") }
        val reading = MessagePageProvider(message, englishClusterText, null, MutableStateFlow(false), null)

        assertNull((prompt.mirror().content as MirrorContent.Message).body)
        assertEquals("On my way", (reading.mirror().content as MirrorContent.Message).body)
    }

    @Test
    fun `selecting a contact moves the cursor and never dials`() {
        val dialer = MockCallDialer()
        val page = CallDialPageProvider(
            seed = DialSeed.Favorites(listOf(ana, anaWork)),
            recognizer = MockSpeechRecognizer(),
            directory = MockContactDirectory(),
            dialer = dialer,
            copy = englishClusterText,
            volumeSource = null,
            activeCall = MutableStateFlow(null)
        )

        assertEquals(NavigationAction.None, page.onItemSelected(1))
        assertEquals(NavigationAction.None, page.onItemSelected(2))

        assertEquals(1, page.items().selectedIndex)
        assertEquals("Work", (page.render(1) as ProjectionFrame.LiveScreen).contentTextLine2)
        assertEquals(listOf("Work", "+34600000002"), page.items().entries[1].lines)
        assertEquals(0, dialer.totalCalls)
    }

    @Test
    fun `selecting a recipient moves the cursor and opens nothing`() {
        val page = MessageContactSelectPageProvider(
            seed = DialSeed.Favorites(listOf(ana, anaWork)),
            recognizer = MockSpeechRecognizer(),
            directory = MockContactDirectory(),
            composePageFactory = { error("a selection must not open the dictation") },
            copy = englishClusterText,
            volumeSource = null
        )

        assertEquals(NavigationAction.None, page.onItemSelected(1))

        assertEquals(1, page.items().selectedIndex)
    }

    @Test
    fun `selecting a quick reply does not send it`() = runTest {
        val source = MockMessageSource().apply { setMessage(MessageInfo("Ana", "Where are you?")) }
        val page = MessageReplyPageProvider(
            recognizer = MockSpeechRecognizer().apply { listensUntilReleased = true },
            messageSource = source,
            sentLinger = MutableStateFlow(2.seconds),
            copy = englishClusterText,
            quickReplies = MutableStateFlow(listOf("Yes", "No", "Later")),
            volumeSource = null
        )
        backgroundScope.launch { page.work() }
        runCurrent()
        assertEquals(MirrorContent.Listening, page.mirror().content)

        page.onInput(FunctionId.SELECT)
        page.onItemSelected(2)
        runCurrent()

        assertEquals(listOf("Yes", "No", "Later"), page.items().entries.map { it.title })
        assertEquals(2, page.items().selectedIndex)
    }

    @Test
    fun `selecting a phrase for a new message does not send it`() = runTest {
        val sms = MockSmsSender()
        val page = MessageComposePageProvider(
            target = ana,
            recognizer = MockSpeechRecognizer().apply { listensUntilReleased = true },
            smsSender = sms,
            sentLinger = MutableStateFlow(2.seconds),
            copy = englishClusterText,
            quickReplies = MutableStateFlow(listOf("Yes", "No")),
            volumeSource = null
        )
        backgroundScope.launch { page.work() }
        runCurrent()

        page.onInput(FunctionId.SELECT)
        page.onItemSelected(1)
        runCurrent()

        assertEquals(1, page.items().selectedIndex)
        assertEquals(0, sms.sendCount)
    }

    private fun weather() = WeatherInfo(
        locationName = "Santiago",
        temperature = 14,
        caption = WmoCaption.RAIN,
        type = WeatherConditionType.RAIN,
        hourly = listOf(
            WeatherForecastSegment(1_000, 13, caption = WmoCaption.RAIN, type = WeatherConditionType.RAIN),
            WeatherForecastSegment(3_000, 12, caption = WmoCaption.OVERCAST, type = WeatherConditionType.CLOUDY)
        )
    )
}
