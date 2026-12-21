package com.opensab.cluster

/**
 * A page whose changes reach the cluster the moment they happen, whatever the refresh rate.
 *
 * [BaseStateManager] spaces out the repaints of a page that changes faster than the cluster can
 * show. A crash countdown and a call are the two things on this screen that a rider acts on against
 * the clock, so they are never held back.
 */
internal interface UrgentPage : PageProvider
