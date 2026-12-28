package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import `is`.xyz.mpv.MPVActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress

/** Things that can be done with a title or an episode. */
object XtreamPlayer {
    // The video files are named after their ID, so the player has to get the title from here
    @Volatile
    private var lastPlayed: Pair<XtreamUrl, String>? = null

    fun play(context: Context, url: XtreamUrl, title: String) {
        lastPlayed = url to title
        val intent = Intent(context, MPVActivity::class.java)
        intent.putExtra("filepath", url.toString())
        context.startActivity(intent)
    }

    fun getTitle(url: XtreamUrl) = lastPlayed?.takeIf { it.first == url }?.second

    /** Only movies can be played themselves, series consist of episodes. */
    fun getUrl(item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> XtreamUrl.create("movie", item.id, item.extension)
        XtreamKind.SERIES -> null
    }

    fun createPageIntent(context: Context, item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> XtreamMovieActivity.createIntent(context, item)
        XtreamKind.SERIES -> XtreamSeriesActivity.createIntent(context, item)
    }

    /** @return false if there is no menu for this title */
    fun showMenu(context: Context, item: XtreamItem, onChanged: () -> Unit): Boolean {
        val url = getUrl(item) ?: return false
        showMenu(context, url, item.name, onChanged)
        return true
    }

    /** Same menu as for files. */
    fun showMenu(context: Context, url: XtreamUrl, title: String, onChanged: () -> Unit) {
        with (AlertDialog.Builder(context)) {
            setTitle(title)
            setItems(arrayOf(
                context.getString(R.string.watch_mark_done),
                context.getString(R.string.watch_mark_not_done)
            )) { _, which ->
                WatchProgress.setDone(context, url.toString(), which == 0)
                onChanged()
            }
            show()
        }
    }
}
