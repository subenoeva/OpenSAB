package com.opensab.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class MessagePreviewModeTest {

    @Test
    fun onlyAnIgnoredMessageHasAPreview() {
        for (inbound in InboundMessageMode.entries) for (chosen in MessagePreviewMode.entries) {
            val settings = AppSettings(inboundMessageMode = inbound, messagePreviewMode = chosen)
            val expected = if (inbound == InboundMessageMode.IGNORE) chosen else MessagePreviewMode.OFF
            assertEquals("$inbound, $chosen", expected, settings.messagePreviewInUse())
        }
    }
}
