package `is`.xyz.mpv.xtream

import android.content.Context
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cover.CustomCovers
import `is`.xyz.mpv.databinding.XtreamCoverItemBinding
import `is`.xyz.mpv.databinding.XtreamEpisodeItemBinding
import `is`.xyz.mpv.databinding.XtreamShelfItemBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.Showcase
import java.util.Locale

class XtreamViewHolder<B>(view: View, val binding: B) : RecyclerView.ViewHolder(view)

/** Tells an adapter what is different, so that the focus stays where it is. */
fun <T> RecyclerView.Adapter<*>.notifyChanges(old: List<T>, new: List<T>, id: (T) -> Any) {
    DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize() = old.size
        override fun getNewListSize() = new.size
        override fun areItemsTheSame(a: Int, b: Int) = id(old[a]) == id(new[b])
        // everything is updated below
        override fun areContentsTheSame(a: Int, b: Int) = true
    }).dispatchUpdatesTo(this)
    notifyItemRangeChanged(0, new.size, Unit)
}

/**
 * Row of buttons of which one is selected: genres or seasons.
 * @param onLongClick returns whether there is something to do for this one
 */
class ChipAdapter(
    private val onLongClick: (Int) -> Boolean = { false },
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<XtreamViewHolder<TextView>>() {
    private var names = emptyList<String>()
    /** Positions of those shown in green, seasons that were watched */
    private var done = emptySet<Int>()
    var selected = -1
        private set

    fun set(names: List<String>, selected: Int) {
        this.names = names
        this.selected = selected
        notifyDataSetChanged()
    }

    /** Like [set] but keeps the focus. */
    fun update(names: List<String>, selected: Int) {
        val old = this.names
        this.names = names
        this.selected = selected
        notifyChanges(old, names) { it }
    }

    fun setDone(positions: Set<Int>) {
        if (done == positions)
            return
        done = positions
        // see below
        notifyItemRangeChanged(0, names.size, Unit)
    }

    /** @param position -1 for none */
    fun select(position: Int) {
        val old = selected
        selected = position
        // a payload keeps the views, and with them the focus
        for (changed in setOf(old, position)) {
            if (changed in names.indices)
                notifyItemChanged(changed, Unit)
        }
    }

    override fun getItemCount() = names.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<TextView> {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.xtream_chip_item, parent, false) as TextView
        return XtreamViewHolder(view, view).also { holder ->
            view.setOnClickListener {
                holder.bindingAdapterPosition.let { if (it != RecyclerView.NO_POSITION) onClick(it) }
            }
            view.setOnLongClickListener {
                holder.bindingAdapterPosition.let { it != RecyclerView.NO_POSITION && onLongClick(it) }
            }
        }
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<TextView>, position: Int) {
        holder.binding.text = names[position]
        holder.binding.isSelected = position == selected
        holder.binding.isActivated = position in done
    }
}

/**
 * Covers of movies or series.
 * @param width of an item in pixels, null to fill the space
 * @param showSource whether to tell where the titles are from
 * @param isCompact whether there is nothing below the covers, because a panel above them shows it
 * @param onFocus called with the item that got the focus, or null when it lost it
 */
