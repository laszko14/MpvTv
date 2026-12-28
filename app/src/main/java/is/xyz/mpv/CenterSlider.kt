package `is`.xyz.mpv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min

/** Shows a value that can be above or below a middle point, does not react to input itself */
class CenterSlider(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    /** -1 to 1 */
    var value = 0f
        set(v) {
            field = v.coerceIn(-1f, 1f)
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillColor = ContextCompat.getColor(context, R.color.theme_focus)
    private val focusedKnobColor = ContextCompat.getColor(context, R.color.player_dark)

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val highlighted = drawableState.any {
            it == android.R.attr.state_focused || it == android.R.attr.state_pressed
        }
        val radius = height / 2f
        val centerY = height / 2f
        val halfTrack = height / 6f
        val middle = width / 2f
        val knob = middle + value * (middle - radius)

        paint.color = if (highlighted) FOCUSED_TRACK_COLOR else TRACK_COLOR
        canvas.drawRoundRect(0f, centerY - halfTrack, width.toFloat(), centerY + halfTrack,
            halfTrack, halfTrack, paint)
        paint.color = fillColor
        canvas.drawRect(min(middle, knob), centerY - halfTrack, max(middle, knob),
            centerY + halfTrack, paint)
        paint.color = if (highlighted) focusedKnobColor else KNOB_COLOR
        canvas.drawCircle(knob, centerY, radius, paint)
    }

    companion object {
        private const val TRACK_COLOR = 0x38FFFFFF
        private const val FOCUSED_TRACK_COLOR = 0xFFCFC6DC.toInt()
        private const val KNOB_COLOR = 0xFFFFFFFF.toInt()
    }
}
