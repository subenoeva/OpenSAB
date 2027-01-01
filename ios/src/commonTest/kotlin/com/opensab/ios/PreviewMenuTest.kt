package com.opensab.ios

import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PreviewMenuTest {
    @Test
    fun factoryCarouselClampsInsteadOfWrappingAndNeverOffersGarage() = runTest {
        val session = SessionPreview(StandardTestDispatcher(testScheduler))
        session.start()
        runCurrent()
        assertNull(session.menu)
        session.grant()
        val entries = listOf(
            PreviewEntry.WEATHER, PreviewEntry.NAVIGATION, PreviewEntry.CALL,
            PreviewEntry.MESSAGE, PreviewEntry.MUSIC, PreviewEntry.VOLUME, PreviewEntry.RIDE
        )
        for (index in entries.indices) {
            val page = checkNotNull(session.menu)
            assertEquals(entries[index], page.entry)
            assertEquals(index > 0, page.canMoveUp)
            assertEquals(index < entries.lastIndex, page.canMoveDown)
            assertEquals(page.entry != PreviewEntry.MESSAGE, page.canOpen)
            session.pressMenu(page, PreviewButton.NEXT)
        }
        assertEquals(PreviewEntry.RIDE, session.menu?.entry)
        repeat(entries.size) { session.pressMenu(checkNotNull(session.menu), PreviewButton.PREVIOUS) }
        assertEquals(PreviewEntry.WEATHER, session.menu?.entry)
        assertFalse(session.pressMenu(checkNotNull(session.menu), PreviewButton.BACK))
        session.stop()
        runCurrent()
    }

    @Test
    fun anEmptyInboxIsClosedAndDetailPagesOnlyLeadBack() = runTest {
        val session = SessionPreview(StandardTestDispatcher(testScheduler))
        session.start()
        runCurrent()
        session.grant()
        for (entry in PreviewEntry.entries) {
            val root = checkNotNull(session.menu)
            assertEquals(entry, root.entry)
            val opened = session.pressMenu(root, PreviewButton.SELECT)
            assertEquals(root.canOpen, opened)
            val page = checkNotNull(session.menu)
            assertFalse(session.pressMenu(page, PreviewButton.SELECT))
            if (opened) {
                assertTrue(page.detail)
                assertFalse(page.canMoveUp || page.canMoveDown || page.canOpen)
                assertFalse(session.pressMenu(page, PreviewButton.NEXT))
                assertFalse(session.pressMenu(page, PreviewButton.PREVIOUS))
                assertTrue(session.pressMenu(page, PreviewButton.BACK))
                assertTrue(session.pressMenu(checkNotNull(session.menu), PreviewButton.SELECT))
                assertTrue(session.pressMenu(checkNotNull(session.menu), PreviewButton.MENU))
            } else {
                assertSame(root, page)
            }
            assertEquals(entry, session.menu?.entry)
            assertFalse(checkNotNull(session.menu).detail)
            session.pressMenu(checkNotNull(session.menu), PreviewButton.NEXT)
        }
        session.stop()
        runCurrent()
    }

    @Test
    fun reentryRestoresThePageButNeverAcceptsAnEarlierDrawing() = runTest {
        val session = SessionPreview(StandardTestDispatcher(testScheduler))
        val seen = mutableListOf<PreviewState>()
        session.observe { state ->
            assertEquals(state == PreviewState.DISPLAY, session.menu != null)
            seen.add(state)
        }
        session.start()
        runCurrent()
        session.grant()
        val first = checkNotNull(session.menu)
        assertTrue(session.pressMenu(first, PreviewButton.NEXT))
        assertFalse(session.pressMenu(first, PreviewButton.SELECT))
        assertTrue(session.pressMenu(checkNotNull(session.menu), PreviewButton.SELECT))
        val detail = checkNotNull(session.menu)
        session.grant()
        assertSame(detail, session.menu)
        session.releaseScreen()
        assertNull(session.menu)
        assertFalse(session.pressMenu(detail, PreviewButton.BACK))
        session.grant()
        val restored = checkNotNull(session.menu)
        assertNotSame(detail, restored)
        assertEquals(PreviewEntry.NAVIGATION, restored.entry)
        assertTrue(restored.detail)
        assertFalse(session.pressMenu(detail, PreviewButton.MENU))
        assertTrue(session.pressMenu(restored, PreviewButton.BACK))
        session.stop()
        assertNull(session.menu)
        runCurrent()
        session.start()
        runCurrent()
        session.grant()
        assertEquals(PreviewEntry.WEATHER, session.menu?.entry)
        assertFalse(session.pressMenu(first, PreviewButton.NEXT))
        session.stop()
        runCurrent()
        assertEquals(3, seen.count { it == PreviewState.DISPLAY })
    }

    @Test
    fun conflatedHoldLossRedrawsAndAnAssumptionCannotGrantAccess() {
        val menu = PreviewMenu()
        menu.update(ScreenHold(ScreenGrant.ASSUMED))
        assertNull(menu.page)
        menu.update(ScreenHold(ScreenGrant.CONFIRMED))
        val first = checkNotNull(menu.page)
        menu.update(ScreenHold(ScreenGrant.CONFIRMED, losses = 1))
        assertNotSame(first, menu.page)
        assertFalse(menu.press(first, PreviewButton.NEXT))
        val other = PreviewMenu()
        other.update(ScreenHold(ScreenGrant.CONFIRMED, losses = 1))
        assertFalse(menu.press(checkNotNull(other.page), PreviewButton.NEXT))
    }

    @Test
    fun visuallyIdenticalRedrawInvalidatesOldInput() = runTest {
        val session = SessionPreview(StandardTestDispatcher(testScheduler))
        session.start()
        runCurrent()
        session.grant()
        for (button in listOf(PreviewButton.PREVIOUS, PreviewButton.MENU)) {
            val old = checkNotNull(session.menu)
            assertTrue(session.pressMenu(old, button))
            val current = checkNotNull(session.menu)
            assertEquals(old.entry, current.entry)
            assertNotSame(old, current)
            assertFalse(session.pressMenu(old, PreviewButton.SELECT))
            assertSame(current, session.menu)
        }
        session.stop()
        runCurrent()
    }
}