class CoverAdapter(
    private val width: Int?,
    private val onClick: (XtreamItem) -> Unit,
    private val onLongClick: (XtreamItem) -> Unit,
    private val getUrl: (XtreamItem) -> String?,
    var showSource: Boolean = false,
    private val isCompact: Boolean = false,
    private val onFocus: ((View?) -> Unit)? = null,
) : RecyclerView.Adapter<XtreamViewHolder<XtreamCoverItemBinding>>() {
    private var items = emptyList<XtreamItem>()

    fun set(items: List<XtreamItem>) {
        this.items = items
        notifyDataSetChanged()
    }

    /** Like [set] but keeps the focus. Only for short lists. */
    fun update(items: List<XtreamItem>) {
        val old = this.items
        this.items = items
        // a movie and a series of the account can have the same ID
        notifyChanges(old, items) { it.kind to it.id }
    }

    /** Shows what has become known about the titles, and how much of them was watched. */
    fun updateState() = notifyItemRangeChanged(0, items.size, Unit)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<XtreamCoverItemBinding> {
        val binding = XtreamCoverItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        width?.let { binding.root.layoutParams.width = it }
        setUp(binding, isCompact)
        onFocus?.let {
            binding.root.setOnFocusChangeListener { view, hasFocus -> it(if (hasFocus) view else null) }
        }
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamCoverItemBinding>, position: Int,
        payloads: List<Any>) {
        if (payloads.isEmpty())
            onBindViewHolder(holder, position)
        else
            bindState(holder.binding, items[position])
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamCoverItemBinding>, position: Int) {
        holder.binding.cover.tag = null
        bindState(holder.binding, items[position])
    }

    private fun loadCover(binding: XtreamCoverItemBinding, item: XtreamItem) {
        val poster = TitleStore.get(binding.root.context)[item]?.poster.orEmpty()
        val tag = Triple(poster, item.isCorrected, CustomCovers.get(binding.root.context, item))
        // nothing new
        if (binding.cover.tag == tag)
            return
        binding.cover.tag = tag
        loadCover(binding.cover, item, poster)
    }

    private fun bindState(binding: XtreamCoverItemBinding, item: XtreamItem) {
        with (binding) {
            // the user can change the name
            name.text = item.name
            // seen while there is no picture
            placeholder.text = item.name
            root.setOnClickListener { onClick(item) }
            root.setOnLongClickListener { onLongClick(item); true }
        }
        Showcase.bind(binding.root, Showcase.Subject.Title(item))
        binding.source.isVisible = showSource
        binding.source.setText(item.source.label)
        val info = TitleStore.get(binding.root.context)[item]
        // the one from the provider may be missing
        loadCover(binding, item)
        val year = if (item.year != 0) item.year else info?.year ?: 0
        binding.year.isVisible = year != 0
        binding.year.text = year.toString()
        binding.rating.isInvisible = info == null || info.rating == 0f
        binding.rating.text = formatRating(info?.rating ?: 0f)
        val entry = getUrl(item)?.let { WatchProgress.get(binding.root.context, it) }
        binding.done.isVisible = entry?.done == true
        binding.progress.isVisible = entry != null && entry.position > 0 && entry.duration > 0
        if (entry != null && entry.duration > 0)
            binding.progress.progress = (entry.position * binding.progress.max / entry.duration).toInt()
        AppLook.setLabel(binding.label, item.name, binding.progress.isVisible)
    }

    override fun onViewRecycled(holder: XtreamViewHolder<XtreamCoverItemBinding>) {
        Glide.with(holder.binding.cover).clear(holder.binding.cover)
    }

    companion object {
        /** Hides what isn't needed in the look of the app. */
        fun setUp(binding: XtreamCoverItemBinding, isCompact: Boolean) {
            val isNew = AppLook.isNew(binding.root.context)
            if (isNew)
                AppLook.setUpCover(binding.root)
            // it's on the cover then
            binding.name.isVisible = !isNew
            binding.placeholder.isVisible = !isNew
            binding.facts.isVisible = !isCompact
        }

        fun formatRating(rating: Float) = String.format(Locale.getDefault(), "%.1f", rating)

        /** What the user has chosen comes first. @param poster path at TMDB, used if the provider has no usable cover or the user has corrected the title */
        fun loadCover(view: ImageView, item: XtreamItem, poster: String) {
            val request = Glide.with(view)
            CustomCovers.get(view.context, item)?.let {
                request.load(it).centerCrop().into(view)
                return
            }
            val url = if (poster.isEmpty()) null else TmdbClient.getPosterUrl(poster)
            // the provider can have the cover of a wrong title
            val urls = if (item.isCorrected) listOfNotNull(url, item.cover) else listOfNotNull(item.cover, url)
            if (urls.size < 2)
                request.load(urls.firstOrNull()).centerCrop().into(view)
            else
                request.load(urls[0]).centerCrop().error(request.load(urls[1]).centerCrop()).into(view)
        }
    }
}

/** List of shelves that shows the whole shelf with its title when a cover gets the focus. */
class ShelfLayoutManager(context: Context) :
    FocusLinearLayoutManager(context, alignTop = AppLook.isNew(context)) {
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect,
        immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        rect.set(0, 0, child.width, child.height)
        return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
    }
}

/** @param id stays the same when the contents change */
class Shelf(val id: Any, val title: String, val items: List<XtreamItem>)

/**
 * Titled rows of covers.
 * @param isCompact see [CoverAdapter]
 */
