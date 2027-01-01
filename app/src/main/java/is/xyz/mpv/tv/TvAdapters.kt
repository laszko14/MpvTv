package `is`.xyz.mpv.tv

import android.text.format.DateFormat
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.TvChannelItemBinding
import `is`.xyz.mpv.databinding.TvDrawerItemBinding
import `is`.xyz.mpv.databinding.TvGuideRowBinding
import `is`.xyz.mpv.look.PhoneLook
import java.util.Date

class TvViewHolder<T>(val binding: T, view: View) : RecyclerView.ViewHolder(view)

private fun showLogo(image: ImageView, name: TextView, channel: TvChannel) {
    // visible behind the logo until that is loaded
    name.text = channel.name
    name.isVisible = true
    if (channel.logo.isEmpty())
        Glide.with(image).clear(image)
    else
        Glide.with(image).load(channel.logo).fitCenter().into(HidingTarget(image, name))
}

/** Hides the text that stands in for a picture once that is there */
private class HidingTarget(image: ImageView, private val placeholder: View) :
    com.bumptech.glide.request.target.DrawableImageViewTarget(image) {
    override fun setResource(resource: android.graphics.drawable.Drawable?) {
        super.setResource(resource)
        if (resource != null)
            placeholder.isVisible = false
    }
}

/**
 * Channels with their programmes next to each other.
 * @param isPhone whether there is only room for what is on now
 */
internal class TvGuideAdapter(private val host: Host, private val isPhone: Boolean = false) : RecyclerView.Adapter<TvViewHolder<TvGuideRowBinding>>() {
    interface Host {
        val window: TvGuideWindow
        /** @return null while loading */
        fun getProgrammes(channel: TvChannel): List<TvProgramme>?
        /** What to show if there are none */
        val guidePlaceholder: String
        fun onFocus(position: Int)
        fun onClick(position: Int)
        fun onLongClick(position: Int)
        /** @return whether the key was used */
        fun onKey(keyCode: Int, event: KeyEvent): Boolean
    }

    var channels = emptyList<TvChannel>()
        private set
    private var favorites = emptySet<String>()
    private var playing: String? = null

