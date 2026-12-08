package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Buttons that share a line in equal widths when every label fits whole, and otherwise stack
 * full-width, one under the other, so a label is never cut to "Downlo" or broken letter by letter
 * on a small phone, a narrow window or with large text.
 */
@Composable
fun ButtonPair(modifier: Modifier = Modifier, gap: Dp = 8.dp, content: @Composable () -> Unit) {
    Layout(content, modifier) { items, c ->
        val gapPx = gap.roundToPx()
        if (items.isEmpty()) return@Layout layout(c.minWidth, c.minHeight) {}
        if (!c.hasBoundedWidth) { // e.g. inside a horizontal scroll: just put them in a line
            val ps = items.map { it.measure(c.copy(minWidth = 0)) }
            val w = ps.sumOf { it.width } + gapPx * (ps.size - 1)
            return@Layout layout(w, ps.maxOf { it.height }) {
                var x = 0
                ps.forEach { it.placeRelative(x, 0); x += it.width + gapPx }
            }
        }
        val n = items.size
        val widest = items.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        val sideBySide = widest * n + gapPx * (n - 1) <= c.maxWidth
        if (sideBySide) {
            val w = (c.maxWidth - gapPx * (n - 1)) / n
            val ps = items.map { it.measure(Constraints(minWidth = w, maxWidth = w, maxHeight = c.maxHeight)) }
            val h = ps.maxOf { it.height }
            layout(c.maxWidth, h) {
                var x = 0
                ps.forEach { it.placeRelative(x, (h - it.height) / 2); x += w + gapPx }
            }
        } else {
            val ps = items.map { it.measure(Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth)) }
            layout(c.maxWidth, ps.sumOf { it.height } + gapPx * (n - 1)) {
                var y = 0
                ps.forEach { it.placeRelative(0, y); y += it.height + gapPx }
            }
        }
    }
}

/**
 * [main] with [action] at its end, or, when [main] would be squeezed below [minMain] (or below its
 * longest word), with [action] on its own line underneath, at the end. Text beside a button then
 * never breaks letter by letter.
 */
@Composable
fun MainWithAction(
    modifier: Modifier = Modifier,
    minMain: Dp = 160.dp,
    gap: Dp = 8.dp,
    /** Also keep [main]'s longest word whole (off for content that ellipsizes on its own). */
    wholeWords: Boolean = true,
    main: @Composable () -> Unit,
    action: @Composable () -> Unit,
) {
    Layout(contents = listOf(main, action), modifier = modifier) { (mainItems, actionItems), c ->
        val gapPx = gap.roundToPx()
        val width = if (c.hasBoundedWidth) c.maxWidth else 4096
        val actions = actionItems.map { it.measure(Constraints(maxWidth = width)) }
        val aw = actions.maxOfOrNull { it.width } ?: 0
        val ah = actions.maxOfOrNull { it.height } ?: 0
        val words = if (wholeWords) mainItems.maxOfOrNull { it.minIntrinsicWidth(Constraints.Infinity) } ?: 0 else 0
        val needMain = maxOf(minMain.roundToPx(), words).coerceAtMost(width)
        val inline = actions.isEmpty() || width - aw - gapPx >= needMain
        val mainW = if (inline) (width - (if (actions.isEmpty()) 0 else aw + gapPx)) else width
        val mains = mainItems.map { it.measure(Constraints(minWidth = mainW, maxWidth = mainW)) }
        val mh = mains.maxOfOrNull { it.height } ?: 0
        if (inline) {
            val h = maxOf(mh, ah)
            layout(width, h) {
                mains.forEach { it.placeRelative(0, (h - it.height) / 2) }
                actions.forEach { it.placeRelative(width - it.width, (h - it.height) / 2) }
            }
        } else {
            layout(width, mh + ah) {
                mains.forEach { it.placeRelative(0, 0) }
                actions.forEach { it.placeRelative(width - it.width, mh) }
            }
        }
    }
}

/**
 * Caps a button beside stretchy text at [fraction] of the room it's offered, so the text always
 * keeps the rest (a long label ends in "…" instead of squeezing the text to a letter a line).
 */
fun Modifier.capWidth(fraction: Float = 0.5f): Modifier = layout { m, c ->
    val max = if (c.hasBoundedWidth) (c.maxWidth * fraction).toInt() else c.maxWidth
    val p = m.measure(c.copy(minWidth = minOf(c.minWidth, max), maxWidth = max))
    layout(p.width, p.height) { p.placeRelative(0, 0) }
}
