package `is`.xyz.mpv

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updateMargins
import androidx.core.view.updatePadding
import `is`.xyz.mpv.databinding.FragmentMainScreenBinding
import `is`.xyz.mpv.databinding.PhoneMenuItemBinding
import `is`.xyz.mpv.look.PhoneLook

/**
 * Menu of the main screen on a phone: below the content, or at the left when the phone is held
 * horizontally, because there isn't much height then. Its background reaches the edges of the screen, so
 * this also keeps everything away from the system bars and the camera. What is in a group is chosen in [SectionSwitch].
 */
class PhoneMenu(private val binding: FragmentMainScreenBinding, private val host: MainMenu.Host) : ScreenMenu {
    private val context = binding.root.context
    private val order = MainMenu.loadOrder(context)
    private val bar = LinearLayout(context)
    private val buttons = order.associateWith { createButton(getLabel(it), it.icon) }
    /** What was open last in each group */
    private val lastSections = mutableMapOf<MenuGroup, MainSection>()
    /** Space taken by the system bars and the camera */
    private var insets = Insets.NONE
    /** The same for the menu at the left and for what is next to it, both can get closer to a camera */
    private var menuInsets = Insets.NONE
    private var pageInsets = Insets.NONE
    /** The content has a margin of its own, next to the camera both together would be too much */
    private var spareRight = 0

    /** At the bottom there is no room for it, it's in the headers then */
    override val settingsButton = createButton(R.string.action_settings, R.drawable.ic_main_settings)
    override var isVisible
        get() = bar.isVisible
        set(value) {
            bar.isVisible = value
            arrangeEdges()
        }
    override val needsBack get() = false

    init {
        with (binding) {
            topMenu.isVisible = false
            sideMenu.isVisible = false
            root.findViewById<View>(R.id.menuShade)?.isVisible = false
            // nothing is focused here, the window has the same colors and also reaches below the system bars
            backdrop.isVisible = false
        }
        bar.setBackgroundColor(ContextCompat.getColor(context, R.color.phone_menu))
        bar.isClickable = true
        for ((group, button) in buttons)
            button.setOnClickListener { onGroupClick(group) }
        arrange()
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, all ->
            val bars = all.getInsets(WindowInsetsCompat.Type.systemBars())
            val camera = all.getInsets(WindowInsetsCompat.Type.displayCutout())
            insets = Insets.max(bars, camera)
            menuInsets = getMenuInsets(all)
            pageInsets = PhoneLook.getPageInsets(context, all)
            spareRight = if (bars.right > 0 || pageInsets.right < insets.right) 0 else
                context.resources.getDimensionPixelSize(R.dimen.phone_margin).coerceAtMost(camera.right)
            arrangeEdges()
            all
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    /** If there is a camera in the corner at the bottom left, the menu ends above it instead of being next to it. */
    private fun getMenuInsets(all: WindowInsetsCompat): Insets {
        val bars = all.getInsets(WindowInsetsCompat.Type.systemBars())
        val camera = all.getInsets(WindowInsetsCompat.Type.displayCutout())
        if (camera.left <= bars.left)
            return insets
        val size = PhoneLook.getWindowSize(context)
        val end = PhoneLook.getCameras(all).filter { it.right < size.x / 2 }.minOfOrNull { it.top } ?: return insets
        // the status bar has nothing in the corner, its clock is next to the camera too
        val start = insets.top / 2
        val needed = (buttons.size + 1) * context.resources.getDimensionPixelSize(R.dimen.phone_menu_item_height)
        if (end - start < needed)
            return insets
        return Insets.of(bars.left, start, 0, maxOf(size.y - end, insets.bottom))
    }

    private fun createButton(@StringRes label: Int, @DrawableRes icon: Int): View {
        val item = PhoneMenuItemBinding.inflate(LayoutInflater.from(context), bar, true)
        item.label.setText(label)
        item.icon.setImageResource(icon)
        return item.root
    }

    /** To be called when the phone was turned. */
    fun arrange() {
        val isLandscape = PhoneLook.isLandscape(context)
        val content = binding.content
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        content.orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        for (view in arrayOf<View>(binding.smbContainer, binding.libraryContainer, binding.tvContainer)) {
            view.updateLayoutParams<LinearLayout.LayoutParams> {
                width = if (isLandscape) 0 else match
                height = if (isLandscape) match else 0
                weight = 1f
            }
        }
        settingsButton.isVisible = isLandscape
        bar.orientation = if (isLandscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (button in buttons.values + settingsButton) {
            button.updateLayoutParams<LinearLayout.LayoutParams> {
                width = if (isLandscape) match else 0
                height = if (isLandscape) 0 else match
                weight = 1f
            }
        }
        content.removeView(bar)
        // the size is set below
        content.addView(bar, if (isLandscape) 0 else -1, LinearLayout.LayoutParams(match, match))
        arrangeEdges()
    }

    /** The menu takes the space at the edges that it touches, the content the rest. */
    private fun arrangeEdges() {
        val isLandscape = PhoneLook.isLandscape(context)
        val isLeft = isLandscape && bar.isVisible
        val isBottom = !isLandscape && bar.isVisible
        val size = context.resources.getDimensionPixelSize(
            if (isLandscape) R.dimen.phone_menu_width else R.dimen.phone_menu_height)
        bar.updateLayoutParams<LinearLayout.LayoutParams> {
            width = if (isLandscape) size + menuInsets.left else ViewGroup.LayoutParams.MATCH_PARENT
            height = if (isLandscape) ViewGroup.LayoutParams.MATCH_PARENT else size + insets.bottom
        }
        bar.updatePadding(left = if (isLandscape) menuInsets.left else 0, top = if (isLandscape) menuInsets.top else 0,
            bottom = if (isLandscape) menuInsets.bottom else insets.bottom)
        for (view in arrayOf<View>(binding.smbContainer, binding.libraryContainer, binding.tvContainer)) {
            view.updateLayoutParams<LinearLayout.LayoutParams> {
                updateMargins(top = if (isLeft) pageInsets.top else 0, bottom = if (isLeft) insets.bottom else 0)
            }
        }
        binding.root.setPadding(if (isLeft) 0 else insets.left, if (isLeft) 0 else insets.top,
            if (isLeft) pageInsets.right - spareRight else insets.right,
            if (isLeft || isBottom) 0 else insets.bottom)
    }

    private fun onGroupClick(group: MenuGroup) {
        val children = group.children
        when {
            children.isEmpty() -> host.onGroupClick(group)
            !host.onUnfold(group) -> host.onSectionClick(lastSections[group] ?: children.first())
        }
    }

    override fun setSection(new: MainSection) {
        if (new in new.group.children)
            lastSections[new.group] = new
        for ((group, button) in buttons)
            button.isSelected = group == new.group
    }

    // There is no focus to take care of

    override fun focusSection(new: MainSection?) {}

    override fun isFocusAtSection(focus: View) = false

    override fun onFocusChanged(old: View?, new: View?) {}

    override fun handleBack() = false

    override fun finishMoving() {}

    override fun isOutdated() = !PhoneLook.isActive(context) || order != MainMenu.loadOrder(context)

    companion object {
        /** The usual names are too long */
        private fun getLabel(group: MenuGroup) = when (group) {
            MenuGroup.FAVORITES -> R.string.phone_menu_favorites
            MenuGroup.RECENT -> R.string.phone_menu_recent
            MenuGroup.ONLINE -> R.string.phone_menu_online
            else -> group.label
        }
    }
}
