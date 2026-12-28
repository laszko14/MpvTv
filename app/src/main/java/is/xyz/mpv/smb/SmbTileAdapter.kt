package `is`.xyz.mpv.smb

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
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

    /** Keeps the focus if the item that has it is still there. */
    fun set(items: List<SmbPath>) {
        val old = this.items
        this.items = items
        if (old.isEmpty() || items.isEmpty())
            notifyDataSetChanged()
        else
            notifyChanges(old, items) { it }
    }

    /** Shows how much of the videos was watched. */
    fun updateState() = notifyItemRangeChanged(0, items.size, Unit)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<SmbTileItemBinding> {
        val binding = SmbTileItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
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
    }
}
