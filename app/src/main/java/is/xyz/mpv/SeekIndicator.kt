package `is`.xyz.mpv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.RelativeLayout
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Shows how far and where to the user is seeking: a rounded panel at the right (forward) or
 * left (backward) edge of the screen with arrows lighting up one after another.
 * Has to be placed in a [RelativeLayout].
 */
internal class SeekIndicator @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    private var forward = true
    private var label = ""

    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.seek_indicator_bg)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.tint_normal)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.tint_normal)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP, resources.displayMetrics)
    }
    private val arrow = Path()

    /** Position in the arrow animation, 0 to 1 */
    private var arrowProgress = 1f
    // another seek came while the arrows were moving, so they should run once more
    private var runArrowsAgain = false
    private val arrowAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ARROWS_DURATION
        interpolator = LinearInterpolator()
        addUpdateListener {
            arrowProgress = it.animatedValue as Float
            invalidate()
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (runArrowsAgain)
                    post { if (isShowing) startArrows() }
            }
        })
    }

    private val fadeOut = Runnable {
        isShowing = false
        animate().alpha(0f).setDuration(FADE_OUT_DURATION).withEndAction { hide() }
    }

    /** Whether the panel is on screen and not yet fading out */
    var isShowing = false
        private set

    /** Show the panel or update it if it's already there. It disappears on its own. */
    fun show(forward: Boolean, seconds: Int, position: Int) {
        val turned = forward != this.forward
        this.forward = forward
        label = context.getString(R.string.ui_seek_indicator,
            formatDistance(abs(seconds)), Utils.prettyTime(position))

        if (turned || visibility != VISIBLE)
            moveToSide()
        removeCallbacks(fadeOut)
        // also stops a running fade out, in that case without calling its end action
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            visibility = VISIBLE
        }
        if (alpha < 1f)
            animate().alpha(1f).setDuration(FADE_IN_DURATION)

        if (!isShowing || turned || !arrowAnimator.isRunning)
            startArrows()
        else
            runArrowsAgain = true
        isShowing = true
        invalidate()
        postDelayed(fadeOut, DISPLAY_TIMEOUT)
    }

    /** Hide the panel instantly */
    fun hide() {
        isShowing = false
        runArrowsAgain = false
        removeCallbacks(fadeOut)
        animate().cancel()
        arrowAnimator.cancel()
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        hide()
        super.onDetachedFromWindow()
    }

    private fun startArrows() {
        arrowAnimator.cancel()
        runArrowsAgain = false
        arrowAnimator.start()
    }

    private fun moveToSide() {
        val params = layoutParams as RelativeLayout.LayoutParams
        // not start/end, the direction of time doesn't depend on the language
        params.removeRule(if (forward) RelativeLayout.ALIGN_PARENT_LEFT else RelativeLayout.ALIGN_PARENT_RIGHT)
        params.addRule(if (forward) RelativeLayout.ALIGN_PARENT_RIGHT else RelativeLayout.ALIGN_PARENT_LEFT)
        layoutParams = params
    }

    private fun formatDistance(seconds: Int): String {
        val minutes = seconds / 60
        val rest = seconds % 60
        return when {
            minutes == 0 -> context.getString(R.string.ui_seek_seconds, rest)
            rest == 0 -> context.getString(R.string.ui_seek_minutes, minutes)
            else -> context.getString(R.string.ui_seek_minutes_seconds, minutes, rest)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = h / 2
        // the other rounded end lies outside of the view
        if (forward)
            canvas.drawRoundRect(0f, 0f, w + h, h, radius, radius, panelPaint)
        else
            canvas.drawRoundRect(-h, 0f, w, h, radius, radius, panelPaint)

        // middle of the part next to the rounded end
        val centerX = w / 2 + (if (forward) 1 else -1) * radius / 4
        drawArrows(canvas, centerX, h * 0.34f, h * 0.2f)
        canvas.drawText(label, centerX, h * 0.76f, textPaint)
    }

    private fun drawArrows(canvas: Canvas, centerX: Float, centerY: Float, size: Float) {
        val direction = if (forward) 1 else -1
        val step = size * 1.15f
        for (i in 0 until ARROW_COUNT) {
            // each arrow lights up and goes out again, a bit later than the one before
            val time = arrowProgress * (ARROW_COUNT + 1) - i
            val brightness = (1f - abs(time - 1f)).coerceIn(0f, 1f)
            if (brightness == 0f)
                continue
            val x = centerX + direction * (i - (ARROW_COUNT - 1) / 2f) * step
            arrow.rewind()
            arrow.moveTo(x - direction * size / 2, centerY - size / 2)
            arrow.lineTo(x + direction * size / 2, centerY)
            arrow.lineTo(x - direction * size / 2, centerY + size / 2)
            arrow.close()
            arrowPaint.alpha = (brightness * 255).toInt()
            canvas.drawPath(arrow, arrowPaint)
        }
    }

    companion object {
        private const val ARROW_COUNT = 3
        private const val TEXT_SIZE_SP = 20f
        // all durations in ms
        private const val ARROWS_DURATION = 650L
        private const val FADE_IN_DURATION = 100L
        private const val FADE_OUT_DURATION = 200L
        private const val DISPLAY_TIMEOUT = 900L
    }
}
