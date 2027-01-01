package `is`.xyz.mpv.look

import android.app.Activity
import android.database.SQLException
import android.view.View
import android.widget.TextView
import `is`.xyz.mpv.R
import `is`.xyz.mpv.xtream.MyList
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamLoader
import java.io.IOException

/** What the pages of movies and series have only on a phone: picture, back button and the one for favorites. */
class PhonePage(private val activity: Activity, private val item: XtreamItem, loader: XtreamLoader) {
    private var root: View? = null
    private var art: BackdropView.Art? = null

    init {
        if (AppLook.hasBackdrop(activity)) {
            loader.load({
                try {
                    BackdropArt.fromTitle(activity, item)
                } catch (e: SQLException) {
                    throw IOException(e)
                }
            }) { result ->
                art = result.getOrNull()
                showArt()
            }
        }
    }

    /** To be called with the new views each time the phone was turned. */
    fun attach(root: View) {
        this.root = root
        root.findViewById<View>(R.id.phoneBackBtn).setOnClickListener { activity.finish() }
        root.findViewById<View>(R.id.phoneListBtn).setOnClickListener {
            MyList.set(activity, item, !MyList.contains(activity, item))
            update()
        }
        update()
        showArt()
    }

    private fun update() {
        root?.findViewById<TextView>(R.id.phoneListBtn)?.setText(
            if (MyList.contains(activity, item)) R.string.phone_listed else R.string.phone_list)
    }

    private fun showArt() {
        art?.let { root?.findViewById<BackdropView>(R.id.backdrop)?.show(it) }
    }
}
