package com.opensab.domain.nav

/** An image as rows of ARGB pixels. */
class IconPixels(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size == width * height) { "argb holds ${argb.size} pixels, not $width×$height" }
    }
}

/**
 * What only the phone knows about the app behind a notification, for a [NavigationReader] whose
 * notification alone does not say enough. Nothing in it is worked out until it is read.
 */
interface NavigationAppView {

    /**
     * The app's own texts named in [NavigationReader.stringNames] and
     * [NavigationReader.stopButtonString], by name: one map for each language it is translated to, the
     * phone's first. Empty until they have been read, or if they
     * cannot be; when they arrive, what the app is guiding is read again.
     */
    val languages: List<Map<String, String>>

    /** "Off route", in the language of the cluster. */
    val offRoute: String

    /** The large icon as posted, or `null` if there is none or it cannot be drawn. */
    fun icon(): IconPixels?

    object None : NavigationAppView {
        override val languages: List<Map<String, String>> = emptyList()
        override val offRoute: String = ""
        override fun icon(): IconPixels? = null
    }
}
