package `is`.xyz.mpv.smb

import android.content.Context
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cover.CustomCovers
import `is`.xyz.mpv.databinding.SmbTileItemBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.Showcase
import `is`.xyz.mpv.xtream.XtreamViewHolder
import `is`.xyz.mpv.xtream.notifyChanges

/**
 * Tiles with folders and videos on the main screen.
 * @param showSource whether to tell which computer they are on
 * @param onFocus called with the tile that got the focus, or null when it lost it
 */
class SmbTileAdapter(
    private val onClick: (SmbPath) -> Unit,
    private val onLongClick: (SmbPath) -> Unit,
    private val showSource: Boolean = false,
    private val onFocus: ((View?) -> Unit)? = null,
) : RecyclerView.Adapter<XtreamViewHolder<SmbTileItemBinding>>() {
    private var items = emptyList<SmbPath>()
    private var covers = emptyMap<SmbPath, SmbCover>()
    private var isNew = false

    /** Keeps the focus if the item that has it is still there. */
    fun set(items: List<SmbPath>) {
        val old = this.items
        this.items = items
        if (old.isEmpty() || items.isEmpty())
            notifyDataSetChanged()
        else
            notifyChanges(old, items) { it }
    }

    /** Like [set], but other adapters that share the list are left alone. */
    fun update(items: List<SmbPath>) {
        val old = this.items
        this.items = items
        notifyChanges(old, items) { it }
    }

    /** @param covers pictures of the folders that have one */
    fun setCovers(covers: Map<SmbPath, SmbCover>) {
        if (covers == this.covers)
            return
        this.covers = covers
        updateState()
    }

    /** Shows how much of the videos was watched. */
    fun updateState() = notifyItemRangeChanged(0, items.size, Unit)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<SmbTileItemBinding> {
        val binding = SmbTileItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        isNew = AppLook.isNew(parent.context)
        if (isNew)
            AppLook.setUpCover(binding.root)
        // a panel above the tiles shows it then
        binding.name.isVisible = !isNew
        binding.placeholder.isVisible = isNew
        binding.source.isVisible = showSource
        // both are at the bottom
        if (showSource)
            binding.placeholder.updatePadding(bottom = Utils.convertDp(parent.context, 36f))
        onFocus?.let {
            binding.root.setOnFocusChangeListener { view, hasFocus -> it(if (hasFocus) view else null) }
        }
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<SmbTileItemBinding>, position: Int) {
        val item = items[position]
        val entry = if (item.isDir) null else WatchProgress.get(holder.itemView.context, item.toUrl())
        with (holder.binding) {
            name.text = if (item.isDir) item.name else item.name.substringBeforeLast('.')
            placeholder.text = name.text
            icon.setImageResource(if (item.isDir) R.drawable.ic_folder_tile else R.drawable.ic_list_play)
            done.isVisible = entry?.done == true
            progress.isVisible = entry != null && entry.position > 0 && entry.duration > 0
            if (entry != null && entry.duration > 0)
                progress.progress = (entry.position * progress.max / entry.duration).toInt()
            root.setOnClickListener { onClick(item) }
            root.setOnLongClickListener { onLongClick(item); true }
            source.setText(if (item.computer == SmbComputer.HOME) R.string.menu_computer else R.string.source_cloud)
        }
        val context = holder.itemView.context
        val cover = getCover(context, item)
        bindCover(holder.binding, cover)
        val facts = when {
            item.isDir -> context.getString(R.string.look_folder)
            entry != null && entry.position > 0 && entry.duration > 0 -> WatchProgress.format(context, entry)
            entry?.done == true -> context.getString(R.string.watch_done)
            else -> ""
        }
        Showcase.bind(holder.itemView, Showcase.Subject.Other(holder.binding.name.text.toString(), facts, cover))
    }

    override fun onViewRecycled(holder: XtreamViewHolder<SmbTileItemBinding>) = bindCover(holder.binding, null)

    private fun bindCover(binding: SmbTileItemBinding, new: Any?) {
        // nothing new
        if (binding.cover.tag == new)
            return
        binding.cover.tag = new
        showIcon(binding, true)
        if (new == null)
            Glide.with(binding.cover).clear(binding.cover)
        else
            // as a bitmap, so that a GIF doesn't move
            Glide.with(binding.cover).asBitmap().load(new).centerCrop()
                .listener(CoverListener(binding)).into(binding.cover)
    }

    /** What the user has chosen comes first. In a folder of the user it can also belong to a folder above. */
    private fun getCover(context: Context, item: SmbPath): Any? =
        (if (showSource) CustomCovers.getNearest(context, item) else CustomCovers.get(context, item)) ?: covers[item]

    /** Without a picture the tile has to tell what it is. */
    private fun showIcon(binding: SmbTileItemBinding, isShown: Boolean) {
        binding.icon.isVisible = isShown
        binding.placeholder.isVisible = isShown && isNew
    }

    /** Shows the icon only as long as there is no picture. */
    private inner class CoverListener(private val binding: SmbTileItemBinding) : RequestListener<Bitmap> {
        override fun onResourceReady(resource: Bitmap, model: Any, target: Target<Bitmap>?,
            dataSource: DataSource, isFirstResource: Boolean): Boolean {
            showIcon(binding, false)
            return false
        }

        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Bitmap>,
            isFirstResource: Boolean): Boolean {
            // so that it's tried again
            binding.cover.tag = null
            return false
        }
    }
}
