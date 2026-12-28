package `is`.xyz.mpv.xtream

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.databinding.XtreamCoverItemBinding
import `is`.xyz.mpv.databinding.XtreamEpisodeItemBinding

class XtreamViewHolder<B>(view: View, val binding: B) : RecyclerView.ViewHolder(view)

/** Row of buttons of which one is selected: folders or seasons. */
class ChipAdapter(private val onClick: (Int) -> Unit) : RecyclerView.Adapter<XtreamViewHolder<TextView>>() {
    private var names = emptyList<String>()
    var selected = -1
        private set

    fun set(names: List<String>, selected: Int) {
        this.names = names
        this.selected = selected
        notifyDataSetChanged()
    }

    fun select(position: Int) {
        val old = selected
        selected = position
        // a payload keeps the views, and with them the focus
        if (old in names.indices)
            notifyItemChanged(old, Unit)
        notifyItemChanged(position, Unit)
    }

    override fun getItemCount() = names.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<TextView> {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.xtream_chip_item, parent, false) as TextView
        return XtreamViewHolder(view, view).also { holder ->
            view.setOnClickListener {
                holder.bindingAdapterPosition.let { if (it != RecyclerView.NO_POSITION) onClick(it) }
            }
        }
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<TextView>, position: Int) {
        holder.binding.text = names[position]
        holder.binding.isSelected = position == selected
    }
}

/** Covers of movies or series. */
class CoverAdapter(
    private val onClick: (XtreamItem) -> Unit,
    private val onLongClick: (XtreamItem) -> Boolean,
    private val getUrl: (XtreamItem) -> XtreamUrl?,
) : RecyclerView.Adapter<XtreamViewHolder<XtreamCoverItemBinding>>() {
    private var items = emptyList<XtreamItem>()

    fun set(items: List<XtreamItem>) {
        this.items = items
        notifyDataSetChanged()
    }

    fun updateProgress() = notifyItemRangeChanged(0, items.size, Unit)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<XtreamCoverItemBinding> {
        val binding = XtreamCoverItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamCoverItemBinding>, position: Int,
        payloads: List<Any>) {
        if (payloads.isEmpty())
            onBindViewHolder(holder, position)
        else
            bindProgress(holder.binding, items[position])
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamCoverItemBinding>, position: Int) {
        val item = items[position]
        with (holder.binding) {
            name.text = item.name
            // seen while there is no picture
            placeholder.text = item.name
            Glide.with(cover).load(item.cover).centerCrop().into(cover)
            root.setOnClickListener { onClick(item) }
            root.setOnLongClickListener { onLongClick(item) }
        }
        bindProgress(holder.binding, item)
    }

    private fun bindProgress(binding: XtreamCoverItemBinding, item: XtreamItem) {
        val entry = getUrl(item)?.let { WatchProgress.get(binding.root.context, it.toString()) }
        binding.done.isVisible = entry?.done == true
        binding.progress.isVisible = entry != null && entry.position > 0 && entry.duration > 0
        if (entry != null && entry.duration > 0)
            binding.progress.progress = (entry.position * binding.progress.max / entry.duration).toInt()
    }

    override fun onViewRecycled(holder: XtreamViewHolder<XtreamCoverItemBinding>) {
        Glide.with(holder.binding.cover).clear(holder.binding.cover)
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

    fun updateProgress() = notifyItemRangeChanged(0, episodes.size, Unit)

    override fun getItemCount() = episodes.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<XtreamEpisodeItemBinding> {
        val binding = XtreamEpisodeItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamEpisodeItemBinding>, position: Int) {
        val episode = episodes[position]
        val context = holder.itemView.context
        val entry = WatchProgress.get(context, episode.url.toString())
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

/** Folders that can be checked. */
class FolderAdapter(private val onClick: (XtreamCategory) -> Unit) : RecyclerView.Adapter<XtreamViewHolder<TextView>>() {
    private var folders = emptyList<XtreamCategory>()
    private var checked = emptySet<String>()

    fun set(folders: List<XtreamCategory>, checked: Set<String>) {
        this.folders = folders
        this.checked = checked
        notifyDataSetChanged()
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
            setOnClickListener { onClick(folder) }
        }
    }
}
