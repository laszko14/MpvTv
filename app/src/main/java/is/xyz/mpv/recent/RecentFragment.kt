package `is`.xyz.mpv.recent

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.MainMenu
import `is`.xyz.mpv.R
import `is`.xyz.mpv.cda.CdaShareDialog
import `is`.xyz.mpv.cda.VideoListObserver
import `is`.xyz.mpv.cover.CoverDialog
import `is`.xyz.mpv.databinding.FragmentCollectionBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbCover
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.MyList
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.UserFolderDialogs
import `is`.xyz.mpv.xtream.XtreamLoader
import `is`.xyz.mpv.xtream.XtreamPlayer

/** Section of the main screen with everything that was watched, no matter where. */
class RecentFragment : Fragment() {
    /** Implemented by the parent fragment */
    interface Host {
        /** Called before another screen of the app is opened */
        fun onOpenScreen()
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canTakeFocus(): Boolean
        /** @param path as in the watch progress */
        fun playRecentFile(path: String)
        fun openRecentSeries(series: VideoSeries)
    }

    private lateinit var binding: FragmentCollectionBinding
    private lateinit var adapter: RecentAdapter
    private lateinit var loader: XtreamLoader
    private lateinit var coverLoader: XtreamLoader
    private var isLoaded = false
    /** Whether [takeFocus] is still to be done */
    var focusWhenLoaded = true

    private val onSynced = ::load
    private val listObserver by lazy { VideoListObserver(requireContext().applicationContext, { host.onOpenScreen() }, ::load) }

    private val handler = Handler(Looper.getMainLooper())
    /** [TitleStore.version] that is shown */
    private var shownVersion = 0
    private val updateRunnable = object : Runnable {
        override fun run() {
            // for the covers that were just found
            val version = TitleStore.get(requireContext()).version
            if (version != shownVersion)
                adapter.updateState()
            shownVersion = version
            handler.postDelayed(this, UPDATE_INTERVAL)
        }
    }

    private val host get() = requireParentFragment() as Host

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(AppLook.pick(requireContext(), R.layout.fragment_collection, R.layout.fragment_collection_new, R.layout.fragment_collection_phone), container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentCollectionBinding.bind(view)
        loader = XtreamLoader(viewLifecycleOwner)
        coverLoader = XtreamLoader(viewLifecycleOwner)
        SmbCover.register(requireContext())
        isLoaded = false
        adapter = RecentAdapter(::open, ::showMenu)
        with (binding) {
            title.setText(R.string.menu_recent)
            message.setText(R.string.recent_empty)
            list.layoutManager = FocusGridLayoutManager(requireContext(), MainMenu.getCoversPerRow(requireContext()),
                alignTop = AppLook.isNew(requireContext()),
                minWidth = PhoneLook.getItemWidth(requireContext(), R.dimen.phone_cover_width))
            list.adapter = adapter
        }
    }

    override fun onResume() {
        super.onResume()
        // something may have been watched
        load()
        ProgressSync.addListener(onSynced)
        listObserver.start()
        handler.postDelayed(updateRunnable, UPDATE_INTERVAL)
    }

    override fun onPause() {
        listObserver.stop()
        ProgressSync.removeListener(onSynced)
        handler.removeCallbacks(updateRunnable)
        super.onPause()
    }

    private fun load() {
        val context = requireContext()
        if (isLoaded) {
            loadNew(context)
            return
        }
        // the first time all lists have to be read, until then there is what was here before
        loader.load({ RecentHistory.loadSaved(context) }) { result ->
            result.onSuccess { if (it.isNotEmpty()) show(it) }
            loadNew(context)
        }
    }

    private fun loadNew(context: Context) = loader.load({ RecentHistory.load(context) }) { result ->
        result.onSuccess {
            show(it)
            TitleIndexer.start(context, it.filterIsInstance<RecentItem.Title>().map { title -> title.item }, isUrgent = true)
        }
    }

    private fun show(items: List<RecentItem>) {
        val isFirst = !isLoaded
        isLoaded = true
        val list = binding.list
        // what was just watched is the first one now
        val wasAtStart = !list.canScrollVertically(-1)
        adapter.update(items)
        if (wasAtStart)
            list.scrollToPosition(0)
        binding.progress.isVisible = false
        binding.message.isVisible = items.isEmpty()
        list.isVisible = items.isNotEmpty()
        if (isFirst && focusWhenLoaded && host.canTakeFocus())
            takeFocus()
        loadCovers(items)
    }

    /** Pictures from the folders on the computer, or from those above them. The one in the cloud isn't asked. */
    private fun loadCovers(items: List<RecentItem>) {
        val files = items.filterIsInstance<RecentItem.Video>().mapNotNull { it.smb }
            .filter { it.computer == SmbComputer.HOME }
        if (files.isEmpty() || SmbAccountStore.apply(requireContext(), SmbComputer.HOME) == null)
            return
        coverLoader.load({ SmbCover.findNearest(files).mapKeys { it.key.toUrl() } }) { result -> result.onSuccess { adapter.setCovers(it) } }
    }

    /** Moves the focus from the menu into this section. */
    fun takeFocus() {
        if (!binding.list.isVisible) {
            focusWhenLoaded = true
            return
        }
        with (binding.list) {
            scrollToPosition(0)
            doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private fun open(item: RecentItem) {
        when (item) {
            is RecentItem.Title -> {
                host.onOpenScreen()
                startActivity(XtreamPlayer.createPageIntent(requireContext(), item.item))
            }
            is RecentItem.Video ->
                if (item.series != null) host.openRecentSeries(item.series) else host.playRecentFile(item.path)
        }
    }

    private fun updateCovers() {
        if (view != null)
            adapter.updateState()
    }

    private fun showMenu(item: RecentItem) {
        val context = requireContext()
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (item is RecentItem.Title) {
            val isListed = MyList.contains(context, item.item)
            actions.add((if (isListed) R.string.favorites_remove else R.string.favorites_add) to
                    { MyList.set(context, item.item, !isListed) })
            actions.add(R.string.user_folder_add to { UserFolderDialogs.chooseFolder(context, item.item, null) {} })
            if (item.item.source.site != null)
                actions.add(R.string.cda_go_to_list to {
                    CdaShareDialog.showSource(requireActivity() as AppCompatActivity, item.item)
                })
            actions.add(R.string.cover_choose to { CoverDialog.show(context, item.item, ::updateCovers) })
        }
        // files on the device itself can't be seen by others
        val video = (item as? RecentItem.Video)?.let { it.smbSeries ?: it.smb }
        if (video != null) {
            actions.add(R.string.user_folder_add to { UserFolderDialogs.chooseFolder(context, video) {} })
            actions.add(R.string.cover_choose to { CoverDialog.show(context, video, ::updateCovers) })
        }
        actions.add(R.string.recent_remove to { RecentHistory.remove(context, item) })
        val title = when (item) {
            is RecentItem.Title -> item.item.name
            is RecentItem.Video -> item.name
        }
        with (AlertDialog.Builder(context)) {
            setTitle(title)
            setItems(actions.map { getString(it.first) }.toTypedArray()) { _, which ->
                actions[which].second()
                load()
            }
            show()
        }
    }

    companion object {
        private const val UPDATE_INTERVAL = 2000L
    }
}
