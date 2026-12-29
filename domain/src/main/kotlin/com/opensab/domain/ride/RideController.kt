package com.opensab.domain.ride

import kotlinx.coroutines.flow.StateFlow

/**
 * The rider's hold on the ride being recorded. Only called from the session's confined scope, and
 * never suspends.
 *
 * [live] comes first: while it holds a ride, [halted] says nothing. With both null the ride is about
 * to start, or there is no session.
 */
interface RideController {

    val live: StateFlow<LiveRide?>

    /** Not null only with a session open and the ride stopped. */
    val halted: StateFlow<RideHalt?>

    /** False if there is no ride, or it is paused already. */
    fun pause(): Boolean

    /** False if there is no paused ride, or the battery is critical: then it closes the ride instead. */
    fun resume(): Boolean

    /** Marks the last fix, also while paused. False without one. */
    fun markSpot(): Boolean

    /**
     * Closes the ride, also one with nothing to save. True if it had a fix, and so was handed over to
     * be written, which is not the same as written.
     */
    fun endAndSave(): Boolean

    /**
     * The segment the ride will have if it gets to open, or null if it cannot start. It has started
     * once [live] carries that id; [RideHalt.last] carrying it means it opened and has closed since.
     */
    fun startNew(): String?
}
