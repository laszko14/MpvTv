package `is`.xyz.mpv.look

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import `is`.xyz.mpv.MainSection
import `is`.xyz.mpv.R

/**
 * In the header of each section on a phone: what else is in the same group of the menu,
 * or only the name if there is nothing else.
 */
class SectionSwitch(context: Context, attrs: AttributeSet?) : HorizontalScrollView(context, attrs) {
    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
    }

    fun show(section: MainSection, onClick: (MainSection) -> Unit) {
        removeAllViews()
        val inflater = LayoutInflater.from(context)
        val children = section.group.children
        if (section !in children) {
            val title = inflater.inflate(R.layout.phone_title, this, false) as TextView
            title.setText(section.group.label)
            addView(title)
            return
        }
        // the frame keeps the background from being stretched to the whole width
        val frame = FrameLayout(context)
        inflater.inflate(R.layout.phone_switch, frame, true)
        val box = frame.findViewById<LinearLayout>(R.id.switchItems)
        for (child in children) {
            val view = inflater.inflate(R.layout.phone_switch_item, box, false) as TextView
            view.setText(child.label)
            view.isSelected = child == section
            view.setOnClickListener { if (child != section) onClick(child) }
            box.addView(view)
        }
        addView(frame)
    }
}
