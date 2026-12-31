package com.opensab.sab.session.projection

/** Who holds a bit of the status bar. A bit stays lit while any of them holds it. */
enum class IndicatorOwner {
    /** The source the bit is about: a call, a message, the music. */
    PRODUCER,

    /** A popup the cluster cannot draw, shown as its bit instead. */
    POPUP
}
