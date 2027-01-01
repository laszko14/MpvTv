package `is`.xyz.mpv.xtream

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import androidx.core.view.doOnLayout
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.MainMenu
import `is`.xyz.mpv.R
import `is`.xyz.mpv.cda.CdaAccountDialog
import `is`.xyz.mpv.cda.CdaAccountStore
import `is`.xyz.mpv.cda.CdaFolder
import `is`.xyz.mpv.cda.CdaList
import `is`.xyz.mpv.cda.CdaShare
import `is`.xyz.mpv.cda.CdaShareDialog
import `is`.xyz.mpv.cda.CdaSync
import `is`.xyz.mpv.cda.ShownLists
import `is`.xyz.mpv.cda.VideoSite
import `is`.xyz.mpv.cda.ViderSync
import `is`.xyz.mpv.databinding.FragmentXtreamLibraryBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.sync.ProgressSync

/**
 * Section of the main screen with the movies or series of the account, or the login form.
 * It also shows those from CDA, for which there is no login.
 * The first tab has shelves with a selection of titles, the others show all of a genre.
 */
class XtreamLibraryFragment : Fragment() {
    /** Implemented by the parent fragment */
    interface Host : FolderVideos.Host {
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canTakeFocus(): Boolean
        /** Shows the folders of CDA, where the list can also be chosen. */
        fun openFolders(site: VideoSite)
        /** Opens the settings of the app. */
        fun openSettings()
    }

    private enum class State { LOGIN, LOADING, MESSAGE, CONTENT }

    private sealed interface Tab {
        data object Start : Tab
        data object MyList : Tab
        data object All : Tab
        data class OfGenre(val genre: Genre) : Tab
        data class OfFolder(val key: String) : Tab

        fun save() = when (this) {
            Start -> "start"
            MyList -> "list"
            All -> "all"
            is OfGenre -> "genre:${genre.name}"
            is OfFolder -> "folder:$key"
        }

        companion object {
            fun restore(text: String): Tab {
                val value = text.substringAfter(':', "")
                return when (text.substringBefore(':')) {
                    "list" -> MyList
                    "all" -> All
                    "genre" -> Genre.entries.find { it.name == value }?.let(::OfGenre) ?: All
                    "folder" -> OfFolder(value)
                    else -> Start
                }
            }
        }
    }

    private lateinit var binding: FragmentXtreamLibraryBinding
    val kind by lazy { XtreamKind.valueOf(requireArguments().getString("kind")!!) }
    val source by lazy { TitleSource.valueOf(requireArguments().getString("source")!!) }
    private val place by lazy { TitlePlace(source, kind) }
    /** Where the videos are, null for the account */
    private val site get() = source.site
    private val isCda get() = site != null
    private val isPhone by lazy { PhoneLook.isActive(requireContext()) }
    private lateinit var tabAdapter: ChipAdapter
    private lateinit var folderAdapter: ChipAdapter
    private lateinit var coverAdapter: CoverAdapter
    private lateinit var shelfAdapter: ShelfAdapter
    private lateinit var loader: XtreamLoader
    // for what happens in the background while the old list is shown
    private lateinit var refresher: XtreamLoader
    private var refreshing = false

    /** null until there is an account and the user has chosen folders */
    private var folders: List<XtreamCategory>? = null
    /** null until loaded */
    private var library: XtreamLibrary? = null
    /** What the library was made of, see [showCdaSync] */
    private var cdaFolders: List<CdaFolder>? = null
    /** The only list that is shown, see [ShownLists.get] */
    private var shownList: String? = null
    private var tabs = listOf<Tab>(Tab.Start)
    /** Those in the row below the others */
    private var folderTabs = emptyList<Tab>()
    private var tabNames = emptyList<String>()
    private var tab: Tab = Tab.Start
    /** Cover to go back to once the titles are loaded, see [onSaveInstanceState] */
    private var restoredPosition = 0
    private var userFolders = emptyList<UserFolder>()
    /** What the folders have from computers */
    private lateinit var folderVideos: FolderVideos
    /** For what the folders have from other sections */
    private lateinit var otherLoader: XtreamLoader
    private var others = FolderLibraries()
    private var otherPlaces = emptySet<TitlePlace>()
    private var loadingOthers = false
    /** Whether the user is choosing the titles of a folder on another screen */
    private var choosingTitles = false
    private var filter = TitleFilter()
    private var state = State.LOADING
    private var loggingIn = false

    private val host get() = requireParentFragment() as Host

