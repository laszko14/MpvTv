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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.MainMenu
import `is`.xyz.mpv.R
import `is`.xyz.mpv.cda.CdaAccountDialog
import `is`.xyz.mpv.cda.CdaAccountStore
import `is`.xyz.mpv.cda.CdaFolder
import `is`.xyz.mpv.cda.CdaHidden
import `is`.xyz.mpv.cda.CdaList
import `is`.xyz.mpv.cda.CdaNames
import `is`.xyz.mpv.cda.CdaSync
import `is`.xyz.mpv.cda.CdaTitlesActivity
import `is`.xyz.mpv.databinding.FragmentXtreamLibraryBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.sync.ProgressSync

/**
 * Section of the main screen with the movies or series of the account, or the login form.
 * It also shows those from CDA, for which there is no login.
 * The first tab has shelves with a selection of titles, the others show all of a genre.
 */
class XtreamLibraryFragment : Fragment() {
    /** Implemented by the parent fragment */
    interface Host {
        /** Called before another screen of the app is opened */
        fun onOpenScreen()
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canTakeFocus(): Boolean
        /** Shows the folders of CDA, where the list can also be chosen. */
        fun openCdaFolders()
        /** Opens the settings of the app. */
        fun openSettings()
    }

    private enum class State { LOGIN, LOADING, MESSAGE, CONTENT }

    /** What the user has hidden and renamed */
    private data class CdaChanges(val hidden: List<CdaHidden.Title> = emptyList(),
        val names: List<CdaNames.Name> = emptyList())

    private sealed interface Tab {
        data object Start : Tab
        data object MyList : Tab
        data object All : Tab
        data class OfGenre(val genre: Genre) : Tab
        data class OfFolder(val id: String) : Tab
    }

    private lateinit var binding: FragmentXtreamLibraryBinding
    val kind by lazy { XtreamKind.valueOf(requireArguments().getString("kind")!!) }
    val source by lazy { TitleSource.valueOf(requireArguments().getString("source")!!) }
    private val isCda get() = source == TitleSource.CDA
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
    /** What [library] was made with, see [updateChanged] */
    private var cdaChanges = CdaChanges()
    private var tabs = listOf<Tab>(Tab.Start)
    /** Those in the row below the others */
    private var folderTabs = emptyList<Tab>()
    private var tabNames = emptyList<String>()
    private var tab: Tab = Tab.Start
    private var userFolders = emptyList<UserFolder>()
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

