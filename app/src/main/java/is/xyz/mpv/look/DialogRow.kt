package `is`.xyz.mpv.look

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** A row in the list of a dialog. What comes after the first line of the text, such as a count, is less prominent. */
class DialogRow(context: Context, attrs: AttributeSet?) : AppCompatTextView(context, attrs) {
    override fun setText(text: CharSequence?, type: BufferType?) {
        val start = text?.indexOf('\n') ?: -1
        if (text == null || start < 0) {
            super.setText(text, type)
            return
        }
        val styled = SpannableString(text)
        styled.setSpan(DetailSpan(), start + 1, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        super.setText(styled, BufferType.SPANNABLE)
    }

    /** Keeps the color, because that depends on whether the row is selected. */
    private class DetailSpan : MetricAffectingSpan() {
        override fun updateMeasureState(paint: TextPaint) {
            paint.textSize *= 0.84f
            paint.typeface = Typeface.DEFAULT
        }

        override fun updateDrawState(paint: TextPaint) {
            updateMeasureState(paint)
            paint.alpha = (paint.alpha * 0.7f).toInt()
        }
    }
}
