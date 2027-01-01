package `is`.xyz.mpv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.animation.doOnEnd
import androidx.core.content.edit
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.preference.PreferenceManager
import `is`.xyz.mpv.databinding.FragmentMainScreenBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import java.lang.ref.WeakReference

/** What can be shown on the main screen. The label and icon are for groups with several of them. */
enum class MainSection(val group: MenuGroup, @param:StringRes val label: Int = 0, @param:DrawableRes val icon: Int = 0) {
    FAVORITES(MenuGroup.FAVORITES),
    RECENT(MenuGroup.RECENT),
    COMPUTER(MenuGroup.COMPUTER, R.string.action_open_smb, R.drawable.ic_main_home),
    CLOUD(MenuGroup.COMPUTER, R.string.action_open_smb_cloud, R.drawable.ic_main_cloud),
    TV(MenuGroup.ONLINE, R.string.tv_title, R.drawable.ic_main_tv),
    MOVIES(MenuGroup.ONLINE, R.string.xtream_movies, R.drawable.ic_main_movies),
    SERIES(MenuGroup.ONLINE, R.string.xtream_series, R.drawable.ic_main_series),
    /** The folders, where the list is chosen. Not in the menu, it's opened when there is no list. */
    CDA(MenuGroup.CDA),
    CDA_MOVIES(MenuGroup.CDA, R.string.xtream_movies, R.drawable.ic_main_movies),
    CDA_SERIES(MenuGroup.CDA, R.string.xtream_series, R.drawable.ic_main_series),
    /** Like [CDA] */
    VIDER(MenuGroup.VIDER),
    VIDER_MOVIES(MenuGroup.VIDER, R.string.xtream_movies, R.drawable.ic_main_movies),
    VIDER_SERIES(MenuGroup.VIDER, R.string.xtream_series, R.drawable.ic_main_series),
}

/** Items of the main menu. The user can move them, so their names are saved. */
enum class MenuGroup(@param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    FAVORITES(R.string.menu_favorites, R.drawable.ic_main_favorites),
    RECENT(R.string.menu_recent, R.drawable.ic_main_recent),
    COMPUTER(R.string.menu_computer, R.drawable.ic_main_computer),
    ONLINE(R.string.menu_online, R.drawable.ic_main_online),
    CDA(R.string.cda_title, R.drawable.ic_main_cda),
    VIDER(R.string.vider_title, R.drawable.ic_main_vider);

    /** What it unfolds to, empty if it opens something itself */
    val children get() = MainSection.entries.filter { it.group == this && it.label != 0 }
}

enum class MenuStyle {
    /** List at the left, groups unfold in place */
    SIDE,
    /** Tabs above everything, groups unfold to a panel below their tab */
    TOP;

    companion object {
        fun load(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)
            .getString("menu_style", null).let { name -> entries.find { it.name == name } } ?: SIDE
    }
}

/**
 * Menu of the main screen, in the style that the user has chosen.
 * Holding OK on a group lets the user move it, with everything that is in it.
 */
class MainMenu(private val binding: FragmentMainScreenBinding, private val host: Host) : ScreenMenu {
    interface Host {
        fun onSectionClick(section: MainSection)
        /** For groups without children */
        fun onGroupClick(group: MenuGroup)
        /** @return whether the group is opened in another way right now */
        fun onUnfold(group: MenuGroup): Boolean
        /** Called when [needsBack] may have changed */
        fun onStateChanged()
    }

    /** @param box holds the button, and in a list also the children */
    private class GroupViews(val box: ViewGroup, val button: TextView, val children: ViewGroup?,
        val buttons: Map<MainSection, TextView>)

    private val context = binding.root.context
    val style = MenuStyle.load(context)
    private val isTop = style == MenuStyle.TOP
    /** The part of the screen that belongs to the menu */
    private val container: View = if (isTop) binding.topMenu else binding.sideMenu
    private val items: LinearLayout = if (isTop) binding.topItems else binding.sideItems
    private val groups: Map<MenuGroup, GroupViews>
    private var order = loadOrder(context)
    private var section = MainSection.RECENT
    private var unfolded: MenuGroup? = null
    /** The group that the user is moving */
    private var held: MenuGroup? = null
    private var oldOrder = order

