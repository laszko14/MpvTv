package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.MainMenu
import `is`.xyz.mpv.R
import `is`.xyz.mpv.cda.VideoListObserver
import `is`.xyz.mpv.databinding.FragmentCollectionBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.sync.ProgressSync
import java.io.IOException

/**
 * Section of the main screen with My List and the folders of the user, from the account and CDA together.
 */
class FavoritesFragment : Fragment() {
    /** Implemented by the parent fragment */
    interface Host : FolderVideos.Host {
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canTakeFocus(): Boolean
    }

    /** One of the lists that are put together here. The library is null if it can't be loaded. */
    private class Part(val source: TitleSource, val kind: XtreamKind, val library: XtreamLibrary?)

    private class HeaderAdapter(private val title: Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var isShown = false
            set(value) {
                if (value == field)
                    return
                field = value
                if (value) notifyItemInserted(0) else notifyItemRemoved(0)
            }

        override fun getItemCount() = if (isShown) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.collection_header, parent, false)
            (view as TextView).setText(title)
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }

    /** Movies or series, with their title */
    private inner class Group(val kind: XtreamKind, title: Int) {
        val header = HeaderAdapter(title)
        val covers = CoverAdapter(null, ::openItem, ::showItemMenu, XtreamPlayer::getUrl, showSource = true,
            isCompact = AppLook.isNew(requireContext()))
    }

    /** What is on computers, only in folders */
    private lateinit var videoHeader: HeaderAdapter
    private lateinit var videos: FolderVideos

    private lateinit var binding: FragmentCollectionBinding
    private lateinit var loader: XtreamLoader
    private lateinit var folderAdapter: ChipAdapter
    private lateinit var groups: List<Group>
    /** null until loaded */
    private var parts: List<Part>? = null
    private var folders = emptyList<UserFolder>()
    /** [UserFolder.key] of the open one, null for My List */
    private var folder: String? = null
    private var wasIndexing = false

    private val host get() = requireParentFragment() as Host
    private val handler = Handler(Looper.getMainLooper())
    private val updateRunnable = object : Runnable {
        override fun run() {
            val isIndexing = TitleIndexer.isRunning
            // for the covers that were just found
            if (isIndexing || wasIndexing)
                updateState()
            wasIndexing = isIndexing
            handler.postDelayed(this, UPDATE_INTERVAL)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(AppLook.pick(requireContext(), R.layout.fragment_collection, R.layout.fragment_collection_new, R.layout.fragment_collection_phone), container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentCollectionBinding.bind(view)
        loader = XtreamLoader(viewLifecycleOwner)
        parts = null
        groups = listOf(Group(XtreamKind.MOVIES, R.string.xtream_movies),
            Group(XtreamKind.SERIES, R.string.xtream_series))
        videoHeader = HeaderAdapter(R.string.menu_computer)
        videos = FolderVideos(this, setOf(SmbComputer.HOME), ::load)
        folderAdapter = ChipAdapter({ showFolderMenu(folders.getOrNull(it - 1)) }) { position ->
            openFolder(folders.getOrNull(position - 1)?.key)
        }
        with (binding) {
            title.setText(R.string.menu_favorites)
            folderList.layoutManager = FocusLinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL)
            folderList.adapter = folderAdapter
            list.layoutManager = GroupLayoutManager(requireContext(), MainMenu.getCoversPerRow(requireContext()))
            list.adapter = ConcatAdapter(groups.flatMap { listOf(it.header, it.covers) } + videoHeader + videos.adapter)
        }
    }

    override fun onResume() {
        super.onResume()
        // anything may have been changed on other screens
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

    private val onSynced = ::load
    private val listObserver by lazy { VideoListObserver(requireContext().applicationContext, { host.onOpenScreen() }, ::load) }

    private fun load() {
        val context = requireContext()
        loader.load({ loadParts(context) }) { result -> result.onSuccess(::show) }
    }

    private fun updateState() {
        groups.forEach { it.covers.updateState() }
        videos.adapter.updateState()
    }

    private fun loadParts(context: Context): Pair<List<Part>, List<UserFolder>> {
        TitleStore.get(context).load()
        val folders = UserFolders.load(context)
        val needed = FolderLibraries.getPlaces(folders)
        val parts = mutableListOf<Part>()
        for (source in TitleSource.entries) {
            for (kind in XtreamKind.entries) {
                if (TitlePlace(source, kind) !in needed && MyList.list(context, source, kind).isEmpty())
                    continue
                val library = try {
                    XtreamLibrary.load(context, source, kind)
                } catch (_: IOException) {
                    // what is on the list can still be shown
                    null
                }
                parts += Part(source, kind, library)
            }
        }
        return parts to folders
    }

    private fun show(new: Pair<List<Part>, List<UserFolder>>) {
        val isFirst = parts == null
        parts = new.first
        folders = new.second
        if (getFolder() == null)
            folder = null
        binding.progress.isVisible = false
        // hiding it would move the focus to the menu
        val moveFocus = folders.isEmpty() && binding.folderList.hasFocus()
        binding.folderList.isVisible = folders.isNotEmpty()
        folderAdapter.update(listOf(getString(R.string.library_all)) + folders.map { it.name }, getFolderIndex() + 1)
        showTitles()
        if (isFirst && host.canTakeFocus())
            takeFocus()
        else if (moveFocus && binding.list.isVisible)
            focusFirstCover()
        TitleIndexer.start(requireContext(), groups.flatMap { select(it.kind) })
    }

    private fun getFolder() = folders.find { it.key == folder }

    /** -1 for My List */
    private fun getFolderIndex() = folders.indexOfFirst { it.key == folder }

    /** Shows what is selected, the focus stays where it is. */
    private fun showTitles() {
        val hadFocus = binding.list.hasFocus()
        val items = groups.associateWith { select(it.kind) }
        for ((group, titles) in items) {
            group.header.isShown = titles.isNotEmpty()
            group.covers.update(titles)
        }
        val videoList = getFolder()?.videos.orEmpty()
        videoHeader.isShown = videoList.isNotEmpty()
        videos.show(videoList)
        val isEmpty = videoList.isEmpty() && items.values.all { it.isEmpty() }
        binding.message.setText(if (folder == null) R.string.favorites_empty else R.string.favorites_folder_empty)
        // there is nothing else that could take it
        if (isEmpty && hadFocus && binding.folderList.isVisible)
            focusFolder()
        binding.message.isVisible = isEmpty
        binding.list.isVisible = !isEmpty
    }

    private fun select(kind: XtreamKind): List<XtreamItem> {
        val context = requireContext()
        val parts = parts.orEmpty().filter { it.kind == kind }
        val folder = getFolder()
        if (folder == null) {
            return MyList.sortByTime(context, parts.flatMap { part ->
                part.library?.selectMyList(context, kind, TitleOrder.ADDED, TitleFilter())
                    ?: XtreamLibrary.loadMyList(context, part.source, kind)
            })
        }
        return parts.flatMap { part ->
            val order = XtreamAccountStore.loadOrder(context, part.source, kind)
            part.library?.select(folder, order, TitleFilter()).orEmpty()
        }
    }

    private fun openFolder(new: String?) {
        folder = new
        folderAdapter.select(getFolderIndex() + 1)
        showTitles()
        binding.list.scrollToPosition(0)
        if (binding.list.isVisible)
            focusFirstCover()
    }

    /** @param folder null for My List, where a new one can be made */
    private fun showFolderMenu(folder: UserFolder?): Boolean {
        val context = requireContext()
        if (folder == null) {
            UserFolderDialogs.askName(context, getString(R.string.user_folder_new), "") { name ->
                this.folder = UserFolders.create(context, name, null)
                chooseTitles(this.folder!!)
            }
            return true
        }
        UserFolderDialogs.showMenu(context, folder, { chooseTitles(folder.key) }) { key ->
            if (this.folder == folder.key)
                this.folder = key
            load()
        }
        return true
    }

    private fun chooseTitles(folder: String) {
        // also if there is nothing to choose from
        load()
        startScreen(UserFolderActivity.createIntent(requireContext(), folder, null))
    }

    /** Moves the focus from the menu into this section. */
    fun takeFocus() {
        if (parts == null)
            return
        if (binding.list.isVisible)
            focusFirstCover()
        else if (binding.folderList.isVisible)
            focusFolder()
    }

    private fun focusFirstCover() = with (binding.list) {
        scrollToPosition(0)
        // the first one is a title
        doOnLayout { findViewHolderForAdapterPosition(1)?.itemView?.requestFocus() }
    }

    private fun focusFolder() = with (binding.folderList) {
        val position = folderAdapter.selected
        scrollToPosition(position)
        doOnLayout { findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() }
    }

    private fun startScreen(intent: Intent) {
        host.onOpenScreen()
        startActivity(intent)
    }

    private fun openItem(item: XtreamItem) = startScreen(XtreamPlayer.createPageIntent(requireContext(), item))

    private fun showItemMenu(item: XtreamItem) {
        val library = parts?.find { it.source == item.source && it.kind == item.kind }?.library
        XtreamPlayer.showMenu(requireContext(), item, library) {
            // it can take a while to look up a new name
            if (view != null)
                load()
        }
    }

    /** Grid in which titles of groups take a whole row. They're shown together with the covers below them. */
    private inner class GroupLayoutManager(context: Context, columns: Int) :
        FocusGridLayoutManager(context, columns, alignTop = AppLook.isNew(context),
            minWidth = PhoneLook.getItemWidth(context, R.dimen.phone_cover_width)) {
        init {
            spanSizeLookup = object : SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (isHeader(position)) spanCount else 1
            }
        }

        private fun isHeader(position: Int): Boolean {
            var start = 0
            for (group in groups) {
                if (group.header.isShown && position == start)
                    return true
                start += group.header.itemCount + group.covers.itemCount
            }
            return videoHeader.isShown && position == start
        }

        /** Without this the list would only try to show its first title, and the focus could never leave it. */
        override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
            val item = findContainingItemView(focused)
            // the first row comes after the title at 0
            if (direction != View.FOCUS_UP || item == null || getPosition(item) > spanCount)
                return super.onInterceptFocusSearch(focused, direction)
            return binding.root.focusSearch(focused, direction) ?: focused
        }

        override fun getSpaceAbove(child: View): Int {
            val column = (child.layoutParams as GridLayoutManager.LayoutParams).spanIndex
            return if (isHeader(getPosition(child) - column - 1))
                child.resources.getDimensionPixelSize(R.dimen.collection_header_height)
            else
                0
        }
    }

    companion object {
        private const val UPDATE_INTERVAL = 3000L
    }
}
