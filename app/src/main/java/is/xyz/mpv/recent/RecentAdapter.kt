package `is`.xyz.mpv.recent

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.RecentItemBinding
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbCover
import `is`.xyz.mpv.xtream.CoverAdapter
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamViewHolder
import `is`.xyz.mpv.xtream.notifyChanges

/** Covers of movies, series, videos and channels. */
class RecentAdapter(
    private val onClick: (RecentItem) -> Unit,
    private val onLongClick: (RecentItem) -> Unit,
) : RecyclerView.Adapter<XtreamViewHolder<RecentItemBinding>>() {
    private var items = emptyList<RecentItem>()
    /** By the path of the video */
    private var covers = emptyMap<String, SmbCover>()

    /** Keeps the focus. */
    fun update(items: List<RecentItem>) {
        val old = this.items
        this.items = items
        notifyChanges(old, items) { it.id }
    }

    /** @param covers pictures of the folders that videos are in, by the path of the video */
    fun setCovers(covers: Map<String, SmbCover>) {
        if (covers == this.covers)
            return
        this.covers = covers
        updateState()
    }

    fun updateState() = notifyItemRangeChanged(0, items.size, Unit)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<RecentItemBinding> {
        val binding = RecentItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<RecentItemBinding>, position: Int) {
        val item = items[position]
        val context = holder.itemView.context
        val entry = when (item) {
            is RecentItem.Title -> item.progress
            is RecentItem.Video -> item.progress
            is RecentItem.Channel -> null
        }
        with (holder.binding) {
            when (item) {
                is RecentItem.Title -> {
                    name.text = item.item.name
                    source.setText(if (item.item.source == TitleSource.CDA) R.string.cda_title else R.string.source_online)
                    details.text = item.details.ifEmpty {
                        context.getString(if (item.item.kind == XtreamKind.MOVIES) R.string.recent_movie
                            else R.string.recent_series)
                    }
                }
                is RecentItem.Video -> {
                    name.text = item.name
                    source.setText(when (item.smb?.computer) {
                        SmbComputer.HOME -> R.string.menu_computer
                        SmbComputer.CLOUD -> R.string.source_cloud
                        null -> R.string.main_files
                    })
                    details.text = item.smb?.parent?.name.orEmpty()
                }
                is RecentItem.Channel -> {
                    name.text = item.channel.name
                    source.setText(R.string.tv_title)
                    details.setText(R.string.recent_channel)
                }
            }
            // of a series only one episode is done
            done.isVisible = entry?.done == true && !(item is RecentItem.Title && item.item.kind == XtreamKind.SERIES)
            progress.isVisible = entry != null && entry.position > 0 && entry.duration > 0
            if (entry != null && entry.duration > 0)
                progress.progress = (entry.position * progress.max / entry.duration).toInt()
            root.setOnClickListener { onClick(item) }
            root.setOnLongClickListener { onLongClick(item); true }
        }
        loadPicture(holder.binding, item)
    }

    private fun loadPicture(binding: RecentItemBinding, item: RecentItem) {
        val picture: Any = when (item) {
            is RecentItem.Title -> item.item.id to TitleStore.get(binding.root.context)[item.item]?.poster.orEmpty()
            is RecentItem.Video -> covers[item.path] ?: ""
            is RecentItem.Channel -> item.channel.logo
        }
        with (binding) {
            icon.setImageResource(when (item) {
                is RecentItem.Channel -> R.drawable.ic_main_tv
                else -> R.drawable.ic_list_play
            })
            // pictures cover it, a logo is transparent
            icon.isVisible = item !is RecentItem.Channel || picture == ""
            logo.isVisible = item is RecentItem.Channel
            // nothing new
            if (root.tag == item.id to picture)
                return
            root.tag = item.id to picture
            clear(binding)
            when (item) {
                is RecentItem.Title -> CoverAdapter.loadCover(cover, item.item, (picture as Pair<*, *>).second as String)
                is RecentItem.Video ->
                    if (picture is SmbCover)
                        // as a bitmap, so that a GIF doesn't move
                        Glide.with(cover).asBitmap().load(picture).centerCrop().into(cover)
                is RecentItem.Channel ->
                    if (picture != "")
                        Glide.with(logo).load(picture).error(R.drawable.ic_main_tv).fitCenter().into(logo)
            }
        }
    }

    private fun clear(binding: RecentItemBinding) {
        Glide.with(binding.cover).clear(binding.cover)
        Glide.with(binding.logo).clear(binding.logo)
    }

    override fun onViewRecycled(holder: XtreamViewHolder<RecentItemBinding>) {
        holder.binding.root.tag = null
        clear(holder.binding)
    }
}
