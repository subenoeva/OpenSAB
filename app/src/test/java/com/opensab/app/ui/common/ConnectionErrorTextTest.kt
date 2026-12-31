package com.opensab.app.ui.common

import com.opensab.app.ui.scan.ScanError
import com.opensab.sab.session.TransportUnreachableException
import com.opensab.sab.session.assignment.AssignmentRejectedException
import com.opensab.sab.session.ble.BondFailedException
import com.opensab.sab.session.ble.BondTimedOutException
import com.opensab.sab.session.ble.NotBondedException
import com.opensab.sab.session.crypto.KeyValidationException
import com.opensab.sab.session.crypto.NoStoredKeyException
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class ConnectionErrorTextTest {

    @Test
    fun everyKnownCauseHasItsOwnError() {
        val bondFailed = BondFailedException(MAC, reason = 1)

        assertEquals(ScanError.BondTimedOut, connectionErrorOf(BondTimedOutException(MAC, 30.seconds)))
        assertEquals(ScanError.BondFailed(bondFailed.message), connectionErrorOf(bondFailed))
        assertEquals(ScanError.NotBonded, connectionErrorOf(NotBondedException(MAC)))
        assertEquals(ScanError.TransportUnreachable, connectionErrorOf(TransportUnreachableException(MAC, null)))
        assertEquals(ScanError.ClusterResetRequired, connectionErrorOf(NoStoredKeyException()))
        assertEquals(ScanError.SecurityKeyRejected, connectionErrorOf(KeyValidationException(rejected = true)))
        assertEquals(ScanError.HandlebarRejected, connectionErrorOf(AssignmentRejectedException(emptyList())))
        assertEquals(ScanError.PipelineFailed("x"), connectionErrorOf(IllegalStateException("x")))
    }

    @Test
    fun theWayOutIsTheOneThatCanWork() {
        val expected = mapOf(
            ScanError.NotBonded to ConnectionProblemAction.PairAgain,
            ScanError.ClusterResetRequired to ConnectionProblemAction.OpenBluetoothSettings,
            ScanError.BondFailed("x") to ConnectionProblemAction.OpenBluetoothSettings,
            ScanError.BondTimedOut to ConnectionProblemAction.Retry,
            ScanError.TransportUnreachable to ConnectionProblemAction.Retry,
        )
        assertEquals(expected, expected.keys.associateWith(::connectionProblemAction))
    }

    private companion object {
        const val MAC = "02:00:00:00:00:AB"
    }
}
