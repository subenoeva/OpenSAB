package com.opensab.sab.protocol.projection

/**
 * [text] with one more space at its end that survives the cut to [ProjectionBuffer.MAX_POPUP_TEXT_BYTES]: it
 * looks the same, and a cluster that ignores a repeated popup takes it for another one.
 */
fun withTrailingSpace(text: String): String =
    ProjectionBuffer.truncateUtf8(text, ProjectionBuffer.MAX_POPUP_TEXT_BYTES - 1).decodeToString() + " "
