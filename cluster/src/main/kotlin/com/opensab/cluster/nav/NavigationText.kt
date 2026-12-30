package com.opensab.cluster.nav

/**
 * The next turn on a single line, for the places that also draw its arrow.
 *
 * [instruction] goes first because the cluster cuts the text off at the end, and half a street name is
 * still of use while half a distance is not.
 */
internal fun navigationText(instruction: String, street: String): String =
    listOf(instruction, street).filter { it.isNotBlank() }.joinToString(" - ")
