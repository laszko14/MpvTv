package `is`.xyz.mpv.tv

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import `is`.xyz.mpv.CenterLinearLayoutManager
import `is`.xyz.mpv.FilePickerActivity
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.MenuPage
import `is`.xyz.mpv.MenuRow
import `is`.xyz.mpv.PlayerMenu
import `is`.xyz.mpv.ProgressLineStyle
import `is`.xyz.mpv.R
import `is`.xyz.mpv.SidePanelMenu
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.FragmentTvBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.smb.SmbSettingsDialog
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamLoader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Section of the main screen with TV channels.
 *
 * Preview and full screen are the same view that only changes its size, so that the channel goes on
 * playing. What is on the screen from left to right: the main menu (not part of this), the drawer with
 * lists and groups, and the channels with their programmes. The first two push the rest aside.
 */
class TvFragment : Fragment(), TvGuideAdapter.Host {
    /** Implemented by the parent fragment */
    interface Host {
        /** Whether the focus may be moved here, that is the user isn't doing something else */
        fun canTakeFocus(): Boolean
        /** Shows the main menu and moves the focus to it. It has to go away when the focus comes back. */
        fun focusTvButton()
        /** Has to be called before opening another activity. */
        fun onOpenScreen()
        /** Opens the section where the Xtream account can be entered. */
        fun openXtreamLogin()
        /** Called when a channel starts or stops to fill the screen. */
        fun onTvFullscreen(isFullscreen: Boolean)
    }

    private enum class State { LOADING, MESSAGE, CONTENT }

    private lateinit var binding: FragmentTvBinding
    private lateinit var player: TvPlayer
    /** null unless this is a phone */
    private var phone: TvPhoneLayout? = null
    private lateinit var schedule: TvScheduleCache
    private lateinit var guideAdapter: TvGuideAdapter
    private lateinit var drawerAdapter: TvDrawerAdapter
    private lateinit var channelAdapter: TvChannelAdapter
    private lateinit var loader: XtreamLoader
    private lateinit var refreshLoader: XtreamLoader
    private lateinit var guideLoader: XtreamLoader
    private lateinit var archiveLoader: XtreamLoader
    private lateinit var filePicker: ActivityResultLauncher<Intent>
    private var pickedType = TvListType.FILE

    private val host get() = requireParentFragment() as Host
    private val handler = Handler(Looper.getMainLooper())

    /** Whether this section is the one that is shown */
    private var isActive = false
    private var state: State? = null
    private var isDrawerOpen = false
    /** The drawer was opened only until something is loaded */
    private var leaveDrawer = false
    private var isFullscreen = false
    private var messageAction: () -> Unit = {}

    private var lists = emptyList<TvList>()
    private var list: TvList? = null
    /** All channels of the list, null until loaded */
    private var source: TvPlaylist? = null
    private var hiddenGroups = emptySet<String>()
    /** What is left of [source] without the hidden groups */
    private var playlist = TvPlaylist(emptyList(), emptyList())
    /** ID, null for all channels */
    private var group: String? = null
    private var favorites = emptyList<String>()
    private var isGuideLoading = false
    /** Whether the user is changing the order of the channels */
    private var isSorting = false
    /** Whether that isn't saved yet */
    private var hasMoved = false
    /** to open the choice of groups by itself only once */
    private var askedForGroups = false

    override val window = TvGuideWindow()

    // What is being played
    private var playing: TvChannel? = null
    /** Where to look for the next channel */
    private var playingFrom = emptyList<TvChannel>()
    private var playingTitle = ""
    /** What is being watched from the archive, null if this is live */
    private var archived: TvProgramme? = null
    /** Everything else that could be watched there */
    private var archivedFrom = emptyList<TvProgramme>()
    /** Where the user is skipping to, null if not */
    private var seekTarget: Long? = null
    private var savedPosition = 0L
    /** What the user is switching to, as long as keys are still being pressed */
    private var zapTarget: TvChannel? = null
    private var isPausing = false
    private var typedNumber = ""
    private var openMenu: SidePanelMenu? = null
    private var openDialog: Dialog? = null

