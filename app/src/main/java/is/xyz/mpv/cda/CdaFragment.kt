package `is`.xyz.mpv.cda

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import `is`.xyz.mpv.FilePickerActivity
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.FragmentCdaBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbSettingsDialog
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.XtreamLoader

/** Section of the main screen with the folders on a [VideoSite], where links are added. */
class CdaFragment : Fragment() {
    /** Implemented by the parent fragment */
    interface Host {
        /** Called before another screen of the app is opened */
        fun onOpenScreen()
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canTakeFocus(): Boolean
    }

    private lateinit var binding: FragmentCdaBinding
    private lateinit var adapter: CdaFolderAdapter
    private lateinit var loader: XtreamLoader
    private lateinit var filePicker: ActivityResultLauncher<Intent>

    val site by lazy { VideoSite.valueOf(requireArguments().getString("site")!!) }
    private val host get() = requireParentFragment() as Host

    /** null until loaded */
    private var folders: List<CdaFolder>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val path = it.data?.getStringExtra("path")
            if (it.resultCode == Activity.RESULT_OK && path != null)
                read(path)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(AppLook.pick(requireContext(), R.layout.fragment_cda, R.layout.fragment_cda,
            R.layout.fragment_cda_phone), container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentCdaBinding.bind(view)
        loader = XtreamLoader(viewLifecycleOwner)
        folders = null
        adapter = CdaFolderAdapter {
            host.onOpenScreen()
            startActivity(CdaFolderActivity.createIntent(requireContext(), it, site))
        }
        with (binding) {
            // not on the phone, whose layout has the same IDs
            view.findViewWithTag<TextView>("siteTitle")?.setText(site.title)
            sharedBtn.setText(if (site == VideoSite.CDA) R.string.cda_shared else R.string.vider_shared)
            chooseBtn.isVisible = site == VideoSite.CDA
            listBtn.setOnClickListener {
                ShownLists.showDialog(requireContext(), site) {
                    show(loadShown())
                    takeFocus()
                }
            }
            list.layoutManager = FocusGridLayoutManager(requireContext(), FOLDERS_PER_ROW,
                minWidth = PhoneLook.getItemWidth(requireContext(), R.dimen.phone_tile_width))
            list.setHasFixedSize(true)
            list.adapter = adapter
            chooseBtn.setOnClickListener { chooseSource() }
            sharedBtn.setOnClickListener {
                CdaShareDialog.show(requireActivity() as AppCompatActivity, site)
            }
            accountBtn.setOnClickListener {
                if (site == VideoSite.VIDER)
                    ViderAccountDialog.show(requireActivity() as AppCompatActivity)
                else CdaAccountDialog.show(requireContext()) {
                    activity?.let { CdaSync.start(it as AppCompatActivity) }
                }
            }
            refreshBtn.setOnClickListener {
                val file = site.list.getFile(requireContext())
                if (site.sync.isRunning)
                    site.sync.cancel()
                else if (site != VideoSite.CDA)
                    site.sync.start(requireActivity() as AppCompatActivity)
                else if (file == null || CdaAccountStore.exists(requireContext()))
                    CdaSync.start(requireActivity() as AppCompatActivity)
                else
                    read(file)
            }
        }
        val context = requireContext().applicationContext
        loader.load({ site.list.load(context) }) { result ->
            result.onSuccess {
                show(loadShown())
                if (host.canTakeFocus())
                    takeFocus()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        adapter.updateProgress()
        site.sync.onChange = ::showSync
        site.sync.onOpenScreen = host::onOpenScreen
        ProgressSync.addListener(onSynced)
        showSync()
    }

    override fun onPause() {
        site.sync.onChange = null
        site.sync.onOpenScreen = null
        ProgressSync.removeListener(onSynced)
        super.onPause()
    }

    private val onSynced = ::showSync

    /** Shows how the update is going and what it has changed. */
    private fun showSync() {
        val old = folders ?: return
        val new = loadShown()
        if (new != old) {
            val hadFocus = binding.list.hasFocus()
            show(new)
            // the focused view is gone
            if (hadFocus || host.canTakeFocus())
                takeFocus()
        }
        showButtons()
        showMessage(site.sync.status ?: if (new.isEmpty()) getString(noListText) else null)
    }

    private fun showButtons() {
        val context = requireContext()
        val hasAccount = CdaAccountStore.exists(context)
        binding.listBtn.isVisible = ShownLists.hasSeveral(context, site)
        val shown = ShownLists.getName(context, site)
        binding.listBtn.text = if (shown == null) getString(R.string.shown_list) else getString(R.string.shown_list_name, shown)
        binding.listBtn.isSelected = shown != null
        binding.accountBtn.setText(when {
            site == VideoSite.VIDER -> R.string.vider_account
            hasAccount -> R.string.cda_account
            else -> R.string.cda_login
        })
        binding.refreshBtn.setText(when {
            site.sync.isRunning -> R.string.video_sync_cancel
            site == VideoSite.VIDER -> R.string.vider_sync
            hasAccount -> R.string.cda_sync
            else -> R.string.cda_refresh
        })
        binding.refreshBtn.isVisible = site.sync.isRunning || CdaShare.listComplete(context, site).isNotEmpty() ||
                (site == VideoSite.CDA && (hasAccount || CdaList.getFile(context) != null))
    }

    /** Moves the focus from the menu into this section. */
    fun takeFocus() {
        val current = folders ?: return
        if (current.isEmpty()) {
            (if (site == VideoSite.CDA) binding.accountBtn else binding.sharedBtn).requestFocus()
            return
        }
        with (binding.list) {
            scrollToPosition(0)
            // the views don't exist before that
            doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private val noListText get() = if (site == VideoSite.CDA) R.string.cda_no_list else R.string.vider_no_list

    /** The folders, or only those of the list that the user has chosen */
    private fun loadShown(): List<CdaFolder> {
        val context = requireContext()
        val id = ShownLists.get(context, site) ?: return site.list.load(context)
        return ShownLists.select(context, site, id).filter { it.videos.isNotEmpty() }
    }

    private fun show(new: List<CdaFolder>) {
        folders = new
        adapter.set(new)
        showButtons()
        showMessage(site.sync.status ?: if (new.isEmpty()) getString(noListText) else null)
    }

    private fun showMessage(text: String?) {
        binding.message.isVisible = text != null
        binding.message.text = text
    }

    /** @param source see [CdaList.read] */
    private fun read(source: String) {
        val context = requireContext().applicationContext
        showMessage(getString(R.string.cda_loading))
        loader.load({ CdaList.read(context, source) }) { result ->
            result.onSuccess { new ->
                show(loadShown())
                // there is nothing else that updates those
                if (CdaShare.listComplete(context).isNotEmpty())
                    activity?.let { CdaSync.start(it as AppCompatActivity) }
                val count = new.sumOf { it.videos.size }
                Toast.makeText(context, getString(R.string.cda_updated, count), Toast.LENGTH_LONG).show()
                takeFocus()
            }.onFailure {
                // the old list stays
                Log.w(TAG, "Failed to read the list of videos")
                showMessage(CdaList.describeError(requireContext(), source, it))
            }
        }
    }

    // Choosing a file

    private fun chooseSource() {
        with (AlertDialog.Builder(requireContext())) {
            setTitle(R.string.cda_choose)
            setItems(arrayOf(getString(R.string.tv_add_smb), getString(R.string.tv_add_file))) { _, which ->
                if (which == 1)
                    pickFile(FilePickerActivity.FILE_PICKER)
                else if (SmbAccountStore.load(context, SmbComputer.HOME) == null)
                    SmbSettingsDialog.show(context, SmbComputer.HOME) { pickFile(FilePickerActivity.SMB_PICKER) }
                else
                    pickFile(FilePickerActivity.SMB_PICKER)
            }
            show()
        }
    }

    private fun pickFile(picker: Int) {
        val intent = Intent(context, FilePickerActivity::class.java)
        intent.putExtra("skip", picker)
        host.onOpenScreen()
        filePicker.launch(intent)
    }

    companion object {
        private const val TAG = "mpv"
        private const val FOLDERS_PER_ROW = 3

        fun newInstance(site: VideoSite) = CdaFragment().apply { arguments = bundleOf("site" to site.name) }
    }
}
