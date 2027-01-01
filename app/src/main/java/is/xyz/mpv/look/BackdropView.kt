package `is`.xyz.mpv.look

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import `is`.xyz.mpv.R
import kotlin.math.abs
import kotlin.math.max

/**
 * Picture behind the main screen, with a background in its colors.
 * In the new look it's in the upper right corner, in the old one it covers everything and is dimmed.
 */
class BackdropView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    /**
     * @param picture as it is drawn, that is with faded edges
     * @param colors of the corners: top left, top right, bottom left, bottom right
     */
    class Art(val picture: Bitmap, val colors: IntArray)

    private class Layer(val picture: Bitmap) {
        var alpha = 0f
        var isLeaving = false
        var animator: ValueAnimator? = null
    }

    private val isNew = AppLook.isNew(context)
    private val isPhone = PhoneLook.isActive(context)
    private val base = ContextCompat.getColor(context, R.color.new_background)
    private var colors = DEFAULT_COLORS
    /** The old look has its own background below this */
    private var colorAlpha = if (isNew) 1f else 0f
    private var colorAnimator: ValueAnimator? = null
    // Stretched to the whole view. Much less work than drawing several gradients on top of each other.
    private val small = Bitmap.createBitmap(COLUMNS, ROWS, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(COLUMNS * ROWS)
    /** The last one is appearing, the others are going away */
    private val layers = mutableListOf<Layer>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val area = RectF()
    private val evaluator = ArgbEvaluator()

    init {
        updateColors()
    }

    /** First the colors change, then the picture appears. null for the usual background. */
    fun show(art: Art?) {
        hidePicture()
        animateColors(art?.colors ?: DEFAULT_COLORS, if (isNew || art != null) 1f else 0f)
        val layer = Layer((art ?: return).picture)
        layers += layer
        animate(layer, 1f, APPEAR_DURATION, COLOR_DURATION / 3)
    }

    /** To be called when something else is focused, for which there is no picture yet. */
    fun hidePicture() {
        // Starting again for every key would keep a picture there as long as a key is held.
        // It's a copy because those that are gone are removed.
        for (layer in layers.filter { !it.isLeaving }) {
            layer.isLeaving = true
            animate(layer, 0f, DISAPPEAR_DURATION, 0)
        }
    }

    private fun animate(layer: Layer, target: Float, duration: Long, delay: Long) {
        layer.animator?.cancel()
        layer.animator = ValueAnimator.ofFloat(layer.alpha, target).apply {
            this.duration = duration
            startDelay = delay
            addUpdateListener {
                layer.alpha = it.animatedValue as Float
                invalidate()
            }
            if (target == 0f)
                doOnEnd { layers -= layer }
            start()
        }
    }

    private fun animateColors(target: IntArray, targetAlpha: Float) {
        colorAnimator?.cancel()
        val start = colors
        val startAlpha = colorAlpha
        // nothing to fade from
        val from = if (startAlpha == 0f) target else start
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = COLOR_DURATION
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val part = it.animatedValue as Float
                colors = IntArray(target.size) { i -> evaluator.evaluate(part, from[i], target[i]) as Int }
                colorAlpha = startAlpha + (targetAlpha - startAlpha) * part
                updateColors()
                invalidate()
            }
            start()
        }
    }

    private fun updateColors() {
        for (y in 0 until ROWS) {
            val v = y / (ROWS - 1f)
            for (x in 0 until COLUMNS) {
                val u = x / (COLUMNS - 1f)
                // darker in the middle
                val strength = 0.45f + 0.55f * max(abs(u - 0.5f), abs(v - 0.5f)) * 2
                pixels[y * COLUMNS + x] = Color.rgb(mix(u, v, strength, 16), mix(u, v, strength, 8), mix(u, v, strength, 0))
            }
        }
        small.setPixels(pixels, 0, COLUMNS, 0, 0, COLUMNS, ROWS)
    }

    /** @param shift of the color channel */
    private fun mix(u: Float, v: Float, strength: Float, shift: Int): Int {
        fun channel(color: Int) = (color shr shift and 0xFF).toFloat()
        val top = channel(colors[0]) * (1 - u) + channel(colors[1]) * u
        val bottom = channel(colors[2]) * (1 - u) + channel(colors[3]) * u
        val color = top * (1 - v) + bottom * v
        return (channel(base) * (1 - strength) + color * strength).toInt()
    }

    override fun onDraw(canvas: Canvas) {
        area.set(0f, 0f, width.toFloat(), height.toFloat())
        if (colorAlpha > 0) {
            paint.alpha = (colorAlpha * 255).toInt()
            canvas.drawBitmap(small, null, area, paint)
        }
        val size = if (isPhone && height > width) 1f else PICTURE_SIZE
        if (isNew)
            area.set(width * (1 - size), 0f, width.toFloat(), width * size * 9 / 16)
        for (layer in layers) {
            if (layer.alpha == 0f)
                continue
            paint.alpha = (layer.alpha * (if (isNew) 1f else OLD_ALPHA) * 255).toInt()
            canvas.drawBitmap(layer.picture, null, area, paint)
        }
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        layers.toList().forEach { it.animator?.cancel() }
        super.onDetachedFromWindow()
    }

    companion object {
        /** Part of the width that the picture takes in the new look, on an upright phone it takes all of it */
        private const val PICTURE_SIZE = 0.6f
        private const val OLD_ALPHA = 0.4f
        private const val COLUMNS = 32
        private const val ROWS = 18
        private const val COLOR_DURATION = 600L
        private const val APPEAR_DURATION = 700L
        private const val DISAPPEAR_DURATION = 250L

        // like bg_new_screen
        private val DEFAULT_COLORS = intArrayOf(0xFF2A3C5A.toInt(), 0xFF16273A.toInt(),
            0xFF33202A.toInt(), 0xFF2B1D14.toInt())
    }
}