    private var recycler: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        recycler = recyclerView
    }

    /** The one that the focus is on or was on last */
    var current = 0
        private set

    /** Whether the current channel is being moved */
    var isHeld = false
        private set

    fun hold(held: Boolean) {
        isHeld = held
        update()
    }

    /** Moves the current channel by one place. */
    fun move(down: Boolean): Boolean {
        val from = current
        val to = if (down) from + 1 else from - 1
        if (from !in channels.indices || to !in channels.indices)
            return false
        channels = channels.toMutableList().apply { add(to, removeAt(from)) }
        current = to
        notifyItemMoved(from, to)
        update()
        return true
    }

    fun set(channels: List<TvChannel>, current: Int, favorites: Collection<String>) {
        this.channels = channels
        this.current = current
        this.favorites = favorites.toSet()
        notifyDataSetChanged()
    }

    fun select(position: Int) {
        current = position
        update()
    }

    fun updateFavorites(favorites: Collection<String>) {
        this.favorites = favorites.toSet()
        update()
    }

    /** @param key of the channel that is being played */
    fun updatePlaying(key: String?) {
        playing = key
        update()
    }

    /** The guide or what is selected in it has changed. */
    fun update() = notifyItemRangeChanged(0, channels.size, Unit)

    override fun getItemCount() = channels.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TvViewHolder<TvGuideRowBinding> {
        val inflater = LayoutInflater.from(parent.context)
        val binding = TvGuideRowBinding.bind(inflater.inflate(
            if (isPhone) R.layout.tv_guide_row_phone else R.layout.tv_guide_row, parent, false))
        val holder = TvViewHolder(binding, binding.root)
        with (binding.root) {
            setOnClickListener { host.onClick(holder.bindingAdapterPosition) }
            setOnLongClickListener { host.onLongClick(holder.bindingAdapterPosition); true }
            setOnKeyListener { _, keyCode, event -> host.onKey(keyCode, event) }
            setOnFocusChangeListener { _, hasFocus ->
                val position = holder.bindingAdapterPosition
                if (hasFocus && position != RecyclerView.NO_POSITION) {
                    val old = current
                    current = position
                    // the focus can move during a layout, when changes can't be announced
                    if (old != position)
                        (recycler?.findViewHolderForAdapterPosition(old) as? TvViewHolder<*>)
                            ?.let { (it.binding as TvGuideRowBinding).strip.isCurrent = false }
                    host.onFocus(position)
                }
                binding.strip.hasCursor = hasFocus
                binding.strip.isCurrent = position == current
            }
        }
        return holder
    }

    override fun onBindViewHolder(holder: TvViewHolder<TvGuideRowBinding>, position: Int) {
        val channel = channels[position]
        with (holder.binding) {
            name.text = channel.name
            showLogo(logo, logoText, channel)
        }
        bindState(holder, position)
    }

    override fun onBindViewHolder(holder: TvViewHolder<TvGuideRowBinding>, position: Int, payloads: List<Any>) {
        if (payloads.isEmpty())
            onBindViewHolder(holder, position)
        else
            bindState(holder, position)
    }

    private fun bindState(holder: TvViewHolder<TvGuideRowBinding>, position: Int) {
        val channel = channels[position]
        with (holder.binding) {
            number.text = (position + 1).toString()
            root.isActivated = isHeld && position == current
            favorite.isVisible = channel.key in favorites
            archive.isVisible = channel.archive != null
            playing.visibility =
                if (channel.key == this@TvGuideAdapter.playing) View.VISIBLE else View.INVISIBLE
            strip.isCurrent = position == current
            strip.hasCursor = root.hasFocus()
            val programmes = host.getProgrammes(channel)
            if (isPhone) {
                root.isSelected = position == current
                bindNow(root, programmes)
            }
            strip.set(host.window, programmes.orEmpty(), if (programmes == null) "" else host.guidePlaceholder)
        }
    }

    private fun bindNow(row: View, programmes: List<TvProgramme>?) {
        val now = System.currentTimeMillis()
        val programme = TvGuideWindow.cellAt(programmes.orEmpty(), now)
        val isKnown = programme.title.isNotEmpty()
        row.findViewById<TextView>(R.id.nowTitle).text =
            if (isKnown) programme.title else if (programmes == null) "" else host.guidePlaceholder
        val progress = row.findViewById<ProgressBar>(R.id.nowProgress)
        progress.isVisible = isKnown
        progress.progress = TvChannelAdapter.getProgress(programme, now, progress.max)
        val end = row.findViewById<TextView>(R.id.nowEnd)
        end.isVisible = isKnown
        if (isKnown)
            end.text = row.context.getString(R.string.tv_until,
                DateFormat.getTimeFormat(row.context).format(Date(programme.end)))
    }

    override fun onViewRecycled(holder: TvViewHolder<TvGuideRowBinding>) {
        Glide.with(holder.binding.logo).clear(holder.binding.logo)
    }
}

