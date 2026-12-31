package com.opensab.app.ui.common

import com.opensab.app.ui.scan.ScanError
import com.opensab.sab.session.TransportUnreachableException
import com.opensab.sab.session.assignment.AssignmentRejectedException
import com.opensab.sab.session.ble.BondFailedException
import com.opensab.sab.session.ble.BondTimedOutException
import com.opensab.sab.session.ble.NotBondedException
import com.opensab.sab.session.crypto.KeyValidationException
import com.opensab.sab.session.crypto.NoStoredKeyException

/** What to tell the rider about [cause], the same wherever the failed connection is shown. */
fun connectionErrorOf(cause: Throwable): ScanError = when (cause) {
    is BondTimedOutException -> ScanError.BondTimedOut
    is BondFailedException -> ScanError.BondFailed(detail = cause.message)
    is NotBondedException -> ScanError.NotBonded
    is TransportUnreachableException -> ScanError.TransportUnreachable
    is NoStoredKeyException -> ScanError.ClusterResetRequired
    is KeyValidationException -> ScanError.SecurityKeyRejected
    is AssignmentRejectedException -> ScanError.HandlebarRejected
    else -> ScanError.PipelineFailed(detail = cause.message)
}
