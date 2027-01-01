package `is`.xyz.mpv.tv

import android.content.Context
import android.os.Bundle
import android.text.format.DateFormat
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.core.view.children
import androidx.core.view.doOnLayout
import androidx.core.view.updateLayoutParams
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.DialogTvArchiveBinding
import `is`.xyz.mpv.databinding.TvArchiveItemBinding
import `is`.xyz.mpv.databinding.TvDayItemBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lets the user choose something that was on earlier. Left and right go through the days.
 * @param current what is being watched from the archive, null if nothing is
 */
internal class TvArchiveDialog(context: Context, private val channel: TvChannel, private val current: TvProgramme?,
    private val onPicked: (TvProgramme) -> Unit) : AppCompatDialog(context, R.style.SidePanel) {
    private class Day(val start: Long, val programmes: List<TvProgramme>)

    private val binding = DialogTvArchiveBinding.inflate(layoutInflater)
    private val adapter = Adapter()
    private var days = emptyList<Day>()
    private var selected = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // doesn't fit on a phone that is held upright
        binding.panel.updateLayoutParams { width = minOf(width, context.resources.displayMetrics.widthPixels) }
        Utils.handleInsetsAsPadding(binding.panel)
        with (binding) {
            outside.setOnClickListener { dismiss() }
            TvChannelAdapter.showChannelLogo(logo, logoText, channel)
            channelName.text = channel.name
            list.layoutManager = FocusLinearLayoutManager(context)
            list.adapter = adapter
            list.itemAnimator = null
        }
    }

    /** @param programmes sorted, not empty */
    fun show(programmes: List<TvProgramme>) {
        binding.loading.isVisible = false
        days = programmes.groupBy { TvArchiveGuide.getDay(it.start) }
            // what was on last is most likely to be of interest
            .map { (start, list) -> Day(start, list.reversed()) }.sortedByDescending { it.start }
        binding.days.removeAllViews()
        for ((i, day) in days.withIndex()) {
            val view = TvDayItemBinding.inflate(layoutInflater, binding.days, true).root
            view.text = formatDay(context, day.start)
            view.setOnClickListener { select(i) }
        }
        select(days.indexOfFirst { day -> current != null && current in day.programmes }.coerceAtLeast(0))
    }

    private fun select(index: Int) {
        val day = days.getOrNull(index) ?: return
        selected = index
        for ((i, view) in binding.days.children.withIndex())
            view.isSelected = i == index
        binding.days.doOnLayout {
            val view = binding.days.getChildAt(index) ?: return@doOnLayout
            binding.dayScroll.smoothScrollTo(view.left - (binding.dayScroll.width - view.width) / 2, 0)
        }
        // stays on the list, so that the focus doesn't get lost in between
        binding.list.isFocusable = true
        binding.list.requestFocus()
        adapter.set(day.programmes)
        val position = day.programmes.indexOf(current).coerceAtLeast(0)
        binding.list.scrollToPosition(position)
        binding.list.doOnLayout {
            binding.list.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            binding.list.isFocusable = false
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val by = when (event.keyCode) {
            // the newest day comes first
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN)
            select(selected + by)
        return true
    }

    private inner class Adapter : RecyclerView.Adapter<TvViewHolder<TvArchiveItemBinding>>() {
        private var programmes = emptyList<TvProgramme>()

        fun set(programmes: List<TvProgramme>) {
            this.programmes = programmes
            notifyDataSetChanged()
        }

        override fun getItemCount() = programmes.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TvViewHolder<TvArchiveItemBinding> {
            val binding = TvArchiveItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            val holder = TvViewHolder(binding, binding.root)
            binding.root.setOnClickListener {
                val programme = programmes.getOrNull(holder.bindingAdapterPosition) ?: return@setOnClickListener
                dismiss()
                onPicked(programme)
            }
            binding.root.setOnFocusChangeListener { _, hasFocus -> showDescription(binding, hasFocus) }
            return holder
        }

        override fun onBindViewHolder(holder: TvViewHolder<TvArchiveItemBinding>, position: Int) {
            val programme = programmes[position]
            with (holder.binding) {
                time.text = DateFormat.getTimeFormat(context).format(Date(programme.start))
                title.text = programme.title.ifEmpty { channel.name }
                description.text = programme.description
                length.text = if (programme.end > System.currentTimeMillis()) context.getString(R.string.tv_archive_running)
                    else formatLength(context, programme.end - programme.start)
                root.isSelected = programme == current
                showDescription(this, root.isFocused)
            }
        }

        private fun showDescription(binding: TvArchiveItemBinding, isFocused: Boolean) {
            binding.description.isVisible = isFocused && binding.description.text.isNotEmpty()
        }
    }

    companion object {
        /** @param time any time of this day */
        fun formatDay(context: Context, time: Long): String {
            val now = System.currentTimeMillis()
            val today = TvArchiveGuide.getDay(now)
            return when (TvArchiveGuide.getDay(time)) {
                today -> context.getString(R.string.tv_today)
                TvArchiveGuide.getDay(today - 1) -> context.getString(R.string.tv_yesterday)
                else -> {
                    val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM")
                    SimpleDateFormat(pattern, Locale.getDefault()).format(Date(time))
                }
            }
        }

        private fun formatLength(context: Context, length: Long): String {
            val minutes = (length + 30_000) / 60_000
            return if (minutes < 60) context.getString(R.string.tv_minutes, minutes)
                else context.getString(R.string.tv_hours, minutes / 60, minutes % 60)
        }
    }
}
