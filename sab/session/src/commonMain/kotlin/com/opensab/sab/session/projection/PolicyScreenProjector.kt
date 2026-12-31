package com.opensab.sab.session.projection

import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder

/**
 * Applies [VehicleFramePolicy] to everything on its way to the cluster, and lets no page through to one
 * that takes none.
 *
 * A decorator rather than a branch inside [DefaultScreenProjector] because the projector already
 * owns receipt tracking, the one-command-in-flight mutex and the pending queue; degrading a frame
 * for the hardware is orthogonal to all three, and testing it should not need any of them.
 *
 * What is not overridden here reaches the delegate as it came, so every method of [ScreenProjector] that
 * carries colours or text has to be.
 *
 * It deliberately does NOT turn a popup into an indicator. That lasts as long as somebody wants the popup
 * seen, and goes through [ActiveIndicatorsPublisher], the single owner of the status bar: both are the
 * business of `com.opensab.cluster.DefaultPopUpBand`.
 */
class PolicyScreenProjector(
    private val delegate: ScreenProjector,
    private val policy: VehicleFramePolicy,
    private val holder: VehicleCapabilitiesHolder
) : ScreenProjector by delegate {

    override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
        val caps = holder.state.value
        if (!caps.supportsPages) return Result.failure(UnsupportedByClusterException())
        return delegate.updateBaseScreen(policy.adapt(frame, caps))
    }

    override suspend fun showWelcome(frame: ProjectionFrame): Result<Receipt> {
        val caps = holder.state.value
        if (!caps.supportsPages) return Result.failure(UnsupportedByClusterException())
        return delegate.showWelcome(policy.adapt(frame, caps))
    }

    override suspend fun showPopUp(function: PopUpFunction, content: PopUpContent): Result<Receipt> {
        val adapted = policy.adapt(content, holder.state.value) ?: return Result.failure(UnsupportedByClusterException())
        return delegate.showPopUp(function, adapted)
    }
}