    private val tickRunnable = Runnable { tick() }
    private val zapRunnable = Runnable { commitZap() }
    private val hideInfoRunnable = Runnable { hideInfoBar() }
    private val seekRunnable = Runnable { commitSeek() }
    private val positionRunnable = Runnable { updatePosition() }
    private val numberRunnable = Runnable { commitNumber() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val path = it.data?.getStringExtra("path")
            if (it.resultCode == Activity.RESULT_OK && path != null)
                addFile(path)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(AppLook.pick(requireContext(), R.layout.fragment_tv, R.layout.fragment_tv,
            R.layout.fragment_tv_phone), container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentTvBinding.bind(view)
        loader = XtreamLoader(viewLifecycleOwner)
        refreshLoader = XtreamLoader(viewLifecycleOwner)
        guideLoader = XtreamLoader(viewLifecycleOwner)
        archiveLoader = XtreamLoader(viewLifecycleOwner)
        player = TvPlayer(binding.video, ::onPlayerState, ::onProgrammeEnded)
        schedule = TvScheduleCache(requireContext(), ::onScheduleChanged)
        val isPhone = PhoneLook.isActive(requireContext())
        phone = if (isPhone) TvPhoneLayout(view, PhoneHost()) else null
        guideAdapter = TvGuideAdapter(this, isPhone)
        drawerAdapter = TvDrawerAdapter(::onDrawerKey)
        channelAdapter = TvChannelAdapter(schedule::get, ::onListFocus, ::onListClick, ::onListKey)
        with (binding) {
            guide.layoutManager = CenterLinearLayoutManager(requireContext())
            guide.adapter = guideAdapter
            guide.itemAnimator = null
            guide.setHasFixedSize(true)
            drawer.layoutManager = FocusLinearLayoutManager(requireContext())
            drawer.adapter = drawerAdapter
            drawer.itemAnimator = null
            channelList.layoutManager = CenterLinearLayoutManager(requireContext())
            channelList.adapter = channelAdapter
            channelList.itemAnimator = null
            times.window = window

            primaryBtn.setOnClickListener { messageAction() }
            primaryBtn.setOnKeyListener { _, keyCode, event ->
                val isLeft = keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN
                if (isLeft)
                    openDrawer()
                isLeft
            }
            secondaryBtn.setOnClickListener { showSettings() }
            video.setOnClickListener {
                // there is no key for it on a phone
                if (phone != null && channelPanel.isVisible)
                    closeChannelList()
                else if (isFullscreen)
                    toggleInfoBar()
                else if (playing != null)
                    setFullscreen(true)
            }
            video.setOnKeyListener { _, keyCode, event -> onVideoKey(keyCode, event) }
            video.isFocusable = false
        }
        onPlayerState(TvPlayer.State.STOPPED)
    }

    override fun onResume() {
        super.onResume()
        ProgressSync.addListener(onSynced)
        updateSynced()
        if (!isActive)
            return
        // groups or accounts may have been changed on another screen
        updateLists()
        tick()
        playing?.let { player.play(it, archived, savedPosition) }
        if (binding.infoBar.isVisible)
            showInfoBar()
    }

    override fun onPause() {
        ProgressSync.removeListener(onSynced)
        finishSorting()
        savedPosition = seekTarget ?: player.position
        seekTarget = null
        handler.removeCallbacksAndMessages(null)
        zapTarget = null
        typedNumber = ""
        binding.typedNumber.isVisible = false
        // Has to be done here, the player for videos may be started next and there can be only one.
        // The channel is started again when the user comes back.
        stopPlayer()
        super.onPause()
    }

    override fun onDestroyView() {
        openDialog?.dismiss()
        stopPlayer()
        super.onDestroyView()
    }

    /** @param active whether this section is the one that is shown */
    fun setActive(active: Boolean) {
        if (isActive == active)
            return
        isActive = active
        if (active) {
            window.reset()
            if (isResumed) {
                updateLists()
                tick()
            }
        } else {
            finishSorting()
            stopChannel()
            setDrawerOpen(false)
            handler.removeCallbacksAndMessages(null)
        }
    }

    private fun toast(text: String) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    // Lists

    private fun updateLists() {
        val context = requireContext()
        lists = TvListStore.load(context)
        val id = list?.id ?: TvListStore.loadActive(context)
        val new = lists.find { it.id == id } ?: lists.firstOrNull()
        if (new == null) {
            list = null
            source = null
            updateDrawer()
            showMessage(getString(R.string.tv_no_lists), R.string.tv_add_list) { addList() }
        } else {
            open(new)
        }
    }

    /** @param refresh whether to ask the provider in any case */
    private fun open(new: TvList, refresh: Boolean = false) {
        val context = requireContext()
        finishSorting()
        if (new.id != list?.id) {
            source = null
            group = TvListStore.loadLastGroup(context, new)
            schedule.reset(new)
            refreshLoader.cancel()
            guideLoader.cancel()
            isGuideLoading = false
        }
        list = new
        TvListStore.saveActive(context, new)

        if (new.type == TvListType.XTREAM) {
            val chosen = TvListStore.loadChosenGroups(context, new)
            if (chosen.isNullOrEmpty()) {
                loader.cancel()
                source = null
                showNoGroups()
                if (chosen == null && !askedForGroups) {
                    askedForGroups = true
                    chooseGroups()
                }
                return
            }
            if (source != null && source?.groups?.map { it.id } != chosen.map { it.id })
                source = null
        }
        if (source == null)
            showLoading()
        updateDrawer()
        loader.load({
            (if (refresh) null else TvChannels.getSaved(context, new)) ?: TvChannels.load(context, new)
        }) { result ->
            result.onSuccess { entry ->
                show(entry.playlist)
                loadGuide(refresh)
                if (entry.isOutdated)
                    refreshQuietly(new)
            }.onFailure {
                val error = TvChannels.describeError(context, new, it)
                if (source != null)
                    toast(error)
                else
                    showMessage(error, R.string.smb_retry) { open(new, true) }
            }
        }
    }

    private fun refreshQuietly(list: TvList) {
        val context = requireContext()
        refreshLoader.load({ TvChannels.load(context, list) }) { result ->
            // otherwise the old channels stay
            result.onSuccess {
                if (source?.isSameAs(it.playlist) == false) {
                    show(it.playlist)
                    loadGuide(false)
                }
            }
        }
    }

    private fun show(new: TvPlaylist) {
        val list = list ?: return
        val hidden = TvListStore.loadHiddenGroups(requireContext(), list)
        if (new === source && hidden == hiddenGroups && state == State.CONTENT)
            return
        finishSorting()
        source = new
        hiddenGroups = hidden
        updatePlaylist()
        favorites = TvListStore.loadFavorites(requireContext(), list)
        if (playlist.channels.isEmpty()) {
            if (new.channels.isEmpty())
                showMessage(getString(R.string.tv_error_no_channels), R.string.smb_retry) { open(list, true) }
            else
                showNoGroups()
            updateDrawer()
            return
        }
        if (group != null && group != FAVORITES && playlist.groups.none { it.id == group })
            group = null
        val key = currentChannel()?.key?.takeIf { state == State.CONTENT }
            ?: TvListStore.loadLastChannel(requireContext(), list)
        showGroup(group, key)
        showState(State.CONTENT)
        updateDrawer()
    }

    private fun updatePlaylist() {
        val source = source ?: return
        val channels = TvOrder.arrange(source.channels, TvListStore.loadOrder(requireContext(), list ?: return))
        playlist = TvPlaylist(source.groups.filter { it.id !in hiddenGroups },
            channels.filter { it.group !in hiddenGroups })
    }

    private fun getChannels(group: String?): List<TvChannel> = when (group) {
        null -> playlist.channels
        FAVORITES -> {
            val channels = playlist.channels.associateBy { it.key }
            favorites.mapNotNull { channels[it] }
        }
        else -> playlist.channels.filter { it.group == group }
    }

    private fun getGroupName(group: String?): String = when (group) {
        null -> getString(R.string.tv_all_channels)
        FAVORITES -> getString(R.string.tv_favorites)
        else -> playlist.groups.find { it.id == group }?.name.orEmpty().ifEmpty { getString(R.string.tv_no_group) }
    }

    /** @param key of the channel to start at, if it's in there */
    private fun showGroup(new: String?, key: String?) {
        group = new
        val channels = getChannels(new)
        val position = channels.indexOfFirst { it.key == key }.coerceAtLeast(0)
        window.reset()
        guideAdapter.set(channels, position, favorites)
        scrollGuide(position)
        updateGuide()
    }

    private fun scrollGuide(position: Int) =
        (binding.guide.layoutManager as CenterLinearLayoutManager).scrollToCenter(position,
            resources.getDimensionPixelSize(if (phone != null) R.dimen.phone_tv_row_height else R.dimen.tv_row_height),
            if (phone != null) 0 else resources.getDimensionPixelSize(R.dimen.tv_row_gap))

    private fun loadGuide(force: Boolean) {
        val list = list ?: return
        val source = source ?: return
        val context = requireContext()
        isGuideLoading = true
        guideAdapter.update()
        guideLoader.load({ TvGuideStore.get(context).refresh(context, list, source, force) }) { result ->
            isGuideLoading = false
            if (result.getOrDefault(false))
                schedule.reset(list)
            onScheduleChanged()
        }
    }

    // Adding and changing lists

    private fun addList() = TvDialogs.pickSource(requireContext()) { type ->
        val context = requireContext()
        when (type) {
            TvListType.XTREAM ->
                if (XtreamAccountStore.load(context) == null) {
                    toast(getString(R.string.tv_login_first))
                    host.openXtreamLogin()
                } else {
                    askedForGroups = false
                    openNew(lists.find { it.type == type } ?: TvListStore.add(context, type, "", ""))
                }
            TvListType.URL -> TvDialogs.askForList(context) { name, address ->
                openNew(TvListStore.add(context, type, name, address))
            }
            TvListType.SMB ->
                if (SmbAccountStore.load(context, SmbComputer.HOME) == null)
                    SmbSettingsDialog.show(context, SmbComputer.HOME) { pickFile(type) }
                else
                    pickFile(type)
            TvListType.FILE -> pickFile(type)
        }
    }

    private fun pickFile(type: TvListType) {
        pickedType = type
        val intent = Intent(context, FilePickerActivity::class.java)
        intent.putExtra("skip",
            if (type == TvListType.SMB) FilePickerActivity.SMB_PICKER else FilePickerActivity.FILE_PICKER)
        host.onOpenScreen()
        filePicker.launch(intent)
    }

    private fun addFile(path: String) {
        // the picker can also lead elsewhere
        val type = if (SmbPath.isSmbUrl(path)) TvListType.SMB else pickedType
        val name = when {
            type == TvListType.SMB -> SmbPath.fromUrl(path, false).name
            path.startsWith("content://") -> ""
            else -> path.substringAfterLast('/')
        }
        openNew(TvListStore.add(requireContext(), type, name.substringBeforeLast('.'), path))
    }

    private fun openNew(new: TvList) {
        lists = TvListStore.load(requireContext())
        TvListStore.saveActive(requireContext(), new)
        // otherwise this is done when the user is back from the file picker
        if (isResumed) {
            open(new)
        } else {
            list = null
            source = null
        }
    }

    private fun chooseGroups() {
        val list = list ?: return
        host.onOpenScreen()
        startActivity(TvGroupsActivity.createIntent(requireContext(), list))
    }

    private fun showSettings() {
        val list = list ?: return addList()
        val context = requireContext()
        val menu = SidePanelMenu(context)

        fun action(@StringRes label: Int, onClick: () -> Unit) = MenuRow.Item(getString(label)) {
            menu.dismiss()
            onClick()
        }
        fun update(new: TvList) {
            TvListStore.update(context, new)
            lists = TvListStore.load(context)
            this.list = new
            updateDrawer()
            updateInfo()
        }
        menu.show()
        menu.openPage {
            MenuPage(list.getTitle(context), listOfNotNull(
                action(R.string.tv_visible_groups) { chooseGroups() },
                action(R.string.tv_refresh) { open(list, true) },
                action(R.string.tv_sort_reset) { resetOrder() }
                    .takeIf { TvListStore.loadOrder(context, list).isNotEmpty() },
                action(R.string.tv_guide_address) {
                    TvDialogs.askForGuide(context, list.guideAddress) {
                        update(list.copy(guideAddress = it))
                        loadGuide(true)
                    }
                },
                action(R.string.tv_rename) {
                    TvDialogs.askForName(context, list.name) { update(list.copy(name = it)) }
                },
                MenuRow.Divider,
                action(R.string.tv_remove) { confirmRemove(list) },
            ))
        }
    }

    private fun confirmRemove(list: TvList) {
        val context = requireContext()
        with (AlertDialog.Builder(context)) {
            setMessage(getString(R.string.tv_remove_confirm, list.getTitle(context)))
            setPositiveButton(R.string.dialog_yes) { _, _ ->
                stopChannel()
                loader.cancel()
                refreshLoader.cancel()
                TvListStore.remove(context, list)
                thread { TvGuideStore.get(context).remove(list) }
                this@TvFragment.list = null
                source = null
                updateLists()
            }
            setNegativeButton(R.string.dialog_no) { dialog, _ -> dialog.cancel() }
            show()
        }
    }

    // What is shown and where the focus is

    private fun showState(new: State) {
        val hadFocus = binding.browser.hasFocus()
        state = new
        with (binding) {
            messageBox.isVisible = new != State.CONTENT
            loading.isVisible = new == State.LOADING
            buttons.isVisible = new == State.MESSAGE
            if (!isFullscreen)
                video.isInvisible = new != State.CONTENT
        }
        if (isFullscreen || !isActive)
            return
        if (new == State.LOADING) {
            // there is nothing else to hold the focus
            if (hadFocus && !isDrawerOpen) {
                openDrawer()
                leaveDrawer = true
            }
        } else if (if (isDrawerOpen) leaveDrawer else hadFocus || host.canTakeFocus()) {
            focusContent()
        }
    }

    private fun showLoading() {
        stopChannel()
        binding.message.setText(R.string.tv_loading)
        showState(State.LOADING)
    }

    private fun showMessage(text: String, @StringRes button: Int, action: () -> Unit) {
        stopChannel()
        binding.message.text = text
        binding.primaryBtn.setText(button)
        binding.secondaryBtn.isVisible = list != null
        messageAction = action
        showState(State.MESSAGE)
    }

    private fun showNoGroups() {
        updateDrawer()
        showMessage(getString(R.string.tv_no_groups), R.string.tv_choose_groups) { chooseGroups() }
    }

    /** Moves the focus from the menu into this section. */
    fun takeFocus() = focusContent()

    private fun focusContent() {
        when (state) {
            State.CONTENT -> focusGuide()
            State.MESSAGE -> {
                binding.primaryBtn.doOnLayout {
                    it.requestFocus()
                    setDrawerOpen(false)
                }
            }
            else -> {}
        }
    }

    private fun focusGuide() {
        if (guideAdapter.channels.isEmpty())
            return openDrawer()
        val guide = binding.guide
        guide.isFocusable = true
        guide.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        val position = guideAdapter.current
        if (guide.findViewHolderForAdapterPosition(position) == null)
            scrollGuide(position)
        guide.doOnLayout {
            guide.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            setDrawerOpen(false)
        }
    }

    private fun openDrawer() {
        if (phone != null)
            return
        leaveDrawer = false
        setDrawerOpen(true)
        focusDrawer()
    }

    private fun focusDrawer() {
        val position = drawerAdapter.rows.indexOfFirst { it.isSelected }
            .takeIf { it >= 0 } ?: drawerAdapter.rows.indexOfFirst { it.isOpen == true }.coerceAtLeast(0)
        val drawer = binding.drawer
        if (drawer.findViewHolderForAdapterPosition(position) == null)
            drawer.scrollToPosition(position)
        drawer.doOnLayout {
            drawer.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            // it's next to the drawer only to the eye, the search for the next focus doesn't know that
            if (isDrawerOpen) {
                binding.guide.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                binding.guide.isFocusable = false
            }
        }
    }

    private fun setDrawerOpen(open: Boolean) {
        if (isDrawerOpen == open)
            return
        isDrawerOpen = open
        binding.drawer.isVisible = open
        binding.browser.translationX =
            if (open) resources.getDimension(R.dimen.tv_drawer_width) else 0f
        if (!open) {
            binding.guide.isFocusable = true
            binding.guide.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        updateVideoLayout()
    }

    private fun updateDrawer() {
        val context = requireContext()
        val rows = mutableListOf<TvDrawerAdapter.Row>()
        for (item in lists) {
            val isOpen = item.id == list?.id
            rows += TvDrawerAdapter.Row(item.getTitle(context), isOpen = isOpen) {
                if (item.id != list?.id)
                    open(item)
            }
            if (!isOpen || source == null)
                continue
            for (id in listOf(FAVORITES, null) + playlist.groups.map { it.id }) {
                rows += TvDrawerAdapter.Row(getGroupName(id), isSelected = id == group) { openGroup(id) }
            }
        }
        if (source != null && playlist.channels.isNotEmpty())
            rows += TvDrawerAdapter.Row(getString(R.string.tv_search), icon = R.drawable.ic_search) { openSearch() }
        rows += TvDrawerAdapter.Row(getString(R.string.tv_add_list), icon = R.drawable.ic_tv_add) { addList() }
        if (list != null)
            rows += TvDrawerAdapter.Row(getString(R.string.tv_settings), icon = R.drawable.ic_main_settings) {
                showSettings()
            }
        val groups = if (source == null) emptyList() else listOf(null, FAVORITES) + playlist.groups.map { it.id }
        phone?.showGroups(groups.map(::getGroupName), groups.indexOf(group))
        val hadFocus = binding.drawer.hasFocus()
        val isOther = rows.map { it.label } != drawerAdapter.rows.map { it.label }
        drawerAdapter.set(rows)
        if (hadFocus && isOther)
            focusDrawer()
    }

    private fun openGroup(id: String?) {
        val list = list ?: return
        if (state != State.CONTENT)
            return
        TvListStore.saveLastGroup(requireContext(), list, id)
        showGroup(id, playing?.key)
        updateDrawer()
        if (guideAdapter.channels.isEmpty())
            toast(getString(R.string.tv_favorites_empty))
        else
            focusGuide()
    }

    private fun onDrawerKey(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT)
            return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT)
                host.focusTvButton()
            else if (state != State.CONTENT || guideAdapter.channels.isNotEmpty())
                focusContent()
        }
        return true
    }

    /** @return false if the focus isn't here, or nothing is left to go back from */
    fun handleBack(): Boolean {
        when {
            binding.channelPanel.isVisible -> closeChannelList()
            isFullscreen -> setFullscreen(false)
            isSorting -> finishSorting()
            phone != null -> return false
            binding.drawer.hasFocus() -> host.focusTvButton()
            binding.browser.hasFocus() -> openDrawer()
            else -> return false
        }
        return true
    }

    /** Turns off the channel. */
    fun handleLongBack(): Boolean {
        if (!isActive || playing == null)
            return false
        stopChannel()
        return true
    }

    // TV guide

    override fun getProgrammes(channel: TvChannel) = schedule.get(channel)

    override val guidePlaceholder: String
        get() = getString(if (isGuideLoading) R.string.tv_guide_loading else R.string.tv_guide_none)

    override fun onFocus(position: Int) = updateInfo()

    override fun onClick(position: Int) {
        if (isSorting)
            return hold(position, !guideAdapter.isHeld)
        val channel = guideAdapter.channels.getOrNull(position) ?: return
        selectTouched(position)
        val hasFailed = player.state == TvPlayer.State.FAILED || player.state == TvPlayer.State.BUSY
        if (channel.key == playing?.key && !hasFailed)
            setFullscreen(true)
        else
            play(channel, guideAdapter.channels, getGroupName(group))
    }

    override fun onLongClick(position: Int) {
        if (isSorting)
            return onClick(position)
        val channel = guideAdapter.channels.getOrNull(position) ?: return
        selectTouched(position)
        val archive = { openArchive(channel, guideAdapter.channels, getGroupName(group)) }
        val dialog = TvDialogs.showChannel(requireContext(), channel, channel.key in favorites,
            archive.takeIf { channel.archive != null }, { toggleFavorite(channel) },
            // that needs the arrows of a remote
            { startSorting(channel) }.takeIf { phone == null })
        keepDialog(dialog)
    }

    /** On a phone nothing gets the focus, which would do this. */
    private fun selectTouched(position: Int) {
        if (phone == null)
            return
        guideAdapter.select(position)
        updateInfo()
    }

    /** What the buttons do that are only there on a phone */
    private inner class PhoneHost : TvPhoneLayout.Host {
        override fun onArranged() = updateVideoLayout()

        override fun onGroupClick(position: Int) =
            openGroup((listOf(null, FAVORITES) + playlist.groups.map { it.id }).getOrNull(position))

        override fun onSearchClick() = openSearch()

        override fun onListsClick() {
            // what the drawer has apart from the groups
            val rows = drawerAdapter.rows.filter { it.isOpen != null || it.icon != null }
                .filter { it.icon != R.drawable.ic_search }
            val names = rows.map { if (it.isOpen == true) "\u2713  ${it.label}" else it.label }
            with (AlertDialog.Builder(requireContext())) {
                setTitle(R.string.tv_lists)
                setItems(names.toTypedArray()) { _, which -> rows[which].onClick() }
                show()
            }
        }

        override fun onFavoriteClick() {
            currentChannel()?.let(::toggleFavorite)
        }

        override fun onZapClick(by: Int) = zap(by)

        override fun onSeekClick(forward: Boolean) = seek(forward, 0)

        override fun onPauseClick() = setPaused(!player.isPaused)

        override fun onChannelListClick() = openChannelList()

        override fun onMenuClick() = showPlayerMenu()

        override fun onExitClick() = setFullscreen(false)
    }

    // Order of the channels

    private fun startSorting(channel: TvChannel) {
        // the list may have been refreshed in the meantime
        val position = guideAdapter.channels.indexOfFirst { it.key == channel.key }
        if (position < 0 || state != State.CONTENT)
            return
        clearNumber()
        isSorting = true
        hold(position, true)
        binding.sortHint.isVisible = true
    }

    /** @param held whether the arrows move this channel or go to another one */
    private fun hold(position: Int, held: Boolean) {
        if (held)
            guideAdapter.select(position)
        guideAdapter.hold(held)
        binding.sortHint.setText(if (held) R.string.tv_sort_held else R.string.tv_sort_pick)
        if (!held)
            saveOrder()
    }

    private fun finishSorting() {
        if (!isSorting)
            return
        isSorting = false
        hold(guideAdapter.current, false)
        binding.sortHint.isVisible = false
    }

    private fun saveOrder() {
        val list = list ?: return
        val source = source ?: return
        if (!hasMoved)
            return
        hasMoved = false
        val context = requireContext()
        val keys = guideAdapter.channels.map { it.key }
        if (group == FAVORITES) {
            favorites = TvOrder.merge(favorites, keys)
            TvListStore.saveFavorites(context, list, favorites)
        } else {
            val old = TvListStore.loadOrder(context, list)
            val all = TvOrder.arrange(source.channels, old).map { it.key }
            TvListStore.saveOrder(context, list, TvOrder.addMissing(TvOrder.merge(all, keys), old))
            updatePlaylist()
        }
        updatePlayingFrom()
    }

    /** Goes back to the order of the provider. The favorites keep theirs. */
    private fun resetOrder() {
        TvListStore.saveOrder(requireContext(), list ?: return, emptyList())
        updatePlaylist()
        updatePlayingFrom()
        if (state == State.CONTENT)
            showGroup(group, currentChannel()?.key)
    }

    private val onSynced = ::updateSynced

    /** Shows the order and favorites that were changed on another device. */
    private fun updateSynced() {
        val list = list ?: return
        if (isSorting)
            return
        // not while watching, the channels could change
        if (isActive && !isFullscreen) {
            val source = source
            val chosen = TvListStore.loadChosenGroups(requireContext(), list)?.map { it.id }
            if (list.type == TvListType.XTREAM && !chosen.isNullOrEmpty() && chosen != source?.groups?.map { it.id }) {
                open(list)
                return
            }
            if (source != null && TvListStore.loadHiddenGroups(requireContext(), list) != hiddenGroups) {
                show(source)
                return
            }
        }
        if (state != State.CONTENT || source == null)
            return
        val oldOrder = playlist.channels.map { it.key }
        val newFavorites = TvListStore.loadFavorites(requireContext(), list)
        updatePlaylist()
        if (playlist.channels.map { it.key } == oldOrder && newFavorites == favorites)
            return
        favorites = newFavorites
        updatePlayingFrom()
        showGroup(group, currentChannel()?.key)
    }

    /** The next channel is the one that now comes next. */
    private fun updatePlayingFrom() {
        val keys = playingFrom.mapTo(HashSet()) { it.key }
        for (group in setOf(group, playing?.group, null, FAVORITES)) {
            val channels = getChannels(group)
            if (channels.size == keys.size && channels.all { it.key in keys }) {
                playingFrom = channels
                return
            }
        }
    }

    private fun onSortKey(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!guideAdapter.isHeld)
                    return false
                if (event.action == KeyEvent.ACTION_DOWN &&
                    guideAdapter.move(keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
                    hasMoved = true
                    scrollGuide(guideAdapter.current)
                }
            }
            // these would leave the list
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SEARCH -> {}
            else -> return getDigit(keyCode) != null
        }
        return true
    }

    private fun toggleFavorite(channel: TvChannel) {
        val list = list ?: return
        val added = TvListStore.toggleFavorite(requireContext(), list, channel)
        favorites = TvListStore.loadFavorites(requireContext(), list)
        toast(getString(if (added) R.string.tv_favorite_added else R.string.tv_favorite_removed, channel.name))
        // a channel doesn't vanish under the user's hands, but the next time the group is opened
        guideAdapter.updateFavorites(favorites)
        updateInfo()
    }

    override fun onKey(keyCode: Int, event: KeyEvent): Boolean {
        if (isSorting)
            return onSortKey(keyCode, event)
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val digit = getDigit(keyCode)
        when {
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (isDown && !moveCursor(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.repeatCount == 0)
                    openDrawer()
            }
            keyCode == KeyEvent.KEYCODE_MENU -> if (isDown && event.repeatCount == 0) showSettings()
            keyCode == KeyEvent.KEYCODE_SEARCH -> if (isDown && event.repeatCount == 0) openSearch()
            digit != null -> if (isDown && event.repeatCount == 0) typeDigit(digit)
            else -> return false
        }
        return true
    }

    private fun moveCursor(forward: Boolean): Boolean {
        val programmes = currentChannel()?.let { schedule.get(it) }.orEmpty()
        if (!window.move(TvGuideWindow.cellAt(programmes, window.cursor), programmes, forward))
            return false
        updateGuide()
        return true
    }

    private fun currentChannel() = guideAdapter.channels.getOrNull(guideAdapter.current)

    private fun onScheduleChanged() {
        updateGuide()
        if (binding.channelPanel.isVisible)
            channelAdapter.update()
        if (binding.infoBar.isVisible)
            updateInfoBar()
        (openDialog as? TvSearchDialog)?.update()
    }

    private fun updateGuide() {
        guideAdapter.update()
        binding.times.invalidate()
        updateInfo()
    }

    private fun tick() {
        handler.removeCallbacks(tickRunnable)
        window.update()
        val now = Date()
        val time = DateFormat.getTimeFormat(requireContext()).format(now)
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM")
        binding.clock.text = getString(R.string.tv_clock,
            SimpleDateFormat(pattern, Locale.getDefault()).format(now), time)
        binding.barClock.text = time
        onScheduleChanged()
        handler.postDelayed(tickRunnable, TICK_INTERVAL)
    }

    private fun formatTime(time: Long) = DateFormat.getTimeFormat(requireContext()).format(Date(time))

    /** What is known about the selected programme */
    private fun updateInfo() {
        val channel = currentChannel()
        val list = list
        with (binding) {
            infoPlaying.text = playing?.let {
                val programme = archived ?: return@let getString(R.string.tv_now_playing, it.name)
                getString(R.string.tv_archive_playing, it.name, programme.title)
            }
            infoPlaying.setTextColor(ContextCompat.getColor(requireContext(),
                if (archived == null) R.color.tv_red_text else R.color.tv_archive))
            infoFavorite.isInvisible = channel == null
            if (channel == null || list == null) {
                infoTitle.text = getGroupName(group)
                infoText.setText(R.string.tv_favorites_empty)
                for (view in arrayOf(infoTime, infoProgress, infoLeft, infoPlace))
                    view.isVisible = false
                return
            }
            val isFavorite = channel.key in favorites
            infoFavorite.setColorFilter(ContextCompat.getColor(requireContext(),
                if (isFavorite) R.color.tv_star else R.color.tv_text_dim))
            infoPlace.isVisible = true
            infoPlace.text = getString(R.string.tv_place, list.getTitle(requireContext()), getGroupName(channel.group))

            val programmes = schedule.get(channel)
            val programme = TvGuideWindow.cellAt(programmes.orEmpty(), window.cursor)
            val isKnown = programme.title.isNotEmpty()
            val isOn = isKnown && window.now in programme.start until programme.end
            infoTitle.text = programme.title.ifEmpty { channel.name }
            infoText.text = when {
                isKnown -> programme.description
                programmes == null -> ""
                else -> guidePlaceholder
            }
            infoTime.isVisible = isKnown
            if (isKnown)
                infoTime.text = getString(R.string.tv_time_range, formatTime(programme.start), formatTime(programme.end))
            infoProgress.isVisible = isOn
            infoLeft.isVisible = isOn
            if (isOn) {
                infoProgress.progress = TvChannelAdapter.getProgress(programme, window.now, infoProgress.max)
                infoLeft.text = getString(R.string.tv_minutes, (programme.end - window.now + 59_999) / 60_000)
            }
        }
    }

    // Playback

    /** @param programme from the archive, null for what is on now */
    private fun play(channel: TvChannel, from: List<TvChannel>, title: String, programme: TvProgramme? = null) {
        val list = list ?: return
        playing = channel
        archived = programme
        if (programme == null)
            archivedFrom = emptyList()
        clearSeek()
        playingFrom = from
        playingTitle = title
        zapTarget = null
        handler.removeCallbacks(zapRunnable)
        TvListStore.saveLastChannel(requireContext(), list, channel)
        openMenu?.dismiss()
        player.play(channel, programme)
        guideAdapter.updatePlaying(channel.key)
        updateInfo()
    }

    private fun stopPlayer() {
        // it talks to the player
        openMenu?.dismiss()
        isPausing = true
        player.stop()
        isPausing = false
    }

    private fun stopChannel() {
        zapTarget = null
        handler.removeCallbacks(zapRunnable)
        if (playing != null) {
            playing = null
            playingFrom = emptyList()
            archived = null
            archivedFrom = emptyList()
            clearSeek()
            guideAdapter.updatePlaying(null)
        }
        stopPlayer()
        if (isFullscreen)
            setFullscreen(false)
        updateInfo()
    }

    private fun onPlayerState(new: TvPlayer.State) {
        with (binding) {
            videoLoading.isVisible = new == TvPlayer.State.LOADING
            videoMessage.text = when (new) {
                TvPlayer.State.STOPPED ->
                    getString(if (phone != null) R.string.tv_tap_channel else R.string.tv_press_ok)
                TvPlayer.State.FAILED ->
                    getString(if (archived == null) R.string.tv_error_play else R.string.tv_error_archive)
                TvPlayer.State.BUSY -> getString(R.string.tv_error_busy)
                else -> ""
            }
        }
        // another app wants to be heard
        if (new == TvPlayer.State.STOPPED && !isPausing && playing != null)
            stopChannel()
    }

    // Full screen

    private fun updateVideoLayout() {
        val start = resources.getDimensionPixelSize(R.dimen.tv_preview_start) +
                (if (isDrawerOpen) resources.getDimensionPixelSize(R.dimen.tv_drawer_width) else 0)
        binding.video.updateLayoutParams<FrameLayout.LayoutParams> {
            if (isFullscreen) {
                width = FrameLayout.LayoutParams.MATCH_PARENT
                height = FrameLayout.LayoutParams.MATCH_PARENT
                marginStart = 0
                topMargin = 0
            } else if (phone != null) {
                phone?.placeVideo(this)
            } else {
                width = resources.getDimensionPixelSize(R.dimen.tv_preview_width)
                height = resources.getDimensionPixelSize(R.dimen.tv_preview_height)
                marginStart = start
                topMargin = resources.getDimensionPixelSize(R.dimen.tv_preview_top)
            }
        }
    }

    private fun setFullscreen(new: Boolean) {
        if (isFullscreen == new)
            return
        isFullscreen = new
        // matters only on devices that have such bars
        val activity = requireActivity()
        // the picture would be tiny on a phone that is held upright
        if (phone != null)
            activity.requestedOrientation = if (new) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        host.onTvFullscreen(new)
        with (WindowCompat.getInsetsController(activity.window, binding.root)) {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (new) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
        with (binding) {
            if (new) {
                setDrawerOpen(false)
                video.isFocusable = true
                video.isInvisible = false
                video.requestFocus()
                browser.isInvisible = true
                updateVideoLayout()
                showInfoBar()
            } else {
                handler.removeCallbacks(zapRunnable)
                zapTarget = null
                clearNumber()
                commitSeek()
                hideInfoBar()
                channelPanel.isVisible = false
                browser.isInvisible = false
                video.isInvisible = state != State.CONTENT
                updateVideoLayout()
                val position = guideAdapter.channels.indexOfFirst { it.key == playing?.key }
                if (position >= 0) {
                    guideAdapter.select(position)
                    scrollGuide(position)
                }
                window.reset()
                updateGuide()
                if (isActive)
                    focusContent()
                video.isFocusable = false
            }
        }
    }

    private fun onVideoKey(keyCode: Int, event: KeyEvent): Boolean {
        if (!isFullscreen)
            return false
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isFirst = isDown && event.repeatCount == 0
        val digit = getDigit(keyCode)
        if (archived != null && zapTarget == null && onArchiveKey(keyCode, event))
            return true
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> if (isDown) zap(1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> if (isDown) zap(-1)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (isFirst) openChannelList()
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS ->
                if (isFirst) showPlayerMenu()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (isFirst) onVideoOk()
            KeyEvent.KEYCODE_MEDIA_STOP -> if (isFirst) stopChannel()
            else -> {
                if (digit == null)
                    return false
                if (isFirst)
                    typeDigit(digit)
            }
        }
        return true
    }

    private fun onVideoOk() {
        when {
            typedNumber.isNotEmpty() -> commitNumber()
            zapTarget != null -> commitZap()
            player.state == TvPlayer.State.FAILED || player.state == TvPlayer.State.BUSY ->
                playing?.let { player.play(it, archived, player.position) }
            else -> toggleInfoBar()
        }
    }

    private fun zap(by: Int) {
        if (playingFrom.isEmpty())
            return
        clearSeek()
        val index = playingFrom.indexOfFirst { it.key == (zapTarget ?: playing)?.key }
        zapTarget = playingFrom[(index + by).mod(playingFrom.size)]
        showInfoBar()
        handler.removeCallbacks(zapRunnable)
        handler.postDelayed(zapRunnable, ZAP_DELAY)
    }

    private fun commitZap() {
        handler.removeCallbacks(zapRunnable)
        val target = zapTarget ?: return
        zapTarget = null
        if (target.key != playing?.key)
            play(target, playingFrom, playingTitle)
    }

    private fun showPlayerMenu() {
        val view = player.view ?: return
        view.loadTracks()
        val host = object : PlayerMenu.Host {
            override val isPlayingAudio get() = true
            override val audioOnly get() = false
            override val isLive get() = true
            override var progressLineStyle = ProgressLineStyle()
            override fun onTrackPicked(type: String, id: Int) {}
            override fun addExternalFile(title: Int, command: String, onDone: () -> Unit) {}
            override fun addPlaylistFile(onDone: () -> Unit) {}
            override fun addPlaylistUrl(onDone: () -> Unit) {}
            override fun playInBackground() {}
        }
        hideInfoBar()
        openMenu = PlayerMenu(requireContext(), view, host) { openMenu = null }.also {
            it.show { livePage(createActions()) }
        }
    }

    // Information over the picture

    private fun showInfoBar() {
        binding.infoBar.isVisible = true
        updateInfoBar()
        handler.removeCallbacks(hideInfoRunnable)
        if (archived == null || zapTarget != null || !player.isPaused)
            handler.postDelayed(hideInfoRunnable, INFO_DURATION)
        updatePosition()
        phone?.updateBar(archived != null && zapTarget == null, player.isPaused)
    }

    private fun hideInfoBar() {
        handler.removeCallbacks(hideInfoRunnable)
        handler.removeCallbacks(positionRunnable)
        binding.infoBar.isVisible = false
    }

    private fun toggleInfoBar() {
        if (binding.infoBar.isVisible)
            hideInfoBar()
        else
            showInfoBar()
    }

    private fun updateInfoBar() {
        val channel = zapTarget ?: playing ?: return
        val archived = archived
        if (archived != null && zapTarget == null)
            return showArchived(channel, archived)
        val now = System.currentTimeMillis()
        val programmes = schedule.get(channel).orEmpty()
        val programme = TvGuideWindow.cellAt(programmes, now)
        val next = programmes.find { it.start > now }
        with (binding) {
            TvChannelAdapter.showChannelLogo(barLogo, barLogoText, channel)
            val number = playingFrom.indexOfFirst { it.key == channel.key } + 1
            barChannel.text = getString(R.string.tv_place, number.toString(), channel.name)
            barTitle.text = programme.title.ifEmpty { channel.name }
            barTimes.isVisible = programme.title.isNotEmpty()
            if (programme.title.isNotEmpty()) {
                barStart.text = formatTime(programme.start)
                barEnd.text = formatTime(programme.end)
                barProgress.progress = TvChannelAdapter.getProgress(programme, now, barProgress.max)
            }
            barNext.isVisible = next != null
            if (next != null)
                barNext.text = getString(R.string.tv_next, formatTime(next.start), next.title)
        }
    }

    // Watching from the archive

    private fun keepDialog(dialog: Dialog) {
        openDialog = dialog
        dialog.setOnDismissListener {
            if (openDialog === dialog)
                openDialog = null
        }
    }

    /** @param from see [playingFrom] */
    private fun openArchive(channel: TvChannel, from: List<TvChannel>, title: String) {
        val list = list ?: return
        val context = requireContext()
        var programmes = emptyList<TvProgramme>()
        val dialog = TvArchiveDialog(context, channel, archived.takeIf { channel.key == playing?.key }) {
            archivedFrom = programmes
            play(channel, from, title, it)
            setFullscreen(true)
            showInfoBar()
        }
        openDialog?.dismiss()
        keepDialog(dialog)
        dialog.show()
        archiveLoader.load({ TvArchiveGuide.load(context, list, channel) }) { result ->
            result.onSuccess {
                programmes = it
                if (dialog.isShowing)
                    dialog.show(it)
            }
        }
    }

    /** What the menu offers for the current channel */
    private fun createActions(): List<MenuRow> {
        val channel = playing ?: return emptyList()
        fun action(@StringRes label: Int, icon: Int, onClick: () -> Unit) = MenuRow.Item(getString(label), icon) {
            openMenu?.dismiss()
            onClick()
        }
        val actions = mutableListOf<MenuRow>()
        if (archived != null)
            actions += action(R.string.tv_archive_live, R.drawable.ic_tv_live) { goLive() }
        if (channel.archive != null)
            actions += action(R.string.tv_archive, R.drawable.ic_tv_archive) {
                openArchive(channel, playingFrom, playingTitle)
            }
        return actions
    }

    private fun goLive() {
        play(playing ?: return, playingFrom, playingTitle)
        if (isFullscreen)
            showInfoBar()
    }

    /** Goes on with what came next, like the channel did. */
    private fun onProgrammeEnded() {
        val channel = playing ?: return
        val last = archived ?: return
        // more may have started since the choice was made
        val next = (archivedFrom + schedule.get(channel).orEmpty())
            .filter { it.start >= last.end - LIVE_DISTANCE && it.start > last.start }.minByOrNull { it.start }
        if (next == null || next.start > System.currentTimeMillis() - LIVE_DISTANCE)
            goLive()
        else {
            play(channel, playingFrom, playingTitle, next)
            if (isFullscreen)
                showInfoBar()
        }
    }

    /** @return whether the key was used, otherwise it does the same as always */
    private fun onArchiveKey(keyCode: Int, event: KeyEvent): Boolean {
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isFirst = isDown && event.repeatCount == 0
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> if (isDown) seek(false, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
                if (isDown) seek(true, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_UP -> if (isFirst) toggleInfoBar()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (isFirst) showPlayerMenu()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (typedNumber.isNotEmpty() || player.state == TvPlayer.State.FAILED ||
                    player.state == TvPlayer.State.BUSY)
                    return false
                if (isFirst)
                    setPaused(!player.isPaused)
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (isFirst) setPaused(false)
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (isFirst) setPaused(true)
            else -> return false
        }
        return true
    }

    private fun setPaused(paused: Boolean) {
        commitSeek()
        player.setPaused(paused)
        showInfoBar()
    }

    /** @param repeats how long the key has been held */
    private fun seek(forward: Boolean, repeats: Int) {
        val programme = archived ?: return
        val step = SEEK_STEP * (if (repeats < 10) 1 else if (repeats < 30) 2 else 6)
        val limit = minOf(programme.end, System.currentTimeMillis()) - programme.start - SEEK_END
        val old = seekTarget ?: player.position
        seekTarget = (if (forward) old + step else old - step).coerceIn(0, limit.coerceAtLeast(0))
        showInfoBar()
        handler.removeCallbacks(seekRunnable)
        handler.postDelayed(seekRunnable, SEEK_DELAY)
    }

    private fun commitSeek() {
        val target = seekTarget ?: return
        clearSeek()
        player.seekTo(target)
    }

    private fun clearSeek() {
        handler.removeCallbacks(seekRunnable)
        seekTarget = null
    }

    /** Keeps the position up to date as long as it's shown. */
    private fun updatePosition() {
        handler.removeCallbacks(positionRunnable)
        if (archived == null || !binding.infoBar.isVisible)
            return
        updateInfoBar()
        handler.postDelayed(positionRunnable, POSITION_INTERVAL)
    }

    private fun showArchived(channel: TvChannel, programme: TvProgramme) {
        val context = requireContext()
        val position = seekTarget ?: player.position
        val length = programme.end - programme.start
        with (binding) {
            TvChannelAdapter.showChannelLogo(barLogo, barLogoText, channel)
            val label = getString(R.string.tv_archive_label)
            val text = SpannableString(getString(R.string.tv_archive_place, label, channel.name,
                TvArchiveDialog.formatDay(context, programme.start), formatTime(programme.start)))
            val start = text.indexOf(label)
            text.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.tv_archive)),
                start, start + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            barChannel.text = text
            barTitle.text = programme.title.ifEmpty { channel.name }
            barTimes.isVisible = true
            barStart.text = Utils.prettyTime((position / 1000).toInt())
            barEnd.text = Utils.prettyTime((length / 1000).toInt())
            barProgress.progress = (position * barProgress.max / length.coerceAtLeast(1)).toInt()
            barNext.isVisible = true
            barNext.setText(if (player.isPaused) R.string.tv_archive_paused else R.string.tv_archive_hint)
        }
    }

    // Search

    private fun openSearch() {
        if (state != State.CONTENT || playlist.channels.isEmpty())
            return
        val dialog = TvSearchDialog(requireContext(), playlist.channels, schedule::get, ::getGroupName, ::openFound)
        keepDialog(dialog)
        dialog.show()
    }

    private fun openFound(channel: TvChannel) {
        val list = list ?: return
        // the list may have been refreshed in the meantime
        if (state != State.CONTENT || playlist.channels.none { it.key == channel.key })
            return
        val isHere = guideAdapter.channels.any { it.key == channel.key }
        // the numbers in the search are the ones that channels have among all of them
        if (!isHere)
            TvListStore.saveLastGroup(requireContext(), list, null)
        showGroup(if (isHere) group else null, channel.key)
        updateDrawer()
        if (channel.key != playing?.key || archived != null)
            play(channel, guideAdapter.channels, getGroupName(group))
        focusGuide()
    }

    // List of channels over the picture

    private fun openChannelList() {
        if (playingFrom.isEmpty())
            return
        commitZap()
        with (binding) {
            hideInfoBar()
            channelPanel.isVisible = true
            listTitle.text = playingTitle
            channelAdapter.set(playingFrom)
            val position = playingFrom.indexOfFirst { it.key == playing?.key }.coerceAtLeast(0)
            (channelList.layoutManager as CenterLinearLayoutManager)
                .scrollToCenter(position, resources.getDimensionPixelSize(R.dimen.tv_list_row_height))
            channelList.doOnLayout {
                channelList.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            }
        }
    }

    private fun closeChannelList() {
        binding.video.requestFocus()
        binding.channelPanel.isVisible = false
    }

    private fun onListFocus(position: Int) {
        binding.listPosition.text = getString(R.string.tv_list_position, position + 1, playingFrom.size)
    }

    private fun onListClick(position: Int) {
        val channel = playingFrom.getOrNull(position) ?: return
        closeChannelList()
        if (channel.key != playing?.key) {
            play(channel, playingFrom, playingTitle)
            showInfoBar()
        }
    }

    private fun onListKey(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_RIGHT && keyCode != KeyEvent.KEYCODE_DPAD_LEFT)
            return false
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN)
            closeChannelList()
        return true
    }

    // Typing the number of a channel

    private fun getDigit(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }

    private fun typeDigit(digit: Int) {
        if (typedNumber.length >= MAX_DIGITS || (typedNumber.isEmpty() && digit == 0))
            return
        typedNumber += digit
        binding.typedNumber.text = typedNumber
        binding.typedNumber.isVisible = true
        handler.removeCallbacks(numberRunnable)
        handler.postDelayed(numberRunnable, NUMBER_DELAY)
    }

    private fun clearNumber() {
        handler.removeCallbacks(numberRunnable)
        typedNumber = ""
        binding.typedNumber.isVisible = false
    }

    private fun commitNumber() {
        val position = (typedNumber.toIntOrNull() ?: 0) - 1
        clearNumber()
        if (isFullscreen) {
            val channel = playingFrom.getOrNull(position) ?: return
            if (channel.key != playing?.key || archived != null)
                play(channel, playingFrom, playingTitle)
            showInfoBar()
        } else if (position in guideAdapter.channels.indices && binding.guide.hasFocus()) {
            guideAdapter.select(position)
            focusGuide()
        }
    }

    companion object {
        /** Stands for the group with the favorites, no provider would use this name */
        private const val FAVORITES = "\u0001favorites"

        private const val TICK_INTERVAL = 15_000L
        private const val INFO_DURATION = 5000L
        // how long to wait for another key before switching
        private const val ZAP_DELAY = 600L
        private const val NUMBER_DELAY = 1800L
        private const val MAX_DIGITS = 5

        private const val SEEK_STEP = 30_000L
        private const val SEEK_DELAY = 600L
        // so that it doesn't end at once
        private const val SEEK_END = 10_000L
        private const val POSITION_INTERVAL = 500L
        // what started so recently is watched live
        private const val LIVE_DISTANCE = 60_000L
    }
}