    /** Whether the list is folded to its icons while it isn't used, that is in the new look */
    private val isRail = !isTop && AppLook.isNew(context)
    private val look = AppLook.load(context)
    private val hasBackdrop = AppLook.hasBackdrop(context)
    /** Behind the list while it's not folded */
    private val shade: View? = binding.root.findViewById(R.id.menuShade)
    private var isFolded = false
    private var foldAnimator: ValueAnimator? = null
    /** What had the focus before the list */
    private var lastFocus: WeakReference<View>? = null

    override val settingsButton: View = if (isTop) binding.topSettingsBtn else binding.settingsBtn

    override var isVisible: Boolean
        get() = container.isVisible
        set(value) {
            container.isVisible = value
            if (isRail) {
                shade?.isVisible = value
                // the content lies below the list, but not below its icons
                binding.content.updatePadding(left =
                    if (value) context.resources.getDimensionPixelSize(R.dimen.new_menu_folded) else 0)
            }
            if (!value)
                foldPanel()
        }

    override val needsBack get() = held != null || (isTop && unfolded != null)

    init {
        binding.sideMenu.isVisible = !isTop
        binding.topMenu.isVisible = isTop
        if (isTop)
            arrangeBelow()
        groups = order.associateWith { if (isTop) createTab(it) else createListItem(it) }
        order.forEach { items.addView(groups.getValue(it).box) }
        shade?.isVisible = isRail
        if (isRail) {
            for (views in groups.values) {
                // there is a common background instead
                views.box.background = null
                views.children?.background = null
            }
            settingsButton.setOnKeyListener { _, keyCode, event -> onRailKey(settingsButton, keyCode, event) }
            setFolded(true)
        }
    }

    /** The sections are next to the menu in the layout. */
    private fun arrangeBelow() = with (binding) {
        content.orientation = LinearLayout.VERTICAL
        for (view in arrayOf(smbContainer, libraryContainer)) {
            view.updateLayoutParams<LinearLayout.LayoutParams> {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = 0
            }
        }
        tvContainer.updateLayoutParams { width = ViewGroup.LayoutParams.MATCH_PARENT }
    }

    // Views

    private fun createListItem(group: MenuGroup): GroupViews {
        val box = inflate(R.layout.main_menu_group, items) as ViewGroup
        val button = box.findViewById<TextView>(R.id.groupBtn)
        val children = box.findViewById<ViewGroup>(R.id.groupChildren)
        setUpGroup(button, group)
        val buttons = group.children.associateWith { createChild(it, children) }
        return GroupViews(box, button, children, buttons)
    }

    private fun createTab(group: MenuGroup): GroupViews {
        val button = inflate(R.layout.main_menu_tab, items) as TextView
        setUpGroup(button, group)
        // so that both styles have a box that can be moved
        val box = LinearLayout(context).apply { addView(button) }
        return GroupViews(box, button, null, emptyMap())
    }

    private fun setUpGroup(button: TextView, group: MenuGroup) {
        button.setText(group.label)
        updateIcons(button, group)
        button.setOnClickListener { onGroupClick(group) }
        button.setOnLongClickListener { startMoving(group); true }
        button.setOnKeyListener { _, keyCode, event -> onKey(group, keyCode, event) }
    }

    private fun updateIcons(button: TextView, group: MenuGroup) {
        val end = when {
            held == group -> if (isTop) R.drawable.ic_move_horizontal else R.drawable.ic_move_vertical
            group.children.isNotEmpty() && !isFolded -> R.drawable.ic_expand
            else -> 0
        }
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(group.icon, 0, end, 0)
    }

