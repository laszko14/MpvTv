package `is`.xyz.mpv

import `is`.xyz.mpv.preferences.PreferenceActivity
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbHomeFragment
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.databinding.FragmentMainScreenBinding
import `is`.xyz.mpv.tv.TvFragment
import `is`.xyz.mpv.cda.CdaFragment
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLibraryFragment
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment

class MainScreenFragment : Fragment(R.layout.fragment_main_screen), XtreamLibraryFragment.Host,
    SmbHomeFragment.Host, TvFragment.Host, CdaFragment.Host {
    private enum class Section { COMPUTER, TV, CDA, MOVIES, SERIES, CLOUD }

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

    /** null until it was opened */
    private val tv
        get() = childFragmentManager.findFragmentById(R.id.tvContainer) as? TvFragment

    /** null unless it's open */
    private val cloud
        get() = childFragmentManager.findFragmentById(R.id.libraryContainer) as? SmbHomeFragment

    /** What is shown next to the menu */
    private var section = Section.COMPUTER
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (section == Section.TV && tv?.handleBack() == true)
                return
            // first back to the menu, then back to the computer
            if (binding.libraryContainer.hasFocus()) {
                menuButton(section).requestFocus()
            } else {
                showSection(Section.COMPUTER)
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
        for (id in intArrayOf(R.id.libraryContainer, R.id.tvContainer)) {
            childFragmentManager.findFragmentById(id)?.let {
                childFragmentManager.beginTransaction().remove(it).commitNow()
            }
        }
        showSection(Section.COMPUTER)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)

        // television needs all of the screen, so the menu is there only while it's used
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateTvWidth() }
        val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, new ->
            if (section == Section.TV && new != null && binding.tvContainer.hasFocus())
                binding.menu.isVisible = false
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) =
                v.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
            override fun onViewDetachedFromWindow(v: View) =
                v.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
        })

        binding.smbBtn.setOnClickListener {
            showSection(Section.COMPUTER)
            focusSmbSection()
        }
        binding.tvBtn.setOnClickListener { openTv() }
        binding.cdaBtn.setOnClickListener { openCda() }
        binding.moviesBtn.setOnClickListener { openLibrary(XtreamKind.MOVIES) }
        binding.seriesBtn.setOnClickListener { openLibrary(XtreamKind.SERIES) }
        binding.smbCloudBtn.setOnClickListener { openCloud() }
        binding.filepickerBtn.setOnClickListener { openPicker("file") }
        binding.settingsBtn.setOnClickListener {
            openedOwnScreen = true
            startActivity(Intent(context, PreferenceActivity::class.java))
        }

        if (BuildConfig.DEBUG) {
            binding.settingsBtn.setOnLongClickListener { showDebugMenu(); true }
        }
    }

    private fun menuButton(section: Section) = when (section) {
        Section.COMPUTER -> binding.smbBtn
        Section.TV -> binding.tvBtn
        Section.CDA -> binding.cdaBtn
        Section.MOVIES -> binding.moviesBtn
        Section.SERIES -> binding.seriesBtn
        Section.CLOUD -> binding.smbCloudBtn
    }

    private fun showSection(new: Section) {
        section = new
        backCallback.isEnabled = new != Section.COMPUTER
        for (s in Section.entries)
            menuButton(s).isSelected = s == new
        if (new != Section.TV)
            binding.menu.isVisible = true
        binding.smbContainer.isVisible = new == Section.COMPUTER
        binding.tvContainer.isVisible = new == Section.TV
        binding.libraryContainer.isVisible = new == Section.CDA || new == Section.MOVIES ||
            new == Section.SERIES || new == Section.CLOUD
        // it would keep trying to connect
        if (new != Section.CLOUD) {
            cloud?.let { childFragmentManager.beginTransaction().remove(it).commitNow() }
        }
        tv?.setActive(new == Section.TV)
    }

    private fun openLibrary(kind: XtreamKind) {
        showSection(if (kind == XtreamKind.MOVIES) Section.MOVIES else Section.SERIES)
        val current = childFragmentManager.findFragmentById(R.id.libraryContainer) as? XtreamLibraryFragment
        if (current != null && current.kind == kind) {
            current.takeFocus()
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, XtreamLibraryFragment.newInstance(kind))
            .commitNow()
    }

    private fun openCda() {
        showSection(Section.CDA)
        val current = childFragmentManager.findFragmentById(R.id.libraryContainer) as? CdaFragment
        if (current != null) {
            current.takeFocus()
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, CdaFragment())
            .commitNow()
    }

    /** The computer in another network. It's connected to only while this is open. */
    private fun openCloud() {
        showSection(Section.CLOUD)
        cloud?.let {
            it.takeFocus()
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, SmbHomeFragment.newInstance(SmbComputer.CLOUD))
            .commitNow()
    }

    private fun openTv() {
        updateTvWidth()
        if (tv == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.tvContainer, TvFragment())
                .commitNow()
        }
        val wasOpen = section == Section.TV
        showSection(Section.TV)
        if (wasOpen)
            tv?.takeFocus()
    }

    /** It keeps the width of the screen and is pushed aside by the menu. */
    private fun updateTvWidth() {
        val width = binding.root.width - binding.root.paddingLeft - binding.root.paddingRight
        val params = binding.tvContainer.layoutParams
        if (width <= 0 || params.width == width)
            return
        params.width = width
        // can't be requested during a layout
        binding.tvContainer.post { binding.tvContainer.requestLayout() }
    }

    override fun focusTvButton() {
        binding.menu.isVisible = true
        binding.tvBtn.doOnLayout { it.requestFocus() }
    }

    override fun openXtreamLogin() = openLibrary(XtreamKind.MOVIES)

    /** Called when the back key is held. */
    fun onBackLongPress() = section == Section.TV && tv?.handleLongBack() == true

    override fun onOpenScreen() {
        openedOwnScreen = true
        // there is no file picker to go back to after playing something from the library
        prev = ""
    }

    override fun canTakeFocus(): Boolean {
        val focus = binding.root.rootView.findFocus()
        return focus == null || focus == menuButton(section)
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

    private fun sectionOf(computer: SmbComputer) = when (computer) {
        SmbComputer.HOME -> Section.COMPUTER
        SmbComputer.CLOUD -> Section.CLOUD
    }

    override fun canSmbTakeFocus(computer: SmbComputer) =
        section == sectionOf(computer) && canTakeFocus()

    override fun focusSmbButton(computer: SmbComputer) {
        menuButton(sectionOf(computer)).requestFocus()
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
            showSection(Section.COMPUTER)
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
