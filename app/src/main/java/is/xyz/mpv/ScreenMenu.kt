package `is`.xyz.mpv

import android.view.View

/** Menu of the main screen: [MainMenu] on a TV, [PhoneMenu] on a phone. */
interface ScreenMenu {
    val settingsButton: View
    var isVisible: Boolean
    /** Whether the back key does something here */
    val needsBack: Boolean

    fun setSection(new: MainSection)
    /** Moves the focus to where the section was opened. */
    fun focusSection(new: MainSection? = null)
    /** Whether the focus is where the user has opened the section */
    fun isFocusAtSection(focus: View): Boolean
    /** To be called when the focus moves */
    fun onFocusChanged(old: View?, new: View?)
    /** @return whether there was something to go back from */
    fun handleBack(): Boolean
    /** To be called when the screen goes away. */
    fun finishMoving()
    /** Whether something was changed on another screen, a new menu is needed then */
    fun isOutdated(): Boolean
}
