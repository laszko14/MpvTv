package `is`.xyz.mpv.smb

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import `is`.xyz.mpv.FilePickerActivity
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.MainMenu
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.databinding.FragmentSmbHomeBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.XtreamLoader
import java.io.IOException

/** Section of the main screen with the folders and videos at the top of a configured computer. */
class SmbHomeFragment : Fragment() {
    /** Implemented by the parent fragment */
    interface Host {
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
        adapter = SmbTileAdapter(
            { if (it.isDir) host.openSmbFolder(it) else host.playSmbFile(it) }, ::showFileMenu)
        with (binding) {
            list.layoutManager = FocusGridLayoutManager(requireContext(), MainMenu.getCoversPerRow(requireContext()),
                alignTop = AppLook.isNew(requireContext()),
                minWidth = PhoneLook.getItemWidth(requireContext(), R.dimen.phone_cover_width))
            list.setHasFixedSize(true)
            list.adapter = adapter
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
        refresh()
    }

    override fun onPause() {
        handler.removeCallbacks(retryRunnable)
        super.onPause()
    }

    /**
     * Moves the focus to the first tile, or to what can be done if there are none.
     * @return false if there is nothing yet, the focus is then taken later if the host permits it
     */
    fun takeFocus(): Boolean {
        when (state) {
            State.CONTENT -> with (binding.list) {
                scrollToPosition(0)
                // the tiles don't exist before that
                doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
            }
            State.MESSAGE -> (if (binding.retryBtn.isVisible) binding.retryBtn else binding.settingsBtn)
                .doOnLayout { it.requestFocus() }
            else -> return false
        }
        return true
    }

    private fun showState(new: State) {
        val changed = new != state
        if (changed && binding.root.hasFocus())
            host.focusSmbButton(computer)
        state = new
        with (binding) {
            progress.isVisible = new == State.LOADING
            message.isVisible = new != State.CONTENT
            buttons.isVisible = new == State.MESSAGE
            list.isVisible = new == State.CONTENT
        }
        if (changed && host.canSmbTakeFocus(computer))
            takeFocus()
    }

    /** @param canRetry false if the settings have to be entered first */
    private fun showMessage(text: String, canRetry: Boolean) {
        adapter.set(emptyList())
        with (binding) {
            message.text = text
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
            binding.message.setText(R.string.smb_connecting)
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
    private fun showFileMenu(file: SmbPath) {
        with (AlertDialog.Builder(requireContext())) {
            setTitle(file.name)
            setItems(arrayOf(getString(R.string.watch_mark_done), getString(R.string.watch_mark_not_done))) {
                    _, which ->
                WatchProgress.setDone(context, file.toUrl(), which == 0)
                adapter.updateState()
            }
            show()
        }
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
