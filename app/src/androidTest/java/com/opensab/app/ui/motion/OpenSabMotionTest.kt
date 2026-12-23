package com.opensab.app.ui.motion

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.navigation.AppNavigator
import com.opensab.app.ui.navigation.AppRoute
import com.opensab.app.ui.navigation.TabAction
import com.opensab.app.ui.navigation.TabBadges
import com.opensab.app.ui.navigation.TabsDisplay
import com.opensab.app.ui.navigation.TopLevelTab
import com.opensab.app.ui.navigation.rememberAppNavigator
import com.opensab.app.ui.riding.RidingMenuScreen
import com.opensab.app.ui.riding.RidingMenuUiState
import com.opensab.app.ui.riding.RidingStage
import com.opensab.app.ui.riding.SafeHoldButton
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorState
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What moves, frame by frame, and that it neither moves nor waits once the system asks for less motion. */
@RunWith(AndroidJUnit4::class)
class OpenSabMotionTest {

    private val scale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule
    val composeTestRule = createComposeRule(effectContext = scale)

    private val clock get() = composeTestRule.mainClock

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)
    private fun isShown(text: String) = composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun leftOf(text: String) = composeTestRule.onNodeWithText(text).getUnclippedBoundsInRoot().left.value

    /** Two frames: the one that hears of the change, and the one that draws it. */
    private fun twoFrames() = repeat(2) { clock.advanceTimeByFrame() }

    // region Screens

    private lateinit var navigator: AppNavigator
    private val connected = mutableStateOf(true)
    private val touched = mutableListOf<AppRoute>()

    private fun showTabs() {
        composeTestRule.setContent {
            navigator = rememberAppNavigator(AppRoute.Scan, connected) {}
            TabsDisplay(navigator, TabBadges(linked = false, recording = false), provider = { route ->
                NavEntry(route) { Box(Modifier.fillMaxSize().clickable { touched += route }) { Text("The $route") } }
            })
        }
        composeTestRule.waitForIdle()
        clock.autoAdvance = false
    }

    private fun move(change: () -> Unit) = composeTestRule.runOnUiThread(change)
    private fun select(tab: TopLevelTab) = move { navigator.dispatch(TabAction.Select(tab)) }
    private fun tapTheMiddle() {
        composeTestRule.onRoot().performTouchInput { click(center) }
        clock.advanceTimeByFrame()
    }

    @Test
    fun aTabSlidesInAndHearsNothingUntilItHasSettled() {
        showTabs()
        select(TopLevelTab.RIDES)
        twoFrames()
        assertTrue("it comes from the right", leftOf("The Rides") > 5f)
        assertFalse("the one that leaves is out of reach of a reader", isShown("The Dashboard"))
        tapTheMiddle()
        clock.advanceTimeBy(100)
        assertTrue("half way", leftOf("The Rides") > 0f)
        tapTheMiddle()
        assertEquals("nobody heard it", emptyList<AppRoute>(), touched)

        clock.advanceTimeBy(240)
        assertEquals(0f, leftOf("The Rides"), 0.01f)
        tapTheMiddle()
        clock.advanceTimeBy(200)
        assertEquals(listOf<AppRoute>(AppRoute.Rides), touched)

        select(TopLevelTab.MOTO)
        twoFrames()
        assertTrue("and back from the left", leftOf("The Dashboard") < -5f)
    }

    @Test
    fun quickChangesOfTabEndOnTheLastOne() {
        showTabs()
        for (tab in listOf(TopLevelTab.RIDES, TopLevelTab.SETTINGS, TopLevelTab.MOTO, TopLevelTab.SETTINGS)) {
            select(tab)
            clock.advanceTimeBy(60)
        }
        clock.advanceTimeBy(600)
        assertTrue(isShown("The Settings"))
        assertEquals(0f, leftOf("The Settings"), 0.01f)
        tapTheMiddle()
        clock.advanceTimeBy(200)
        assertEquals(listOf<AppRoute>(AppRoute.Settings), touched)
    }

    @Test
    fun losingTheMotorcycleIsShownAtOnce() {
        showTabs()
        move { connected.value = false }
        twoFrames()
        assertEquals(0f, leftOf("The Scan"), 0.01f)
        tapTheMiddle()
        clock.advanceTimeBy(200)
        assertEquals(listOf<AppRoute>(AppRoute.Scan), touched)
    }

    @Test
    fun withLessMotionATabIsThereAtOnceAlsoIfItIsAskedForHalfway() {
        showTabs()
        move { scale.scaleFactor = 0f }
        clock.advanceTimeByFrame()
        select(TopLevelTab.RIDES)
        twoFrames()
        assertEquals(0f, leftOf("The Rides"), 0.01f)
        tapTheMiddle()
        clock.advanceTimeBy(200)
        assertEquals(listOf<AppRoute>(AppRoute.Rides), touched)

        move { scale.scaleFactor = 1f }
        clock.advanceTimeByFrame()
        select(TopLevelTab.SETTINGS)
        twoFrames()
        assertTrue("and moves again when it may", leftOf("The Settings") > 5f)
    }

    // endregion

    // region Pages of the menu

    private fun projecting(content: MirrorContent, vararg trail: String) = MirrorState.Projecting(
        MirrorPage(trail.last(), null, emptyList(), ColorId.BLUE, emptyList(), content),
        trail = trail.toList(),
        mount = Any(),
    )

    private val menu = projecting(MirrorContent.Items(listOf(MirrorItem("Music", accent = ColorId.BLUE, subject = "music")), 0), "Root")
    private val music = projecting(MirrorContent.Music("Song", "Band", null, playing = true), "Root", "Music")
    private var page by mutableStateOf(menu)

    private fun showRiding() {
        composeTestRule.setContent { RidingMenuScreen(RidingMenuUiState(RidingStage.Live(page)), onIntent = {}, onRequestHandover = {}) }
        composeTestRule.waitForIdle()
        clock.autoAdvance = false
    }

    @Test
    fun aPageSlidesInAndTheRowsOfTheMenuAreGoneAtOnce() {
        showRiding()
        move { page = music }
        clock.advanceTimeByFrame()
        assertFalse("a row that opens nothing any more", isShown("Music"))
        clock.advanceTimeByFrame()
        val start = leftOf("Song")
        clock.advanceTimeBy(400)
        val end = leftOf("Song")
        assertTrue("from $start to $end", start > end + 2f)

        move { page = menu }
        twoFrames()
        assertFalse(isShown("Song"))
        val row = leftOf("Music")
        clock.advanceTimeBy(400)
        assertEquals("the menu does not move", leftOf("Music"), row, 0.01f)
    }

    @Test
    fun aCallIsThereAtOnceEvenInTheMiddleOfAChange() {
        showRiding()
        move { page = music }
        clock.advanceTimeBy(64)
        move { page = projecting(MirrorContent.Call("Alice", "1", CallStatus.RINGING), "Root", "Call") }
        twoFrames()
        assertFalse(isShown("Song"))
        val call = leftOf("Alice")
        clock.advanceTimeBy(400)
        assertEquals(leftOf("Alice"), call, 0.01f)
    }

    @Test
    fun theSamePageDrawnAgainDoesNotMove() {
        showRiding()
        move { page = music }
        clock.advanceTimeBy(400)
        val still = leftOf("Song")
        move { page = music.copy(page = music.page.copy(content = MirrorContent.Music("Song", "Another", null, playing = true)), renderToken = 7) }
        twoFrames()
        assertTrue(isShown("Another"))
        assertEquals(still, leftOf("Song"), 0.01f)
    }

    @Test
    fun withLessMotionAPageIsThereAtOnce() {
        scale.scaleFactor = 0f
        showRiding()
        move { page = music }
        twoFrames()
        val start = leftOf("Song")
        clock.advanceTimeBy(400)
        assertEquals(leftOf("Song"), start, 0.01f)
    }

    // endregion

    // region One line

    private val long = "A song with a name that goes on and on and does not fit in any phone there is"

    private fun picture(text: String) = composeTestRule.onNodeWithText(text).captureToImage().asAndroidBitmap()

    private fun playing(title: String, artist: String, token: Long = 1) = music.copy(
        page = music.page.copy(content = MirrorContent.Music(title, artist, null, playing = true)),
        renderToken = token,
    )

    /** What goes round and round is cancelled in a test whose clock runs by itself. */
    private fun showLine() {
        clock.autoAdvance = false
        composeTestRule.setContent { RidingMenuScreen(RidingMenuUiState(RidingStage.Live(page)), onIntent = {}, onRequestHandover = {}) }
        twoFrames()
    }

    @Test
    fun onlyWhatDoesNotFitGoesByAfterAPauseToReadIt() {
        page = playing(long, "Band")
        showLine()
        val start = picture(long)
        val short = picture("Band")
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS - 300L)
        assertTrue("it can be read from its start", start.sameAs(picture(long)))
        clock.advanceTimeBy(1_500)
        assertFalse(start.sameAs(picture(long)))
        assertTrue("what fits stays", short.sameAs(picture("Band")))
        assertEquals("nor does the room it takes change", start.width to start.height, picture(long).run { width to height })
    }

    /** The page is drawn again with each second of the song. */
    @Test
    fun theSameTextDrawnAgainGoesOnFromWhereItWas() {
        page = playing(long, "Band")
        showLine()
        val start = picture(long)
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS + 1_500L)
        for (token in 2L..4L) {
            move { page = playing(long, "Band $token", token) }
            twoFrames()
            assertTrue(isShown("Band $token"))
            assertFalse("it started over", start.sameAs(picture(long)))
        }
    }

    @Test
    fun aLineUnderACrashAlertStays() {
        var covered by mutableStateOf(false)
        clock.autoAdvance = false
        composeTestRule.setContent {
            CompositionLocalProvider(LocalSosShown provides covered) { SlidingText(long, Modifier.width(200.dp)) }
        }
        twoFrames()
        val start = picture(long)
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS + 1_500L)
        assertFalse(start.sameAs(picture(long)))
        move { covered = true }
        twoFrames()
        val under = picture(long)
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS + 1_500L)
        assertTrue(under.sameAs(picture(long)))
    }

    /** Out of the column it is in, which is not the end of the window. It is read from its start on coming back. */
    @Test
    fun aLineScrolledAwayWaitsToBeSeenAgain() {
        val scroll = ScrollState(0)
        clock.autoAdvance = false
        composeTestRule.setContent {
            Column(Modifier.size(200.dp, 100.dp).verticalScroll(scroll)) {
                SlidingText(long)
                Spacer(Modifier.height(300.dp))
            }
        }
        twoFrames()
        val start = picture(long)
        move { scroll.dispatchRawDelta(10f) }
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS + 1_500L)
        move { scroll.dispatchRawDelta(-10f) }
        twoFrames()
        assertFalse("part of it is still in sight", start.sameAs(picture(long)))

        move { scroll.dispatchRawDelta(Float.MAX_VALUE) }
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS + 1_500L)
        move { scroll.dispatchRawDelta(-Float.MAX_VALUE) }
        twoFrames()
        assertTrue(start.sameAs(picture(long)))
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS + 1_500L)
        assertFalse(start.sameAs(picture(long)))
    }

    @Test
    fun withLessMotionALineEndsInDotsAndStays() {
        scale.scaleFactor = 0f
        page = playing(long, "Band")
        showLine()
        val start = picture(long)
        clock.advanceTimeBy(SLIDE_PAUSE_MILLIS + 3_000L)
        assertTrue(start.sameAs(picture(long)))
        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText(long).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        assertTrue(layouts.single().isLineEllipsized(0))
    }

    // endregion

    /** The bar would jump to the end and say it is done. The hold takes as long as ever. */
    @Test
    fun withLessMotionAHoldShowsNoProgressAndTakesTheSame() {
        scale.scaleFactor = 0f
        var held = 0
        composeTestRule.setContent {
            SafeHoldButton("Hold", "Confirm", Icons.Filled.CallEnd, Color.Red, { _, _ -> held++ }, Modifier.size(240.dp, 96.dp), clock = { clock.currentTime })
        }
        composeTestRule.waitForIdle()
        clock.autoAdvance = false
        val button = composeTestRule.onNodeWithContentDescription("Hold")
        val before = button.captureToImage().asAndroidBitmap()
        button.performTouchInput { down(center) }
        clock.advanceTimeBy(300)
        assertTrue(before.sameAs(button.captureToImage().asAndroidBitmap()))
        assertEquals(0, held)
        clock.advanceTimeBy(320)
        assertEquals(1, held)
    }
}
