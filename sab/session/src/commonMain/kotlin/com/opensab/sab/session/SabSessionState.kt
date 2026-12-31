package com.opensab.sab.session

import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.vehicle.KnownVehicle

sealed interface SabSessionState {

    /**
     * The attempt this state belongs to. [SabSessionController] puts one in everything it publishes
     * but [Disconnected], which belongs to none; null anywhere else is a state it has not published.
     */
    val attempt: SessionAttemptId?

    data object Disconnected : SabSessionState {
        override val attempt: SessionAttemptId? = null
    }

    /** [recovering] in every stage of getting back a link that was lost, so nobody takes it for a first connection. */
    data class Connecting(
        val step: ConnectionStep,
        override val attempt: SessionAttemptId? = null,
        val recovering: Boolean = false
    ) : SabSessionState

    data class Connected(
        val vehicle: KnownVehicle,
        val session: SecuritySession,
        override val attempt: SessionAttemptId? = null
    ) : SabSessionState

    data class Error(val cause: Throwable, override val attempt: SessionAttemptId? = null) : SabSessionState
}

/** Whether there is a motorcycle to show, its link up or being recovered. What needs the link asks for Connected. */
val SabSessionState.hasMotorcycle: Boolean
    get() = this is SabSessionState.Connected || (this is SabSessionState.Connecting && recovering)

/**
 * The stages [SabSessionState.Connecting] walks through, named rather than worded.
 *
 * The service layer has no Context and cannot know the rider's language, so it reports which stage
 * is running and the UI resolves the name against `strings.xml`.
 */
enum class ConnectionStep {
    NEGOTIATING_MTU,
    ESTABLISHING_SECURITY,
    READING_VEHICLE_IDENTITY,
    ARMING_CHANNELS,
    RUNNING_ASSIGNMENT,
    STARTING_ADAPTERS,

    /** Between a failed attempt and the next one, while the motorcycle is still linked. */
    WAITING_TO_RETRY,

    /** The link of a connected session dropped, and nothing has answered yet. */
    RECOVERING_LINK
}
