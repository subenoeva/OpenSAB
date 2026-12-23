package com.opensab.app.ui.navigation

import com.opensab.app.ui.navigation.AppRoute.Dashboard
import com.opensab.app.ui.navigation.AppRoute.Permissions
import com.opensab.app.ui.navigation.AppRoute.RideDetail
import com.opensab.app.ui.navigation.AppRoute.RideSettings
import com.opensab.app.ui.navigation.AppRoute.Rides
import com.opensab.app.ui.navigation.AppRoute.RidingMode
import com.opensab.app.ui.navigation.AppRoute.Scan
import com.opensab.app.ui.navigation.TopLevelTab.MOTO
import com.opensab.app.ui.navigation.TopLevelTab.RIDES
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
    fun losingTheLinkKeepsWhatIsOpenOverTheRoot() {
        assertEquals(listOf(Scan, RidingMode), moto(Dashboard, RidingMode).lost().current)
        assertEquals(listOf(Scan, Permissions()), moto(Dashboard, Permissions()).lost().current)
        assertEquals(listOf(Dashboard, Permissions()), moto(Scan, Permissions()).linked().current)
    }

    /** Only the last link counts, however many there were while something covered the root. */
    @Test
    fun leavingRidingModeFindsTheRootOfTheLinkThereIsNow() {
        val flapped = moto(Dashboard, RidingMode).lost().linked().lost()
        assertEquals(listOf(Scan), flapped.then(TabAction.Close(RidingMode)).lost().current)
        assertEquals(listOf(Dashboard), flapped.linked().then(TabAction.Close(RidingMode)).linked().current)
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
    fun theFirstRunIntroIsNotSkippedByALink() {
        assertEquals(moto(Permissions(isIntro = true)), moto(Permissions(isIntro = true)).linked())
    }

    /** The process died in riding mode: there is no session, and the dashboard must not wait under it. */
    @Test
    fun aRestoredStateIsPutRightByTheLinkThereIsNow() {
        val restored = TabNavigation.decode(TabNavigation.encode(moto(Dashboard, RidingMode)))!!

        assertEquals(listOf(Scan, RidingMode), restored.lost().current)
    }

    // endregion

    // region Riding mode

    @Test
    fun ridingModeOpensOnceAndOnlyOverTheDashboard() {
        val riding = SessionNavigationPolicy.openRiding(moto(Dashboard))
        assertEquals(listOf(Dashboard, RidingMode), riding.current)
        assertEquals(riding, SessionNavigationPolicy.openRiding(riding))

        assertEquals("The link went before the event came", moto(Scan), SessionNavigationPolicy.openRiding(moto(Scan)))
        assertEquals(moto(Dashboard, Permissions()), SessionNavigationPolicy.openRiding(moto(Dashboard, Permissions())))
        val elsewhere = moto(Dashboard, active = RIDES)
        assertEquals(elsewhere, SessionNavigationPolicy.openRiding(elsewhere))
    }

    @Test
    fun ridingIsHavingRidingModeInFront() {
        assertTrue(SessionNavigationPolicy.isRiding(moto(Dashboard, RidingMode)))
        assertTrue("Also without a link", SessionNavigationPolicy.isRiding(moto(Scan, RidingMode)))
        assertFalse(SessionNavigationPolicy.isRiding(moto(Dashboard)))
        assertFalse(SessionNavigationPolicy.isRiding(moto(Dashboard, RidingMode, active = RIDES)))
    }

    // endregion

    // region What a notification asks for

    @Test
    fun aRequestWaitsForTheAlertAndForRidingMode() {
        val ride = OutsideRequest.Ride("a")
        assertEquals(ride, SessionNavigationPolicy.due(moto(Dashboard).copy(waiting = ride), sosShown = false))
        assertNull(SessionNavigationPolicy.due(moto(Dashboard).copy(waiting = ride), sosShown = true))
        assertNull(SessionNavigationPolicy.due(moto(Dashboard, RidingMode).copy(waiting = ride), sosShown = false))
        assertNull(SessionNavigationPolicy.due(moto(Dashboard), sosShown = false))
    }

    @Test
    fun aWaitingRequestSurvivesARotationAndIsMetOnce() {
        val waiting = moto(Dashboard, RidingMode).copy(waiting = OutsideRequest.Ride("a"))
        val restored = TabNavigation.decode(TabNavigation.encode(waiting))!!
        assertEquals(waiting, restored)

        val left = restored.then(TabAction.Close(RidingMode))
        assertEquals(OutsideRequest.Ride("a"), SessionNavigationPolicy.due(left, sosShown = false))
        val shown = SessionNavigationPolicy.openRide(left, "a")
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
        for (root in listOf(Scan, Dashboard)) {
            val shown = SessionNavigationPolicy.openLastRide(moto(root), "a")

            assertEquals(RIDES, shown.active)
            assertEquals(listOf(Rides, RideDetail("a")), shown.current)
            assertEquals(shown, SessionNavigationPolicy.openLastRide(shown, "a"))
            assertEquals(listOf(Rides), shown.then(TabAction.Pop).current)
        }
        val elsewhere = moto(Dashboard, RidingMode)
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
        assertTrue("In another tab", ride.then(TabAction.Select(MOTO)).hasRoomForNotice())

        assertFalse(SessionNavigationPolicy.openMaintenance(moto(Dashboard)).hasRoomForNotice())
    }

    @Test
    fun aNoticeNeverComesUpOverAnAlertNorOverRidingMode() {
        assertTrue(moto(Dashboard).hasRoomForNotice())
        assertTrue("Where the ride log is turned on", rides(Rides, RideSettings).hasRoomForNotice())
        assertFalse(moto(Dashboard).hasRoomForNotice(sosShown = true))
        assertFalse(moto(Dashboard, RidingMode).hasRoomForNotice())
    }

    @Test
    fun theFirstRunQuestionOnlyComesUpOverTheScan() {
        fun TabsState.hasRoom(sosShown: Boolean = false) = SessionNavigationPolicy.hasRoomForQuestion(this, sosShown)
        assertTrue(moto(Scan).hasRoom())
        assertFalse("an alert", moto(Scan).hasRoom(sosShown = true))
        for (request in listOf(OutsideRequest.Ride("a"), OutsideRequest.Maintenance, OutsideRequest.Update)) {
            assertFalse("$request", moto(Scan).copy(waiting = request).hasRoom())
        }
        assertFalse("with a motorcycle", SessionNavigationPolicy.settle(moto(Scan), connected = true).hasRoom())
        assertFalse(moto(Dashboard, RidingMode).hasRoom())
        assertFalse("link lost in riding mode", SessionNavigationPolicy.settle(moto(Dashboard, RidingMode), connected = false).hasRoom())
        assertFalse("another tab", rides(Rides).hasRoom())
    }

    // endregion

    @Test
    fun ridingModeOpensByItselfOnlyOverABareDashboard() {
        fun TabsState.hasRoom(sosShown: Boolean = false) = SessionNavigationPolicy.hasRoomForRiding(this, sosShown)
        assertTrue(moto(Dashboard).hasRoom())
        assertFalse("an alert", moto(Dashboard).hasRoom(sosShown = true))
        assertFalse("something asked for", moto(Dashboard).copy(waiting = OutsideRequest.Update).hasRoom())
        assertFalse("another tab", moto(Dashboard, active = RIDES).hasRoom())
        assertFalse("something over it", moto(Dashboard, Permissions()).hasRoom())
        assertFalse("already open", moto(Dashboard, RidingMode).hasRoom())
        assertFalse("no motorcycle", moto(Scan).hasRoom())
        assertFalse("the introduction", moto(Permissions(isIntro = true)).hasRoom())
    }
}
