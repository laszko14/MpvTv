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

/** Videos in one folder. */
class CdaFolderActivity : AppCompatActivity() {
    private lateinit var binding: ActivityCdaFolderBinding
    private lateinit var adapter: CdaVideoAdapter
    private lateinit var folder: CdaFolder

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCdaFolderBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        val name = intent.getStringExtra("folder")
        folder = CdaList.load(this).find { it.name == name } ?: CdaFolder("", emptyList())
        adapter = CdaVideoAdapter(folder.videos, ::play, ::showMenu)
        if (folder.videos.isEmpty()) {
            finish()
            return
        }
        binding.title.text = getTitle(this, folder)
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

    override fun onResume() {
        super.onResume()
        updateProgress()
    }

    private fun updateProgress() {
        adapter.updateProgress()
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
        val intent = Intent(this, MPVActivity::class.java)
        intent.putExtra("filepath", video.url.toString())
        startActivity(intent)
    }

    private fun showMenu(video: CdaVideo) {
        with (AlertDialog.Builder(this)) {
            setTitle(video.title)
            setItems(arrayOf(getString(R.string.watch_mark_done), getString(R.string.watch_mark_not_done))) {
                    _, which ->
                WatchProgress.setDone(context, video.url.toString(), which == 0)
                updateProgress()
            }
            show()
        }
    }

    companion object {
        fun createIntent(context: Context, folder: CdaFolder): Intent =
            Intent(context, CdaFolderActivity::class.java).putExtra("folder", folder.name)
    }
}
