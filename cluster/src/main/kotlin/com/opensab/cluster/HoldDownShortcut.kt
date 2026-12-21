package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorActionToken

/**
 * Where a long press of ▼ takes the rider, when it is not left to the mounted page.
 *
 * [BaseStateManager] decides when it applies; this only knows the destination.
 */
interface HoldDownShortcut {

    /**
     * What the press does right now, or null while the page keeps its own behaviour. Read on every
     * projected frame, so answering it must not build a page.
     */
    val label: MirrorActionToken?

    /** The page to open from [mounted]; [mounted] itself when the rider is already there. */
    fun pageFrom(mounted: PageProvider): PageProvider

    object None : HoldDownShortcut {
        override val label: MirrorActionToken? = null
        override fun pageFrom(mounted: PageProvider): PageProvider = mounted
    }
}
