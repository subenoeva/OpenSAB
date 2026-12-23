package com.opensab.domain.safety

/** What leaves an SOS without the place of the crash, or with a poor one. Whether it is sent at all is up to [SosProblem]. */
enum class SosLocationGap { NOT_ALLOWED, TURNED_OFF, APPROXIMATE }

/**
 * The worst first. The permission is only ever asked for while the app is in use, and the service of
 * a connected motorcycle counts as that, so holding it like that is no gap.
 *
 * @param isTurnedOn the phone's own location switch, above any permission.
 */
fun sosLocationGaps(hasPrecise: Boolean, hasApproximate: Boolean, isTurnedOn: Boolean): List<SosLocationGap> = buildList {
    if (!hasPrecise && !hasApproximate) add(SosLocationGap.NOT_ALLOWED)
    if (!isTurnedOn) add(SosLocationGap.TURNED_OFF)
    if (!hasPrecise && hasApproximate) add(SosLocationGap.APPROXIMATE)
}
