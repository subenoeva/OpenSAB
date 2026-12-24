package com.opensab.sab.protocol.projection

import platform.Foundation.NSString
import platform.Foundation.precomposedStringWithCanonicalMapping

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun normalizeText(value: String): String =
    (value as NSString).precomposedStringWithCanonicalMapping
