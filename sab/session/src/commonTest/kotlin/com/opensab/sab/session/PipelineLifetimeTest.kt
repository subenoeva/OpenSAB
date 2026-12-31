package com.opensab.sab.session

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** What the pipeline holds from before the link until there is no motorcycle left to come back. */
class PipelineLifetimeTest {

    private fun lifetime(body: suspend TestScope.(RecoveryRig) -> Unit) = runTest {
        val rig = RecoveryRig(this)
        try {
            body(rig)
        } finally {
            rig.shutdown()
        }
    }

    private val silence = Attempt(link = null)
    private val RecoveryRig.releases get() = lifetime.count { it == "release" }

    @Test
    fun thePipelineIsPreparedAfterTheBondAndBeforeTheLink() = lifetime { rig ->
        rig.start()

        assertEquals(listOf("bond", "prepare", "link", "open"), rig.lifetime)
    }

    @Test
    fun retriesAndRecoveriesDoNotReleaseIt() = lifetime { rig ->
        rig.start()
        rig.loseLink()
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.loseLink()
        rig.pass(5.seconds)
        assertIs<SabSessionState.Connected>(rig.state)
        assertEquals(0, rig.releases)

        rig.disconnect()

        assertEquals(1, rig.releases)
        assertEquals("release", rig.lifetime.last())
    }

    @Test
    fun everyEndReleasesItOnce() {
        fun ends(how: String, body: suspend TestScope.(RecoveryRig) -> Unit) = lifetime { rig ->
            body(rig)
            assertEquals(1, rig.releases, how)
            rig.pass(120.seconds)
            rig.shutdown()
            assertEquals(1, rig.releases, "$how, and nothing more")
        }

        ends("a failure") { it.script += Attempt(failure = IllegalStateException()); it.start() }
        ends("a disconnect") { it.start(); it.disconnect() }
        ends("the end of the window") { it.start(); it.script += silence; it.loseLink(); it.pass(60.seconds) }
        ends("a shutdown") { it.start(); it.shutdown() }
        ends("a disconnect while preparing") { it.preparations += { awaitCancellation() }; it.start(); it.disconnect() }
        ends("a disconnect while linking") { it.script += silence; it.start(); it.disconnect() }
    }

    @Test
    fun aBondThatFailsReleasesNothing() = lifetime { rig ->
        rig.script += Attempt(bond = { Result.failure(IllegalStateException()) })

        rig.start()

        assertIs<SabSessionState.Error>(rig.state)
        assertEquals(listOf("bond"), rig.lifetime)
    }

    @Test
    fun replacingTheMotorcycleKeepsItUntilTheNewOneEnds() = lifetime { rig ->
        rig.start()
        rig.script += Attempt(link = 5.seconds, linkFailure = IllegalStateException())
        rig.start(RecoveryRig.OTHER)
        assertEquals(0, rig.releases)

        rig.pass(5.seconds)

        assertEquals(1, rig.releases)
        assertIs<SabSessionState.Error>(rig.stateAtRelease.single())
    }

    @Test
    fun replacingItWhileItIsBeingPreparedPreparesTheOther() = lifetime { rig ->
        rig.preparations += {
            try {
                awaitCancellation()
            } finally {
                rig.lifetime += "cancelled"
            }
        }
        rig.start()

        rig.start(RecoveryRig.OTHER)

        assertEquals(listOf("bond", "prepare", "cancelled", "bond", "prepare", "link", "open"), rig.lifetime)
        rig.disconnect()
        assertEquals(1, rig.releases)
    }

    @Test
    fun cancellingWhileItIsBeingPreparedOpensNoLink() = lifetime { rig ->
        rig.preparations += { awaitCancellation() }
        rig.start()

        rig.disconnect()

        assertEquals(listOf("bond", "prepare", "release"), rig.lifetime)
        assertEquals(1, rig.idles.size)
    }

    @Test
    fun aPreparationThatThrowsStillConnects() = lifetime { rig ->
        rig.preparations += { error("no clock today") }

        rig.start()

        assertIs<SabSessionState.Connected>(rig.state)
    }
}
