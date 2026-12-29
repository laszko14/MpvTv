package `is`.xyz.mpv.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.AttributeSet
import android.view.View
import `is`.xyz.mpv.R
import java.util.Date

/** Which part of the TV guide is shown and what is selected in it, the same for all channels */
class TvGuideWindow {
    /** Time at the left edge */
    var start = 0L
        private set
    var now = 0L
        private set
    /** What is on at this time is selected */
    var cursor = 0L
        private set
    /** The selection moves on with the time */
    var isLive = true
        private set

    init {
        reset()
    }

    fun reset() {
        isLive = true
        update()
    }

    /** Has to be called regularly */
    fun update() {
        now = System.currentTimeMillis()
        if (isLive || cursor <= now) {
            isLive = true
            cursor = now
            start = roundDown(now)
        } else if (start < roundDown(now)) {
            start = roundDown(now)
        }
    }

    /**
     * @param cell what is selected currently
     * @return false if there is nothing on this side
     */
    fun move(cell: TvProgramme, programmes: List<TvProgramme>, forward: Boolean): Boolean {
        val time = if (forward) cell.end else cell.start - 1
        if (time >= now + MAX_AHEAD || time < now)
            return false
        val next = cellAt(programmes, time)
        if (next.start <= now) {
            reset()
            return true
        }
        isLive = false
        cursor = next.start
        // keep something of what comes before and after it in view
        if (cursor < start + SLOT || cursor > start + VISIBLE - SLOT)
            start = maxOf(roundDown(cursor) - SLOT, roundDown(now))
        return true
    }

    companion object {
        /** Distance of the times in the header */
        const val SLOT = 30 * 60_000L
        // about what fits onto the screen
        private const val VISIBLE = 4 * SLOT
        private const val MAX_AHEAD = 48 * 3600_000L

        private fun roundDown(time: Long) = time - time.mod(SLOT)

        /** @return the programme, or a gap without a title */
        fun cellAt(programmes: List<TvProgramme>, time: Long): TvProgramme {
            var index = programmes.binarySearch { it.start.compareTo(time) }
            if (index < 0)
                index = -index - 2 // the last one that has started
            val last = programmes.getOrNull(index)
            if (last != null && last.end > time)
                return last
            return TvProgramme(last?.end ?: 0, programmes.getOrNull(index + 1)?.start ?: Long.MAX_VALUE, "", "")
        }
    }
}

private fun View.dp(value: Float) = value * resources.displayMetrics.density

private fun View.timeToX(window: TvGuideWindow, time: Long) =
    (time - window.start).toFloat() / TvGuideWindow.SLOT * resources.getDimension(R.dimen.tv_slot_width)

/** The programmes of one channel. */
class TvGuideStripView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val background = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = resources.getDimension(R.dimen.tv_guide_text) }

    private var window: TvGuideWindow? = null
    private var programmes: List<TvProgramme> = emptyList()
    private var placeholder = ""

    /** Whether this is the current channel */
    var isCurrent = false
        set(value) {
            if (field != value)
                invalidate()
            field = value
        }
    /** Whether the remote points at it, too */
    var hasCursor = false
        set(value) {
            if (field != value)
                invalidate()
            field = value
        }

    /** @param placeholder shown where nothing is known */
    fun set(window: TvGuideWindow, programmes: List<TvProgramme>, placeholder: String) {
        this.window = window
        this.programmes = programmes
        this.placeholder = placeholder
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val window = window ?: return
        var time = window.start
        while (true) {
            val cell = TvGuideWindow.cellAt(programmes, time)
            val left = maxOf(timeToX(window, cell.start), 0f)
            if (left >= width)
                break
            val right = minOf(timeToX(window, cell.end) - dp(3f), width + dp(20f))
            drawCell(canvas, cell, left, right, window.cursor in cell.start until cell.end)
            if (cell.end == Long.MAX_VALUE)
                break
            time = cell.end
        }
    }

    private fun drawCell(canvas: Canvas, cell: TvProgramme, left: Float, right: Float, atCursor: Boolean) {
        if (right <= left)
            return
        val isSelected = atCursor && hasCursor
        background.color = when {
            isSelected -> 0xFFE9EAEC.toInt()
            isCurrent -> 0xFF3B3F43.toInt()
            else -> 0xFF1B1F22.toInt()
        }
        canvas.drawRoundRect(left, 0f, right, height.toFloat(), dp(4f), dp(4f), background)

        val padding = dp(11f)
        val space = minOf(right, width.toFloat()) - left - 2 * padding
        if (space < dp(14f))
            return
        text.color = when {
            isSelected -> 0xFF111111.toInt()
            isCurrent -> 0xFFFFFFFF.toInt()
            else -> 0xFFA7ABB0.toInt()
        }
        text.typeface = if (isSelected) MEDIUM else Typeface.DEFAULT
        val label = TextUtils.ellipsize(cell.title.ifEmpty { placeholder }, text, space, TextUtils.TruncateAt.END)
        val y = (height - text.ascent() - text.descent()) / 2
        canvas.drawText(label, 0, label.length, left + padding, y, text)
    }

    companion object {
        private val MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}

/** The times above the programmes and the line that marks the current one */
class TvGuideTimeView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = resources.getDimension(R.dimen.tv_guide_text)
        color = 0xFFA7ABB0.toInt()
        textAlign = Paint.Align.CENTER
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val format = DateFormat.getTimeFormat(context)

    var window: TvGuideWindow? = null
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val window = window ?: return
        val inset = resources.getDimension(R.dimen.tv_guide_inset)
        val top = resources.getDimension(R.dimen.tv_guide_header)

        var time = window.start
        while (inset + timeToX(window, time) < width + dp(40f)) {
            canvas.drawText(format.format(Date(time)), inset + timeToX(window, time), dp(14f), text)
            time += TvGuideWindow.SLOT
        }
        line.color = 0xFF33373B.toInt()
        canvas.drawRect(0f, top - dp(4.5f), width.toFloat(), top - dp(3.5f), line)

        val x = inset + timeToX(window, window.now)
        if (x in inset..width.toFloat()) {
            line.color = resources.getColor(R.color.theme_focus, null)
            canvas.drawCircle(x, top - dp(4f), dp(3.75f), line)
            line.alpha = 0x80
            canvas.drawRect(x - dp(0.75f), top, x + dp(0.75f), height.toFloat(), line)
        }
    }
}
