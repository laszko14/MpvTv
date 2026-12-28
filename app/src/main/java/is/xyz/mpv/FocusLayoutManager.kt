package `is`.xyz.mpv

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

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

open class FocusLinearLayoutManager(context: Context, orientation: Int = VERTICAL) :
    LinearLayoutManager(context, orientation, false) {
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect,
        immediate: Boolean, focusedChildVisible: Boolean) =
        super.requestChildRectangleOnScreen(parent, child, rect,
            prepareScrollTo(parent, child) || immediate, focusedChildVisible)
}

class FocusGridLayoutManager(context: Context, columns: Int) : GridLayoutManager(context, columns) {
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect,
        immediate: Boolean, focusedChildVisible: Boolean) =
        super.requestChildRectangleOnScreen(parent, child, rect,
            prepareScrollTo(parent, child) || immediate, focusedChildVisible)
}
