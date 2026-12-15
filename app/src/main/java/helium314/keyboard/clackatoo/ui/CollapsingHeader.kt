// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt

/**
 * A header that scrolls away with the list below it, so the list gets the whole screen: it takes the list's upward scroll
 * until it is gone, and comes back when the list is pulled down at its top. Put the state on a parent of both with
 * `Modifier.nestedScroll` and the header in [collapsingHeader].
 */
class CollapsingHeaderState : NestedScrollConnection {
    /** How much of the header is scrolled away, in pixels. */
    var hidden by mutableFloatStateOf(0f)
        private set
    internal var height = 0

    /** Moves the header by [delta] pixels (negative: away) and returns what it took of it. */
    internal fun scrollBy(delta: Float): Float {
        val now = (hidden - delta).coerceIn(0f, height.toFloat())
        val taken = hidden - now
        hidden = now
        return taken
    }

    /** Shows the whole header again. */
    fun expand() {
        hidden = 0f
    }

    // upwards the header goes first, then the list scrolls
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (available.y < 0f) Offset(0f, scrollBy(available.y)) else Offset.Zero

    // downwards the list goes first; what it leaves at its top brings the header back
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (available.y > 0f) Offset(0f, scrollBy(available.y)) else Offset.Zero
}

/** The header of a [CollapsingHeaderState]: it gets shorter by what is scrolled away, and fades while it goes. */
fun Modifier.collapsingHeader(state: CollapsingHeaderState): Modifier = this
    .clipToBounds()
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        state.height = placeable.height
        val hidden = state.hidden.roundToInt().coerceIn(0, placeable.height)
        layout(placeable.width, placeable.height - hidden) { placeable.place(0, -hidden) }
    }
    .graphicsLayer { alpha = if (state.height == 0) 1f else 1f - (state.hidden / state.height).coerceIn(0f, 1f) }
