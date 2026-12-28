package `is`.xyz.mpv

import `is`.xyz.mpv.preferences.PreferenceActivity
import `is`.xyz.mpv.smb.SmbHomeFragment
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.databinding.FragmentMainScreenBinding
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLibraryFragment
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment

class MainScreenFragment : Fragment(R.layout.fragment_main_screen), XtreamLibraryFragment.Host,
    SmbHomeFragment.Host {
    private lateinit var binding: FragmentMainScreenBinding
    private val smbHome
        get() = childFragmentManager.findFragmentById(R.id.smbContainer) as SmbHomeFragment

    private lateinit var filePickerLauncher: ActivityResultLauncher<Intent>
    private lateinit var playerLauncher: ActivityResultLauncher<Intent>

    private var returningFromPlayer = false
    // set when we open another screen of the app, to tell apart coming back from it and
    // the user opening the app
    private var openedOwnScreen = false
    private var focusFirst = false

    /** What is shown next to the menu, null for the computer */
    private var library: XtreamKind? = null
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            // first back to the menu, then back to the computer
            if (binding.libraryContainer.hasFocus()) {
                menuButton(library).requestFocus()
            } else {
                showSection(null)
                binding.smbBtn.requestFocus()
            }
        }
    }

    private var prev = ""
    private var prevData: String? = null
    private var lastPath = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        filePickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode != Activity.RESULT_OK) {
                return@registerForActivityResult
            }
            it.data?.getStringExtra("last_path")?.let { path ->
                lastPath = path
            }
            it.data?.getStringExtra("path")?.let { path ->
                playFile(path)
                return@registerForActivityResult
            }
            it.data?.getStringArrayExtra("paths")?.let { paths ->
                // need to convert to playlist at this point
                if (paths.size == 1) {
                    playFile(paths[0])
                } else {
                    val memoryUri = Utils.makeMemoryPlaylist(paths.asIterable())
                    playFile(memoryUri)
                }
            }
        }
        playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // we don't care about the result but remember that we've been here
            returningFromPlayer = true
            Log.v(TAG, "returned from player ($it)")
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentMainScreenBinding.bind(view)

        Utils.handleInsetsAsPadding(binding.root)

        // a new instance is made when it's needed
        childFragmentManager.findFragmentById(R.id.libraryContainer)?.let {
            childFragmentManager.beginTransaction().remove(it).commitNow()
        }
        showSection(null)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)

        binding.smbBtn.setOnClickListener {
            showSection(null)
            focusSmbSection()
        }
        binding.moviesBtn.setOnClickListener { openLibrary(XtreamKind.MOVIES) }
        binding.seriesBtn.setOnClickListener { openLibrary(XtreamKind.SERIES) }
        binding.filepickerBtn.setOnClickListener { openPicker("file") }
        binding.settingsBtn.setOnClickListener {
            openedOwnScreen = true
            startActivity(Intent(context, PreferenceActivity::class.java))
        }

        if (BuildConfig.DEBUG) {
            binding.settingsBtn.setOnLongClickListener { showDebugMenu(); true }
        }
    }

    private fun menuButton(kind: XtreamKind?) = when (kind) {
        null -> binding.smbBtn
        XtreamKind.MOVIES -> binding.moviesBtn
        XtreamKind.SERIES -> binding.seriesBtn
    }

    /** @param kind null for the computer */
    private fun showSection(kind: XtreamKind?) {
        library = kind
        backCallback.isEnabled = kind != null
        for (k in listOf(null, XtreamKind.MOVIES, XtreamKind.SERIES))
            menuButton(k).isSelected = k == kind
        binding.smbContainer.isVisible = kind == null
        binding.libraryContainer.isVisible = kind != null
    }

    private fun openLibrary(kind: XtreamKind) {
        val current = childFragmentManager.findFragmentById(R.id.libraryContainer) as? XtreamLibraryFragment
        if (current != null && current.kind == kind) {
            showSection(kind)
            current.takeFocus()
            return
        }
        showSection(kind)
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, XtreamLibraryFragment.newInstance(kind))
            .commitNow()
    }

    override fun onOpenScreen() {
        openedOwnScreen = true
        // there is no file picker to go back to after playing something from the library
        prev = ""
    }

    override fun canTakeFocus(): Boolean {
        val focus = binding.root.rootView.findFocus()
        return focus == null || focus == menuButton(library)
    }

    /**
     * @param type "smb" or "file"
     * @param folder where to start, null for the last used one
     */
    private fun openPicker(type: String, folder: String? = null) {
        if (prev != type)
            lastPath = ""
        prev = type
        prevData = folder

        val i = Intent(context, FilePickerActivity::class.java)
        i.putExtra("skip",
            if (type == "smb") FilePickerActivity.SMB_PICKER else FilePickerActivity.FILE_PICKER)
        i.putExtra("allow_dir", true)
        // it is what this screen shows
        i.putExtra("root_elsewhere", true)
        val path = folder ?: lastPath
        if (path != "")
            i.putExtra("default_path", path)
        openedOwnScreen = true
        filePickerLauncher.launch(i)
    }

    override fun openSmbFolder(folder: SmbPath) = openPicker("smb", folder.toUrl())

    override fun playSmbFile(file: SmbPath) {
        // there is no file picker to go back to
        prev = ""
        playFile(file.toUrl())
    }

    override fun canSmbTakeFocus() = library == null && canTakeFocus()

    override fun focusSmbButton() {
        binding.smbBtn.requestFocus()
    }

    /** Moves the focus to the first folder or video. If they are still loading this happens later. */
    private fun focusSmbSection() {
        // views can't take the focus before they're laid out
        if (!smbHome.takeFocus())
            binding.smbBtn.doOnLayout { it.requestFocus() }
    }

    private fun showDebugMenu() {
        assert(BuildConfig.DEBUG)
        val context = requireContext()
        with (AlertDialog.Builder(context)) {
            setItems(DEBUG_ACTIVITIES) { dialog, idx ->
                dialog.dismiss()
                val intent = Intent(Intent.ACTION_MAIN)
                intent.setClassName(context, "${context.packageName}.${DEBUG_ACTIVITIES[idx]}")
                startActivity(intent)
            }
            create().show()
        }
    }

    override fun onStart() {
        super.onStart()
        focusFirst = !openedOwnScreen
        openedOwnScreen = false
    }

    override fun onResume() {
        super.onResume()
        if (focusFirst) {
            showSection(null)
            focusSmbSection()
        }
        focusFirst = false
        if (returningFromPlayer)
            reopenPicker()
        returningFromPlayer = false
    }

    /** Shows the picker from which the last file was opened. */
    private fun reopenPicker() {
        // the last used folder takes precedence over the one that was opened
        val folder = prevData?.takeIf { lastPath == "" }
        if (prev != "")
            openPicker(prev, folder)
    }

    private fun playFile(filepath: String) {
        val i: Intent
        if (filepath.startsWith("content://")) {
            i = Intent(Intent.ACTION_VIEW, Uri.parse(filepath))
        } else {
            i = Intent()
            // if we pass 'filepath' it will go directly to mpv without any processing
            i.putExtra("filepath", filepath)
        }
        i.setClass(requireContext(), MPVActivity::class.java)
        openedOwnScreen = true
        playerLauncher.launch(i)
    }

    companion object {
        private const val TAG = "mpv"

        // list of debug or testing activities that can be launched
        private val DEBUG_ACTIVITIES = arrayOf(
            "IntentTestActivity",
            "CodecInfoActivity"
        )
    }
}
