package `is`.xyz.mpv.xtream

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.FragmentXtreamLibraryBinding

/** Section of the main screen with the movies or series of the account, or the login form. */
class XtreamLibraryFragment : Fragment(R.layout.fragment_xtream_library) {
    /** Implemented by the parent fragment */
    interface Host {
        /** Called before another screen of the app is opened */
        fun onOpenScreen()
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canTakeFocus(): Boolean
    }

    private enum class State { LOGIN, LOADING, MESSAGE, COVERS }

    private lateinit var binding: FragmentXtreamLibraryBinding
    val kind by lazy { XtreamKind.valueOf(requireArguments().getString("kind")!!) }
    private lateinit var folderAdapter: ChipAdapter
    private lateinit var coverAdapter: CoverAdapter
    private lateinit var loader: XtreamLoader

    /** null until there is an account and the user has chosen folders */
    private var folders: List<XtreamCategory>? = null
    private var state = State.LOADING
    private var loggingIn = false

    private val host get() = requireParentFragment() as Host

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentXtreamLibraryBinding.bind(view)
        loader = XtreamLoader(viewLifecycleOwner)

        folderAdapter = ChipAdapter { openFolder(it) }
        coverAdapter = CoverAdapter(::openItem, ::showItemMenu, ::getUrl)
        with (binding) {
            title.setText(if (kind == XtreamKind.MOVIES) R.string.xtream_movies else R.string.xtream_series)
            folderList.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            folderList.adapter = folderAdapter
            coverList.layoutManager = GridLayoutManager(context, COVERS_PER_ROW)
            coverList.setHasFixedSize(true)
            coverList.adapter = coverAdapter
            foldersBtn.setOnClickListener { chooseFolders() }
            moreBtn.setOnClickListener { showMenu() }
            retryBtn.setOnClickListener { openFolder(folderAdapter.selected) }
            loginBtn.setOnClickListener { login() }
            password.setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE)
                    loginBtn.requestFocus()
                false
            }
        }

        if (XtreamAccountStore.load(requireContext()) == null) {
            showLogin()
        } else if (XtreamAccountStore.loadFolders(requireContext(), kind) == null) {
            showMessage(getString(R.string.xtream_no_folders))
            chooseFolders()
        }
    }

    override fun onResume() {
        super.onResume()
        // the folders may have been changed on the other screen
        if (state != State.LOGIN)
            updateFolders()
        coverAdapter.updateProgress()
    }

    /** Moves the focus from the menu into this section. */
    fun takeFocus() {
        when (state) {
            State.LOGIN ->
                if (XtreamAccountStore.load(requireContext()) == null) {
                    binding.server.requestFocus()
                } else {
                    // the user has decided against another account
                    folders = null
                    state = State.LOADING
                    updateFolders()
                }
            State.LOADING -> {}
            State.MESSAGE ->
                (if (binding.retryBtn.isVisible) binding.retryBtn else binding.foldersBtn).requestFocus()
            State.COVERS -> focusFirstCover()
        }
    }

    private fun showState(new: State) {
        state = new
        with (binding) {
            val hadFocus = loginForm.hasFocus() || coverList.hasFocus() || retryBtn.hasFocus()
            library.isVisible = new != State.LOGIN
            // hiding a focused view would move the focus to the menu
            if (hadFocus && new != State.LOGIN)
                foldersBtn.requestFocus()
            loginForm.isVisible = new == State.LOGIN
            progress.isVisible = new == State.LOADING
            message.isVisible = new == State.MESSAGE
            coverList.isVisible = new == State.COVERS
            retryBtn.isVisible = false
        }
    }

    private fun showMessage(text: String, canRetry: Boolean = false) {
        binding.message.text = text
        showState(State.MESSAGE)
        binding.retryBtn.isVisible = canRetry
        if (binding.foldersBtn.hasFocus() || host.canTakeFocus())
            takeFocus()
    }

    // Account

    private fun showLogin() {
        loader.cancel()
        val context = requireContext()
        with (binding) {
            server.setText(XtreamAccountStore.loadField(context, "server"))
            user.setText(XtreamAccountStore.loadField(context, "user"))
            password.setText("")
            loginError.text = ""
        }
        setLoggingIn(false)
        showState(State.LOGIN)
        binding.server.doOnLayout { it.requestFocus() }
    }

    private fun setLoggingIn(value: Boolean) {
        // the button isn't disabled because it would lose the focus
        loggingIn = value
        binding.loginBtn.setText(if (value) R.string.xtream_logging_in else R.string.xtream_login)
    }

    private fun login() {
        if (loggingIn)
            return
        val server = XtreamAccount.parseServer(binding.server.text.toString())
        val account = XtreamAccount(server.orEmpty(), binding.user.text.toString().trim(),
            binding.password.text.toString().trim())
        val missing = when {
            server == null -> binding.server
            account.user.isEmpty() -> binding.user
            account.password.isEmpty() -> binding.password
            else -> null
        }
        if (missing != null) {
            missing.requestFocus()
            return
        }

        binding.loginError.text = ""
        setLoggingIn(true)
        loader.load({ XtreamClient.login(account) }) { result ->
            setLoggingIn(false)
            result.onSuccess {
                XtreamAccountStore.save(requireContext(), account)
                binding.password.setText("")
                folders = null
                if (XtreamAccountStore.loadFolders(requireContext(), kind) == null) {
                    showMessage(getString(R.string.xtream_no_folders))
                    chooseFolders()
                } else {
                    state = State.LOADING
                    updateFolders()
                }
            }.onFailure {
                binding.loginError.text = XtreamClient.describeError(requireContext(), it)
                binding.loginBtn.requestFocus()
            }
        }
    }

    private fun showMenu() {
        with (AlertDialog.Builder(requireContext())) {
            setItems(arrayOf(getString(R.string.xtream_refresh),
                getString(R.string.xtream_change_account))) { _, which ->
                if (which == 0) {
                    XtreamClient.clearCache()
                    if (folderAdapter.selected != -1)
                        openFolder(folderAdapter.selected)
                } else {
                    showLogin()
                }
            }
            show()
        }
    }

    // Folders

    private fun startScreen(intent: Intent) {
        host.onOpenScreen()
        startActivity(intent)
    }

    private fun chooseFolders() = startScreen(XtreamFoldersActivity.createIntent(requireContext(), kind))

    private fun updateFolders() {
        val context = requireContext()
        val new = XtreamAccountStore.loadFolders(context, kind)
        if (new != null && new == folders)
            return
        folders = new
        if (new.isNullOrEmpty()) {
            loader.cancel()
            folderAdapter.set(emptyList(), -1)
            coverAdapter.set(emptyList())
            showMessage(getString(R.string.xtream_no_folders))
            return
        }
        val last = XtreamAccountStore.loadLastFolder(context, kind)
        val position = new.indexOfFirst { it.id == last }.coerceAtLeast(0)
        folderAdapter.set(new.map { it.name }, position)
        binding.folderList.scrollToPosition(position)
        openFolder(position, focusCovers = true)
    }

    /** @param focusCovers whether to move on to the covers even if the focus is on a button */
    private fun openFolder(position: Int, focusCovers: Boolean = false) {
        val folder = folders?.getOrNull(position) ?: return
        val context = requireContext().applicationContext
        folderAdapter.select(position)
        XtreamAccountStore.saveLastFolder(context, kind, folder.id)
        val moveOn = focusCovers || binding.retryBtn.hasFocus()
        showState(State.LOADING)
        loader.load({
            val account = XtreamAccountStore.load(context)
                ?: throw XtreamException(XtreamException.Reason.LOGIN)
            XtreamClient.getItems(account, kind, folder.id)
        }) { result ->
            result.onSuccess { items ->
                coverAdapter.set(items)
                binding.coverList.scrollToPosition(0)
                if (items.isEmpty()) {
                    showMessage(getString(R.string.xtream_empty_folder))
                } else {
                    showState(State.COVERS)
                    if (host.canTakeFocus() || (moveOn && binding.foldersBtn.hasFocus()))
                        focusFirstCover()
                }
            }.onFailure {
                showMessage(XtreamClient.describeError(requireContext(), it), canRetry = true)
            }
        }
    }

    // Covers

    private fun focusFirstCover() {
        with (binding.coverList) {
            scrollToPosition(0)
            doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private fun getUrl(item: XtreamItem) = when (kind) {
        XtreamKind.MOVIES -> XtreamUrl.create("movie", item.id, item.extension)
        XtreamKind.SERIES -> null
    }

    private fun openItem(item: XtreamItem) {
        if (kind == XtreamKind.SERIES) {
            startScreen(XtreamSeriesActivity.createIntent(requireContext(), item))
            return
        }
        val url = getUrl(item) ?: return
        host.onOpenScreen()
        XtreamPlayer.play(requireContext(), url, item.name)
    }

    private fun showItemMenu(item: XtreamItem): Boolean {
        val url = getUrl(item) ?: return false
        XtreamPlayer.showMenu(requireContext(), url, item.name) { coverAdapter.updateProgress() }
        return true
    }

    companion object {
        private const val COVERS_PER_ROW = 5

        fun newInstance(kind: XtreamKind) = XtreamLibraryFragment().apply {
            arguments = bundleOf("kind" to kind.name)
        }
    }
}
