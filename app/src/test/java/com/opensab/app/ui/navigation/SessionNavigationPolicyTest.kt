package com.opensab.app.ui.navigation

import com.opensab.app.ui.navigation.AppRoute.Dashboard
import com.opensab.app.ui.navigation.AppRoute.Permissions
import com.opensab.app.ui.navigation.AppRoute.RideDetail
import com.opensab.app.ui.navigation.AppRoute.RideSettings
import com.opensab.app.ui.navigation.AppRoute.Rides
import com.opensab.app.ui.navigation.AppRoute.Scan
import com.opensab.app.ui.navigation.AppRoute.Settings
import com.opensab.app.ui.navigation.AppRoute.Setup
import com.opensab.app.ui.navigation.TopLevelTab.MOTO
import com.opensab.app.ui.navigation.TopLevelTab.RIDES
import com.opensab.app.ui.navigation.TopLevelTab.SETTINGS
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.hasMotorcycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionNavigationPolicyTest {

    private fun moto(vararg stack: AppRoute, active: TopLevelTab = MOTO) =
        TabNavigation.initial(Scan).let { it.copy(active = active, stacks = it.stacks + (MOTO to stack.toList())) }

    private fun rides(vararg stack: AppRoute) =
        TabNavigation.initial(Scan).let { it.copy(active = RIDES, stacks = it.stacks + (RIDES to stack.toList())) }

    private fun TabsState.linked() = SessionNavigationPolicy.settle(this, connected = true)
    private fun TabsState.lost() = SessionNavigationPolicy.settle(this, connected = false)
    private fun TabsState.then(action: TabAction) = TabNavigation.reduce(this, action)!!

    // region The root of the bike tab

    @Test
    fun theRootOfTheBikeIsWhatTheLinkSays() {
        assertEquals(moto(Dashboard), moto(Scan).linked())
        assertEquals(moto(Scan), moto(Dashboard).lost())
        assertEquals(moto(Dashboard), moto(Dashboard).linked())
        assertEquals(moto(Scan), moto(Scan).lost())
    }

    @Test
    fun aLinkBeingRecoveredKeepsTheDashboard() {
        fun rootFor(session: SabSessionState) =
            SessionNavigationPolicy.settle(moto(Dashboard), connected = session.hasMotorcycle).stack(MOTO).single()

        for (step in ConnectionStep.entries) {
            assertEquals("$step", Dashboard, rootFor(SabSessionState.Connecting(step, recovering = true)))
            assertEquals("$step", Scan, rootFor(SabSessionState.Connecting(step)))
        }
        assertEquals(Scan, rootFor(SabSessionState.Error(IllegalStateException())))
        assertEquals(Scan, rootFor(SabSessionState.Disconnected))
    }

    @Test
    fun losingTheLinkKeepsWhatIsOpenOverTheRoot() {
        assertEquals(listOf(Scan, Permissions), moto(Dashboard, Permissions).lost().current)
        assertEquals(listOf(Dashboard, Permissions), moto(Scan, Permissions).linked().current)
    }

    @Test
    fun theLinkMovesNothingButTheRootOfTheBike() {
        val state = moto(Dashboard, active = RIDES).then(TabAction.Push(RideDetail("a")))
        val lost = state.lost()

        assertEquals(RIDES, lost.active)
        assertEquals(listOf(Rides, RideDetail("a")), lost.current)
        assertEquals(listOf(Scan), lost.stack(MOTO))
    }

    @Test
    fun aLinkPutsTheAssistantAsideWhereverItIs() {
        assertEquals("on its first showing", moto(Dashboard), TabNavigation.initial(Setup).linked())
        assertEquals("with its permissions open", moto(Dashboard), moto(Scan, Setup, Permissions).linked())
        assertEquals("from the settings", listOf(Settings), TabNavigation.initial(Scan).then(TabAction.Select(SETTINGS)).then(TabAction.Push(Setup)).linked().current)
        assertEquals("and losing the link does not bring it", moto(Scan), moto(Scan, Setup).linked().lost())
    }

    @Test
    fun theAssistantIsOpenOnceAndOverWhatIsInFront() {
        val opened = SessionNavigationPolicy.openSetup(moto(Scan, Setup, active = SETTINGS))
        assertEquals(listOf(Settings, Setup), opened.current)
        assertEquals(listOf(Scan), opened.stack(MOTO))
        assertEquals(opened, SessionNavigationPolicy.openSetup(opened))
    }

    /** The process died with the menu up: there is no session, and nothing may look like one. */
    @Test
    fun aRestoredStateIsPutRightByTheLinkThereIsNow() {
        val restored = TabNavigation.decode(TabNavigation.encode(moto(Dashboard, Permissions)))!!

        assertEquals(listOf(Scan, Permissions), restored.lost().current)
    }

    /** The process died with the assistant up, and there is a call or a motorcycle on its way by now. */
    @Test
    fun theAssistantComesBackWithTheRestOnlyAtAQuietMoment() {
        fun restored(kept: TabsState, isQuiet: Boolean) = tabsStateSaver(restoresSetup = isQuiet).restore(TabNavigation.encode(kept))!!

        for (kept in listOf(moto(Scan, Setup), moto(Scan, Setup, Permissions))) {
            assertEquals(kept, restored(kept, isQuiet = true))
            assertEquals(moto(Scan), restored(kept, isQuiet = false).lost())
        }
        val without = moto(Scan, Permissions, active = RIDES)
        assertEquals("nothing else is closed", without, restored(without, isQuiet = false))
    }

    // endregion

    // region The menu in front

    @Test
    fun theMenuIsTheDashboardWithNothingOverItInTheActiveTab() {
        assertTrue(SessionNavigationPolicy.isMenuInFront(moto(Scan).linked()))
        assertFalse("no motorcycle", SessionNavigationPolicy.isMenuInFront(moto(Dashboard).lost()))
        assertFalse("something over it", SessionNavigationPolicy.isMenuInFront(moto(Dashboard, Permissions)))
        assertFalse("another tab", SessionNavigationPolicy.isMenuInFront(moto(Dashboard, active = RIDES)))
    }

    @Test
    fun whoIsInAnotherTabFindsTheMenuOnComingBack() {
        val elsewhere = rides(Rides).linked()
        assertEquals("nobody is taken there", listOf(Rides), elsewhere.current)
        assertEquals(listOf(Dashboard), elsewhere.then(TabAction.Select(MOTO)).current)
    }

    /** The menu goes with the link and comes back with it, however many times. */
    @Test
    fun theMenuComesBackByItself() {
        assertEquals(listOf(Scan), moto(Dashboard).lost().current)
        assertEquals(listOf(Dashboard), moto(Dashboard).lost().linked().lost().linked().current)
    }

    // endregion

    // region What a notification asks for

    /** The rider touched it, so it takes them there from the menu too. Only an alert goes first. */
    @Test
    fun aRequestWaitsOnlyForTheAlert() {
        val ride = OutsideRequest.Ride("a")
        assertEquals(ride, SessionNavigationPolicy.due(moto(Dashboard).copy(waiting = ride), sosShown = false))
        assertNull(SessionNavigationPolicy.due(moto(Dashboard).copy(waiting = ride), sosShown = true))
        assertNull(SessionNavigationPolicy.due(moto(Dashboard), sosShown = false))
    }

    @Test
    fun aWaitingRequestSurvivesARotationAndIsMetOnce() {
        val waiting = moto(Dashboard).copy(waiting = OutsideRequest.Ride("a"))
        val restored = TabNavigation.decode(TabNavigation.encode(waiting))!!
        assertEquals(waiting, restored)

        assertEquals(OutsideRequest.Ride("a"), SessionNavigationPolicy.due(restored, sosShown = false))
        val shown = SessionNavigationPolicy.openRide(restored, "a")
        assertEquals(listOf(Rides, RideDetail("a")), shown.current)
        assertNull(SessionNavigationPolicy.due(shown, sosShown = false))
    }

    @Test
    fun aRideOpensOverWhatTheRidesTabWasShowing() {
        val shown = SessionNavigationPolicy.openRide(rides(Rides, RideDetail("a")).copy(active = MOTO), "b")

        assertEquals(RIDES, shown.active)
        assertEquals(listOf(Rides, RideDetail("a"), RideDetail("b")), shown.current)
        assertEquals(listOf(Rides, RideDetail("a")), shown.then(TabAction.Pop).current)
    }

    @Test
    fun theLastRideOpensOnceFromTheBikeAndBackLeadsToTheLog() {
        val shown = SessionNavigationPolicy.openLastRide(moto(Scan), "a")

        assertEquals(RIDES, shown.active)
        assertEquals(listOf(Rides, RideDetail("a")), shown.current)
        assertEquals(shown, SessionNavigationPolicy.openLastRide(shown, "a"))
        assertEquals(listOf(Rides), shown.then(TabAction.Pop).current)
        val elsewhere = moto(Dashboard)
        assertEquals("a late tap", elsewhere, SessionNavigationPolicy.openLastRide(elsewhere, "a"))
    }

    @Test
    fun aRideIsNeverOpenTwice() {
        val onTop = rides(Rides, RideDetail("a"))
        assertEquals(onTop, SessionNavigationPolicy.openRide(onTop, "a"))

        val covered = SessionNavigationPolicy.openRide(rides(Rides, RideDetail("a"), RideSettings), "a")
        assertEquals(listOf(Rides, RideSettings, RideDetail("a")), covered.current)
    }

    @Test
    fun maintenanceOpensOnceInItsTabAndIsNoLongerWaiting() {
        val asked = moto(Dashboard).copy(waiting = OutsideRequest.Maintenance)
        val shown = SessionNavigationPolicy.openMaintenance(asked)
        assertEquals(TopLevelTab.SETTINGS, shown.active)
        assertEquals(listOf(AppRoute.Settings, AppRoute.Maintenance), shown.current)
        assertNull(shown.waiting)

        val covered = shown.then(TabAction.Push(RideSettings)).copy(waiting = OutsideRequest.Maintenance)
        assertEquals(
            listOf(AppRoute.Settings, RideSettings, AppRoute.Maintenance),
            SessionNavigationPolicy.openMaintenance(covered).current
        )
    }

    @Test
    fun ofWhatTheNoticesAskForOnlyTheLastOneIsTakenAndOnce() {
        val requests = listOf(OutsideRequest.Maintenance, OutsideRequest.Update, OutsideRequest.Ride("a"))
        for (first in requests) for (last in requests) {
            val inbox = OutsideInbox()
            inbox.ask(first)
            inbox.ask(last)

            assertEquals(last, inbox.asked)
            assertEquals(last, inbox.take())
            assertNull(inbox.take())

            inbox.ask(last)
            assertEquals("Asked for again", last, inbox.take())
        }
    }

    // endregion

    // region What the app says without being asked

    private fun TabsState.hasRoomForNotice(sosShown: Boolean = false) = SessionNavigationPolicy.hasRoomForNotice(this, sosShown)

    @Test
    fun aNoticeWaitsForWhatWasAskedForAndForWhatItOpened() {
        for (request in listOf(OutsideRequest.Ride("a"), OutsideRequest.Maintenance, OutsideRequest.Update)) {
            assertFalse("$request", moto(Dashboard).copy(waiting = request).hasRoomForNotice())
        }
        val ride = SessionNavigationPolicy.openRide(moto(Dashboard).copy(waiting = OutsideRequest.Ride("a")), "a")
        assertFalse(ride.hasRoomForNotice())
        assertFalse("After a rotation", TabNavigation.decode(TabNavigation.encode(ride))!!.hasRoomForNotice())
        assertTrue("Once it is closed", ride.then(TabAction.Close(RideDetail("a"))).hasRoomForNotice())
        assertTrue("In another tab", ride.lost().then(TabAction.Select(MOTO)).hasRoomForNotice())

        assertFalse(SessionNavigationPolicy.openMaintenance(moto(Dashboard)).hasRoomForNotice())
    }

    @Test
    fun aNoticeNeverComesUpOverAnAlertNorOverTheMenu() {
        assertTrue(moto(Scan).hasRoomForNotice())
        assertFalse("over the assistant", moto(Scan, Setup).hasRoomForNotice())
        assertTrue("under its permissions", SessionNavigationPolicy.isSetupOpen(moto(Scan, Setup, Permissions)))
        assertFalse(SessionNavigationPolicy.isSetupOpen(moto(Scan, Permissions)))
        assertTrue("Where the ride log is turned on", rides(Rides, RideSettings).hasRoomForNotice())
        assertFalse(moto(Scan).hasRoomForNotice(sosShown = true))
        assertFalse(moto(Dashboard).hasRoomForNotice())
        assertTrue("with something over the menu", moto(Dashboard, Permissions).hasRoomForNotice())
    }

    // endregion
}
