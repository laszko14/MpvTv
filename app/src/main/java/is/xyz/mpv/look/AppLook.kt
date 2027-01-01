package `is`.xyz.mpv.look

import android.animation.AnimatorInflater
import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.preference.PreferenceManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils

/**
 * How the app looks, except for the player, television and settings. The new one is a style applied
 * over the theme, which replaces backgrounds and styles of views, and other layouts for the main screen.
 */
enum class AppLook {
    NEW, OLD;

    /** Changes the theme of those activities that have a look. */
    private class Callbacks : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            // this is called before the activity creates its views
            if (load(activity) == NEW && activity.theme.resolveAttribute(R.attr.lookTab, TypedValue(), false)) {
                activity.theme.applyStyle(R.style.NewLook, true)
                if (PhoneLook.isActive(activity))
                    activity.theme.applyStyle(R.style.PhoneLook, true)
                activity.window.setBackgroundDrawableResource(R.drawable.bg_new_screen)
            }
        }

        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    companion object {
        private const val PREF_LOOK = "app_look"
        private const val PREF_BACKDROP = "cover_backdrop"

        fun init(app: Application) = app.registerActivityLifecycleCallbacks(Callbacks())

        fun load(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(PREF_LOOK, null).let { name -> entries.find { it.name == name } } ?: NEW

        fun isNew(context: Context) = load(context) == NEW

        /** Whether the picture of the focused title is shown behind everything */
        fun hasBackdrop(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(PREF_BACKDROP, true)

        /** All layouts must have the same IDs, so that they can share a binding. */
        @LayoutRes
        fun pick(context: Context, @LayoutRes old: Int, @LayoutRes new: Int, @LayoutRes phone: Int = new) = when {
            PhoneLook.isActive(context) -> phone
            isNew(context) -> new
            else -> old
        }

        /** Makes an item with a cover grow while it has the focus. */
        fun setUpCover(item: View) {
            item.stateListAnimator = AnimatorInflater.loadStateListAnimator(item.context, R.animator.cover_focus)
        }

        /**
         * Shows the name on the cover, the old look has it below.
         * @param hasProgress whether there is a progress bar, which is at the bottom of the cover
         */
        fun setLabel(label: TextView, name: CharSequence, hasProgress: Boolean) {
            label.isVisible = isNew(label.context)
            label.text = name
            label.updatePadding(bottom = Utils.convertDp(label.context, if (hasProgress) 15f else 6f))
        }

        /** Lets the items of a list be drawn larger than they are. */
        fun allowOverflow(view: ViewGroup) {
            view.clipChildren = false
            view.clipToPadding = false
        }
    }
}
