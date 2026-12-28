package `is`.xyz.mpv.xtream

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView

/** Has the shape of a movie poster. The corners are those of the background. */
class CoverImageView(context: Context, attrs: AttributeSet?) : AppCompatImageView(context, attrs) {
    init {
        clipToOutline = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, width * 3 / 2)
    }
}
