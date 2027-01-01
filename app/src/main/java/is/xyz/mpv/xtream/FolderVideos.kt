package `is`.xyz.mpv.xtream

import android.view.View
import androidx.fragment.app.Fragment
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbCover
import `is`.xyz.mpv.smb.SmbFileMenu
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.smb.SmbTileAdapter

/**
 * Tiles for what a [UserFolder] has from computers. To be made together with the view of the fragment.
 * @param computers those that may be asked for pictures
 * @param onChanged called after something was done in the menu of a tile
 * @param onFocus see [CoverAdapter]
 */
class FolderVideos(private val fragment: Fragment, private val computers: Set<SmbComputer>,
    private val onChanged: () -> Unit, onFocus: ((View?) -> Unit)? = null) {
    /** Implemented by the main screen */
    interface Host {
        /** Called before another screen of the app is opened */
        fun onOpenScreen()
        /** Plays a file, or opens a folder from which the back key leads back here. */
        fun openVideo(video: SmbPath)
    }

    val adapter = SmbTileAdapter({ (fragment.requireParentFragment() as Host).openVideo(it) }, ::showMenu,
        showSource = true, onFocus)
    private val loader = XtreamLoader(fragment.viewLifecycleOwner)
    private var videos = emptyList<SmbPath>()

    init {
        SmbCover.register(fragment.requireContext())
    }

    /** Keeps the focus. */
    fun show(new: List<SmbPath>) {
        adapter.update(new)
        if (new == videos)
            return
        videos = new
        loadCovers()
    }

    private fun showMenu(video: SmbPath) = SmbFileMenu.show(fragment.requireContext(), video) {
        if (fragment.view != null)
            onChanged()
    }

    private fun loadCovers() {
        loader.cancel()
        val context = fragment.requireContext()
        val known = videos.filter { it.computer in computers }.groupBy { it.computer }
            .filterKeys { SmbAccountStore.apply(context, it) != null }.values
        if (known.isEmpty())
            return
        loader.load({ SmbCover.findNearest(known.flatten()) }) { result -> result.onSuccess { adapter.setCovers(it) } }
    }
}
