package `is`.xyz.mpv.recent

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cover.CustomCovers
import `is`.xyz.mpv.databinding.RecentItemBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.Showcase
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbCover
import `is`.xyz.mpv.xtream.CoverAdapter
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamViewHolder
import `is`.xyz.mpv.xtream.notifyChanges

/** Covers of movies, series and videos. */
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
        // a panel above the covers shows this then
        val isNew = AppLook.isNew(parent.context)
        if (isNew)
            AppLook.setUpCover(binding.root)
        binding.name.isVisible = !isNew
        binding.details.isVisible = !isNew
        binding.placeholder.isVisible = isNew
        // it would dim the name behind it
        if (isNew)
            binding.cover.background = null
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<RecentItemBinding>, position: Int) {
        val item = items[position]
        val context = holder.itemView.context
        val entry = when (item) {
            is RecentItem.Title -> item.progress
            // of a series only one episode was watched
            is RecentItem.Video -> item.progress.takeIf { item.series == null }
        }
        with (holder.binding) {
            when (item) {
                is RecentItem.Title -> {
                    name.text = item.item.name
                    source.setText(if (item.item.source == TitleSource.CDA) R.string.cda_title else R.string.source_online)
                    details.setText(if (item.item.kind == XtreamKind.MOVIES) R.string.recent_movie
                        else R.string.recent_series)
                }
                is RecentItem.Video -> {
                    name.text = item.name
                    source.setText(when (item.smb?.computer) {
                        SmbComputer.HOME -> R.string.menu_computer
                        SmbComputer.CLOUD -> R.string.source_cloud
                        null -> R.string.main_files
                    })
                    details.text = if (item.series != null) context.getString(R.string.recent_series)
                        else item.smb?.parent?.name.orEmpty()
                }
            }
            placeholder.text = name.text
            done.isVisible = entry?.done == true
            progress.isVisible = entry != null && entry.position > 0 && entry.duration > 0
            if (entry != null && entry.duration > 0)
                progress.progress = (entry.position * progress.max / entry.duration).toInt()
            root.setOnClickListener { onClick(item) }
            root.setOnLongClickListener { onLongClick(item); true }
        }
        loadPicture(holder.binding, item)
        Showcase.bind(holder.itemView, when (item) {
            is RecentItem.Title -> Showcase.Subject.Title(item.item)
            is RecentItem.Video -> Showcase.Subject.Other(item.name, describe(holder.binding, entry), getCover(context, item))
        })
    }

    /** What the panel shows below the name */
    private fun describe(binding: RecentItemBinding, entry: WatchProgress.Entry?) = listOfNotNull(
        binding.source.text, binding.details.text,
        entry?.takeIf { it.position > 0 && it.duration > 0 }?.let { WatchProgress.format(binding.root.context, it) },
    ).filter { it.isNotEmpty() }.joinToString("   ")

    private fun loadPicture(binding: RecentItemBinding, item: RecentItem) {
        val context = binding.root.context
        val picture: Any = when (item) {
            is RecentItem.Title -> Triple(item.item.id, TitleStore.get(context)[item.item]?.poster.orEmpty(),
                CustomCovers.get(context, item.item))
            is RecentItem.Video -> getCover(context, item) ?: ""
        }
        with (binding) {
            // nothing new
            if (root.tag == item.id to picture)
                return
            root.tag = item.id to picture
            clear(binding)
            when (item) {
                is RecentItem.Title -> CoverAdapter.loadCover(cover, item.item, (picture as Triple<*, *, *>).second as String)
                is RecentItem.Video ->
                    if (picture != "")
                        // as a bitmap, so that a GIF doesn't move
                        Glide.with(cover).asBitmap().load(picture).centerCrop().into(cover)
            }
        }
    }

    private fun getCover(context: Context, item: RecentItem.Video): Any? =
        item.smb?.let { CustomCovers.getNearest(context, it) } ?: covers[item.path]

    private fun clear(binding: RecentItemBinding) = Glide.with(binding.cover).clear(binding.cover)

    override fun onViewRecycled(holder: XtreamViewHolder<RecentItemBinding>) {
        holder.binding.root.tag = null
        clear(holder.binding)
    }
}
