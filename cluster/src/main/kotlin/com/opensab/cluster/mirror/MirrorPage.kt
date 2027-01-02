package com.opensab.cluster.mirror

import com.opensab.cluster.garage.GarageReference
import com.opensab.cluster.safety.AlertRunId
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.projection.PopUpFunction

/**
 * What an action means to the rider, independent of which physical button carries it.
 * The UI layer maps each token to a localized label and a Material icon; the engine never
 * knows either.
 */
enum class MirrorActionToken {
    // Carousel and stack
    CAROUSEL_PREVIOUS, CAROUSEL_NEXT, OPEN, GO_BACK, OPEN_ROOT_MENU,

    // Media
    PLAY, PAUSE, NEXT_TRACK,

    // Volume, shared by every page that owns a volume source
    VOLUME_UP, VOLUME_DOWN, VOLUME_MUTE,

    // Telephony
    ACCEPT_CALL, REJECT_CALL, HANG_UP, PLACE_CALL, RETRY_CALL,

    // Page specific
    REPEAT_MANEUVER, STOP_NAVIGATION, REPEAT_FORECAST, REFRESH_WEATHER, DISMISS_MESSAGE, READ_MESSAGE,

    // Replying to a message
    REPLY_MESSAGE, SEND_MESSAGE, RETRY_DICTATION, CANCEL_DICTATION, QUICK_REPLIES,

    // What holding ▼ does when it is not the mute
    OPEN_GARAGE, SWITCH_MUSIC_NAVIGATION,

    // The ride being recorded
    RIDE_SUMMARY,

    // Modal layer
    DISMISS
}

/**
 * Where the action sits on the mirrored card. A layout hint for the UI, and unique within a page:
 * two actions sharing a slot have no place to be drawn.
 *
 * [HEADER] is reserved for the escape back to the root carousel, which every page maps to `MENU`.
 * [EXTRA] is for a page with one action more than the card has places: it goes after the others.
 */
enum class MirrorSlot { LEFT, RIGHT, PRIMARY, UP, DOWN, EXTRA, HEADER }

/**
 * What an action is for, when a plain touch on the phone is not enough to do it.
 *
 * The page declares it, because only the page knows: `DISMISS` clears a notice in one place and
 * stops an SOS in another. The engine refuses a touch on anything but [Ordinary], so a mistake in a
 * screen cannot get past it; the handlebar is not affected.
 */
sealed interface MirrorPurpose {

    data object Ordinary : MirrorPurpose

    /** Stops a crash alert. The phone does it through the alert's own controller. */
    data object CancelCrash : MirrorPurpose

    /** Puts away the outcome of a crash alert that is over. It cannot cancel one. */
    data object DismissCrash : MirrorPurpose

    /** Opens a door or fires a webhook. [reference] is the offer on screen, null while there is none. */
    data class TriggerGarage(val reference: GarageReference?) : MirrorPurpose
}

/**
 * One touch target of the mirror. A tap emits exactly [functionId] as a synthetic handlebar press.
 *
 * [aliases] holds the other FunctionIds that the page routes to the same effect — several pages
 * map `PREVIOUS` and `VOLUME_UP` to the same volume source. They are declared so the contract
 * harness can prove no button is silently unreachable, without the mirror painting a duplicate
 * zone for each one.
 *
 * [commits] marks a press the rider makes on the strength of what they read and cannot take back:
 * it sends, calls, opens a door, or settles who the next page is about without that page
 * saying so. The engine drops such a press, from the handlebar and from the phone alike, unless the
 * last frame of the page was accepted by the cluster before the press was made and the page still
 * renders exactly that. A popup, a call or the native screen over the page starts that over: what
 * was accepted before does not count once it is back. The rider presses again once they see the new
 * content. A page needs to do nothing about any of this but declare its action.
 *
 * Tokens that always mean one of those things commit by themselves. **A page that gives another
 * token such an effect has to set [commitsHere]**: `OPEN` on a garage door, `RETRY_DICTATION` on a
 * face that resends.
 * Leave it alone on cursors, volume, menus, answering a call and every way out: cancelling,
 * rejecting, hanging up and going back must work whatever the cluster is showing.
 *
 * The comparison is made on the frame, so two choices that render alike count as the same one unless
 * the action names its [subject]: the very object the press would act on, such as a door, a contact or
 * a phrase. The press then also needs the subject to equal the one the accepted frame was drawn for.
 *
 * A touch on the phone is held to its subject always, whether or not the action commits: it acts on the
 * object that was drawn under the finger, and does nothing if the page is about another by the time it
 * gets here. So set it on every action that acts on something that can be replaced while the page
 * stays: opening an entry, putting a message away, answering a call. It is what decides, and neither
 * the place it was drawn in nor how many times it was drawn since. An entry that opens one thing or
 * another depending on what is going on names what it would open. Leave it null when there is no such
 * object: cursors, volume, going back; but a key whose way back depends on the step of the page names
 * what the step is about.
 *
 * Answering, rejecting and hanging up are the exception: they reach the call they were drawn for, if it
 * is still on, although the page is about another by then.
 *
 * A subject is compared with `equals` and never shown or sent to the cluster. Build it from ids, not
 * from names, phone numbers or URLs, and return an equal one for as long as the object is the same: a
 * new instance without `equals` on every [PageProvider.mirror][com.opensab.cluster.PageProvider.mirror]
 * would drop every press. If the same object can be offered again as a new question, include which
 * time it is. On the handlebar it only counts on an action that [commits].
 *
 * [seenAs] is the lighter hold on a key whose meaning changes with the object the page is about, on a
 * page whose frame changes by itself. A handlebar press then only counts if the cluster had accepted,
 * before it was made, some frame of this page drawn with an equal value. Which one does not matter,
 * nor what the page has drawn since, so changing figures drop no press; anything over the page starts
 * it over, as with [commits]. It proves that the object was on the cluster, not that the rider looked.
 * A touch does not need it: it goes by its [subject].
 */
