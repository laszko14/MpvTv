package `is`.xyz.mpv.xtream

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.FocusFinder
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.MenuStyle
import `is`.xyz.mpv.R
import `is`.xyz.mpv.look.AppLook
import kotlin.math.abs

/**
 * Rows of a library: buttons, genres, folders of the user, covers.
 * There are often only few folders at the left. Without this the focus would skip them when it comes
 * from further right, because something in another row is closer.
 */
class LibraryLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    /** The menu at the left then partly lies over this, so it would be found in every direction. */
    private val isOverlapped = AppLook.isNew(context) && MenuStyle.load(context) == MenuStyle.SIDE

    override fun focusSearch(focused: View?, direction: Int): View? {
        var next = super.focusSearch(focused, direction)
        if (focused == null || (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN))
            return next
        if (isOverlapped && next != null && getRow(next) == null)
            // the menu can be closer than what is meant
            next = FocusFinder.getInstance().findNextFocus(this, focused, direction)
        next = findSkipped(focused, direction, next) ?: next
        if (next == null && isOverlapped) {
            // the buttons are at the end of the tabs, which is far away
            val search = findViewById<View>(R.id.searchBtn)
            if (direction == View.FOCUS_UP && search != null && getRow(search) == getRow(focused))
                return search
            return focused
        }
        return next
    }

    /** @return a folder of the user, if those are between the two views */
    private fun findSkipped(focused: View, direction: Int, next: View?): View? {
        val folders = findViewById<RecyclerView>(R.id.folderList)
        if (folders == null || !folders.isVisible)
            return null
        val row = getRow(folders) ?: return null
        val from = getRow(focused) ?: return null
        val to = next?.let { getRow(it) }
        val isSkipped = if (direction == View.FOCUS_DOWN) from < row && (to == null || to > row)
            else from > row && (to == null || to < row)
        if (!isSkipped)
            return null
        val center = getCenter(focused)
        return folders.children.minByOrNull { abs(getCenter(it) - center) }
    }

    private fun getRow(view: View) = children.indexOfFirst { row ->
        generateSequence(view) { it.parent as? View }.any { it === row }
    }.takeIf { it >= 0 }

    private fun getCenter(view: View): Int {
        val rect = Rect(0, 0, view.width, view.height)
        offsetDescendantRectToMyCoords(view, rect)
        return rect.centerX()
    }
}
