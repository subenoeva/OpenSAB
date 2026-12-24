package com.opensab.app.ui.permissions

/** What is left to say after asking for a permission that is still missing. */
enum class PermissionHelp {

    /** Android no longer asks: it can only be allowed from the app's own page in the settings. */
    APP_INFO,

    /** The same, and Android may be restricting it because the app came as an APK file. */
    RESTRICTED
}

/** Whether this install is known to be free of the restriction. */
interface RestrictionMemory {
    var lifted: Boolean
}

/**
 * Android's "restricted settings": what it withholds from an app installed from an APK file until somebody
 * opens the menu of its page and allows it, once, for the whole app. An update keeps it allowed.
 *
 * Android tells no app whether it is still restricted, only that it came from a file. So this is a "may",
 * until a question of Android's is seen to come up, which it does not while the restriction is there.
 */
class RestrictedSettings(private val probe: PermissionProbe, private val memory: RestrictionMemory) {

    /**
     * What to say after asking for [entry]. The last two are `shouldShowRequestPermissionRationale` on each
     * side of the question: a change means somebody answered it, and there is nothing to add.
     */
    fun helpAfter(
        entry: PermissionEntry,
        isGranted: Boolean,
        couldExplainBefore: Boolean,
        canExplainNow: Boolean
    ): PermissionHelp? {
        val isRestrictable = isRestrictable(entry.id)
        if (isGranted || couldExplainBefore != canExplainNow) {
            if (isRestrictable) memory.lifted = true
            return null
        }
        return when {
            isRestrictable && probe.isInstalledFromFile() && !memory.lifted -> PermissionHelp.RESTRICTED
            entry.kind == PermissionKind.RUNTIME && !canExplainNow -> PermissionHelp.APP_INFO
            else -> null
        }
    }

    private fun isRestrictable(id: PermissionId): Boolean = when (id) {
        PermissionId.NOTIFICATION_ACCESS -> probe.sdkInt >= ANDROID_13
        PermissionId.SEND_SMS, PermissionId.DRAW_OVERLAYS -> probe.sdkInt >= ANDROID_15
        else -> false
    }

    private companion object {
        const val ANDROID_13 = 33
        const val ANDROID_15 = 35
    }
}
