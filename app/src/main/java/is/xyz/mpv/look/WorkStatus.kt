package `is`.xyz.mpv.look

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import `is`.xyz.mpv.R
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.TitleIndexer.Step

/**
 * Small panel in the corner of the main screen about what [TitleIndexer] is doing: what, how much is done
 * and how much is left.
 * @param isAllowed whether there is room for it right now
 * @param getBottom where the content above the menu of a phone ends, as seen from the parent of the panel
 */
class WorkStatus(private val panel: View, private val isAllowed: () -> Boolean, private val getBottom: () -> Int) {
    private val context = panel.context
    private val text = panel.findViewById<TextView>(R.id.workText)
    private val bar = panel.findViewById<ProgressBar>(R.id.workBar)
    private val handler = Handler(Looper.getMainLooper())
    private val updateRunnable = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, INTERVAL)
        }
    }
    private var last: TitleIndexer.Progress? = null
    /** How many more times the result is shown */
    private var resultUpdates = 0

    fun start() {
        stop()
        updateRunnable.run()
    }

    fun stop() = handler.removeCallbacks(updateRunnable)

    private fun update() {
        val progress = TitleIndexer.progress
        if (progress != null) {
            show(progress)
            resultUpdates = 0
        } else if (last != null) {
            showResult(last!!)
            resultUpdates = RESULT_UPDATES
        } else if (resultUpdates > 0) {
            resultUpdates--
        }
        last = progress
        panel.isVisible = (progress != null || resultUpdates > 0) && isAllowed()
        val parent = panel.parent as View
        panel.translationY = (getBottom() - (parent.height - parent.paddingBottom)).coerceAtMost(0).toFloat()
    }

    private fun show(progress: TitleIndexer.Progress) {
        val (step, done, total) = progress
        text.text = when (step) {
            Step.TITLES -> context.getString(R.string.work_titles, done, total, total - done)
            Step.EPISODES -> context.getString(R.string.work_episodes, done, total, total - done)
            Step.RATINGS -> context.getString(R.string.library_ratings)
        }
        bar.isVisible = total > 0
        bar.max = total
        bar.progress = done
    }

    private fun showResult(last: TitleIndexer.Progress) {
        bar.isVisible = false
        text.text = when {
            TitleIndexer.keyRefused -> context.getString(R.string.library_key_refused)
            TitleIndexer.hasFailed -> context.getString(R.string.work_failed)
            last.step == Step.EPISODES -> context.getString(R.string.work_episodes_done, last.total)
            else -> context.getString(R.string.work_done)
        }
    }

    companion object {
        private const val INTERVAL = 500L
        private const val RESULT_UPDATES = 12
    }
}