    private fun createChild(child: MainSection, parent: ViewGroup): TextView {
        val view = inflate(R.layout.main_menu_child, parent) as TextView
        view.setText(child.label)
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(child.icon, 0, 0, 0)
        view.setOnClickListener {
            if (held != null)
                return@setOnClickListener
            // what has the focus is about to disappear
            if (isTop) {
                focusGroup(child.group)
                foldPanel()
            }
            host.onSectionClick(child)
        }
        view.setOnLongClickListener { startMoving(child.group); true }
        if (isRail)
            view.setOnKeyListener { _, keyCode, event -> onRailKey(view, keyCode, event) }
        parent.addView(view)
        return view
    }

    private fun inflate(layout: Int, parent: ViewGroup) = LayoutInflater.from(context).inflate(layout, parent, false)

    // State

    override fun setSection(new: MainSection) {
        section = new
        if (isTop)
            foldPanel()
        else
            unfold(new.group.takeIf { it.children.isNotEmpty() && new.label != 0 })
        updateSelected()
        // with a touchscreen it never has the focus
        if (isRail && !container.hasFocus())
            setFolded(true)
    }

    private fun updateSelected() {
        for ((group, views) in groups) {
            val isOpen = group == section.group
            // otherwise the section below it is marked
            views.button.isSelected = isOpen && (isTop || isRail || unfolded != group || section !in views.buttons)
            views.buttons.forEach { (child, button) -> button.isSelected = child == section }
        }
    }

    override fun isFocusAtSection(focus: View) =
        focus == groups.getValue(section.group).button || focus == groups.getValue(section.group).buttons[section]

    override fun focusSection(new: MainSection?) {
        val new = new ?: section
        if (isRail)
            setFolded(false)
        val child = groups.getValue(new.group).buttons[new]
        if (child != null && unfolded == new.group)
            child.requestFocus()
        else
            focusGroup(new.group)
    }

    private fun focusGroup(group: MenuGroup) = groups.getValue(group).button.requestFocus()

    private fun onGroupClick(group: MenuGroup) {
        if (held != null) {
            // with a touchscreen, the remote is handled in onKey
            stopMoving(true)
            return
        }
        if (isRail && group.children.isNotEmpty())
            setFolded(false)
        when {
            group.children.isEmpty() -> host.onGroupClick(group)
            unfolded == group -> unfold(null)
            !host.onUnfold(group) -> {
                unfold(group)
                focusChildren(group)
            }
        }
    }

    /** @param group the only one to show the children of */
    private fun unfold(group: MenuGroup?) {
        unfolded = group
        for ((other, views) in groups) {
            views.button.isActivated = other == group
            views.children?.isVisible = other == group && !isFolded
            if (!isTop)
                views.box.isActivated = other == group
        }
        if (isTop)
            showPanel(group)
        updateSelected()
        host.onStateChanged()
    }

    private fun foldPanel() {
        if (isTop && unfolded != null)
            unfold(null)
    }