        val isNew = AppLook.isNew(requireContext())
        tabAdapter = ChipAdapter({ showTabMenu(tabs.getOrNull(it)) }) { openTab(tabs[it]) }
        folderAdapter = ChipAdapter({ showTabMenu(folderTabs.getOrNull(it)) }) { openTab(folderTabs[it]) }
        coverAdapter = CoverAdapter(null, ::openItem, ::showItemMenu, XtreamPlayer::getUrl,
            isCompact = isNew, onFocus = ::showPosition)
        shelfAdapter = ShelfAdapter(::openItem, ::showItemMenu, XtreamPlayer::getUrl, isNew)
        with (binding) {
            title.setText(when {
                isCda -> if (kind == XtreamKind.MOVIES) R.string.cda_movies else R.string.cda_series
                kind == XtreamKind.MOVIES -> R.string.xtream_movies
                else -> R.string.xtream_series
            })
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
            coverList.adapter = coverAdapter
            searchBtn.setOnClickListener { startScreen(XtreamSearchActivity.createIntent(requireContext(), source)) }
            sortBtn.setOnClickListener { showSortDialog() }
            moreBtn.setOnClickListener { showMenu() }
            retryBtn.setOnClickListener {
                when {
                    isAllHidden() -> chooseTitles()
                    // there is nothing on the list
                    isCda && this@XtreamLibraryFragment.library != null -> host.openCdaFolders()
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
        coverAdapter.updateState()
        // what the user has just watched goes to the front
        if (state == State.CONTENT && tab == Tab.Start)
            shelfAdapter.update(createShelves())
        // titles can also be added on other screens
        if (hasTitles())
            showTabs(keepFocus = true)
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
        if (isCda) {
            CdaSync.onChange = ::showCdaSync
            showCdaSync()
            // titles can also be hidden and renamed on other screens
            updateChanged()
        }
    }

    override fun onPause() {
        handler.removeCallbacks(updateRunnable)
        ProgressSync.removeListener(onSynced)
        if (isCda)
            CdaSync.onChange = null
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
        if ((state != State.CONTENT && state != State.MESSAGE) || !hasTitles())
            return
        coverAdapter.updateState()
        val old = tab
        val oldFolder = getUserFolder()
        showTabs(keepFocus = true)
        when {
            tab != old -> showTab(false)
            tab == Tab.Start -> shelfAdapter.update(createShelves())
            tab == Tab.MyList || getUserFolder() != oldFolder -> updateSelection()
        }
        if (isCda)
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

    private fun showCdaMenu() {
        val context = requireContext()
        val hasAccount = CdaAccountStore.exists(context)
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (hasAccount)
            actions.add(R.string.cda_sync to { CdaSync.start(requireActivity() as AppCompatActivity) })
        else if (CdaList.getFile(context) != null)
            actions.add(R.string.cda_refresh to { loadLibrary(refresh = true) })
        actions.add((if (hasAccount) R.string.cda_account else R.string.cda_login) to {
            CdaAccountDialog.show(context) {
                activity?.let { CdaSync.start(it as AppCompatActivity) }
            }
        })
        if (hasTitles())
            actions.add(R.string.user_folder_new to { createFolder() })
        actions.add(R.string.cda_choose_titles to ::chooseTitles)
        actions.add(R.string.cda_folders to { host.openCdaFolders() })
        if (isPhone)
            actions.add(R.string.action_settings to host::openSettings)
        showActions(null, actions)
    }

    /** Opens the list where titles can be hidden and shown again. */
    private fun chooseTitles() = startScreen(CdaTitlesActivity.createIntent(requireContext(), kind))

    private fun isAllHidden() = isCda && library?.items?.isEmpty() == true &&
            cdaChanges.hidden.isNotEmpty() && !cdaFolders.isNullOrEmpty()

    private fun loadCdaChanges(): CdaChanges {
        val context = requireContext()
        return if (isCda) CdaChanges(CdaHidden.load(context, kind), CdaNames.load(context, kind)) else CdaChanges()
    }

    /** Shows what was hidden, restored or renamed since the library was made. */
    private fun updateChanged() {
        val old = library ?: return
        if (cdaChanges == loadCdaChanges())
            return
        if (old.items.isEmpty())
            loadLibrary()
        else
            refreshLibrary(readAgain = false, updateTab = true)
    }

    /** Shows how the update is going and what it has changed. */
    private fun showCdaSync() {
        updateSummary()
        // still loading
        val old = cdaFolders ?: return
        val current = CdaList.load(requireContext())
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
        if (isCda) {
            showCdaMenu()
            return
        }
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (hasTitles())
            actions.add(R.string.user_folder_new to { createFolder() })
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
            val folder = UserFolder(UserFolders.createId(), name, emptyList())
            UserFolders.save(context, source, kind, UserFolders.load(context, source, kind) + folder)
            tab = Tab.OfFolder(folder.id)
            showTabs(keepFocus = true)
            if (isPhone)
                binding.tabList.scrollToPosition(tabs.indexOf(tab))
            else
                binding.folderList.scrollToPosition(folderTabs.lastIndex)
            showTab(false)
            chooseFolderTitles(folder)
        }
    }

    private fun chooseFolderTitles(folder: UserFolder) {
        choosingTitles = true
        startScreen(UserFolderActivity.createIntent(requireContext(), source, kind, folder.id))
    }

    private fun showFolderMenu(folder: UserFolder) = showActions(folder.name, listOfNotNull(
        R.string.user_folder_titles to {
            openTab(Tab.OfFolder(folder.id))
            chooseFolderTitles(folder)
        },
        R.string.user_folder_rename to {
            val context = requireContext()
            UserFolderDialogs.askName(context, getString(R.string.user_folder_rename), folder.name) { name ->
                UserFolders.update(context, source, kind, folder.id) { it.copy(name = name) }
                showTabs(keepFocus = true)
                updateSummary()
            }
        },
        (R.string.user_folder_move to { moveFolder(folder) }).takeIf { userFolders.size > 1 },
        R.string.user_folder_delete to {
            val context = requireContext()
            UserFolderDialogs.confirmDelete(context, folder) {
                UserFolders.save(context, source, kind,
                    UserFolders.load(context, source, kind).filter { it.id != folder.id })
                val wasOpen = tab == Tab.OfFolder(folder.id)
                showTabs(keepFocus = true)
                if (wasOpen)
                    showTab(false)
            }
        },
    ))

    private fun moveFolder(folder: UserFolder) {
        val context = requireContext()
        val others = userFolders - folder
        UserFolderDialogs.askPosition(context, others, userFolders.indexOf(folder)) { position ->
            // another device may have changed them in the meantime
            val (moved, rest) = UserFolders.load(context, source, kind).partition { it.id == folder.id }
            val index = if (position == 0) 0 else rest.indexOfFirst { it.id == others[position - 1].id } + 1
            UserFolders.save(context, source, kind, rest.take(index) + moved + rest.drop(index))
            showTabs(keepFocus = true)
        }
    }

    // Folders

    private fun startScreen(intent: Intent) {
        host.onOpenScreen()
        startActivity(intent)
    }

    private fun chooseFolders() = startScreen(XtreamFoldersActivity.createIntent(requireContext(), kind))

    private fun updateFolders() {
        if (isCda) {
            if (library == null)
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
        val changes = loadCdaChanges()
        library = null
        showState(State.LOADING)
        updateSummary()
        cdaFolders = null
        loader.load({
            val list = if (isCda && !refresh) CdaList.load(context) else null
            val new = XtreamLibrary.load(context, source, kind, refresh)
            new to if (isCda) list ?: CdaList.load(context) else null
        }) { result ->
            result.onSuccess { (new, folders) ->
                library = new
                cdaFolders = folders
                cdaChanges = changes
                // it can have changed again by now
                if (isCda)
                    handler.post {
                        if (isResumed) {
                            showCdaSync()
                            updateChanged()
                        }
                    }
                TitleIndexer.start(context, new.items)
                if (new.items.isEmpty()) {
                    hideTabs()
                    coverAdapter.set(emptyList())
                    if (isAllHidden())
                        showMessage(getString(R.string.cda_all_hidden), R.string.cda_choose_titles)
                    else if (isCda)
                        showMessage(getString(R.string.cda_no_titles), R.string.cda_folders)
                    else
                        showMessage(getString(R.string.xtream_empty_folder))
                    return@onSuccess
                }
                showTabs(keepFocus = false)
                showTab(moveOn && binding.searchBtn.hasFocus())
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
        val changes = loadCdaChanges()
        // this can replace a refresh that was meant to do it
        val updateAll = updateTab || changes != cdaChanges
        refreshing = true
        refresher.load({ XtreamLibrary.load(context, source, kind, readAgain) }) { result ->
            refreshing = false
            // if it fails the old list is still good, the next try is when this is opened again
            val new = result.getOrNull() ?: return@load
            if (new.items.isEmpty()) {
                if (updateAll)
                    loadLibrary()
                return@load
            }
            library = new
            cdaChanges = changes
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
        }
    }

    // Tabs

    private fun showTabs(keepFocus: Boolean) {
        val library = library ?: return
        userFolders = UserFolders.load(requireContext(), source, kind)
        val allFolders = userFolders.map { Tab.OfFolder(it.id) }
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
        is Tab.OfFolder -> userFolders.find { it.id == tab.id }?.name.orEmpty()
    }

    /** The open folder, null if this is another tab */
    private fun getUserFolder() = (tab as? Tab.OfFolder)?.let { tab -> userFolders.find { it.id == tab.id } }

    private fun openTab(new: Tab) {
        if (library == null)
            return
        selectTab(new)
        showTab(false)
    }

    /** @param moveOn whether to move the focus to the covers */
    private fun showTab(moveOn: Boolean) {
        val library = library ?: return
        if (tab == Tab.Start) {
            coverAdapter.set(emptyList())
            shelfAdapter.update(createShelves())
            binding.shelfList.scrollToPosition(0)
        } else {
            val items = selectTitles(library)
            coverAdapter.set(items)
            binding.coverList.scrollToPosition(0)
            if (items.isEmpty()) {
                binding.message.setText(when {
                    tab == Tab.MyList && MyList.list(requireContext(), source, kind).isEmpty() ->
                        R.string.my_list_empty
                    getUserFolder()?.titles?.isEmpty() == true -> R.string.user_folder_empty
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
        return getUserFolder()?.let { library.select(it, order, filter) }
            ?: library.select((tab as? Tab.OfGenre)?.genre, order, filter)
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
        if (state == State.CONTENT && items.isNotEmpty()) {
            coverAdapter.update(items)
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
            is Tab.OfFolder -> showFolderMenu(userFolders.find { it.id == tab.id } ?: return false)
            else -> return false
        }
        return true
    }

    // Information about the titles, which arrives slowly

    private fun updateSummary() {
        val name = if (tab == Tab.Start) null else getName(tab)
        val progress = TitleIndexer.progress
        val sync = if (isCda) CdaSync.status else null
        with (binding) {
            summary.text = when {
                sync != null -> sync
                this@XtreamLibraryFragment.library == null -> ""
                TitleIndexer.keyRefused -> getString(R.string.library_key_refused)
                progress != null -> getString(R.string.library_indexing, progress.first, progress.second)
                TitleIndexer.isRunning -> getString(R.string.library_ratings)
                // the count is part of the position
                name != null && position.isVisible -> name
                name != null -> getString(R.string.library_count, name, coverAdapter.itemCount)
                else -> ""
            }
            // otherwise it always takes the same space
            if (isPhone)
                summary.isVisible = summary.text.isNotEmpty()
            sortBtn.isSelected = filter != TitleFilter()
        }
    }

    /**
     * Shows where in the list the user is.
     * @param cover the focused one, null if the focus is elsewhere
     */
    private fun showPosition(cover: View?) {
        val index = cover?.let { binding.coverList.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
        with (binding.position) {
            isVisible = index != RecyclerView.NO_POSITION
            if (isVisible)
                text = getString(R.string.library_position, index + 1, coverAdapter.itemCount)
        }
        updateSummary()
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
            coverAdapter.updateState()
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

    private fun openItem(item: XtreamItem) =
        startScreen(XtreamPlayer.createPageIntent(requireContext(), item))

    private fun showItemMenu(item: XtreamItem) = XtreamPlayer.showMenu(requireContext(), item, library) {
        // it can take a while to look up a new name
        if (view != null)
            updateItems()
    }

    private fun updateItems() {
        // for the rating of a title that was just found
        if (isCda)
            library?.let { TitleIndexer.start(requireContext(), it.items) }
        coverAdapter.updateState()
        if (tab == Tab.Start)
            shelfAdapter.update(createShelves())
        // the title may have been put in a folder, also in a new one
        if (hasTitles())
            showTabs(keepFocus = true)
        updateSelection()
        updateChanged()
    }

    companion object {
        private const val TITLES_PER_SHELF = 20
        private const val UPDATE_INTERVAL = 2000L
        private const val UPDATES_PER_REFRESH = 5

        fun newInstance(source: TitleSource, kind: XtreamKind) = XtreamLibraryFragment().apply {
            arguments = bundleOf("source" to source.name, "kind" to kind.name)
        }
    }
}
