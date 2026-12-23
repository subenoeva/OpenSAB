package com.opensab.app.ui.riding

import com.opensab.app.BuildConfig
import com.opensab.domain.settings.RidingSetting

/**
 * **The one switch of the way into riding mode**, which has not been tried on a motorcycle yet. Every
 * place that offers it reads [isOffered], which is always true in a debug build. To offer it to
 * everyone, make [IN_RELEASES] true.
 */
object RidingModeAccess {

    private const val IN_RELEASES = false

    val isOffered: Boolean = isOffered(BuildConfig.DEBUG)

    /** The riding settings the rider may see: one that needs riding mode is nothing without it. */
    val settings: List<RidingSetting> = settings(isOffered)

    internal fun settings(offered: Boolean): List<RidingSetting> = RidingSetting.entries.filter { offered || it != RidingSetting.AUTO_OPEN }

    internal fun isOffered(debugBuild: Boolean): Boolean = IN_RELEASES || debugBuild
}
