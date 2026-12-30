package `is`.xyz.mpv.cda

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.databinding.CdaFolderItemBinding
import `is`.xyz.mpv.databinding.XtreamEpisodeItemBinding
import `is`.xyz.mpv.xtream.XtreamViewHolder

/** Text such as "Watched: 5 of 38" */
internal fun describeWatched(context: Context, folder: CdaFolder): String {
    val done = folder.videos.count { WatchProgress.get(context, it.url.toString())?.done == true }
    return context.getString(R.string.cda_watched, done, folder.videos.size)
}

internal fun getTitle(context: Context, folder: CdaFolder) =
    folder.name.ifEmpty { context.getString(R.string.cda_other_videos) }

internal class CdaFolderAdapter(private val onClick: (CdaFolder) -> Unit) :
    RecyclerView.Adapter<XtreamViewHolder<CdaFolderItemBinding>>() {
    private var folders = emptyList<CdaFolder>()

    fun set(folders: List<CdaFolder>) {
        this.folders = folders
        notifyDataSetChanged()
    }

    fun updateProgress() = notifyItemRangeChanged(0, folders.size, Unit)

    override fun getItemCount() = folders.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<CdaFolderItemBinding> {
        val binding = CdaFolderItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<CdaFolderItemBinding>, position: Int) {
        val folder = folders[position]
        val context = holder.itemView.context
        with (holder.binding) {
            name.text = getTitle(context, folder)
            watched.text = describeWatched(context, folder)
            root.setOnClickListener { onClick(folder) }
        }
    }
}

/**
 * Looks like the episodes of a series, but the titles already have numbers.
 * @param getName what to show for a video
 */
internal class CdaVideoAdapter(
    private val videos: List<CdaVideo>,
    private val getName: (CdaVideo) -> String,
    private val onClick: (CdaVideo) -> Unit,
    private val onLongClick: (CdaVideo) -> Unit,
) : RecyclerView.Adapter<XtreamViewHolder<XtreamEpisodeItemBinding>>() {
    /** Shows how much was watched and what was renamed. */
    fun updateState() = notifyItemRangeChanged(0, videos.size, Unit)

    override fun getItemCount() = videos.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): XtreamViewHolder<XtreamEpisodeItemBinding> {
        val binding = XtreamEpisodeItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return XtreamViewHolder(binding.root, binding)
    }

    override fun onBindViewHolder(holder: XtreamViewHolder<XtreamEpisodeItemBinding>, position: Int) {
        val video = videos[position]
        val context = holder.itemView.context
        val entry = WatchProgress.get(context, video.url.toString())
        val partial = entry != null && entry.position > 0 && entry.duration > 0
        with (holder.binding) {
            name.text = getName(video)
            done.isVisible = entry?.done == true
            icon.isVisible = !done.isVisible
            duration.isVisible = !partial && video.duration > 0
            duration.text = WatchProgress.formatDuration(context, video.duration)
            progress.isVisible = partial
            if (entry != null && partial) {
                progressText.text = WatchProgress.format(context, entry)
                progressBar.progress = (entry.position * progressBar.max / entry.duration).toInt()
            }
            root.setOnClickListener { onClick(video) }
            root.setOnLongClickListener { onLongClick(video); true }
        }
    }
}
