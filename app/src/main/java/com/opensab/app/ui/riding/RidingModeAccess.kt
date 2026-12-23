package com.opensab.app.ui.riding

import com.opensab.app.BuildConfig
import com.opensab.domain.settings.RidingSetting

/**
 * **The one switch of the way into riding mode.** Every place that offers it reads [isOffered], so
 * making [IN_RELEASES] false takes it out of a release. A debug build always has it.
 */
object RidingModeAccess {

    private const val IN_RELEASES = true

    val isOffered: Boolean = isOffered(BuildConfig.DEBUG)

    /** The riding settings the rider may see: one that needs riding mode is nothing without it. */
    val settings: List<RidingSetting> = settings(isOffered)

    internal fun settings(offered: Boolean): List<RidingSetting> = RidingSetting.entries.filter { offered || it != RidingSetting.AUTO_OPEN }

    internal fun isOffered(debugBuild: Boolean): Boolean = IN_RELEASES || debugBuild
}
