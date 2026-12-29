package com.opensab.domain.settings

import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The garage entry is opt-in, and exists only while there is a webhook to fire. */
class GarageRootMenuTest {

    private val door = GarageAction(id = "door", name = "Door", url = "https://ha.local/door")

    private fun settings(inRootMenu: Boolean, vararg actions: GarageAction) =
        AppSettings(garage = GarageSettings(actions = actions.toList(), inRootMenu = inRootMenu))

    private fun AppSettings.visible() = rootMenuRows().visibleEntries()

    @Test
    fun `the factory carousel has no garage entry`() {
        assertEquals(RootMenuEntry.entries - RootMenuEntry.GARAGE, AppSettings().visible())
    }

    @Test
    fun `configured webhooks alone do not change the carousel`() {
        val rows = settings(inRootMenu = false, door).rootMenuRows()

        assertFalse(rows.single { it.entry == RootMenuEntry.GARAGE }.visible)
    }

    @Test
    fun `turning it on without webhooks offers no entry at all`() {
        assertTrue(settings(inRootMenu = true).rootMenuRows().none { it.entry == RootMenuEntry.GARAGE })
    }

    @Test
    fun `turning it on with a webhook shows it last`() {
        assertEquals(RootMenuEntry.GARAGE, settings(inRootMenu = true, door).visible().last())
    }

    @Test
    fun `the ride goes right before it and leaves with the log`() {
        val settings = settings(inRootMenu = true, door)

        assertEquals(listOf(RootMenuEntry.RIDE, RootMenuEntry.GARAGE), settings.visible().takeLast(2))
        val off = settings.copy(rides = settings.rides.copy(enabled = false))
        assertEquals(listOf(RootMenuEntry.VOLUME, RootMenuEntry.GARAGE), off.visible().takeLast(2))
    }

    @Test
    fun `it does not depend on the proximity prompts being on`() {
        val settings = settings(inRootMenu = true, door)

        assertFalse(settings.garage.enabled)
        assertTrue(RootMenuEntry.GARAGE in settings.visible())
    }

    @Test
    fun `ticking the row turns the same switch on and leaves no trace in the hidden names`() {
        val before = settings(inRootMenu = false, door)

        val after = before.withRootMenu(before.rootMenuRows().toggled(RootMenuEntry.GARAGE))

        assertTrue(after.garage.inRootMenu)
        assertTrue(after.rootMenuHidden.isEmpty())
    }

    @Test
    fun `rearranging while the entry is unavailable keeps the switch`() {
        val before = settings(inRootMenu = true)

        val after = before.withRootMenu(before.rootMenuRows().moved(0, 1))

        assertTrue(after.garage.inRootMenu)
    }

    @Test
    fun `losing the last webhook never leaves an empty carousel`() {
        val onlyGarage = settings(inRootMenu = true, door).let { s ->
            s.withRootMenu(s.rootMenuRows().map { it.copy(visible = it.entry == RootMenuEntry.GARAGE) })
        }
        assertEquals(listOf(RootMenuEntry.GARAGE), onlyGarage.visible())

        val emptied = onlyGarage.copy(garage = onlyGarage.garage.copy(actions = emptyList()))

        assertEquals(1, emptied.visible().size)
    }

    /** The carousel is never empty, but what comes back is not the entry the rider just switched off. */
    @Test
    fun `switching it off removes it even when every other entry is hidden`() {
        val onlyGarage = settings(inRootMenu = true, door).copy(
            rootMenuOrder = listOf("GARAGE", "MUSIC"),
            rootMenuHidden = FACTORY_ROOT_MENU.map { it.name }.toSet()
        )
        assertEquals(listOf(RootMenuEntry.GARAGE), onlyGarage.visible())

        val off = onlyGarage.copy(garage = onlyGarage.garage.copy(inRootMenu = false))

        assertEquals(listOf(RootMenuEntry.MUSIC), off.visible())
    }

    @Test
    fun `holding down does what it always did until the rider chooses`() {
        assertEquals(HoldDownAction.MUTE, AppSettings().holdDownAction)
    }
}