    private val handler = Handler(Looper.getMainLooper())
    private var updates = 0
    private var wasIndexing = false
    private val updateRunnable = object : Runnable {
        override fun run() {
            checkIndexer()
            handler.postDelayed(this, UPDATE_INTERVAL)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(AppLook.pick(requireContext(), R.layout.fragment_xtream_library, R.layout.fragment_xtream_library_new,
            R.layout.fragment_xtream_library_phone), container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentXtreamLibraryBinding.bind(view)
        loader = XtreamLoader(viewLifecycleOwner)
        refresher = XtreamLoader(viewLifecycleOwner)
        refreshing = false
        otherLoader = XtreamLoader(viewLifecycleOwner)
        otherPlaces = emptySet()
        loadingOthers = false

        savedInstanceState?.getString(STATE_TAB)?.let {
            tab = Tab.restore(it)
            restoredPosition = savedInstanceState.getInt(STATE_POSITION)
        }

        val isNew = AppLook.isNew(requireContext())
        tabAdapter = ChipAdapter({ showTabMenu(tabs.getOrNull(it)) }) { openTab(tabs[it]) }
        folderAdapter = ChipAdapter({ showTabMenu(folderTabs.getOrNull(it)) }) { openTab(folderTabs[it]) }
        coverAdapter = CoverAdapter(null, ::openItem, ::showItemMenu, XtreamPlayer::getUrl,
            isCompact = isNew, onFocus = ::showPosition)
        folderVideos = FolderVideos(this, setOf(SmbComputer.HOME), ::updateItems, ::showPosition)
        shelfAdapter = ShelfAdapter(::openItem, ::showItemMenu, XtreamPlayer::getUrl, isNew)
        with (binding) {
            title.setText(source.getTitle(kind))
            // in the new look the buttons are next to them
            tabList.layoutManager = FocusLinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL,
                stopAtEnd = !isNew)
            tabList.adapter = tabAdapter
            folderList.layoutManager = FocusLinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL)
            folderList.adapter = folderAdapter
            shelfList.layoutManager = ShelfLayoutManager(requireContext())
            shelfList.adapter = shelfAdapter
            coverList.layoutManager = FocusGridLayoutManager(requireContext(),
                MainMenu.getCoversPerRow(requireContext()), alignTop = isNew,
                minWidth = PhoneLook.getItemWidth(requireContext(), R.dimen.phone_cover_width))
            coverList.setHasFixedSize(true)
            coverList.adapter = ConcatAdapter(coverAdapter, folderVideos.adapter)
            if (isPhone) {
                coverList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    // also called after a layout, where views can't be changed yet
                    override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) = postScrollPosition()
                })
            }
            searchBtn.setOnClickListener { startScreen(XtreamSearchActivity.createIntent(requireContext(), source)) }
            sortBtn.setOnClickListener { showSortDialog() }
            listBtn.setOnClickListener { chooseList() }
            moreBtn.setOnClickListener { showMenu() }
            retryBtn.setOnClickListener {
                when {
                    shownList != null && this@XtreamLibraryFragment.library?.items?.isEmpty() == true -> chooseList()
                    isAllHidden() -> chooseTitles()
                    // there is nothing on the list
                    isCda && this@XtreamLibraryFragment.library != null -> host.openFolders(site!!)
                    !isCda && folders.isNullOrEmpty() -> chooseFolders()
                    else -> loadLibrary()
                }
            }
            loginForm.loginBtn.setOnClickListener { login() }
            loginForm.password.setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE)
                    loginForm.loginBtn.requestFocus()
                false
            }
        }

        if (isCda) {
            showState(State.LOADING)
        } else if (XtreamAccountStore.load(requireContext()) == null) {
            showLogin()
        } else if (XtreamAccountStore.loadFolders(requireContext(), kind) == null) {
            showNoFolders()
            chooseFolders()
        }
    }

    override fun onResume() {
        super.onResume()
        // the folders may have been changed on the other screen
        if (state != State.LOGIN)
            updateFolders()
        updateCoverState()
        // what the user has just watched goes to the front
        if (state == State.CONTENT && tab == Tab.Start)
            shelfAdapter.update(createShelves())
        // titles can also be added on other screens
        if (hasTitles()) {
            showTabs(keepFocus = true)
            loadOthers()
        }
        updateSelection()
        if (choosingTitles) {
            choosingTitles = false
            if (state == State.CONTENT && tab is Tab.OfFolder)
                focusFirstCover()
        }
        library?.let { TitleIndexer.start(requireContext(), it.items) }
        refreshOutdated()
        handler.post(updateRunnable)
        ProgressSync.addListener(onSynced)
        site?.let {
            it.sync.onChange = ::showCdaSync
            it.sync.onOpenScreen = host::onOpenScreen
            showCdaSync()
        }
        // titles can also be hidden and renamed on other screens
        updateChanged()
    }

    /** The system can end the app while it's in the background. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, tab.save())
        val position = if (view == null || state != State.CONTENT) restoredPosition else
            (binding.coverList.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
        outState.putInt(STATE_POSITION, position)
    }

    override fun onPause() {
        handler.removeCallbacks(updateRunnable)
        ProgressSync.removeListener(onSynced)
        site?.let {
            it.sync.onChange = null
            it.sync.onOpenScreen = null
        }
        super.onPause()
    }

    private val onSynced = ::updateSynced

    /** Shows what was changed on another device. */
    private fun updateSynced() {
        if (isCda) {
            showCdaSync()
        } else if (state != State.LOGIN) {
            val chosen = XtreamAccountStore.loadFolders(requireContext(), kind)
            if (chosen != null && chosen != folders) {
                updateFolders()
                return
            }
        }
        if (state != State.CONTENT && state != State.MESSAGE)
            return
        if (!hasTitles()) {
            updateChanged()
            return
        }
        updateCoverState()
        val old = tab
        val oldFolder = getUserFolder()
        showTabs(keepFocus = true)
        loadOthers()
        when {
            tab != old -> showTab(false)
            tab == Tab.Start -> shelfAdapter.update(createShelves())
            tab == Tab.MyList || getUserFolder() != oldFolder -> updateSelection()
        }
        updateChanged()
    }

    /** Moves the focus from the menu into this section. */
    fun takeFocus() {
        when (state) {
            State.LOGIN ->
                if (XtreamAccountStore.load(requireContext()) == null) {
                    binding.loginForm.server.requestFocus()
                } else {
                    // the user has decided against another account
                    folders = null
                    state = State.LOADING
                    updateFolders()
                }
            State.LOADING -> {}
            State.MESSAGE ->
                (if (binding.retryBtn.isVisible) binding.retryBtn else binding.sortBtn).requestFocus()
            State.CONTENT -> focusFirstCover()
        }
    }

    private fun showState(new: State) {
        state = new
        with (binding) {
            val hadFocus = loginForm.root.hasFocus() || coverList.hasFocus() || shelfList.hasFocus() ||
                    retryBtn.hasFocus()
            library.isVisible = new != State.LOGIN
            // hiding a focused view would move the focus to the menu
            if (hadFocus && new != State.LOGIN)
                searchBtn.requestFocus()
            loginForm.root.isVisible = new == State.LOGIN
            root.findViewById<View>(R.id.phoneActions)?.isVisible = new != State.LOGIN
            progress.isVisible = new == State.LOADING
            message.isVisible = new == State.MESSAGE
            coverList.isVisible = new == State.CONTENT && tab != Tab.Start
            shelfList.isVisible = new == State.CONTENT && tab == Tab.Start
            retryBtn.isVisible = false
            // it belongs to the covers
            root.findViewById<View>(R.id.titlePanel)?.isInvisible = new != State.CONTENT
        }
    }

    /** @param button what can be done about it, null for nothing */
    private fun showMessage(text: String, @StringRes button: Int? = null) {
        binding.message.text = text
        showState(State.MESSAGE)
        binding.retryBtn.isVisible = button != null
        if (button != null)
            binding.retryBtn.setText(button)
        if (binding.searchBtn.hasFocus() || host.canTakeFocus())
            takeFocus()
    }

    private fun showNoFolders() =
        showMessage(getString(R.string.xtream_no_folders), R.string.xtream_choose_folders)

    // Account

    private fun showLogin() {
        loader.cancel()
        cancelRefresh()
        val context = requireContext()
        with (binding.loginForm) {
            server.setText(XtreamAccountStore.loadField(context, "server"))
            user.setText(XtreamAccountStore.loadField(context, "user"))
            password.setText("")
            loginError.text = ""
        }
        setLoggingIn(false)
        showState(State.LOGIN)
        binding.loginForm.server.doOnLayout { it.requestFocus() }
    }

    private fun setLoggingIn(value: Boolean) {
        // the button isn't disabled because it would lose the focus
        loggingIn = value
        binding.loginForm.loginBtn.setText(if (value) R.string.xtream_logging_in else R.string.xtream_login)
    }

    private fun login() {
        if (loggingIn)
            return
        val server = XtreamAccount.parseServer(binding.loginForm.server.text.toString())
        val account = XtreamAccount(server.orEmpty(), binding.loginForm.user.text.toString().trim(),
            binding.loginForm.password.text.toString().trim())
        val missing = when {
            server == null -> binding.loginForm.server
            account.user.isEmpty() -> binding.loginForm.user
            account.password.isEmpty() -> binding.loginForm.password
            else -> null
        }
        if (missing != null) {
            missing.requestFocus()
            return
        }

        binding.loginForm.loginError.text = ""
        setLoggingIn(true)
        loader.load({ XtreamClient.login(account) }) { result ->
            setLoggingIn(false)
            result.onSuccess {
                XtreamAccountStore.save(requireContext(), account)
                binding.loginForm.password.setText("")
                folders = null
                if (XtreamAccountStore.loadFolders(requireContext(), kind) == null) {
                    showNoFolders()
                    chooseFolders()
                } else {
                    state = State.LOADING
                    updateFolders()
                }
            }.onFailure {
                binding.loginForm.loginError.text = XtreamClient.describeError(requireContext(), it)
                binding.loginForm.loginBtn.requestFocus()
            }
        }
    }

    private fun showViderMenu() {
        val context = requireContext()
        val activity = requireActivity() as AppCompatActivity
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (ViderSync.isRunning)
            actions.add(R.string.video_sync_cancel to ViderSync::cancel)
        else if (CdaShare.listComplete(context, VideoSite.VIDER).isNotEmpty())
            actions.add(R.string.vider_sync to { ViderSync.start(activity) })
        actions.add(R.string.vider_shared to { CdaShareDialog.show(activity, VideoSite.VIDER) })
        if (hasTitles())
            actions.add(R.string.user_folder_new to { createFolder() })
        actions.add(R.string.cda_choose_titles to ::chooseTitles)
        actions.add(R.string.vider_folders to { host.openFolders(VideoSite.VIDER) })
        if (isPhone)
            actions.add(R.string.action_settings to host::openSettings)
        showActions(null, actions)
    }

    /** Lets the user see only what is from one link. */
    private fun chooseList() {
        ShownLists.showDialog(requireContext(), site ?: return, ::loadLibrary)
    }

    private fun showCdaMenu() {
        val context = requireContext()
        val hasAccount = CdaAccountStore.exists(context)
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (CdaSync.isRunning)
            actions.add(R.string.video_sync_cancel to CdaSync::cancel)
        else if (hasAccount)
            actions.add(R.string.cda_sync to { CdaSync.start(requireActivity() as AppCompatActivity) })
        else if (CdaList.getFile(context) != null)
            actions.add(R.string.cda_refresh to { loadLibrary(refresh = true) })
        else if (CdaShare.listComplete(context).isNotEmpty())
            actions.add(R.string.cda_refresh to { CdaSync.start(requireActivity() as AppCompatActivity) })
        actions.add(R.string.cda_shared to {
            CdaShareDialog.show(requireActivity() as AppCompatActivity, VideoSite.CDA)
        })
        actions.add((if (hasAccount) R.string.cda_account else R.string.cda_login) to {
            CdaAccountDialog.show(context) {
                activity?.let { CdaSync.start(it as AppCompatActivity) }
            }
        })
        if (hasTitles())
            actions.add(R.string.user_folder_new to { createFolder() })
        actions.add(R.string.cda_choose_titles to ::chooseTitles)
        actions.add(R.string.cda_folders to { host.openFolders(VideoSite.CDA) })
        if (isPhone)
            actions.add(R.string.action_settings to host::openSettings)
        showActions(null, actions)
    }

    /** Opens the list where titles can be hidden and shown again. */
    private fun chooseTitles() = startScreen(HiddenTitlesActivity.createIntent(requireContext(), source, kind))

    private fun isAllHidden() = library?.let { it.items.isEmpty() && it.hasHidden } == true

    /** Shows what was hidden, restored or renamed since the library was made. */
    private fun updateChanged() {
        val old = library ?: return
        if (state == State.LOGIN || old.changes == TitleChanges.load(requireContext(), source, kind))
            return
        if (old.items.isEmpty())
            loadLibrary()
        else
            refreshLibrary(readAgain = false, updateTab = true)
    }

    /** Shows how the update is going and what it has changed. */
    private fun showCdaSync() {
        val site = site ?: return
        updateSummary()
        // still loading
        val old = cdaFolders ?: return
        val current = site.list.load(requireContext())
        if (current === old)
            return
        cdaFolders = current
        val library = library
        if (library == null || library.items.isEmpty())
            loadLibrary()
        else
            refreshLibrary(readAgain = false)
    }

    private fun showMenu() {
        when (site) {
            VideoSite.CDA -> return showCdaMenu()
            VideoSite.VIDER -> return showViderMenu()
            null -> {}
        }
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (hasTitles())
            actions.add(R.string.user_folder_new to { createFolder() })
        if (!folders.isNullOrEmpty())
            actions.add(R.string.cda_choose_titles to ::chooseTitles)
        actions.add(R.string.xtream_choose_folders to ::chooseFolders)
        actions.add(R.string.xtream_refresh to {
            XtreamClient.clearCache()
            if (!folders.isNullOrEmpty())
                loadLibrary(refresh = true)
        })
        actions.add(R.string.xtream_change_account to ::showLogin)
        // there the button for it isn't always seen
        if (isPhone)
            actions.add(R.string.action_settings to host::openSettings)
        showActions(null, actions)
    }

    private fun showActions(title: String?, actions: List<Pair<Int, () -> Unit>>) {
        with (AlertDialog.Builder(requireContext())) {
            setTitle(title)
            setItems(actions.map { getString(it.first) }.toTypedArray()) { _, which -> actions[which].second() }
            show()
        }
    }

    // Folders made by the user

    private fun hasTitles() = !library?.items.isNullOrEmpty()

    private fun createFolder() {
        val context = requireContext()
        UserFolderDialogs.askName(context, getString(R.string.user_folder_new), "") { name ->
            if (library == null)
                return@askName
            val key = UserFolders.create(context, name, place)
            tab = Tab.OfFolder(key)
            showTabs(keepFocus = true)
            if (isPhone)
                binding.tabList.scrollToPosition(tabs.indexOf(tab))
            else
                binding.folderList.scrollToPosition(folderTabs.indexOf(tab))
            showTab(false)
            chooseFolderTitles(key)
        }
    }

    private fun chooseFolderTitles(folder: String) {
        choosingTitles = true
        startScreen(UserFolderActivity.createIntent(requireContext(), folder, place))
    }

    private fun showFolderMenu(folder: UserFolder) = UserFolderDialogs.showMenu(requireContext(), folder, {
        openTab(Tab.OfFolder(folder.key))
        chooseFolderTitles(folder.key)
    }) { key ->
        val wasOpen = tab == Tab.OfFolder(folder.key)
        if (wasOpen && key != null)
            tab = Tab.OfFolder(key)
        showTabs(keepFocus = true)
        if (wasOpen && key == null)
            showTab(false)
        else
            updateSummary()
    }

    // Folders

    private fun startScreen(intent: Intent) {
        host.onOpenScreen()
        startActivity(intent)
    }

    private fun chooseFolders() = startScreen(XtreamFoldersActivity.createIntent(requireContext(), kind))

    private fun updateFolders() {
        site?.let {
            // another one can have been chosen where the folders are
            if (library == null || shownList != ShownLists.get(requireContext(), it))
                loadLibrary()
            return
        }
        val context = requireContext()
        val new = XtreamAccountStore.loadFolders(context, kind)
        if (new != null && new == folders)
            return
        folders = new
        library = null
        filter = TitleFilter()
        if (new.isNullOrEmpty()) {
            loader.cancel()
            cancelRefresh()
            hideTabs()
            updateSummary()
            showNoFolders()
            return
        }
        loadLibrary()
    }

    /** @param refresh see [XtreamLibrary.load] */
    private fun loadLibrary(refresh: Boolean = false) {
        cancelRefresh()
        val context = requireContext().applicationContext
        val moveOn = binding.retryBtn.hasFocus()
        library = null
        showState(State.LOADING)
        updateSummary()
        cdaFolders = null
        val videos = site?.list
        loader.load({
            val list = if (refresh) null else videos?.load(context)
            val shown = site?.let { ShownLists.get(context, it) }
            Triple(XtreamLibrary.load(context, source, kind, refresh, shown), list ?: videos?.load(context), shown)
        }) { result ->
            result.onSuccess { (new, folders, shown) ->
                library = new
                shownList = shown
                if (isCda && new.folders.none { it.id == filter.folder })
                    filter = filter.copy(folder = null)
                cdaFolders = folders
                // it can have changed again by now
                handler.post {
                    if (isResumed) {
                        if (isCda)
                            showCdaSync()
                        updateChanged()
                    }
                }
                TitleIndexer.start(context, new.items)
                if (new.items.isEmpty()) {
                    hideTabs()
                    coverAdapter.set(emptyList())
                    if (shown != null)
                        showMessage(getString(R.string.shown_list_empty), R.string.shown_list_choose)
                    else if (isAllHidden())
                        showMessage(getString(R.string.cda_all_hidden), R.string.cda_choose_titles)
                    else if (isCda)
                        showMessage(getString(if (site == VideoSite.CDA) R.string.cda_no_titles else R.string.vider_no_list),
                            if (site == VideoSite.CDA) R.string.cda_folders else R.string.vider_folders)
                    else
                        showMessage(getString(R.string.xtream_empty_folder))
                    return@onSuccess
                }
                showTabs(keepFocus = false)
                showTab(moveOn && binding.searchBtn.hasFocus())
                if (restoredPosition > 0 && state == State.CONTENT && tab != Tab.Start)
                    binding.coverList.scrollToPosition(restoredPosition.coerceAtMost(getCoverCount() - 1))
                restoredPosition = 0
                refreshOutdated()
            }.onFailure {
                showMessage(describeError(it), R.string.smb_retry)
            }
        }
    }

    private fun describeError(error: Throwable) = if (isCda)
        CdaList.describeError(requireContext(), CdaList.getSource(requireContext()).orEmpty(), error)
    else
        XtreamClient.describeError(requireContext(), error)

    private fun cancelRefresh() {
        refresher.cancel()
        refreshing = false
    }

    /** Looks for new titles while those from the last time are already shown. */
    private fun refreshOutdated() {
        if (!refreshing && library?.isOutdated == true)
            refreshLibrary(readAgain = true)
    }

    /**
     * @param readAgain see [XtreamLibrary.load]
     * @param updateTab whether to change every tab right away
     */
    private fun refreshLibrary(readAgain: Boolean, updateTab: Boolean = false) {
        val context = requireContext().applicationContext
        refreshing = true
        refresher.load({
            val shown = site?.let { ShownLists.get(context, it) }
            XtreamLibrary.load(context, source, kind, readAgain, shown) to shown
        }) { result ->
            refreshing = false
            // if it fails the old list is still good, the next try is when this is opened again
            val (new, shown) = result.getOrNull() ?: return@load
            // this can have replaced a refresh that was meant to do it
            val updateAll = updateTab || new.changes != library?.changes
            if (new.items.isEmpty()) {
                // the user can remove everything from CDA
                if (updateAll || isCda)
                    loadLibrary()
                return@load
            }
            library = new
            shownList = shown
            if (isCda && new.folders.none { it.id == filter.folder })
                filter = filter.copy(folder = null)
            TitleIndexer.start(context, new.items)
            showTabs(keepFocus = true)
            when (tab) {
                Tab.Start -> shelfAdapter.update(createShelves())
                Tab.MyList, is Tab.OfFolder -> updateSelection()
                // otherwise shown when the tab is opened again, nothing should move while browsing
                else -> if (updateAll) updateCovers(selectTitles(new))
            }
            // the other way around
            if (!readAgain)
                refreshOutdated()
        }
    }

    // Tabs

    private fun showTabs(keepFocus: Boolean) {
        val library = library ?: return
        userFolders = UserFolders.load(requireContext())
        if (getOtherPlaces() != otherPlaces)
            loadOthers()
        val allFolders = userFolders.map { Tab.OfFolder(it.key) }
        // on a phone there is no room for another row
        val newTabs = listOf(Tab.Start, Tab.MyList) + (if (isPhone) allFolders else emptyList()) +
                Tab.All + library.getGenres().map { Tab.OfGenre(it) }
        val newFolders = if (isPhone) emptyList() else allFolders
        val names = (newTabs + newFolders).map(::getName)
        if (keepFocus && newTabs == tabs && newFolders == folderTabs && names == tabNames)
            return
        tabs = newTabs
        folderTabs = newFolders
        tabNames = names
        if (tab !in tabs && tab !in folderTabs)
            tab = Tab.All
        // hiding it would move the focus to the menu
        if (folderTabs.isEmpty() && binding.folderList.hasFocus())
            binding.tabList.getChildAt(0)?.requestFocus()
        binding.folderList.isVisible = folderTabs.isNotEmpty()
        val show = if (keepFocus) ChipAdapter::update else ChipAdapter::set
        show(tabAdapter, names.take(tabs.size), tabs.indexOf(tab))
        show(folderAdapter, names.drop(tabs.size), folderTabs.indexOf(tab))
    }

    private fun hideTabs() {
        tabAdapter.set(emptyList(), -1)
        folderAdapter.set(emptyList(), -1)
        binding.folderList.isVisible = false
    }

    private fun selectTab(new: Tab) {
        tab = new
        tabAdapter.select(tabs.indexOf(new))
        folderAdapter.select(folderTabs.indexOf(new))
    }

    private fun getName(tab: Tab) = when (tab) {
        Tab.Start -> getString(R.string.library_start)
        Tab.MyList -> getString(R.string.my_list)
        Tab.All -> getString(R.string.library_all)
        is Tab.OfGenre -> getString(tab.genre.label)
        is Tab.OfFolder -> userFolders.find { it.key == tab.key }?.name.orEmpty()
    }

    /** The open folder, null if this is another tab */
    private fun getUserFolder() = (tab as? Tab.OfFolder)?.let { tab -> userFolders.find { it.key == tab.key } }

    private fun openTab(new: Tab) {
        if (library == null)
            return
        selectTab(new)
        showTab(false)
    }

    /** @param moveOn whether to move the focus to the covers */
    private fun showTab(moveOn: Boolean) {
        val library = library ?: return
        val videos = selectVideos()
        folderVideos.show(videos)
        coverAdapter.showSource = tab is Tab.OfFolder
        if (tab == Tab.Start) {
            coverAdapter.set(emptyList())
            shelfAdapter.update(createShelves())
            binding.shelfList.scrollToPosition(0)
        } else {
            val items = selectTitles(library)
            coverAdapter.set(items)
            binding.coverList.scrollToPosition(0)
            if (items.isEmpty() && videos.isEmpty()) {
                if (tab is Tab.OfFolder && loadingOthers) {
                    showState(State.LOADING)
                    updateSummary()
                    return
                }
                binding.message.setText(when {
                    tab == Tab.MyList && MyList.list(requireContext(), source, kind).isEmpty() ->
                        R.string.my_list_empty
                    getUserFolder()?.isEmpty == true -> R.string.user_folder_empty
                    else -> R.string.library_nothing
                })
                showState(State.MESSAGE)
                updateSummary()
                return
            }
        }
        showState(State.CONTENT)
        updateSummary()
        if (host.canTakeFocus() || moveOn)
            focusFirstCover()
    }

    /** What is in the current tab */
    private fun selectTitles(library: XtreamLibrary): List<XtreamItem> {
        val context = requireContext()
        if (tab == Tab.MyList)
            return library.selectMyList(context, kind, XtreamAccountStore.loadMyListOrder(context, source, kind), filter)
        val order = XtreamAccountStore.loadOrder(context, source, kind)
        val folder = getUserFolder() ?: return library.select((tab as? Tab.OfGenre)?.genre, order, filter)
        return library.sortAll(TitlePlace.entries.flatMap {
            getLibrary(it)?.select(folder, order, filter).orEmpty()
        }, order)
    }

    /** What is on computers, nothing is known about it that could be compared with a filter. */
    private fun selectVideos() = getUserFolder()?.videos?.takeIf { filter == TitleFilter() }.orEmpty()

    private fun getLibrary(place: TitlePlace) = if (place == this.place) library else others[place]

    private fun getOtherPlaces() = FolderLibraries.getPlaces(userFolders) - place

    /** Loads what the folders have from other sections, or what has changed there. */
    private fun loadOthers() {
        val context = requireContext().applicationContext
        val places = getOtherPlaces()
        val old = others
        otherPlaces = places
        loadingOthers = true
        otherLoader.load({ old.update(context, places) }) { result ->
            loadingOthers = false
            others = result.getOrDefault(old)
            if (library == null || tab !is Tab.OfFolder)
                return@load
            if (state == State.LOADING)
                showTab(false)
            else if (others !== old)
                updateSelection()
            TitleIndexer.start(context, getUserFolder()?.let { others.select(context, it) }.orEmpty())
        }
    }

    /** For the tabs with what the user has put there */
    private fun updateSelection() {
        val library = library ?: return
        if ((tab == Tab.MyList || tab is Tab.OfFolder) && library.items.isNotEmpty())
            updateCovers(selectTitles(library))
    }

    /** Shows what was added or removed, without moving the focus. */
    private fun updateCovers(items: List<XtreamItem>) {
        if (state != State.CONTENT && state != State.MESSAGE)
            return
        val videos = selectVideos()
        if (state == State.CONTENT && (items.isNotEmpty() || videos.isNotEmpty())) {
            coverAdapter.update(items)
            folderVideos.show(videos)
            showPosition(binding.coverList.focusedChild)
        } else {
            showTab(false)
        }
    }

    private fun createShelves(): List<Shelf> {
        val library = library ?: return emptyList()
        val newest = library.select(null, TitleOrder.ADDED, TitleFilter())
        val shelves = mutableListOf(
            Shelf("continue", getString(R.string.library_continue),
                library.getStarted(requireContext(), kind, TITLES_PER_SHELF)),
            Shelf("added", getString(R.string.library_added), newest.take(TITLES_PER_SHELF)),
            Shelf("best", getString(R.string.library_best), library.getBest(TITLES_PER_SHELF)),
        )
        library.groupByGenre(newest, TITLES_PER_SHELF).mapTo(shelves) { (genre, items) ->
            Shelf(genre, getString(genre.label), items)
        }
        return shelves.filter { it.items.isNotEmpty() }
    }

    private fun showSortDialog() {
        if (tab == Tab.MyList) {
            showMyListSortDialog(hasFilters = true)
            return
        }
        val library = library ?: return
        val context = requireContext()
        XtreamSortDialog(context, library.folders, getString(R.string.sort_title), TitleOrder.GENERAL, true,
            XtreamAccountStore.loadOrder(context, source, kind), filter) { order, filter ->
            XtreamAccountStore.saveOrder(context, source, kind, order)
            this.filter = filter
            // the shelves have their own order
            if (tab == Tab.Start)
                selectTab(Tab.All)
            showTab(false)
        }.show()
    }

    /** My List has its own order, the other tabs share one. */
    private fun showMyListSortDialog(hasFilters: Boolean) {
        val library = library ?: return
        val context = requireContext()
        XtreamSortDialog(context, library.folders, getString(R.string.my_list), TitleOrder.entries, hasFilters,
            XtreamAccountStore.loadMyListOrder(context, source, kind), filter) { order, filter ->
            XtreamAccountStore.saveMyListOrder(context, source, kind, order)
            this.filter = filter
            if (tab != Tab.MyList)
                selectTab(Tab.MyList)
            showTab(false)
        }.show()
    }

    /** Called when OK is held on a tab. */
    private fun showTabMenu(tab: Tab?): Boolean {
        if (library == null)
            return false
        when (tab) {
            Tab.MyList -> showMyListSortDialog(hasFilters = false)
            Tab.All, is Tab.OfGenre -> createFolder()
            is Tab.OfFolder -> showFolderMenu(userFolders.find { it.key == tab.key } ?: return false)
            else -> return false
        }
        return true
    }

    // Information about the titles, which arrives slowly

    private fun updateSummary() {
        val name = if (tab == Tab.Start) null else getName(tab)
        val progress = TitleIndexer.progress
        val sync = site?.sync?.status
        val list = site?.let { ShownLists.getName(requireContext(), it) }
        /** The name of a tab, after that of the only list that is shown */
        fun addList(text: String) = if (list == null) text else "$list · $text"
        with (binding) {
            summary.text = when {
                sync != null -> sync
                this@XtreamLibraryFragment.library == null -> ""
                TitleIndexer.keyRefused -> getString(R.string.library_key_refused)
                progress != null -> getString(R.string.library_indexing, progress.first, progress.second)
                TitleIndexer.isRunning -> getString(R.string.library_ratings)
                // the count is part of the position
                name != null && position.isVisible -> addList(name)
                name != null -> getString(R.string.library_count, addList(name), getCoverCount())
                else -> list.orEmpty()
            }
            // otherwise it always takes the same space
            if (isPhone) {
                summary.isVisible = summary.text.isNotEmpty()
                postScrollPosition()
            }
            sortBtn.isSelected = filter != TitleFilter()
            listBtn.isVisible = site?.let { ShownLists.hasSeveral(requireContext(), it) } == true
            listBtn.isSelected = list != null
        }
    }

    private fun getCoverCount() = coverAdapter.itemCount + folderVideos.adapter.itemCount

    /**
     * Shows where in the list the user is.
     * @param cover the focused one, null if the focus is elsewhere
     */
    private fun showPosition(cover: View?) {
        if (isPhone) {
            updateSummary()
            return
        }
        val index = cover?.let { binding.coverList.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
        with (binding.position) {
            isVisible = index != RecyclerView.NO_POSITION
            if (isVisible)
                text = getString(R.string.library_position, index + 1, getCoverCount())
        }
        updateSummary()
    }

    private val scrollPositionRunnable = Runnable { showScrollPosition() }

    private fun postScrollPosition() {
        binding.coverList.removeCallbacks(scrollPositionRunnable)
        binding.coverList.post(scrollPositionRunnable)
    }

    /** On a phone nothing is focused, there it's the last cover that can be seen. */
    private fun showScrollPosition() {
        // it was posted, the section can be gone by now
        if (view == null)
            return
        val manager = binding.coverList.layoutManager as LinearLayoutManager
        val index = manager.findLastCompletelyVisibleItemPosition().takeIf { it != RecyclerView.NO_POSITION }
            ?: manager.findLastVisibleItemPosition()
        with (binding.position) {
            val wasVisible = isVisible
            isVisible = state == State.CONTENT && tab != Tab.Start && index in 0 until getCoverCount()
            if (isVisible)
                text = getString(R.string.library_position, index + 1, getCoverCount())
            // the count is shown only once
            if (isVisible != wasVisible)
                updateSummary()
        }
    }

    private fun checkIndexer() {
        val isIndexing = TitleIndexer.isRunning
        val isDone = wasIndexing && !isIndexing
        wasIndexing = isIndexing
        if (!isIndexing && !isDone)
            return
        updateSummary()
        if (state != State.CONTENT || (!isDone && ++updates % UPDATES_PER_REFRESH != 0))
            return
        showTabs(keepFocus = true)
        if (tab == Tab.Start)
            shelfAdapter.update(createShelves())
        else
            // the order stays until the tab is opened again, nothing should move while browsing
            updateCoverState()
    }

    // Covers

    private fun focusFirstCover() {
        if (tab == Tab.Start) {
            with (binding.shelfList) {
                scrollToPosition(0)
                doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
            }
            return
        }
        with (binding.coverList) {
            scrollToPosition(0)
            doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private fun updateCoverState() {
        coverAdapter.updateState()
        folderVideos.adapter.updateState()
    }

    private fun openItem(item: XtreamItem) =
        startScreen(XtreamPlayer.createPageIntent(requireContext(), item))

    private fun showItemMenu(item: XtreamItem) = XtreamPlayer.showMenu(requireContext(), item,
        getLibrary(TitlePlace(item))) {
        // it can take a while to look up a new name
        if (view != null)
            updateItems()
    }

    private fun updateItems() {
        // for the rating of a title that was just found
        library?.let { TitleIndexer.start(requireContext(), it.items) }
        updateCoverState()
        if (tab == Tab.Start)
            shelfAdapter.update(createShelves())
        // the title may have been put in a folder, also in a new one
        if (hasTitles())
            showTabs(keepFocus = true)
        updateSelection()
        updateChanged()
        // the title can be from another section
        if (tab is Tab.OfFolder)
            loadOthers()
    }

    companion object {
        private const val TITLES_PER_SHELF = 20
        private const val STATE_TAB = "tab"
        private const val STATE_POSITION = "position"
        private const val UPDATE_INTERVAL = 2000L
        private const val UPDATES_PER_REFRESH = 5

        fun newInstance(source: TitleSource, kind: XtreamKind) = XtreamLibraryFragment().apply {
            arguments = bundleOf("source" to source.name, "kind" to kind.name)
        }
    }
}
