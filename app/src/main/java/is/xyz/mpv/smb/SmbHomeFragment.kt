package `is`.xyz.mpv.smb

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import `is`.xyz.mpv.FilePickerActivity
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.MainMenu
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.FragmentSmbHomeBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.ChipAdapter
import `is`.xyz.mpv.xtream.CoverAdapter
import `is`.xyz.mpv.xtream.FolderLibraries
import `is`.xyz.mpv.xtream.FolderVideos
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.TitlePlace
import `is`.xyz.mpv.xtream.UserFolder
import `is`.xyz.mpv.xtream.UserFolderActivity
import `is`.xyz.mpv.xtream.UserFolderDialogs
import `is`.xyz.mpv.xtream.UserFolders
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamLoader
import `is`.xyz.mpv.xtream.XtreamPlayer
import java.io.IOException

/** Section of the main screen with the folders and videos at the top of a configured computer. */
class SmbHomeFragment : Fragment() {
    /** Implemented by the parent fragment */
    interface Host : FolderVideos.Host {
        fun openSmbFolder(folder: SmbPath)
        fun playSmbFile(file: SmbPath)
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canSmbTakeFocus(computer: SmbComputer): Boolean
        /** Moves the focus to the button of this section, because what had it goes away. */
        fun focusSmbButton(computer: SmbComputer)
    }

    private enum class State { LOADING, MESSAGE, CONTENT }

    private lateinit var binding: FragmentSmbHomeBinding
    private lateinit var adapter: SmbTileAdapter
    private lateinit var loader: XtreamLoader
    private lateinit var coverLoader: XtreamLoader

    /** null until something was requested */
    private var state: State? = null
    /** What [state] is about, null if the user hasn't entered anything yet */
    private var account: SmbAccount? = null
    private var computerMessage = ""

    // Folders of the user, which are the same in all sections
    private lateinit var folderAdapter: ChipAdapter
    private lateinit var folderCovers: CoverAdapter
    private lateinit var folderVideos: FolderVideos
    private lateinit var folderContents: ConcatAdapter
    private lateinit var folderLoader: XtreamLoader
    private var folders = emptyList<UserFolder>()
    /** [UserFolder.key] of the open one, null if the computer is shown */
    private var folder: String? = null
    private var libraries = FolderLibraries()
    private var loadingFolder = false

