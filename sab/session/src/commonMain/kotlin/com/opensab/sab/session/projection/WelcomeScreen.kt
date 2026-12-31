package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame

/** What a cluster is given to show while it is still being asked for its screen. */
fun welcomeScreen(requestId: Int, connecting: String): ProjectionFrame.MenuScreen = ProjectionFrame.MenuScreen(
    requestId = requestId,
    headerBgColorId = ColorId.GREEN_LIGHT,
    headerText = null,
    headerTextColorId = null,
    bodyBgColorId = ColorId.GREEN_LIGHT,
    upActionIconId = IconId.IC_NONE,
    upActionIconTintColorId = null,
    downActionIconId = IconId.IC_NONE,
    downActionIconTintColorId = null,
    leftActionIconId = IconId.IC_NONE,
    leftActionIconTintColorId = null,
    rightActionIconId = IconId.IC_NONE,
    rightActionIconTintColorId = null,
    contentIconId = IconId.IC_NONE,
    contentIconTintColorId = null,
    contentTextLine1 = "OpenSAB",
    contentTextColorIdLine1 = ColorId.PURE_WHITE,
    contentTextLine2 = connecting,
    contentTextColorIdLine2 = ColorId.PURE_WHITE
)
