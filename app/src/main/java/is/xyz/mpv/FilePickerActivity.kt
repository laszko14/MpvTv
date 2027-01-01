package `is`.xyz.mpv

import `is`.xyz.filepicker.AbstractFilePickerFragment
import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.preference.PreferenceManager
import android.util.Log
import android.view.*
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.util.Predicate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.filepicker.DocumentPickerFragment
import `is`.xyz.filepicker.FilePickerFragment
import `is`.xyz.mpv.databinding.FragmentFilepickerChoiceBinding
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbCover
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.smb.SmbPickerFragment
import java.io.File
import java.io.FileFilter
import kotlin.concurrent.thread

class FilePickerActivity : AppCompatActivity(), AbstractFilePickerFragment.OnFilePickedListener {
    private var fragment: MPVFilePickerFragment? = null
    private var fragment2: MPVDocumentPickerFragment? = null
    private var fragment3: SmbPickerFragment? = null

    private var lastSeenInsets: WindowInsets? = null

    private var allowPickingDirectory = false
    private var picksPicture = false

    private var documentOpener = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri ->
            finishWithResult(RESULT_OK, uri.toString())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        Log.v(TAG, "FilePickerActivity: created")

        setContentView(R.layout.activity_filepicker)
        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        toolbar.overflowIcon = ContextCompat.getDrawable(this, R.drawable.ic_more_tile)
        setSupportActionBar(toolbar)
        supportActionBar?.title = ""
        supportActionBar?.hide()

        onBackPressedDispatcher.addCallback(this) {
            onBackPressedImpl()
        }

        // The basic issue we have here is this: https://stackoverflow.com/questions/31190612/
        // Some part of the view hierarchy swallows the insets during fragment transitions
        // and it's impossible to invoke this calculation a second time (requestApplyInsets doesn't help).
        // For that reason I wrote this creative workaround, it works surprisingly well.
        findViewById<View>(R.id.fragment_container_view).setOnApplyWindowInsetsListener { _, insets ->
            lastSeenInsets = WindowInsets(insets)
            insets
        }

