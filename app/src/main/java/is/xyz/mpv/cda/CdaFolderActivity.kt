package `is`.xyz.mpv.cda

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.LinearLayoutManager
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.MPVActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.databinding.ActivityCdaFolderBinding
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.TitleNameDialog
import `is`.xyz.mpv.xtream.TitleNames
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLoader
import `is`.xyz.mpv.xtream.XtreamPlayer

/** Videos in one folder. */
class CdaFolderActivity : AppCompatActivity() {
    private lateinit var binding: ActivityCdaFolderBinding
    private lateinit var adapter: CdaVideoAdapter
    private lateinit var folder: CdaFolder
    private val site by lazy { VideoSite.valueOf(intent.getStringExtra("site")!!) }
    private val loader = XtreamLoader(this)

    /** What the videos are part of, with the names from the user. Empty until loaded. */
    private var items = emptyMap<CdaVideo, XtreamItem>()
    private var renamed = emptySet<CdaVideo>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCdaFolderBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        val name = intent.getStringExtra("folder")
        // if only one list is shown, its folders also have the videos that are in others too
        val folders = if (ShownLists.get(this, site) == null) site.list.load(this) else site.list.loadAll(this)
        folder = folders.find { it.name == name } ?: CdaFolder("", emptyList())
        adapter = CdaVideoAdapter(folder.videos, { getMovieName(it) ?: it.title }, ::play, ::showMenu)
        if (folder.videos.isEmpty()) {
            finish()
            return
        }
        binding.title.text = getTitle(this, folder)
        loadItems()
        val position = findNextVideo()
        with (binding.list) {
            val manager = FocusLinearLayoutManager(this@CdaFolderActivity)
            layoutManager = manager
            adapter = this@CdaFolderActivity.adapter
            // leaves the previous video in view
            (manager as LinearLayoutManager).scrollToPositionWithOffset((position - 1).coerceAtLeast(0), 0)
            doOnLayout { findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() }
        }
    }

    /** Finds out which titles the videos belong to. */
    private fun loadItems() = loader.load({
        val catalog = CdaCatalog.load(this, site)
        val originals = folder.videos.mapNotNull { video -> catalog.getItem(video.url)?.let { video to it } }.toMap()
        originals to XtreamKind.entries.flatMap { kind ->
            // names can only be told apart if all titles are there
            TitleNames.apply(catalog.getItems(kind), TitleNames.load(this, site.source, kind)).values.flatten()
        }.associateBy { it.kind to it.id }
    }) { result ->
        result.onSuccess { (originals, all) ->
            items = originals.mapValues { (_, item) -> all[item.kind to item.id] ?: item }
            renamed = items.filter { (video, item) -> item != originals[video] }.keys
            adapter.updateState()
        }
    }

    /** @return null unless this is a movie that the user has renamed, episodes keep their titles */
    private fun getMovieName(video: CdaVideo): String? {
        val item = items[video]?.takeIf { it.kind == XtreamKind.MOVIES && video in renamed } ?: return null
        return if (item.year == 0) item.name else "${item.name} (${item.year})"
    }

    override fun onResume() {
        super.onResume()
        updateProgress()
    }

    private fun updateProgress() {
        adapter.updateState()
        binding.watched.text = describeWatched(this, folder)
    }

    /** The video to go on with: the last one that was started, or the one after it if it's done. */
    private fun findNextVideo(): Int {
        val entries = folder.videos.map { WatchProgress.get(this, it.url.toString()) }
        val last = entries.indexOfLast { it != null && (it.done || it.position > 0) }
        if (last == -1)
            return 0
        return if (entries[last]!!.position > 0) last else (last + 1).coerceAtMost(entries.size - 1)
    }

    private fun play(video: CdaVideo) {
        if (getMovieName(video) != null) {
            XtreamPlayer.play(this, video.url.toString(), items.getValue(video).name)
            return
        }
        val intent = Intent(this, MPVActivity::class.java)
        intent.putExtra("filepath", video.url.toString())
        startActivity(intent)
    }

    private fun showMenu(video: CdaVideo) {
        val item = items[video]
        val labels = listOfNotNull(R.string.watch_mark_done, R.string.watch_mark_not_done,
            item?.let { TitleNameDialog.getLabel(it.kind) })
        with (AlertDialog.Builder(this)) {
            setTitle(getMovieName(video) ?: video.title)
            setItems(labels.map { getString(it) }.toTypedArray()) { _, which ->
                if (which == 2) {
                    TitleNameDialog.show(this@CdaFolderActivity, item!!) { loadItems() }
                } else {
                    WatchProgress.setDone(context, video.url.toString(), which == 0)
                    updateProgress()
                }
            }
            show()
        }
    }

    companion object {
        fun createIntent(context: Context, folder: CdaFolder, site: VideoSite): Intent =
            Intent(context, CdaFolderActivity::class.java).putExtra("folder", folder.name).putExtra("site", site.name)
    }
}
