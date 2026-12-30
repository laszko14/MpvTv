package `is`.xyz.mpv

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.children

/** Tabs of the main menu. The focus enters them at the one that is open, not at the closest one. */
class MenuTabsLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        val selected = if (hasFocus() || direction != View.FOCUS_UP) null
            else children.mapNotNull { (it as? LinearLayout)?.getChildAt(0) }.find { it.isSelected }
        if (selected != null)
            selected.addFocusables(views, direction, focusableMode)
        else
            super.addFocusables(views, direction, focusableMode)
    }
}
