package com.opensab.app.ui.navigation

import com.opensab.app.ui.navigation.TabAction.Pop
import com.opensab.app.ui.navigation.TabAction.Push
import com.opensab.app.ui.navigation.TabAction.ReplaceRoot
import com.opensab.app.ui.navigation.TabAction.Select
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabNavigationTest {

    private val start = TabNavigation.initial(AppRoute.Scan)

    private fun TabsState?.then(action: TabAction): TabsState? = this?.let { TabNavigation.reduce(it, action) }

    @Test
    fun eachTabStartsAtItsOwnRoot() {
        assertEquals(TopLevelTab.MOTO, start.active)
        assertEquals(listOf<AppRoute>(AppRoute.Scan), start.stack(TopLevelTab.MOTO))
        assertEquals(listOf<AppRoute>(AppRoute.Rides), start.stack(TopLevelTab.RIDES))
        assertEquals(listOf<AppRoute>(AppRoute.Settings), start.stack(TopLevelTab.SETTINGS))
    }

    @Test
    fun switchingTabsKeepsTheOtherTabsStack() {
        val state = start.then(Select(TopLevelTab.SETTINGS)).then(Push(AppRoute.RootMenuSettings))
            .then(Select(TopLevelTab.MOTO)).then(Select(TopLevelTab.SETTINGS))!!

        assertEquals(listOf(AppRoute.Settings, AppRoute.RootMenuSettings), state.current)
    }

    @Test
    fun tappingTheActiveTabGoesBackToItsRoot() {
        val state = start.then(Select(TopLevelTab.SETTINGS)).then(Push(AppRoute.RootMenuSettings))
            .then(Select(TopLevelTab.SETTINGS))!!

        assertEquals(listOf<AppRoute>(AppRoute.Settings), state.current)
    }

    @Test
    fun backPopsInsideTheTab() {
        val state = start.then(Push(AppRoute.Permissions())).then(Pop)!!

        assertEquals(listOf<AppRoute>(AppRoute.Scan), state.current)
    }

    @Test
    fun backAtTheRootOfRidesOrSettingsGoesToTheBike() {
        assertEquals(TopLevelTab.MOTO, start.then(Select(TopLevelTab.RIDES)).then(Pop)!!.active)
        assertEquals(TopLevelTab.MOTO, start.then(Select(TopLevelTab.SETTINGS)).then(Pop)!!.active)
    }

    @Test
    fun backAtTheRootOfTheBikeExits() {
        assertNull(start.then(Pop))
    }

    @Test
    fun aConnectionWhileLookingAtRidesChangesTheBikeRootButNotTheTab() {
        val state = start.then(Select(TopLevelTab.RIDES)).then(ReplaceRoot(TopLevelTab.MOTO, AppRoute.Dashboard))!!

        assertEquals(TopLevelTab.RIDES, state.active)
        assertEquals(listOf<AppRoute>(AppRoute.Dashboard), state.stack(TopLevelTab.MOTO))
    }

    @Test
    fun aRepeatedPushDoesNotStackDuplicates() {
        val state = start.then(Push(AppRoute.Permissions())).then(Push(AppRoute.Permissions()))!!

        assertEquals(2, state.current.size)
    }

    @Test
    fun theBarHidesDuringTheFirstRunIntro() {
        val intro = TabNavigation.initial(AppRoute.Permissions(isIntro = true))

        assertFalse(intro.barVisible)
        assertTrue(intro.then(ReplaceRoot(TopLevelTab.MOTO, AppRoute.Scan))!!.barVisible)
        assertTrue(start.then(Push(AppRoute.Permissions()))!!.barVisible)
    }

    @Test
    fun aRideDetailLivesInTheRidesTab() {
        val state = start.then(Select(TopLevelTab.RIDES)).then(Push(AppRoute.RideDetail("r1")))!!

        assertEquals(listOf(AppRoute.Rides, AppRoute.RideDetail("r1")), state.current)
    }

    @Test
    fun theStateSurvivesAsText() {
        val state = start.then(Select(TopLevelTab.RIDES)).then(Push(AppRoute.RideDetail("r1")))!!

        assertEquals(state, TabNavigation.decode(TabNavigation.encode(state)))
    }

    /** The display only handles back with something under the top entry: the root of a tab is the app's. */
    @Test
    fun theAppHandlesBackOnlyAtTheRootOfATabThatIsNotTheBike() {
        val start = TabNavigation.initial(AppRoute.Scan)
        assertEquals(false, TabNavigation.backAtTabRoot(start))
        assertEquals(true, TabNavigation.backAtTabRoot(start.then(TabAction.Select(TopLevelTab.RIDES))!!))
        assertEquals(false, TabNavigation.backAtTabRoot(start.then(TabAction.Select(TopLevelTab.RIDES)).then(TabAction.Push(AppRoute.RideDetail("a")))!!))
    }

    /** An earlier version had another screen over the dashboard. What it kept starts over instead of failing. */
    @Test
    fun aKeptStateWithAScreenThatIsGoneIsNotRestored() {
        val kept = TabNavigation.encode(TabNavigation.initial(AppRoute.Dashboard).then(Push(AppRoute.Maintenance))!!)
        assertNull(TabNavigation.decode(kept.replace("Maintenance", "RidingMode")))
    }

    /** Two quick taps on the way out of a screen: the second one finds another screen, or the app itself. */
    @Test
    fun aRouteThatIsNoLongerOnTopClosesNothing() {
        val open = TabNavigation.initial(AppRoute.Dashboard).then(Push(AppRoute.Permissions()))
        val closed = open.then(TabAction.Close(AppRoute.Permissions()))!!

        assertEquals(listOf<AppRoute>(AppRoute.Dashboard), closed.current)
        assertEquals("It must not leave the app", closed, closed.then(TabAction.Close(AppRoute.Permissions())))
    }

    @Test
    fun aLateCloseDoesNotTakeTheScreenThatCameAfter() {
        val state = start.then(Select(TopLevelTab.RIDES)).then(Push(AppRoute.RideDetail("b")))!!

        assertEquals(state, state.then(TabAction.Close(AppRoute.RideDetail("a"))))
    }

    @Test
    fun replacingARootKeepsWhatIsOpenOverIt() {
        val state = start.then(Push(AppRoute.Permissions())).then(ReplaceRoot(TopLevelTab.MOTO, AppRoute.Dashboard))!!

        assertEquals(listOf(AppRoute.Dashboard, AppRoute.Permissions()), state.current)
    }

    @Test
    fun aStateNobodyCanReadIsNotRestored() {
        assertNull(TabNavigation.decode("""{"active":"MOTO","stacks":{"MOTO":[{"type":"a.route.of.another.version"}]}}"""))
        assertNull(TabNavigation.decode("""{"active":"MOTO","stacks":{"MOTO":[]}}"""))
    }
}
