package `is`.xyz.mpv

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import `is`.xyz.mpv.databinding.FragmentMainScreenBinding
import `is`.xyz.mpv.databinding.PhoneMenuItemBinding
import `is`.xyz.mpv.look.PhoneLook

/**
 * Menu of the main screen on a phone: below the content, or at the left when the phone is held
 * horizontally, because there isn't much height then. What is in a group is chosen in [SectionSwitch].
 */
class PhoneMenu(private val binding: FragmentMainScreenBinding, private val host: MainMenu.Host) : ScreenMenu {
    private val context = binding.root.context
    private val order = MainMenu.loadOrder(context)
    private val bar = LinearLayout(context)
    private val buttons = order.associateWith { createButton(getLabel(it), it.icon) }
    /** What was open last in each group */
    private val lastSections = mutableMapOf<MenuGroup, MainSection>()

    /** At the bottom there is no room for it, it's in the headers then */
    override val settingsButton = createButton(R.string.action_settings, R.drawable.ic_main_settings)
    override var isVisible by bar::isVisible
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
        val size = context.resources.getDimensionPixelSize(
            if (isLandscape) R.dimen.phone_menu_width else R.dimen.phone_menu_height)
        if (isLandscape)
            content.addView(bar, 0, LinearLayout.LayoutParams(size, match))
        else
            content.addView(bar, LinearLayout.LayoutParams(match, size))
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
