package com.opensab.app.ui.riding

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import com.opensab.cluster.mirror.MirrorAction

internal val PadGap = 12.dp

/** The least a gloved finger can be asked to hit. */
internal val MinTouch = 64.dp

/** One button of the pad. The last three only move between pages of the pad itself. */
internal sealed interface PadCell {
    data class Do(val action: MirrorAction) : PadCell
    data object More : PadCell
    data object Volume : PadCell
    data object Back : PadCell
}

/**
 * Where every button goes. The pad never scrolls: what does not fit is behind [PadCell.More], and
 * the volume leaves for pages of its own when there is no room for its row.
 */
internal data class RidingPadLayout(
    val main: List<List<PadCell>>,
    val volumeRow: List<PadCell>,
    val volumePages: List<List<PadCell>>,
    val mainHeight: Dp,
    val volumeHeight: Dp
) {
    val isEmpty: Boolean get() = main.isEmpty() && volumeRow.isEmpty()
}

internal fun padCellWidth(width: Dp, cells: Int): Dp = (width - PadGap * (cells - 1)) / cells

internal fun ridingPadLayoutOf(pad: RidingPad, width: Dp, height: Dp, fontScale: Float): RidingPadLayout {
    val main = (listOfNotNull(pad.primary) + pad.side).map { PadCell.Do(it) }
    val volume = pad.volume.map { PadCell.Do(it) }
    val rowFits = volume.isNotEmpty() && padCellWidth(width, volume.size) >= MinTouch
    val stacked = main.isNotEmpty() && volume.isNotEmpty()

    val roomy = height >= FullMain + if (stacked) PadGap + FullVolume else 0.dp
    val inline = rowFits && (!stacked || height >= CompactMain + PadGap + CompactVolume)
    val mainColumns = columnsOf(width, MinLabelled * fontScale.coerceIn(1f, 1.5f))

    return RidingPadLayout(
        main = paged(if (volume.isEmpty() || inline) main else main + PadCell.Volume, mainColumns),
        volumeRow = if (inline) volume else emptyList(),
        volumePages = if (volume.isEmpty() || inline) emptyList() else pagedWithBack(volume, columnsOf(width, MinTouch)),
        mainHeight = if (roomy) FullMain else CompactMain.coerceAtMost(maxOf(height, MinTouch)),
        volumeHeight = if (roomy) FullVolume else CompactVolume
    )
}

/** At least two, or there would be no room for the button that leads to the rest. */
private fun columnsOf(width: Dp, min: Dp): Int = ((width + PadGap) / (min + PadGap)).toInt().coerceAtLeast(2)

private fun paged(cells: List<PadCell>, columns: Int): List<List<PadCell>> {
    if (cells.isEmpty()) return emptyList()
    return if (cells.size <= columns) listOf(cells) else pagedWithBack(cells, columns)
}

private fun pagedWithBack(cells: List<PadCell>, columns: Int): List<List<PadCell>> {
    val pages = cells.chunked(columns - 1)
    return pages.mapIndexed { index, page -> page + if (index == pages.lastIndex) PadCell.Back else PadCell.More }
}

private val FullMain = 96.dp
private val FullVolume = 76.dp
private val CompactMain = 76.dp
private val CompactVolume = 64.dp

/** A button with words on it needs more than a finger's width to be read. */
private val MinLabelled = 104.dp

/** The rows of a list and how many of them, whole, fit in a height. */
internal data class RowMetrics(val folded: Dp, val focused: Dp, val gap: Dp) {

    /** As many rows as fit around the cursor, which is always one of them. */
    fun windowOn(size: Int, selected: Int, height: Dp): IntRange {
        if (selected !in 0 until size) return windowFrom(0, size, selected, height)
        var window = selected..selected
        while (true) {
            var wider = window
            if (wider.last + 1 < size) wider = wider.first..wider.last + 1
            if (!fits(wider, selected, height)) wider = window
            val below = wider
            if (below.first > 0 && fits(below.first - 1..below.last, selected, height)) wider = below.first - 1..below.last
            if (wider == window) return window
            window = wider
        }
    }

    fun windowFrom(first: Int, size: Int, selected: Int, height: Dp): IntRange {
        if (first !in 0 until size) return IntRange.EMPTY
        var last = first
        while (last + 1 < size && fits(first..last + 1, selected, height)) last++
        return first..last
    }

    fun windowUpTo(last: Int, size: Int, selected: Int, height: Dp): IntRange {
        if (last !in 0 until size) return IntRange.EMPTY
        var first = last
        while (first > 0 && fits(first - 1..last, selected, height)) first--
        return first..last
    }

    private fun fits(window: IntRange, selected: Int, height: Dp): Boolean {
        val count = window.count()
        val rows = if (selected in window) folded * (count - 1) + focused else folded * count
        return rows + gap * (count - 1) <= height
    }
}