    private val computer get() = arguments?.getString(ARG_COMPUTER)
        ?.let { SmbComputer.valueOf(it) } ?: SmbComputer.HOME
    private val host get() = requireParentFragment() as Host
    private val handler = Handler(Looper.getMainLooper())
    private val retryRunnable = Runnable { refresh(quiet = true) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(AppLook.pick(requireContext(), R.layout.fragment_smb_home, R.layout.fragment_smb_home_new, R.layout.fragment_smb_home_phone), container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentSmbHomeBinding.bind(view)
        loader = XtreamLoader(viewLifecycleOwner)
        coverLoader = XtreamLoader(viewLifecycleOwner)
        SmbCover.register(requireContext())
        state = null
        account = null
        folder = null
        folderLoader = XtreamLoader(viewLifecycleOwner)
        adapter = SmbTileAdapter(
            { if (it.isDir) host.openSmbFolder(it) else host.playSmbFile(it) }, ::showFileMenu)
        folderAdapter = ChipAdapter({ showFolderMenu(folders.getOrNull(it - 1)) }) { position ->
            openFolder(folders.getOrNull(position - 1)?.key)
        }
        folderCovers = CoverAdapter(null, ::openItem, ::showItemMenu, XtreamPlayer::getUrl, showSource = true,
            isCompact = AppLook.isNew(requireContext()))
        folderVideos = FolderVideos(this, setOf(SmbComputer.HOME, computer), ::updateFolders)
        folderContents = ConcatAdapter(folderCovers, folderVideos.adapter)
        with (binding) {
            list.layoutManager = FocusGridLayoutManager(requireContext(), MainMenu.getCoversPerRow(requireContext()),
                alignTop = AppLook.isNew(requireContext()),
                minWidth = PhoneLook.getItemWidth(requireContext(), R.dimen.phone_cover_width))
            list.setHasFixedSize(true)
            list.adapter = adapter
            folderList.layoutManager = FocusLinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL)
            folderList.adapter = folderAdapter
            retryBtn.setOnClickListener { refresh() }
            settingsBtn.setOnClickListener {
                SmbSettingsDialog.show(requireContext(), computer) {
                    if (this@SmbHomeFragment.view != null)
                        refresh()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // something may have been watched, or changed on the computer or in the settings
        adapter.updateState()
        updateFolders()
        refresh()
        ProgressSync.addListener(onSynced)
    }

    private val onSynced = ::updateFolders

    override fun onPause() {
        ProgressSync.removeListener(onSynced)
        handler.removeCallbacks(retryRunnable)
        super.onPause()
    }

    /**
     * Moves the focus to the first tile, or to what can be done if there are none.
     * @return false if there is nothing yet, the focus is then taken later if the host permits it
     */
    fun takeFocus(): Boolean {
        // they may have been changed in another section
        updateFolders()
        if (folder != null) {
            if (binding.list.isVisible) focusFirst() else focusFolder()
            return true
        }
        when (state) {
            State.CONTENT -> focusFirst()
            State.MESSAGE -> (if (binding.retryBtn.isVisible) binding.retryBtn else binding.settingsBtn)
                .doOnLayout { it.requestFocus() }
            else -> return false
        }
        return true
    }

    private fun focusFirst() = with (binding.list) {
        scrollToPosition(0)
        // the tiles don't exist before that
        doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
    }

    private fun focusFolder() = with (binding.folderList) {
        val position = folderAdapter.selected
        scrollToPosition(position)
        doOnLayout { findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() }
    }

    private fun showState(new: State) {
        val changed = new != state
        state = new
        // it's shown when the folder is closed
        if (folder != null)
            return
        if (changed && (binding.list.hasFocus() || binding.buttons.hasFocus()))
            host.focusSmbButton(computer)
        showComputer()
        if (changed && host.canSmbTakeFocus(computer))
            takeFocus()
    }

    private fun showComputer() {
        with (binding) {
            if (list.adapter !== adapter)
                list.adapter = adapter
            message.text = computerMessage
            progress.isVisible = state == State.LOADING
            message.isVisible = state != State.CONTENT
            buttons.isVisible = state == State.MESSAGE
            list.isVisible = state == State.CONTENT
        }
    }

    // Folders of the user

    private fun getFolder() = folders.find { it.key == folder }

    private fun updateFolders() {
        folders = UserFolders.load(requireContext())
        val isGone = folder != null && getFolder() == null
        if (isGone)
            folder = null
        // hiding it would move the focus to the menu, as would another list
        val moveFocus = (folders.isEmpty() && binding.folderList.hasFocus()) || (isGone && binding.list.hasFocus())
        binding.folderList.isVisible = folders.isNotEmpty()
        folderAdapter.update(listOf(getString(R.string.library_all)) + folders.map { it.name },
            folders.indexOfFirst { it.key == folder } + 1)
        if (isGone)
            showComputer()
        if (moveFocus)
            takeFocus()
        if (folder != null)
            loadFolder()
    }

    /** @param new null to show the computer again */
    private fun openFolder(new: String?) {
        if (new == folder)
            return
        folder = new
        folderAdapter.select(folders.indexOfFirst { it.key == new } + 1)
        if (new == null) {
            showComputer()
        } else {
            folderCovers.set(emptyList())
            binding.list.adapter = folderContents
            loadFolder()
        }
        binding.list.scrollToPosition(0)
    }

    private fun loadFolder() {
        val folder = getFolder() ?: return
        val context = requireContext().applicationContext
        val old = libraries
        loadingFolder = true
        showFolder()
        folderLoader.load({ old.update(context, FolderLibraries.getPlaces(listOf(folder))) }) { result ->
            loadingFolder = false
            libraries = result.getOrDefault(old)
            showFolder()
            TitleIndexer.start(context, libraries.select(context, folder))
        }
    }

    /** Shows what is known of the open folder, the focus stays where it is. */
    private fun showFolder() {
        val folder = getFolder() ?: return
        val items = libraries.select(requireContext(), folder)
        // the rest would only push the first ones aside, the old ones stay until then
        if (!loadingFolder || folderCovers.itemCount == 0)
            folderCovers.update(items)
        folderVideos.show(folder.videos)
        val isEmpty = folderContents.itemCount == 0
        with (binding) {
            if (isEmpty && list.hasFocus())
                focusFolder()
            progress.isVisible = isEmpty && loadingFolder
            message.setText(if (folder.isEmpty) R.string.user_folder_empty else R.string.favorites_folder_empty)
            message.isVisible = isEmpty && !loadingFolder
            buttons.isVisible = false
            list.isVisible = !isEmpty
        }
    }

    /** @param folder null for the computer, where a new one can be made */
    private fun showFolderMenu(folder: UserFolder?): Boolean {
        val context = requireContext()
        if (folder == null) {
            UserFolderDialogs.askName(context, getString(R.string.user_folder_new), "") { name ->
                val key = UserFolders.create(context, name, null)
                updateFolders()
                openFolder(key)
            }
            return true
        }
        UserFolderDialogs.showMenu(context, folder, {
            openFolder(folder.key)
            startScreen(UserFolderActivity.createIntent(context, folder.key, null))
        }) { key ->
            if (this.folder == folder.key && key != null)
                this.folder = key
            updateFolders()
        }
        return true
    }

    private fun startScreen(intent: Intent) {
        host.onOpenScreen()
        startActivity(intent)
    }

    private fun openItem(item: XtreamItem) = startScreen(XtreamPlayer.createPageIntent(requireContext(), item))

    private fun showItemMenu(item: XtreamItem) =
        XtreamPlayer.showMenu(requireContext(), item, libraries[TitlePlace(item)]) {
            // it can take a while to look up a new name
            if (view != null)
                updateFolders()
        }

    // The computer

    /** @param canRetry false if the settings have to be entered first */
    private fun showMessage(text: String, canRetry: Boolean) {
        adapter.set(emptyList())
        computerMessage = text
        with (binding) {
            retryBtn.isVisible = canRetry
            settingsBtn.setText(if (canRetry) R.string.smb_change_settings else R.string.smb_enter_settings)
        }
        showState(State.MESSAGE)
    }

    /** @param quiet whether to keep showing the last error until this succeeds */
    private fun refresh(quiet: Boolean = false) {
        handler.removeCallbacks(retryRunnable)
        val new = SmbAccountStore.apply(requireContext(), computer)
        val isOther = new != account
        account = new
        if (isOther) {
            coverLoader.cancel()
            adapter.setCovers(emptyMap())
        }
        val root = SmbClient.getRoot(computer)
        binding.title.text = root.name.ifEmpty { getString(computer.title) }
        if (new == null) {
            loader.cancel()
            showMessage(getString(computer.notConfigured), false)
            return
        }
        // otherwise the tiles stay until there is something new
        if (isOther || (state != State.CONTENT && !quiet)) {
            adapter.set(emptyList())
            computerMessage = getString(R.string.smb_connecting)
            showState(State.LOADING)
        }
        loader.load({ list(root) }) { result ->
            result.onSuccess {
                if (it.isEmpty()) {
                    showMessage(getString(R.string.xtream_empty_folder), true)
                } else {
                    adapter.set(it)
                    showState(State.CONTENT)
                    loadCovers(it.filter { item -> item.isDir })
                }
            }.onFailure {
                Log.w(TAG, "Failed to list the computer")
                showMessage(SmbPickerFragment.describeError(requireContext(), computer, it), true)
                // The TV or the computer may still be starting. A wrong password isn't tried again,
                // that could lock the user out.
                if (isResumed && SmbClient.isConnectionLost(it))
                    handler.postDelayed(retryRunnable, RETRY_INTERVAL)
            }
        }
    }

    /** Done after the tiles are shown, because every folder has to be looked into. */
    private fun loadCovers(folders: List<SmbPath>) {
        coverLoader.load({ SmbCover.find(folders) }) { result ->
            // otherwise the old ones stay, this is tried again when the screen is shown the next time
            result.onSuccess { adapter.setCovers(it) }
        }
    }

    private fun list(root: SmbPath): List<SmbPath> = try {
        SmbPickerFragment.listSorted(root, FilePickerActivity.MEDIA_SMB_FILTER)
    } catch (e: RuntimeException) {
        // what smbj throws if the computer refuses something
        throw IOException(e.message, e)
    }

    /** Same menu as in the list of files. */
    private fun showFileMenu(file: SmbPath) = SmbFileMenu.show(requireContext(), file) {
        adapter.updateState()
        // the first one may have been made
        if (view != null)
            updateFolders()
    }

    companion object {
        private const val TAG = "mpv"
        private const val RETRY_INTERVAL = 5000L
        private const val ARG_COMPUTER = "computer"

        fun newInstance(computer: SmbComputer) = SmbHomeFragment().apply {
            arguments = bundleOf(ARG_COMPUTER to computer.name)
        }
    }
}
