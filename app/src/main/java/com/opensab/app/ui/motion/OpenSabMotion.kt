package com.opensab.app.ui.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import com.opensab.cluster.mirror.MirrorState
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/** Whether the system was told to remove animations. Compose applies any other scale by itself. */
private val CoroutineContext.isMotionReduced: Boolean get() = this[MotionDurationScale]?.scaleFactor == 0f

/** [isMotionReduced] for a composition, which hears of a change while it is on screen. */
@Composable
internal fun isMotionReduced(): Boolean = rememberCoroutineScope().coroutineContext.isMotionReduced

internal suspend fun isMotionReducedNow(): Boolean = currentCoroutineContext().isMotionReduced

/** [spec], or at once when motion is [reduced]. */
internal fun <T> motionOf(reduced: Boolean, spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = if (reduced) snap() else spec

internal fun <T> unfoldSpec(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
    spring(dampingRatio = 1f, stiffness = 460f, visibilityThreshold = visibilityThreshold)

internal val Immediately: ContentTransform get() = EnterTransition.None togetherWith ExitTransition.None

/** [tabShift] is how far a tab travels, in pixels, and [within] the transition of a push or a pop. */
internal fun ScreenMotion.transform(tabShift: Int, within: ContentTransform): ContentTransform = when (this) {
    ScreenMotion.None -> Immediately
    ScreenMotion.Within -> within
    ScreenMotion.Fade -> fadeIn(tween(160)) togetherWith fadeOut(tween(120))
    is ScreenMotion.Tab ->
        (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { sign * tabShift } + fadeIn(tween(180))) togetherWith
            (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { -sign * tabShift } + fadeOut(tween(140)))
}

/**
 * A screen hears no touch until it has settled, and one on its way out is gone for a screen reader.
 * [isImmediate] is whether the last change came without moving: then the new screen settled as it was
 * drawn, some frames before the display says so.
 */
@Composable
internal fun <T : Any> rememberSettledTouchDecorator(isImmediate: State<Boolean>): NavEntryDecorator<T> = remember(isImmediate) {
    NavEntryDecorator { entry ->
        val transition = LocalNavAnimatedContentScope.current.transition
        val leaving = transition.targetState != EnterExitState.Visible
        val settled = !leaving && (isImmediate.value || transition.currentState == EnterExitState.Visible)
        Box(Modifier.deaf(!settled).goneForReaders(leaving), propagateMinConstraints = true) { entry.Content() }
    }
}

/**
 * [content] for the page of [mirror], moving from one page to the next as [MotionPolicy.ridingPage]
 * says. The page left behind hears nothing, and if it had anything to touch it is not there any more.
 */
@Composable
internal fun ColumnScope.RidingPageMotion(mirror: MirrorState.Projecting, content: @Composable (MirrorState.Projecting) -> Unit) {
    val reduced = isMotionReduced()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shift = with(LocalDensity.current) { 12.dp.roundToPx() }
    val pages = remember { Pages(mirror) }
    pages.show(mirror)
    val side = pages.left?.let { MotionPolicy.ridingPage(it, mirror, rtl, reduced) } ?: 0
    AnimatedContent(
        targetState = mirror.mount,
        transitionSpec = {
            if (side == 0) {
                Immediately
            } else {
                ContentTransform(
                    targetContentEnter = slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { side * shift },
                    initialContentExit = fadeOut(tween(140)),
                    sizeTransform = null,
                )
            }
        },
        modifier = Modifier.weight(1f),
        label = "riding page",
    ) { mount ->
        val isLeft = mount != mirror.mount
        val shown = if (isLeft) pages.left?.takeIf { side != 0 && it.mount == mount && MotionPolicy.mayLinger(it) } else mirror
        if (shown != null) Box(Modifier.deaf(isLeft).goneForReaders(isLeft), propagateMinConstraints = true) { content(shown) }
    }
}

/** The page on screen and the one before it, each as it was last drawn. */
private class Pages(private var shown: MirrorState.Projecting) {
    var left: MirrorState.Projecting? = null
        private set

    fun show(mirror: MirrorState.Projecting) {
        if (mirror.mount != shown.mount) left = shown
        shown = mirror
    }
}

/** Takes every touch before what is inside hears of it. */
private fun Modifier.deaf(on: Boolean): Modifier = if (!on) this else pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

private fun Modifier.goneForReaders(gone: Boolean): Modifier = if (gone) clearAndSetSemantics {} else this
