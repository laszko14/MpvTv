package `is`.xyz.mpv

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/*
 * Layout managers for lists that are browsed by holding a key on the remote.
 *
 * The list scrolls smoothly to the focused item. If the TV is slower than the key repeats, the
 * focus gets ahead of that and leaves the visible part. The next layout then doesn't include
 * the focused item anymore, it's removed, and Android gives the focus to the first view on the
 * screen, such as the main menu. So items that are completely out of view are shown at once.
 */

/** @return true if the scrolling to this item must not be animated */
private fun RecyclerView.LayoutManager.prepareScrollTo(parent: RecyclerView, child: View): Boolean {
    val isVisible = child.bottom > paddingTop && child.top < height - paddingBottom &&
        child.right > paddingLeft && child.left < width - paddingRight
    // the rest of the running animation would be added
    if (!isVisible)
        parent.stopScroll()
    return !isVisible
}

/**
 * Makes the row of an item the first one that is seen, so that nothing above it is cut off.
 * @param space what has to be seen above it, in pixels
 */
private fun RecyclerView.LayoutManager.scrollToTop(parent: RecyclerView, child: View, space: Int,
    immediate: Boolean): Boolean {
    val margin = (child.layoutParams as RecyclerView.LayoutParams).topMargin
    val distance = getDecoratedTop(child) - margin - space - paddingTop
    if (distance == 0)
        return false
    if (prepareScrollTo(parent, child) || immediate)
        parent.scrollBy(0, distance)
    else
        parent.smoothScrollBy(0, distance)
    return true
}

/**
 * @param stopAtEnd false if there is something else next to a row
 * @param alignTop whether the item with the focus is always the first one, if there is enough below it
 */
open class FocusLinearLayoutManager @JvmOverloads constructor(context: Context, orientation: Int = VERTICAL,
    private val stopAtEnd: Boolean = true, private val alignTop: Boolean = false) :
    LinearLayoutManager(context, orientation, false) {
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect,
        immediate: Boolean, focusedChildVisible: Boolean) =
        if (alignTop)
            scrollToTop(parent, child, 0, immediate)
        else
            super.requestChildRectangleOnScreen(parent, child, rect,
                prepareScrollTo(parent, child) || immediate, focusedChildVisible)

    /** Stops at the end of a row, otherwise holding the key would lead on to whatever is below it. */
    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val forward = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) View.FOCUS_LEFT else View.FOCUS_RIGHT
        if (stopAtEnd && orientation == HORIZONTAL && direction == forward) {
            val item = findContainingItemView(focused)
            if (item != null && getPosition(item) == itemCount - 1)
                return focused
        }
        return super.onInterceptFocusSearch(focused, direction)
    }
}

/** Vertical list that keeps the focused item in the middle, except near its ends. */
class CenterLinearLayoutManager(context: Context) : LinearLayoutManager(context) {
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect,
        immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        val distance = (child.top + child.bottom) / 2 - (paddingTop + height - paddingBottom) / 2
        if (distance == 0)
            return false
        // if the key is held the animation must not fall behind
        if (immediate || abs(distance) > child.height * MAX_ANIMATED_ROWS) {
            parent.stopScroll()
            parent.scrollBy(0, distance)
        } else {
            parent.smoothScrollBy(0, distance, LinearInterpolator(), DURATION)
        }
        return true
    }

    /** @param gap between the rows */
    fun scrollToCenter(position: Int, rowHeight: Int, gap: Int = 0) {
        val center = ((height - paddingTop - paddingBottom - rowHeight) / 2).coerceAtLeast(0)
        // there must not be a gap above the first row
        scrollToPositionWithOffset(position, minOf(position * (rowHeight + gap), center))
    }

    companion object {
        private const val MAX_ANIMATED_ROWS = 2.5f
        private const val DURATION = 100
    }
}

/**
 * @param alignTop whether the row with the focus is always the first one, if there is enough below it
 * @param minWidth of an item, then there are as many columns as fit. 0 to always have the same number.
 */
open class FocusGridLayoutManager(context: Context, columns: Int, private val alignTop: Boolean = false,
    private val minWidth: Int = 0) : GridLayoutManager(context, columns) {
    /** The width changes when a phone is turned. */
    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        val space = width - paddingLeft - paddingRight
        if (minWidth > 0 && space > 0)
            spanCount = (space / minWidth).coerceAtLeast(1)
        super.onLayoutChildren(recycler, state)
    }

    /** What belongs to the row of this item and is above it, in pixels */
    protected open fun getSpaceAbove(child: View) = 0

    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect,
        immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        val space = getSpaceAbove(child)
        if (alignTop)
            return scrollToTop(parent, child, space, immediate)
        rect.top -= space
        return super.requestChildRectangleOnScreen(parent, child, rect,
            prepareScrollTo(parent, child) || immediate, focusedChildVisible)
    }
}
