package com.opensab.app.ui.dashboard

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.ui.dashboard.mirror.ClusterMirrorCard
import com.opensab.app.ui.dashboard.mirror.ui
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.projection.PopUpPriority
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A tap on the mirror presses the button the finger went down on, or none. */
@RunWith(AndroidJUnit4::class)
class MirrorTapTargetTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var state by mutableStateOf(drawing(subject = "Music"))
    private val pressed = mutableListOf<FunctionId>()

    private fun drawing(
        subject: String?,
        mount: String = "page",
        slot: MirrorSlot = MirrorSlot.PRIMARY,
        popUp: MirrorPopUp? = null,
    ) = MirrorState.Projecting(
        page = MirrorPage(
            pageName = "Page",
            title = "Title",
            lines = emptyList(),
            accent = ColorId.ORANGE,
            actions = listOf(MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, slot, subject = subject)),
        ),
        popUp = popUp,
        mount = mount,
    )

    private fun notice(subject: Long) = MirrorPopUp(
        id = "notice",
        message = "Notice",
        priority = PopUpPriority.SYSTEM_NOTIFICATION,
        actions = listOf(
            MirrorAction(MirrorActionToken.DISMISS, FunctionId.BACK, MirrorSlot.LEFT, subject = subject),
        ),
    )

    /** Finger down on what is drawn, then each of [next] in turn, then finger up. */
    private fun tapWhileItTurnsInto(vararg next: MirrorState, on: MirrorActionToken = MirrorActionToken.OPEN) {
        var shown by mutableStateOf<MirrorState>(state)
        composeTestRule.setContent {
            ClusterMirrorCard(
                state = shown,
                onAction = { functionId, _, _ -> pressed += functionId },
                onCancelAlert = {},
                onDismissAlert = {},
                onRequestHandover = {},
            )
        }
        val label = ApplicationProvider.getApplicationContext<Context>().getString(on.ui().labelRes)
        val button = composeTestRule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.center
        composeTestRule.onRoot().performTouchInput { down(button) }
        for (drawing in next) {
            composeTestRule.runOnIdle { shown = drawing }
            composeTestRule.waitForIdle()
        }
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    @Test
    fun theSamePageDrawnAgainKeepsTheTap() {
        tapWhileItTurnsInto(drawing(subject = "Music").copy(renderToken = 2))
        assertEquals(listOf(FunctionId.SELECT), pressed)
    }

    @Test
    fun theSameButtonForAnotherObjectDoesNothing() {
        tapWhileItTurnsInto(drawing(subject = "Volume"))
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun theSameButtonOnAnotherPageDoesNothing() {
        state = drawing(subject = null)
        tapWhileItTurnsInto(drawing(subject = null, mount = "another"))
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun theHeaderButtonFollowsTheSameRule() {
        state = drawing(subject = null, slot = MirrorSlot.HEADER)
        tapWhileItTurnsInto(drawing(subject = null, slot = MirrorSlot.HEADER, mount = "another"))
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun losingTheScreenVoidsTheTapEvenIfItComesBack() {
        tapWhileItTurnsInto(MirrorState.ClusterOwnsScreen(), state)
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun aNoticeInThePlaceOfAnotherDoesNotTakeItsTap() {
        state = drawing(subject = "Music", popUp = notice(subject = 1))
        tapWhileItTurnsInto(drawing(subject = "Music", popUp = notice(subject = 2)), on = MirrorActionToken.DISMISS)
        assertEquals(emptyList<FunctionId>(), pressed)
    }
}
