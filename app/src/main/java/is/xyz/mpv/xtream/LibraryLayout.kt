package `is`.xyz.mpv.xtream

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.R
import kotlin.math.abs

/**
 * Rows of a library: buttons, genres, folders of the user, covers.
 * There are often only few folders at the left. Without this the focus would skip them when it comes
 * from further right, because something in another row is closer.
 */
class LibraryLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun focusSearch(focused: View?, direction: Int): View? {
        val next = super.focusSearch(focused, direction)
        if (focused == null || (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN))
            return next
        val folders = findViewById<RecyclerView>(R.id.folderList)
        if (!folders.isVisible)
            return next
        val row = indexOfChild(folders)
        val from = getRow(focused) ?: return next
        val to = next?.let { getRow(it) }
        val isSkipped = if (direction == View.FOCUS_DOWN) from < row && (to == null || to > row)
            else from > row && (to == null || to < row)
        if (!isSkipped)
            return next
        val center = getCenter(focused)
        return folders.children.minByOrNull { abs(getCenter(it) - center) } ?: next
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