        // The toolbar covers the area behind the status bar, so the list must not do it too.
        val toolbarPadding = toolbar.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            if (!toolbar.isVisible)
                return@setOnApplyWindowInsetsListener insets
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            toolbar.updatePadding(top = toolbarPadding + bars.top)
            WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.systemBars(),
                    Insets.of(bars.left, 0, bars.right, bars.bottom))
                .build()
        }

        allowPickingDirectory = intent.getBooleanExtra("allow_dir", false)
        picksPicture = intent.getBooleanExtra(EXTRA_PICTURES, false)

        when (intent.getIntExtra("skip", -1)) {
            URL_DIALOG -> {
                showUrlDialog()
                return
            }
            FILE_PICKER -> {
                initFilePicker()
                return
            }
            DOC_PICKER -> {
                val root = Uri.parse(intent.getStringExtra("root")!!)
                initDocPicker(root)
                return
            }
            SMB_PICKER -> {
                initSmbPicker(SmbComputer.HOME)
                return
            }
            SMB_CLOUD_PICKER -> {
                initSmbPicker(SmbComputer.CLOUD)
                return
            }
        }

        // Ask the user what he wants
        val args = Bundle().apply {
            putString("title", intent.getStringExtra("title"))
            putBoolean("allow_document", intent.getBooleanExtra("allow_document", false))
        }
        with (supportFragmentManager.beginTransaction()) {
            setReorderingAllowed(true)
            add(R.id.fragment_container_view, ChoiceFragment::class.java, args, null)
            commit()
        }
    }

    private fun doUiTweaks() {
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // Part 2 of the workaround: apply the insets to the recycler so it can
        // take them into account.
        val recycler: RecyclerView = findViewById(android.R.id.list)
        lastSeenInsets?.let { recycler.onApplyWindowInsets(lastSeenInsets) }
    }

    private val fileFilter get() = if (picksPicture) PICTURE_FILE_FILTER else MEDIA_FILE_FILTER
    private val smbFilter get() = if (picksPicture) PICTURE_SMB_FILTER else MEDIA_SMB_FILTER

    private fun getFilterState(): Boolean {
        if (picksPicture)
            return true
        with (PreferenceManager.getDefaultSharedPreferences(this)) {
            // naming is a legacy leftover
            return getBoolean("MainActivity_filter_state", false)
        }
    }

    private fun saveFilterState(enabled: Boolean) {
        with (PreferenceManager.getDefaultSharedPreferences(this).edit()) {
            this.putBoolean("MainActivity_filter_state", enabled)
            apply()
        }
    }

    private fun inflateOptionsMenu(menu: Menu) {
        menuInflater.inflate(R.menu.menu_filepicker, menu)
        // document picker does not have a concept of storages
        if (fragment == null)
            menu.findItem(R.id.action_external_storage).isVisible = false
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val uiModeManager = getSystemService(UI_MODE_SERVICE) as UiModeManager
        if (uiModeManager.currentModeType != Configuration.UI_MODE_TYPE_TELEVISION) {
            inflateOptionsMenu(menu)
        } else {
            // add a dummy menu item so the menu icon shows up, even though you can't use it on TV.
            // it is instead opened via dpad keys
            menu.add(Menu.NONE, Menu.NONE, Menu.NONE, "...")
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_external_storage -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                    val path = Environment.getExternalStorageDirectory()
                    fragment!!.goToDir(path) // attempt to do something useful
                    return true
                }

                val vols = Utils.getStorageVolumes(this)

                with (AlertDialog.Builder(this)) {
                    setItems(vols.map { it.description }.toTypedArray()) { dialog, item ->
                        val vol = vols[item]
                        with (fragment!!) {
                            root = vol.path
                            goToDir(vol.path)
                        }
                        dialog.dismiss()
                    }
                    show()
                }
                return true
            }
            R.id.action_file_filter -> {
                var old = false
                fragment?.apply {
                    old = filterPredicate != null
                    filterPredicate = if (!old) fileFilter else null
                }
                fragment2?.apply {
                    old = filterPredicate != null
                    filterPredicate = if (!old) MEDIA_DOC_FILTER else null
                }
                fragment3?.apply {
                    old = filterPredicate != null
                    filterPredicate = if (!old) smbFilter else null
                }
                with (Toast.makeText(this, "", Toast.LENGTH_SHORT)) {
                    setText(if (!old) R.string.notice_show_media_files else R.string.notice_show_all_files)
                    show()
                }
                if (!picksPicture)
                    saveFilterState(!old)
                return true
            }
            else -> return false
        }
    }

    private fun initFilePicker() {
        // Create fragment first
        if (fragment == null) {
            fragment = MPVFilePickerFragment()
            fragment!!.setSeriesTop(intent.getStringExtra(EXTRA_SERIES_TOP)?.let { File(it) })
            with (supportFragmentManager.beginTransaction()) {
                setReorderingAllowed(true)
                add(R.id.fragment_container_view, fragment!!, null)
                runOnCommit { doUiTweaks() }
                commit()
            }
        }
        supportActionBar?.show()

        if (!FilePickerFragment.hasPermission(this, File("/"))) {
            Log.v(TAG, "FilePickerActivity: waiting for file picker permission")
            return
        }

        Log.v(TAG, "FilePickerActivity: showing file picker")
        val sharedPrefs = PreferenceManager.getDefaultSharedPreferences(this)

        if (getFilterState())
            fragment!!.filterPredicate = fileFilter

        var defaultPathStr = intent.getStringExtra("default_path")
        if (defaultPathStr.isNullOrEmpty()) {
            // TODO: rework or remove this setting
            defaultPathStr = sharedPrefs.getString("default_file_manager_path",
                Environment.getExternalStorageDirectory().path)
        }
        val defaultPath = File(defaultPathStr!!)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // check that the preferred path is inside a storage volume
            val vols = Utils.getStorageVolumes(this)
            var vol = vols.find { defaultPath.startsWith(it.path) }
            if (vol == null) {
                // looks like it wasn't
                Log.w(TAG, "default path set to \"$defaultPath\" but no such storage volume")
                vol = vols.firstOrNull()
                if (vol == null) {
                    Log.e(TAG, "can't find any volumes at all!")
                } else {
                    with(fragment!!) {
                        root = vol.path
                        goToDir(vol.path)
                    }
                }
            } else {
                with (fragment!!) {
                    root = vol.path
                    goToDir(defaultPath)
                }
            }
        } else {
            // Old device: go to preferred path but don't restrict root
            fragment!!.goToDir(defaultPath)
        }
    }

    override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
        // If up is pressed at the header element display the usual options menu as a popup menu
        // to make it usable on Android TV.
        var openMenu = false
        if (ev.action == KeyEvent.ACTION_DOWN && ev.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            val recycler: RecyclerView = findViewById(android.R.id.list)
            val holder = try {
                window.currentFocus?.let { recycler.getChildViewHolder(it) }
            } catch (e: IllegalArgumentException) {
                null
            }
            openMenu = (holder is AbstractFilePickerFragment<*>.HeaderViewHolder)
        }
        if (openMenu) {
            PopupMenu(this, findViewById(R.id.context_anchor)).apply {
                setOnMenuItemClickListener {
                    this@FilePickerActivity.onOptionsItemSelected(it)
                }
                this@FilePickerActivity.inflateOptionsMenu(menu)
                show()
            }
            return true
        }

        return super.dispatchKeyEvent(ev)
    }

    private fun initDocPicker(root: Uri) {
        Log.v(TAG, "FilePickerActivity: showing document picker at \"$root\"")
        assert(fragment2 == null)
        fragment2 = MPVDocumentPickerFragment(root)
        supportActionBar?.show()

        val defaultPathStr = intent.getStringExtra("default_path")
        if (!defaultPathStr.isNullOrEmpty()) {
            fragment2!!.apply {
                goToDir(pathFromString(defaultPathStr))
            }
        }

        if (getFilterState())
            fragment2!!.filterPredicate = MEDIA_DOC_FILTER

        with (supportFragmentManager.beginTransaction()) {
            setReorderingAllowed(true)
            add(R.id.fragment_container_view, fragment2!!, null)
            runOnCommit { doUiTweaks() }
            commit()
        }
    }

    /** @param default which computer to show, unless there is a path to start from */
    private fun initSmbPicker(default: SmbComputer) {
        Log.v(TAG, "FilePickerActivity: showing SMB picker")
        assert(fragment3 == null)
        val startPath = intent.getStringExtra("default_path")
            ?.takeIf { SmbPath.isSmbUrl(it) }?.let { SmbPath.fromUrl(it, true) }
        val computer = startPath?.computer ?: default
        val account = SmbAccountStore.apply(this, computer)
        fragment3 = SmbPickerFragment()
        fragment3!!.computer = computer
        fragment3!!.isRootElsewhere = intent.getBooleanExtra("root_elsewhere", false)
        fragment3!!.seriesTop = intent.getStringExtra(EXTRA_SERIES_TOP)
            ?.takeIf { SmbPath.isSmbUrl(it) }?.let { SmbPath.fromUrl(it, true) }
        supportActionBar?.show()

        // the settings could've been changed in the meantime
        if (startPath != null && account != null && startPath.share in account.shares)
            fragment3!!.goToDir(startPath)

        if (getFilterState())
            fragment3!!.filterPredicate = smbFilter

        with (supportFragmentManager.beginTransaction()) {
            setReorderingAllowed(true)
            add(R.id.fragment_container_view, fragment3!!, null)
            runOnCommit { doUiTweaks() }
            commit()
        }
    }

    private fun showUrlDialog() {
        Log.v(TAG, "FilePickerActivity: showing url dialog")
        val helper = Utils.OpenUrlDialog(this)
        with (helper) {
            builder.setPositiveButton(R.string.dialog_ok) { _, _ ->
                finishWithResult(RESULT_OK, helper.text)
            }
            builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
            builder.setOnCancelListener { finishWithResult(RESULT_CANCELED) }
            create().show()
        }
    }

    private fun onBackPressedImpl() {
        fragment?.apply {
            if (!isBackTop) {
                goUp()
                return
            }
        }
        fragment2?.apply {
            if (!isBackTop) {
                goUp()
                return
            }
        }
        fragment3?.apply {
            if (!isBackTop) {
                goUp()
                return
            }
        }
        finishWithResult(RESULT_CANCELED)
    }

    private fun finishWithResult(code: Int, path: String? = null, paths: Array<String>? = null) {
        val result = Intent()
        fragment?.apply {
            result.putExtra("last_path", pathToString(currentDir))
        }
        fragment2?.apply {
            result.putExtra("last_path", pathToString(currentDir))
        }
        fragment3?.apply {
            result.putExtra("last_path", pathToString(currentDir))
        }
        if (paths != null) {
            result.putExtra("paths", paths)
            Log.v(TAG, "FilePickerActivity: picked ${paths.size} paths")
        } else if (path != null) {
            result.putExtra("path", path)
            Log.v(TAG, "FilePickerActivity: picked \"$path\"")
        } else {
            Log.v(TAG, "FilePickerActivity: nothing picked")
        }
        setResult(code, result)
        finish()
    }

    // Listener methods

    override fun onFilePicked(file: File) = finishWithResult(RESULT_OK, file.absolutePath)

    override fun onDirPicked(dir: File) {
        if (allowPickingDirectory)
            finishWithResult(RESULT_OK, dir.absolutePath)
    }

    override fun onDocumentPicked(uri: Uri, isDir: Boolean) {
        fragment3?.let { return onSmbPicked(uri.toString(), isDir) }

        val f = fragment2!!
        if (!isDir)
            return finishWithResult(RESULT_OK, f.pathToString(uri))
        if (!allowPickingDirectory)
            return
        // mpv doesn't know about child items of content URLs, but we can do it here
        // (this won't do recursive on-demand expansion like normal file paths do)
        val items = f.listDir(uri)
        val paths = items.filter { !it.isDirectory }.map { f.pathToString(it.uri) }.toTypedArray()
        if (paths.isNotEmpty())
            finishWithResult(RESULT_OK, null, paths)
    }

    private fun onSmbPicked(url: String, isDir: Boolean) {
        if (!isDir)
            return finishWithResult(RESULT_OK, url)
        if (!allowPickingDirectory)
            return
        // same as for document trees above, but this needs the network
        thread {
            val paths = try {
                SmbPickerFragment.listSorted(SmbPath.fromUrl(url, true), MEDIA_SMB_FILTER)
                    .filter { !it.isDir }.map { it.toUrl() }.toTypedArray()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to list SMB directory", e)
                emptyArray()
            }
            runOnUiThread {
                if (paths.isNotEmpty() && !isFinishing)
                    finishWithResult(RESULT_OK, null, paths)
            }
        }
    }

    override fun onPermissionGranted() {
        assert(fragment != null)
        // re-init file picker with correct paths
        initFilePicker()
    }

    override fun onCancelled() = finishWithResult(RESULT_CANCELED)

    class ChoiceFragment : Fragment(R.layout.fragment_filepicker_choice) {
        private lateinit var binding: FragmentFilepickerChoiceBinding

        private fun removeMyself() {
            with (requireActivity().supportFragmentManager.beginTransaction()) {
                setReorderingAllowed(true)
                remove(this@ChoiceFragment)
                commit()
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            binding = FragmentFilepickerChoiceBinding.bind(view)

            binding.message.text = requireArguments().getString("title")
            binding.fileBtn.setOnClickListener {
                removeMyself()
                (activity as FilePickerActivity).initFilePicker()
            }
            binding.urlBtn.setOnClickListener {
                // leave visible, dialog will exit anyway
                (activity as FilePickerActivity).showUrlDialog()
            }
            binding.docBtn.setOnClickListener {
                (activity as FilePickerActivity).documentOpener.launch(arrayOf("*/*"))
            }
            binding.smbBtn.setOnClickListener {
                removeMyself()
                (activity as FilePickerActivity).initSmbPicker(SmbComputer.HOME)
            }
            binding.smbCloudBtn.setOnClickListener {
                removeMyself()
                (activity as FilePickerActivity).initSmbPicker(SmbComputer.CLOUD)
            }
            if (SmbAccountStore.load(requireContext(), SmbComputer.HOME) == null)
                binding.smbBtn.visibility = View.GONE
            if (SmbAccountStore.load(requireContext(), SmbComputer.CLOUD) == null)
                binding.smbCloudBtn.visibility = View.GONE
            if (!requireArguments().getBoolean("allow_document", false))
                binding.docBtn.visibility = View.GONE
        }
    }

    companion object {
        private const val TAG = "mpv"

        private val MEDIA_FILE_FILTER = FileFilter { file ->
            file.isDirectory || Utils.MEDIA_EXTENSIONS.contains(file.extension.lowercase())
        }

        private val MEDIA_DOC_FILTER = Predicate<DocumentPickerFragment.Document> { doc ->
            if (doc.isDirectory) {
                true
            } else {
                val ext = doc.displayName.substringAfterLast('.', "")
                Utils.MEDIA_EXTENSIONS.contains(ext.lowercase())
            }
        }

        val MEDIA_SMB_FILTER = { file: SmbPath ->
            // the cover is already on the tile of the folder
            file.isDir || (!SmbCover.isCover(file) && Utils.MEDIA_EXTENSIONS.contains(
                file.name.substringAfterLast('.', "").lowercase()))
        }

        private val PICTURE_FILE_FILTER = FileFilter { file ->
            file.isDirectory || file.extension.lowercase() in SmbCover.EXTENSIONS
        }

        private val PICTURE_SMB_FILTER = { file: SmbPath ->
            file.isDir || file.name.substringAfterLast('.', "").lowercase() in SmbCover.EXTENSIONS
        }

        /** Whether the user is to choose a picture instead of something to play */
        const val EXTRA_PICTURES = "pictures"

        /**
         * Folder of the series that the user wants to continue. Going back ends there, and the
         * episode after the last watched one is selected.
         */
        const val EXTRA_SERIES_TOP = "series_top"

        // values for "skip" in intent
        const val URL_DIALOG = 0
        const val FILE_PICKER = 1
        const val DOC_PICKER = 2
        const val SMB_PICKER = 3
        const val SMB_CLOUD_PICKER = 4
    }
}