class ShelfAdapter(
    private val onClick: (XtreamItem) -> Unit,
    private val onLongClick: (XtreamItem) -> Unit,
    private val getUrl: (XtreamItem) -> String?,
    private val isCompact: Boolean = false,
) : RecyclerView.Adapter<XtreamViewHolder<XtreamShelfItemBinding>>() {
    private var shelves = emptyList<Shelf>()
    /** Only for measuring, see [updateHeight] */
    private var sample: XtreamCoverItemBinding? = null
    private val coverPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 20) }

    fun update(shelves: List<Shelf>) {
        val old = this.shelves
        this.shelves = shelves
        notifyChanges(old, shelves) { it.id }
    }

    fun updateState() = notifyItemRangeChanged(0, shelves.size, Unit)

    override fun getItemCount() = shelves.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<XtreamShelfItemBinding> {
        val binding = XtreamShelfItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val context = parent.context
        if (AppLook.isNew(context)) {
            AppLook.allowOverflow(binding.root)
            AppLook.allowOverflow(binding.list)
            // the focused cover is larger
            binding.title.updatePadding(bottom = context.resources.getDimensionPixelSize(R.dimen.new_shelf_gap))
        }
        with (binding.list) {
            layoutManager = FocusLinearLayoutManager(context, LinearLayoutManager.HORIZONTAL)
            setRecycledViewPool(coverPool)
            adapter = CoverAdapter(resources.getDimensionPixelSize(R.dimen.shelf_cover_width),
                onClick, onLongClick, getUrl, isCompact = isCompact)
        }
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamShelfItemBinding>, position: Int,
        payloads: List<Any>) {
        if (payloads.isEmpty())
            onBindViewHolder(holder, position)
        else
            (holder.binding.list.adapter as CoverAdapter).update(shelves[position].items)
        updateHeight(holder.binding.list, shelves[position].items)
    }

    /**
     * Makes room for the longest name on the shelf. The list itself only knows the items that are in view,
     * so it would cut off longer names further right.
     */
    private fun updateHeight(list: RecyclerView, items: List<XtreamItem>) {
        val sample = sample ?: XtreamCoverItemBinding.inflate(LayoutInflater.from(list.context), list, false)
            .also {
                CoverAdapter.setUp(it, isCompact)
                sample = it
            }
        val nameParams = sample.name.layoutParams as ViewGroup.MarginLayoutParams
        val width = list.resources.getDimensionPixelSize(R.dimen.shelf_cover_width)
        val nameWidth = View.MeasureSpec.makeMeasureSpec(
            width - nameParams.leftMargin - nameParams.rightMargin, View.MeasureSpec.EXACTLY)
        val longest = items.maxByOrNull {
            sample.name.text = it.name
            sample.name.measure(nameWidth, View.MeasureSpec.UNSPECIFIED)
            sample.name.measuredHeight
        } ?: return
        sample.name.text = longest.name
        sample.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.UNSPECIFIED)
        val height = sample.root.measuredHeight +
                (sample.root.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        if (list.minimumHeight != height)
            list.minimumHeight = height
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamShelfItemBinding>, position: Int) {
        holder.binding.title.text = shelves[position].title
        (holder.binding.list.adapter as CoverAdapter).set(shelves[position].items)
        holder.binding.list.scrollToPosition(0)
    }
}

class EpisodeAdapter(
    private val onClick: (XtreamEpisode) -> Unit,
    private val onLongClick: (XtreamEpisode) -> Unit,
) : RecyclerView.Adapter<XtreamViewHolder<XtreamEpisodeItemBinding>>() {
    private var episodes = emptyList<XtreamEpisode>()

    fun set(episodes: List<XtreamEpisode>) {
        this.episodes = episodes
        notifyDataSetChanged()
    }

    /** Shows other names for the same episodes. */
    fun updateNames(episodes: List<XtreamEpisode>) {
        this.episodes = episodes
        updateProgress()
    }

    fun updateProgress() = notifyItemRangeChanged(0, episodes.size, Unit)

    override fun getItemCount() = episodes.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<XtreamEpisodeItemBinding> {
        val binding = XtreamEpisodeItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamEpisodeItemBinding>, position: Int) {
        val episode = episodes[position]
        val context = holder.itemView.context
        val entry = WatchProgress.get(context, episode.url)
        val partial = entry != null && entry.position > 0 && entry.duration > 0
        with (holder.binding) {
            name.text = context.getString(R.string.xtream_episode_name, episode.number, episode.title)
            done.isVisible = entry?.done == true
            icon.isVisible = !done.isVisible
            duration.isVisible = !partial && episode.duration > 0
            duration.text = WatchProgress.formatDuration(context, episode.duration)
            progress.isVisible = partial
            if (entry != null && partial) {
                progressText.text = WatchProgress.format(context, entry)
                progressBar.progress = (entry.position * progressBar.max / entry.duration).toInt()
            }
            root.setOnClickListener { onClick(episode) }
            root.setOnLongClickListener { onLongClick(episode); true }
        }
    }
}

/**
 * Folders that can be checked.
 * @param onLongClick null if there is nothing else to do
 * @param isCheckable false for a list in which they are only opened
 */
class FolderAdapter(
    private val onLongClick: ((XtreamCategory) -> Unit)? = null,
    /** Another icon at the end, 0 for none */
    private val getIcon: (XtreamCategory) -> Int = { 0 },
    private val isCheckable: Boolean = true,
    private val onClick: (XtreamCategory) -> Unit,
) : RecyclerView.Adapter<XtreamViewHolder<TextView>>() {
    var folders = emptyList<XtreamCategory>()
        private set
    private var checked = emptySet<String>()

    fun set(folders: List<XtreamCategory>, checked: Set<String>) {
        this.folders = folders
        this.checked = checked
        notifyDataSetChanged()
    }

    /** Shows other names for the same folders. */
    fun updateNames(folders: List<XtreamCategory>) {
        this.folders = folders
        notifyItemRangeChanged(0, folders.size, Unit)
    }

    fun updateChecked(checked: Set<String>) {
        this.checked = checked
        notifyItemRangeChanged(0, folders.size, Unit)
    }

    override fun getItemCount() = folders.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<TextView> {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.xtream_folder_item, parent, false) as TextView
        return XtreamViewHolder(view, view)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<TextView>, position: Int) {
        val folder = folders[position]
        with (holder.binding) {
            text = folder.name
            isSelected = folder.id in checked
            setCompoundDrawablesRelativeWithIntrinsicBounds(if (isCheckable) R.drawable.ic_folder_check else 0, 0, getIcon(folder), 0)
            setOnClickListener { onClick(folder) }
            onLongClick?.let { setOnLongClickListener { _ -> it(folder); true } }
        }
    }
}
