package com.opensab.cluster

import com.opensab.sab.protocol.assignment.FunctionId

/**
 * A page that, while it claims the cluster, takes handlebar presses even when the cluster is not
 * showing it: the tachometer owns the screen, or projection is suspended.
 *
 * It may act on the press but not navigate or draw: nothing is written to a screen that was not
 * handed over, and taking a press never asks for it.
 */
interface OffScreenPressTarget {
    fun onOffScreenPress(functionId: FunctionId)
}
