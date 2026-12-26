package com.opensab.domain.audio

import kotlin.math.pow

/**
 * How loud the rider wants the cues. With a headset they follow the music volume, and with that one
 * already where it is comfortable the only room left to raise them is what the recipes leave unused.
 *
 * Each level hands over a share of that room, in decibels: the quietest cues rise the most, the balance
 * between them stays in order, and since the share is under 1 nothing can clip.
 */
enum class CueLoudness(private val roomTaken: Float) {
    /** The gains of the recipes, which were the only ones before there was a choice. */
    SOFT(0f),
    NORMAL(0.5f),
    LOUD(0.85f);

    /** The amplitude for [recipe], from 0 to 1. */
    fun gainOf(recipe: CueRecipe): Float = recipe.gain.pow(1 - roomTaken)
}