/** Channels with what is on now, shown over the picture. */
internal class TvChannelAdapter(
    private val getProgrammes: (TvChannel) -> List<TvProgramme>?,
    private val onFocus: (Int) -> Unit,
    private val onClick: (Int) -> Unit,
    private val onKey: (keyCode: Int, event: KeyEvent) -> Boolean,
) : RecyclerView.Adapter<TvViewHolder<TvChannelItemBinding>>() {
    private var channels = emptyList<TvChannel>()
    private var numbers: List<Int>? = null
    private var groups: List<String>? = null

    /**
     * @param numbers of the channels, null to count them
     * @param groups names to show next to the channels
     */
    fun set(channels: List<TvChannel>, numbers: List<Int>? = null, groups: List<String>? = null) {
        this.channels = channels
        this.numbers = numbers
        this.groups = groups
        notifyDataSetChanged()
    }

    fun update() = notifyItemRangeChanged(0, channels.size, Unit)

    override fun getItemCount() = channels.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TvViewHolder<TvChannelItemBinding> {
        val binding = TvChannelItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val holder = TvViewHolder(binding, binding.root)
        // the name of the channel needs the room more
        if (PhoneLook.isActive(parent.context))
            binding.group.maxWidth = Utils.convertDp(parent.context, 110f)
        binding.root.setOnClickListener { onClick(holder.bindingAdapterPosition) }
        binding.root.setOnKeyListener { _, keyCode, event -> onKey(keyCode, event) }
        binding.root.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus)
                onFocus(holder.bindingAdapterPosition)
        }
        return holder
    }

    override fun onBindViewHolder(holder: TvViewHolder<TvChannelItemBinding>, position: Int) {
        val channel = channels[position]
        with (holder.binding) {
            number.text = (numbers?.get(position) ?: (position + 1)).toString()
            name.text = channel.name
            group.isVisible = groups != null
            group.text = groups?.get(position)
            showLogo(logo, logoText, channel)
        }
        bindProgramme(holder, channel)
    }

    override fun onBindViewHolder(holder: TvViewHolder<TvChannelItemBinding>, position: Int, payloads: List<Any>) {
        if (payloads.isEmpty())
            onBindViewHolder(holder, position)
        else
            bindProgramme(holder, channels[position])
    }

    private fun bindProgramme(holder: TvViewHolder<TvChannelItemBinding>, channel: TvChannel) {
        val now = System.currentTimeMillis()
        val programme = TvGuideWindow.cellAt(getProgrammes(channel).orEmpty(), now)
        with (holder.binding) {
            programmeTitle.text = programme.title
            progress.isVisible = programme.title.isNotEmpty()
            progress.progress = getProgress(programme, now, progress.max)
        }
    }

    override fun onViewRecycled(holder: TvViewHolder<TvChannelItemBinding>) {
        Glide.with(holder.binding.logo).clear(holder.binding.logo)
    }

    companion object {
        fun getProgress(programme: TvProgramme, now: Long, max: Int): Int {
            if (programme.title.isEmpty() || now <= programme.start)
                return 0
            return ((now - programme.start) * max / (programme.end - programme.start)).toInt()
        }

        /** Same as in the lists, for use elsewhere */
        fun showChannelLogo(image: ImageView, name: TextView, channel: TvChannel) = showLogo(image, name, channel)
    }
}

/** Lists of channels, the groups of the one that is open, and what can be done with them. */
internal class TvDrawerAdapter(private val onKey: (keyCode: Int, event: KeyEvent) -> Boolean) :
    RecyclerView.Adapter<TvViewHolder<TvDrawerItemBinding>>() {
    /**
     * @param isOpen for lists, whether their groups are shown, null for anything else
     * @param icon null for lists and groups
     */
    class Row(val label: String, val isOpen: Boolean? = null, val icon: Int? = null,
        val isSelected: Boolean = false, val onClick: () -> Unit)

    var rows = emptyList<Row>()
        private set

    fun set(rows: List<Row>) {
        val hasSameShape = rows.map { it.label } == this.rows.map { it.label }
        this.rows = rows
        // otherwise this would lose the focus
        if (hasSameShape)
            notifyItemRangeChanged(0, rows.size, Unit)
        else
            notifyDataSetChanged()
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TvViewHolder<TvDrawerItemBinding> {
        val binding = TvDrawerItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val holder = TvViewHolder(binding, binding.root)
        binding.root.setOnClickListener { rows.getOrNull(holder.bindingAdapterPosition)?.onClick?.invoke() }
        binding.root.setOnKeyListener { _, keyCode, event -> onKey(keyCode, event) }
        return holder
    }

    override fun onBindViewHolder(holder: TvViewHolder<TvDrawerItemBinding>, position: Int) {
        val row = rows[position]
        val isGroup = row.isOpen == null && row.icon == null
        with (holder.binding) {
            label.text = row.label
            root.isSelected = row.isSelected
            icon.isVisible = row.icon != null
            row.icon?.let { icon.setImageResource(it) }
            arrow.isVisible = row.isOpen != null
            arrow.rotation = if (row.isOpen == true) -90f else 90f
            label.setTypeface(null, if (row.isOpen != null) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            val density = root.resources.displayMetrics.density
            root.setPaddingRelative(((if (isGroup) 24 else 12) * density).toInt(), 0, (12 * density).toInt(), 0)
        }
    }
}
