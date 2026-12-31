package com.opensab.sab.session.input

/** When a cluster that has not handed its screen over yet is sent a page to welcome the rider with. */
enum class WelcomePolicy {
    /** Never: the screen is only asked for. */
    OFF,

    /** Once, before the request at the end of the opening window. A cluster that grants earlier sees none. */
    ON_TIMEOUT,

    /** Before each request of the opening. */
    BEFORE_REQUEST
}
