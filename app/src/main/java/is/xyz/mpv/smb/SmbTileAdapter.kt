package `is`.xyz.mpv.smb

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.target.CustomViewTarget
import com.bumptech.glide.request.transition.Transition
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.databinding.SmbTileItemBinding
import `is`.xyz.mpv.xtream.XtreamViewHolder
import `is`.xyz.mpv.xtream.notifyChanges

/** Tiles with folders and videos on the main screen. */
class SmbTileAdapter(
    private val onClick: (SmbPath) -> Unit,
    private val onLongClickFile: (SmbPath) -> Unit,
) : RecyclerView.Adapter<XtreamViewHolder<SmbTileItemBinding>>() {
    private var items = emptyList<SmbPath>()
    private var covers = emptyMap<SmbPath, SmbCover>()

    /** Keeps the focus if the item that has it is still there. */
    fun set(items: List<SmbPath>) {
        val old = this.items
        this.items = items
        if (old.isEmpty() || items.isEmpty())
            notifyDataSetChanged()
        else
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
        binding.cover.clipToOutline = true
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<SmbTileItemBinding>, position: Int) {
        val item = items[position]
        val entry = if (item.isDir) null else WatchProgress.get(holder.itemView.context, item.toUrl())
        with (holder.binding) {
            name.text = if (item.isDir) item.name else item.name.substringBeforeLast('.')
            icon.setImageResource(when {
                item.isDir -> R.drawable.ic_folder_tile
                entry?.done == true -> R.drawable.ic_watched
                else -> R.drawable.ic_list_play
            })
            progress.isVisible = entry != null && entry.position > 0 && entry.duration > 0
            if (entry != null && entry.duration > 0)
                progress.progress = (entry.position * progress.max / entry.duration).toInt()
            root.setOnClickListener { onClick(item) }
            root.setOnLongClickListener {
                if (!item.isDir)
                    onLongClickFile(item)
                !item.isDir
            }
        }
        bindCover(holder.binding, covers[item])
    }

    override fun onViewRecycled(holder: XtreamViewHolder<SmbTileItemBinding>) = bindCover(holder.binding, null)

    private fun bindCover(binding: SmbTileItemBinding, new: SmbCover?) {
        // nothing new
        if (binding.cover.tag == new)
            return
        binding.cover.tag = new
        val target = CoverTarget(binding)
        if (new == null) {
            Glide.with(binding.cover).clear(target)
            target.showCover(null)
            return
        }
        val resources = binding.root.resources
        Glide.with(binding.cover).asBitmap().load(new)
            .downsample(DownsampleStrategy.CENTER_OUTSIDE)
            .override(resources.getDimensionPixelSize(R.dimen.smb_tile_cover_width),
                resources.getDimensionPixelSize(R.dimen.smb_tile_cover_height))
            .into(target)
    }

    /** Arranges the tile depending on the shape of the picture. */
    private class CoverTarget(private val binding: SmbTileItemBinding) :
        CustomViewTarget<ImageView, Bitmap>(binding.cover) {
        override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) = showCover(resource)
        override fun onResourceCleared(placeholder: Drawable?) = showCover(null)
        override fun onLoadFailed(errorDrawable: Drawable?) {
            // so that it's tried again
            binding.cover.tag = null
            showCover(null)
        }

        fun showCover(picture: Bitmap?) {
            val resources = binding.root.resources
            // A poster is shown as a whole with the name beside it, anything else fills the tile.
            val isPoster = picture != null && picture.width < picture.height * MAX_POSTER_RATIO
            val height = resources.getDimensionPixelSize(R.dimen.smb_tile_cover_height)
            val width = if (isPoster) height * picture!!.width / picture.height else 0
            val padding = resources.getDimensionPixelSize(R.dimen.smb_tile_padding)
            val posterPadding = resources.getDimensionPixelSize(R.dimen.smb_tile_poster_padding)
            with (binding) {
                cover.setImageBitmap(picture)
                cover.isVisible = picture != null
                cover.updateLayoutParams {
                    this.width = if (isPoster) width else FrameLayout.LayoutParams.MATCH_PARENT
                }
                shade.isVisible = picture != null && !isPoster
                icon.isVisible = picture == null
                content.updatePaddingRelative(
                    start = if (isPoster) width + posterPadding else padding,
                    end = if (isPoster) posterPadding else padding)
                // long words have less space there
                name.textSize = if (isPoster) 12.5f else 13.5f
                name.maxLines = if (isPoster) 5 else 3
            }
        }
    }

    companion object {
        private const val MAX_POSTER_RATIO = 0.85f
    }
}