    private fun focusChildren(group: MenuGroup) {
        val views = groups.getValue(group).children ?: binding.menuPanel
        val last = views.getChildAt(views.childCount - 1)
        last.doOnLayout {
            views.getChildAt(0).requestFocus()
            // all should be seen, on a phone there isn't much space
            it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), true)
        }
    }

    /** Shows the children below the tab of their group. */
    private fun showPanel(group: MenuGroup?) = with (binding.menuPanel) {
        isVisible = group != null
        removeAllViews()
        if (group == null)
            return@with
        for (child in group.children) {
            val view = createChild(child, this)
            view.isSelected = child == section
            view.setOnKeyListener { _, keyCode, event -> onPanelKey(view, keyCode, event) }
        }
        val rect = Rect()
        val button = groups.getValue(group).button
        button.getDrawingRect(rect)
        binding.root.offsetDescendantRectToMyCoords(button, rect)
        val space = binding.root.width - binding.root.paddingRight - layoutParams.width
        updateLayoutParams<ViewGroup.MarginLayoutParams> {
            leftMargin = minOf(rect.left, space).coerceAtLeast(binding.root.paddingLeft) - binding.root.paddingLeft
        }
    }

    /** Shows only the icons of the list, or all of it. */
    private fun setFolded(value: Boolean) {
        if (value == isFolded)
            return
        isFolded = value
        groups.forEach { (group, views) ->
            updateIcons(views.button, group)
            views.children?.isVisible = unfolded == group && !value
        }
        val folded = context.resources.getDimensionPixelSize(R.dimen.new_menu_folded)
        val full = context.resources.getDimensionPixelSize(R.dimen.new_menu_width)
        // Not only hidden. To the left of the content there would be nothing that can take the focus otherwise.
        container.updateLayoutParams { width = if (value) folded else full }
        foldAnimator?.cancel()
        shade?.animate()?.alpha(if (value) 0f else 1f)?.setDuration(FOLD_DURATION)?.start()
        if (value) {
            container.clipBounds = null
            return
        }
        container.clipBounds = Rect(0, 0, folded, binding.root.height)
        foldAnimator = ValueAnimator.ofInt(folded, full).apply {
            duration = FOLD_DURATION
            interpolator = DecelerateInterpolator()
            addUpdateListener { container.clipBounds = Rect(0, 0, it.animatedValue as Int, binding.root.height) }
            // also when it's cancelled, but then the list is folded
            doOnEnd { container.clipBounds = null }
            start()
        }
    }

    private fun updateRail(old: View?, new: View?) {
        // for example a dialog was opened
        if (new == null)
            return
        val isInside = generateSequence(new) { it.parent as? View }.any { it === container }
        if (!isInside) {
            setFolded(true)
        } else if (isFolded) {
            lastFocus = old?.let { WeakReference(it) }
            setFolded(false)
            // the user comes back to what is open, no matter which icon is the closest
            if (held == null)
                focusSection()
        }
    }

    /** The content is partly below the list, which confuses the search of Android for what is next to a view. */
    private fun onRailKey(view: View, keyCode: Int, event: KeyEvent): Boolean {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> return false
        }
        if (event.action != KeyEvent.ACTION_DOWN)
            return true
        if (direction != View.FOCUS_RIGHT) {
            FocusFinder.getInstance().findNextFocus(container as ViewGroup, view, direction)?.requestFocus(direction)
            return true
        }
        val last = lastFocus?.get()?.takeIf { it.isAttachedToWindow && it.isShown }
        if (last?.requestFocus() == true)
            return true
        val rect = Rect()
        view.getDrawingRect(rect)
        binding.root.offsetDescendantRectToMyCoords(view, rect)
        rect.left = 0
        rect.right = 1
        FocusFinder.getInstance().findNextFocusFromRect(binding.content, rect, View.FOCUS_RIGHT)?.requestFocus()
        return true
    }

    /** To be called when the focus moves, the panel is there only while it's used. */
    override fun onFocusChanged(old: View?, new: View?) {
        if (isRail)
            updateRail(old, new)
        val group = unfolded ?: return
        if (isTop && new != null && !binding.menuPanel.hasFocus() && new != groups.getValue(group).button)
            foldPanel()
    }

    // Keys

    private fun onPanelKey(view: View, keyCode: Int, event: KeyEvent): Boolean {
        val panel = binding.menuPanel
        val position = panel.indexOfChild(view)
        val target = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (position == 0) -1 else position - 1
            KeyEvent.KEYCODE_DPAD_DOWN -> position + 1
            // the panel stays open until the user goes up or back
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> position
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (target == -1)
                unfolded?.let { focusGroup(it) }
            else
                panel.getChildAt(target)?.requestFocus()
        }
        return true
    }

    private fun onKey(group: MenuGroup, keyCode: Int, event: KeyEvent): Boolean {
        if (held != group) {
            // into the open panel, there may be something of the section closer to the tab
            if (isTop && unfolded == group && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.action == KeyEvent.ACTION_DOWN)
                    binding.menuPanel.getChildAt(0)?.requestFocus()
                return true
            }
            if (isRail)
                return onRailKey(groups.getValue(group).button, keyCode, event)
            // otherwise something below the first tab would get the focus
            return isTop && group == order.first() && keyCode == KeyEvent.KEYCODE_DPAD_LEFT
        }
        val isDown = event.action == KeyEvent.ACTION_DOWN
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                // the key is still held from before, a new press has no repeats yet
                if (isDown && event.repeatCount == 0)
                    stopMoving(true)
                else if (!isDown)
                    return false
            KeyEvent.KEYCODE_DPAD_UP -> if (isDown && !isTop) move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (isDown && !isTop) move(1)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (isDown && isTop) move(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (isDown && isTop) move(1)
            else -> return false
        }
        return true
    }

    override fun handleBack(): Boolean {
        val group = unfolded
        if (held != null) {
            stopMoving(false)
        } else if (isTop && group != null) {
            focusGroup(group)
            foldPanel()
        } else {
            return false
        }
        return true
    }

    // Order

    private fun startMoving(group: MenuGroup) {
        if (held != null)
            return
        // the children may have had the focus
        focusGroup(group)
        unfold(null)
        held = group
        oldOrder = order
        showHeld(group, true)
        host.onStateChanged()
    }

    private fun showHeld(group: MenuGroup, isHeld: Boolean) {
        updateIcons(groups.getValue(group).button, group)
        binding.menuHint.isVisible = isHeld
        binding.menuHint.setText(if (isTop) R.string.menu_move_hint_top else R.string.menu_move_hint)
    }

    private fun move(by: Int) {
        val group = held ?: return
        val position = order.indexOf(group)
        val other = order.getOrNull(position + by) ?: return
        order = order.toMutableList().apply {
            set(position, other)
            set(position + by, group)
        }
        // the one that is held stays in the layout, it would lose the focus
        val box = groups.getValue(other).box
        items.removeView(box)
        items.addView(box, position)
        val button = groups.getValue(group).button
        button.doOnLayout { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), true) }
    }

    override fun finishMoving() {
        if (held != null)
            stopMoving(true)
    }

    private fun stopMoving(save: Boolean) {
        val group = held ?: return
        held = null
        showHeld(group, false)
        if (save) {
            saveOrder(context, order)
        } else if (order != oldOrder) {
            order = oldOrder
            val focused = groups.getValue(group).box
            // same as above
            order.map { groups.getValue(it).box }.filter { it != focused }.forEach { items.removeView(it) }
            order.forEachIndexed { i, it ->
                val box = groups.getValue(it).box
                if (box != focused)
                    items.addView(box, i)
            }
        }
        host.onStateChanged()
    }

    override fun isOutdated() = held == null && (PhoneLook.isActive(context) || style != MenuStyle.load(context) || order != loadOrder(context) ||
            look != AppLook.load(context) || hasBackdrop != AppLook.hasBackdrop(context))

    companion object {
        private const val PREF_ORDER = "menu_order"
        private const val FOLD_DURATION = 180L

        /** How many covers fit in a row next to or below the menu */
        fun getCoversPerRow(context: Context) =
            if (MenuStyle.load(context) == MenuStyle.TOP || AppLook.isNew(context)) 7 else 5

        fun loadOrder(context: Context): List<MenuGroup> {
            val names = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_ORDER, "")!!.split(',')
            // up to version 0.40 there were files of the device, now they are in the settings
            val saved = names.map { if (it == "FILES") MenuGroup.VIDER.name else it }
                .mapNotNull { name -> MenuGroup.entries.find { it.name == name } }.distinct()
            return saved + (MenuGroup.entries - saved.toSet())
        }

        private fun saveOrder(context: Context, order: List<MenuGroup>) =
            PreferenceManager.getDefaultSharedPreferences(context)
                .edit { putString(PREF_ORDER, order.joinToString(",") { it.name }) }
    }
}
