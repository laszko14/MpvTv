package `is`.xyz.mpv

import `is`.xyz.mpv.cda.VideoSite
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.look.SectionSwitch
import `is`.xyz.mpv.look.Showcase
import `is`.xyz.mpv.look.WorkStatus
import `is`.xyz.mpv.preferences.PreferenceActivity
import `is`.xyz.mpv.recent.RecentFragment
import `is`.xyz.mpv.recent.VideoSeries
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbHomeFragment
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.databinding.FragmentMainScreenBinding
import `is`.xyz.mpv.tv.TvFragment
import `is`.xyz.mpv.cda.CdaFragment
import `is`.xyz.mpv.xtream.FavoritesFragment
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLibraryFragment
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager

class MainScreenFragment : Fragment(), XtreamLibraryFragment.Host,
    SmbHomeFragment.Host, TvFragment.Host, CdaFragment.Host, FavoritesFragment.Host, RecentFragment.Host,
    MainMenu.Host {

    private lateinit var binding: FragmentMainScreenBinding
    private lateinit var menu: ScreenMenu
    private val isPhone get() = menu is PhoneMenu
    private lateinit var showcase: Showcase
    private lateinit var workStatus: WorkStatus
    private val smbHome
        get() = childFragmentManager.findFragmentById(R.id.smbContainer) as SmbHomeFragment

    private lateinit var filePickerLauncher: ActivityResultLauncher<Intent>
    private lateinit var settingsLauncher: ActivityResultLauncher<Intent>
    private lateinit var playerLauncher: ActivityResultLauncher<Intent>

    private var returningFromPlayer = false
    // set when we open another screen of the app, to tell apart coming back from it and
    // the user opening the app
    private var openedOwnScreen = false
    private var focusFirst = false
    /** When the user has left this screen, 0 if that wasn't yet */
    private var leftAt = 0L
    /** What was open when the system ended the app in the background, until it's shown again */
    private var restored: MainSection? = null

    /** null until it was opened */
    private val tv
        get() = childFragmentManager.findFragmentById(R.id.tvContainer) as? TvFragment

    /** null unless it's open */
    private val cloud
        get() = childFragmentManager.findFragmentById(R.id.libraryContainer) as? SmbHomeFragment

    /** What is shown next to the menu */
    private var section = START
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (menu.handleBack())
                return
            if (section == MainSection.TV && tv?.handleBack() == true)
                return
            // first back to the menu, then back to where the app starts
            if (isPhone) {
                openRecent()
            } else if (binding.libraryContainer.hasFocus() || binding.smbContainer.hasFocus()) {
                menu.focusSection()
            } else {
                openRecent(false)
                menu.focusSection()
            }
        }
    }

    private var prev = ""
    private var prevData: String? = null
    private var prevSeriesTop: String? = null
    private var lastPath = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        childFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) =
                setUpHeader(f, v)
        }, false)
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
        settingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.data?.getBooleanExtra(PreferenceActivity.EXTRA_OPEN_FILES, false) == true)
                openPicker("file")
        }
        playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // we don't care about the result but remember that we've been here
            returningFromPlayer = true
            Log.v(TAG, "returned from player ($it)")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(AppLook.pick(requireContext(), R.layout.fragment_main_screen,
            R.layout.fragment_main_screen_new), container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentMainScreenBinding.bind(view)

        if (PhoneLook.isActive(requireContext())) {
            menu = PhoneMenu(binding, this)
            // otherwise there is a stripe of another color behind the buttons
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                requireActivity().window.isNavigationBarContrastEnforced = false
        } else {
            Utils.handleInsetsAsPadding(binding.root)
            menu = MainMenu(binding, this)
        }
        showcase = Showcase(binding.backdrop, viewLifecycleOwner)
        workStatus = WorkStatus(binding.workStatus,
            { section != MainSection.TV && !binding.menuHint.isVisible },
            { if (section == MainSection.COMPUTER) binding.smbContainer.bottom else binding.libraryContainer.bottom })
        // the backdrop covers all of it
        if (AppLook.isNew(requireContext()) && !isPhone)
            requireActivity().window.setBackgroundDrawable(null)

        leftAt = savedInstanceState?.getLong(STATE_LEFT_AT) ?: 0
        restored = savedInstanceState?.getString(STATE_SECTION)
            ?.let { name -> MainSection.entries.find { it.name == name } }?.takeIf { canKeepPlace() }

        // a new instance is made when it's needed, unless it remembers what the user has seen
        val containers = if (restored == null || restored == MainSection.COMPUTER || restored == MainSection.TV)
            intArrayOf(R.id.libraryContainer, R.id.tvContainer) else intArrayOf(R.id.tvContainer)
        for (id in containers) {
            childFragmentManager.findFragmentById(id)?.let {
                childFragmentManager.beginTransaction().remove(it).commitNow()
            }
        }
        showSection(restored?.takeIf { it != MainSection.TV } ?: START)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)

        // television needs all of the screen, so the menu is there only while it's used
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateTvSize() }
        val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
            if (!isPhone && section == MainSection.TV && new != null && binding.tvContainer.hasFocus())
                menu.isVisible = false
            menu.onFocusChanged(old, new)
            if (!isPhone)
                showcase.onFocusChanged(new)
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) =
                v.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
            override fun onViewDetachedFromWindow(v: View) =
                v.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
        })

        menu.settingsButton.setOnClickListener { openSettings() }

        if (BuildConfig.DEBUG) {
            menu.settingsButton.setOnLongClickListener { showDebugMenu(); true }
        }
    }

    override fun openSettings() {
        openedOwnScreen = true
        settingsLauncher.launch(Intent(context, PreferenceActivity::class.java))
    }

    /** On a phone each section has a header, which shows what is next to it in the menu. */
    private fun setUpHeader(fragment: Fragment, view: View) {
        val shown = when (fragment.id) {
            R.id.smbContainer -> MainSection.COMPUTER
            R.id.tvContainer -> MainSection.TV
            else -> section
        }
        view.findViewById<SectionSwitch>(R.id.sectionSwitch)?.show(shown, ::onSectionClick)
        view.findViewById<View>(R.id.phoneSettingsBtn)?.setOnClickListener { openSettings() }
        updateHeader(view)
    }

    /** The menu has the button for the settings if there is room. */
    private fun updateHeader(view: View) {
        view.findViewById<View>(R.id.phoneSettingsBtn)?.isVisible = !PhoneLook.isLandscape(requireContext())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (menu as? PhoneMenu)?.arrange()
        childFragmentManager.fragments.forEach { fragment -> fragment.view?.let(::updateHeader) }
    }

    override fun onTvFullscreen(isFullscreen: Boolean) {
        if (!isPhone)
            return
        menu.isVisible = !isFullscreen
        // next to the picture, where the camera is
        binding.root.setBackgroundColor(if (isFullscreen) Color.BLACK else Color.TRANSPARENT)
    }

    override fun onSectionClick(section: MainSection) {
        when (section) {
            MainSection.FAVORITES -> openFavorites()
            MainSection.RECENT -> openRecent()
            MainSection.COMPUTER -> {
                showSection(MainSection.COMPUTER)
                focusSmbSection()
            }
            MainSection.CLOUD -> openCloud()
            MainSection.TV -> openTv()
            MainSection.CDA -> openVideoFolders(VideoSite.CDA)
            MainSection.VIDER -> openVideoFolders(VideoSite.VIDER)
            MainSection.MOVIES, MainSection.SERIES, MainSection.CDA_MOVIES, MainSection.CDA_SERIES,
            MainSection.VIDER_MOVIES, MainSection.VIDER_SERIES ->
                openLibrary(section)
        }
    }

    override fun onGroupClick(group: MenuGroup) =
        onSectionClick(MainSection.entries.first { it.group == group })

    override fun onUnfold(group: MenuGroup): Boolean {
        // the list has to be chosen first
        val site = when (group) {
            MenuGroup.CDA -> VideoSite.CDA
            MenuGroup.VIDER -> VideoSite.VIDER
            else -> return false
        }
        if (site.list.getSource(requireContext()) != null)
            return false
        openVideoFolders(site)
        return true
    }

    override fun onStateChanged() = updateBackCallback()

    private fun updateBackCallback() {
        backCallback.isEnabled = section != START || menu.needsBack
    }

    private fun showSection(new: MainSection) {
        if (new != section)
            showcase.clear()
        section = new
        if (new != MainSection.TV)
            menu.isVisible = true
        menu.setSection(new)
        updateBackCallback()
        binding.smbContainer.isVisible = new == MainSection.COMPUTER
        binding.tvContainer.isVisible = new == MainSection.TV
        binding.libraryContainer.isVisible = new != MainSection.COMPUTER && new != MainSection.TV
        // it would keep trying to connect
        if (new != MainSection.CLOUD) {
            cloud?.let { childFragmentManager.beginTransaction().remove(it).commitNow() }
        }
        tv?.setActive(new == MainSection.TV)
    }

    /** @param new one of those with movies or series */
    private fun openLibrary(new: MainSection) {
        val source = when (new.group) {
            MenuGroup.CDA -> TitleSource.CDA
            MenuGroup.VIDER -> TitleSource.VIDER
            else -> TitleSource.ACCOUNT
        }
        val kind = if (new in MOVIE_SECTIONS) XtreamKind.MOVIES else XtreamKind.SERIES
        showSection(new)
        val current = childFragmentManager.findFragmentById(R.id.libraryContainer) as? XtreamLibraryFragment
        if (current != null && current.kind == kind && current.source == source) {
            current.takeFocus()
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, XtreamLibraryFragment.newInstance(source, kind))
            .commitNow()
    }

    private fun openFavorites() {
        showSection(MainSection.FAVORITES)
        val current = childFragmentManager.findFragmentById(R.id.libraryContainer) as? FavoritesFragment
        if (current != null) {
            current.takeFocus()
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, FavoritesFragment())
            .commitNow()
    }

    /** @param takeFocus false to leave the focus in the menu */
    private fun openRecent(takeFocus: Boolean = true) {
        showSection(MainSection.RECENT)
        val current = childFragmentManager.findFragmentById(R.id.libraryContainer) as? RecentFragment
        if (current != null) {
            if (takeFocus)
                current.takeFocus()
            return
        }
        val new = RecentFragment()
        new.focusWhenLoaded = takeFocus
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, new)
            .commitNow()
    }

    /** What the user sees after opening the app */
    private fun openStart() {
        showSection(START)
        // the list takes the focus from there once it's loaded
        menu.focusSection()
        openRecent()
        // some views can't have it before they're laid out
        binding.content.doOnLayout {
            if (section == START && !binding.libraryContainer.hasFocus())
                menu.focusSection()
        }
    }

    private fun openVideoFolders(site: VideoSite) {
        showSection(if (site == VideoSite.CDA) MainSection.CDA else MainSection.VIDER)
        val current = childFragmentManager.findFragmentById(R.id.libraryContainer) as? CdaFragment
        if (current != null && current.site == site) {
            current.takeFocus()
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, CdaFragment.newInstance(site))
            .commitNow()
    }

    /** The computer in another network. It's connected to only while this is open. */
    private fun openCloud() {
        showSection(MainSection.CLOUD)
        cloud?.let {
            it.takeFocus()
            return
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.libraryContainer, SmbHomeFragment.newInstance(SmbComputer.CLOUD))
            .commitNow()
    }

    private fun openTv() {
        updateTvSize()
        if (tv == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.tvContainer, TvFragment())
                .commitNow()
        }
        val wasOpen = section == MainSection.TV
        showSection(MainSection.TV)
        if (wasOpen)
            tv?.takeFocus()
    }

    /** It keeps the size of the screen and is pushed aside by the menu. */
    private fun updateTvSize() {
        // on a phone there is always room for the menu
        if (isPhone)
            return
        val root = binding.root
        val params = binding.tvContainer.layoutParams
        if (MenuStyle.load(requireContext()) == MenuStyle.TOP) {
            val height = root.height - root.paddingTop - root.paddingBottom
            if (height <= 0 || params.height == height)
                return
            params.height = height
        } else {
            val width = root.width - root.paddingLeft - root.paddingRight
            if (width <= 0 || params.width == width)
                return
            params.width = width
        }
        // can't be requested during a layout
        binding.tvContainer.post { binding.tvContainer.requestLayout() }
    }

    override fun focusTvButton() {
        if (isPhone)
            return
        menu.isVisible = true
        binding.content.doOnLayout { menu.focusSection(MainSection.TV) }
    }

    override fun openXtreamLogin() = openLibrary(MainSection.MOVIES)

    override fun openFolders(site: VideoSite) {
        // what has the focus is about to disappear
        menu.focusSection()
        openVideoFolders(site)
    }

    /** Called when the back key is held. */
    fun onBackLongPress() = section == MainSection.TV && tv?.handleLongBack() == true

    override fun onOpenScreen() {
        openedOwnScreen = true
        // there is no file picker to go back to after playing something from the library
        prev = ""
    }

    override fun canTakeFocus(): Boolean {
        val focus = binding.root.rootView.findFocus()
        return focus == null || menu.isFocusAtSection(focus)
    }

    /**
     * @param type "smb" or "file"
     * @param folder where to start, null for the last used one
     * @param seriesTop see [FilePickerActivity.EXTRA_SERIES_TOP]
     */
    private fun openPicker(type: String, folder: String? = null, seriesTop: String? = null) {
        if (prev != type)
            lastPath = ""
        prev = type
        prevData = folder
        prevSeriesTop = seriesTop

        val i = Intent(context, FilePickerActivity::class.java)
        i.putExtra("skip",
            if (type == "smb") FilePickerActivity.SMB_PICKER else FilePickerActivity.FILE_PICKER)
        i.putExtra("allow_dir", true)
        // it is what this screen shows
        i.putExtra("root_elsewhere", true)
        i.putExtra(FilePickerActivity.EXTRA_SERIES_TOP, seriesTop)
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

    override fun openVideo(video: SmbPath) {
        if (video.isDir)
            openPicker("smb", video.toUrl(), video.toUrl())
        else
            playSmbFile(video)
    }

    override fun playRecentFile(path: String) {
        // there is no file picker to go back to
        prev = ""
        playFile(path)
    }

    override fun openRecentSeries(series: VideoSeries) =
        openPicker(if (SmbPath.isSmbUrl(series.folder)) "smb" else "file", series.folder, series.top)

    private fun sectionOf(computer: SmbComputer) = when (computer) {
        SmbComputer.HOME -> MainSection.COMPUTER
        SmbComputer.CLOUD -> MainSection.CLOUD
    }

    override fun canSmbTakeFocus(computer: SmbComputer) =
        section == sectionOf(computer) && canTakeFocus()

    override fun focusSmbButton(computer: SmbComputer) {
        menu.focusSection(sectionOf(computer))
    }

    /** Moves the focus to the first folder or video. If they are still loading this happens later. */
    private fun focusSmbSection() {
        // views can't take the focus before they're laid out
        if (!smbHome.takeFocus())
            binding.content.doOnLayout { menu.focusSection(MainSection.COMPUTER) }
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

    /** On a phone people leave the app for a moment all the time, and want to go on where they were. */
    private fun canKeepPlace() = isPhone && System.currentTimeMillis() - leftAt in 0..KEEP_PLACE_FOR

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_LEFT_AT, leftAt)
        outState.putString(STATE_SECTION, (restored ?: section).name)
    }

    override fun onStart() {
        super.onStart()
        focusFirst = !openedOwnScreen
        openedOwnScreen = false
    }

    override fun onResume() {
        super.onResume()
        if (menu.isOutdated()) {
            requireActivity().recreate()
            return
        }
        val last = restored
        restored = null
        if (last != null)
            onSectionClick(last)
        else if (focusFirst && !canKeepPlace())
            openStart()
        focusFirst = false
        if (returningFromPlayer)
            reopenPicker()
        returningFromPlayer = false
        workStatus.start()
        if (!isPhone)
            showcase.start(binding.root.findFocus())
    }

    override fun onPause() {
        leftAt = System.currentTimeMillis()
        menu.finishMoving()
        showcase.stop()
        workStatus.stop()
        super.onPause()
    }

    /** Shows the picker from which the last file was opened. */
    private fun reopenPicker() {
        // the last used folder takes precedence over the one that was opened
        val folder = prevData?.takeIf { lastPath == "" }
        if (prev != "")
            openPicker(prev, folder, prevSeriesTop)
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
        private const val STATE_LEFT_AT = "left_at"
        private const val STATE_SECTION = "section"
        private const val KEEP_PLACE_FOR = 12 * 3600_000L

        /** Shown when the app is opened, the back key leads there from the others */
        private val START = MainSection.RECENT

        private val MOVIE_SECTIONS = setOf(MainSection.MOVIES, MainSection.CDA_MOVIES, MainSection.VIDER_MOVIES)

        // list of debug or testing activities that can be launched
        private val DEBUG_ACTIVITIES = arrayOf(
            "IntentTestActivity",
            "CodecInfoActivity"
        )
    }
}
