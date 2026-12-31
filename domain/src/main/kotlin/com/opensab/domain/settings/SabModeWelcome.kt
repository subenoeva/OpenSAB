package com.opensab.domain.settings

import kotlinx.serialization.Serializable

/** When a motorcycle that has not handed its screen over yet is sent a welcome page. */
@Serializable
enum class SabModeWelcome {
    /** Never: the screen is only asked for. */
    OFF,

    /** Only once 5 seconds have gone by without it, right before asking again. */
    ON_TIMEOUT,

    /** Each time the screen is asked for while connecting. */
    BEFORE_REQUEST
}