data class MirrorAction(
    val token: MirrorActionToken,
    val functionId: FunctionId,
    val slot: MirrorSlot,
    val aliases: Set<FunctionId> = emptySet(),
    val enabled: Boolean = true,
    val commitsHere: Boolean = false,
    val subject: Any? = null,
    val purpose: MirrorPurpose = MirrorPurpose.Ordinary,
    val seenAs: Any? = null
) {
    val commits: Boolean get() = commitsHere || token in COMMITTING_TOKENS

    /** The [subject] can be a contact or a message. */
    override fun toString(): String =
        "MirrorAction(token=$token, functionId=$functionId, slot=$slot, enabled=$enabled, commits=$commits, " +
            "purpose=$purpose, hasSubject=${subject != null}, hasSeenAs=${seenAs != null})"
}

/** `REPLY_MESSAGE` is here because the reply page does not show who it answers. */
private val COMMITTING_TOKENS = setOf(
    MirrorActionToken.PLACE_CALL,
    MirrorActionToken.RETRY_CALL,
    MirrorActionToken.REPLY_MESSAGE,
    MirrorActionToken.SEND_MESSAGE,
    MirrorActionToken.STOP_NAVIGATION
)

/**
 * Semantic twin of the frame currently mounted on the cluster.
 *
 * [title] and [lines] are the very strings the cluster received, shown verbatim: they are the
 * rider's context, not app copy. Everything the app words itself travels as a token.
 *
 * [content] is what the source knows beyond those strings; see [MirrorContent].
 *
 * [alertRun] is the crash alert the page draws, if it draws one. A tap on it can cancel that run and
 * no other, so a surface must not let a touch that began on one run finish on the next.
 */
data class MirrorPage(
    val pageName: String,
    val title: String?,
    val lines: List<String>,
    val accent: ColorId,
    val actions: List<MirrorAction>,
    val content: MirrorContent = MirrorContent.Lines,
    val alertRun: AlertRunId? = null
) {
    override fun toString(): String =
        "MirrorPage(pageName=$pageName, lines=${lines.size}, actions=$actions, content=$content, alertRun=$alertRun)"
}

/**
 * A popup mirrored above the page, which the rider cannot see meanwhile. The only [actions] on offer are
 * its own, and a touch on one of them reaches the page as that key.
 */
data class MirrorPopUp(
    val id: String,
    val message: String,
    val function: PopUpFunction,
    val actions: List<MirrorAction>
) {
    override fun toString(): String = "MirrorPopUp(messageChars=${message.length}, function=$function, actions=$actions)"
}

/** What the band says under the page. Nothing to touch, and the page goes on as it was. */
data class MirrorStrip(val message: String, val function: PopUpFunction) {
    override fun toString(): String = "MirrorStrip(messageChars=${message.length}, function=$function)"
}

/**
 * The requestId a page renders with when it is only being read for the mirror.
 *
 * The mirror never reaches the wire, so no Receipt will ever be matched against this frame and the
 * counter must not be spent on it: `RequestIdGenerator` is the single source of projection ids and
 * every id it hands out belongs to a frame that was actually written.
 */
const val MIRROR_REQUEST_ID: Int = 0

/**
 * Projects a rendered frame onto the text slots of a [MirrorPage]: `title` is the header, `lines`
 * are the non-empty content lines and `accent` is the header background.
 *
 * Reading them off the frame instead of rebuilding them is what makes drift impossible rather than
 * merely detectable: a page cannot change what it projects and forget to change what it mirrors.
 *
 * `LiveScreen` and `MenuScreen` carry these three slots but share no supertype that declares them,
 * hence the branch. Any other variant is a page rendering something the mirror has no twin for, and
 * fails loudly instead of mirroring a blank card.
 */
fun mirrorPageOf(
    pageName: String,
    frame: ProjectionFrame,
    actions: List<MirrorAction>,
    content: MirrorContent = MirrorContent.Lines
): MirrorPage = when (frame) {
    is ProjectionFrame.LiveScreen -> MirrorPage(
        pageName = pageName,
        title = frame.headerText,
        lines = contentLines(frame.contentTextLine1, frame.contentTextLine2),
        accent = frame.headerBgColorId,
        actions = actions,
        content = content
    )

    is ProjectionFrame.MenuScreen -> MirrorPage(
        pageName = pageName,
        title = frame.headerText,
        lines = contentLines(frame.contentTextLine1, frame.contentTextLine2),
        accent = frame.headerBgColorId,
        actions = actions,
        content = content
    )

    else -> error(
        "Page $pageName renders a ${frame::class.simpleName}, which carries no header or content " +
            "slots for the mirror to twin"
    )
}

private fun contentLines(line1: String?, line2: String?): List<String> =
    listOfNotNull(line1, line2).filter { it.isNotEmpty() }
