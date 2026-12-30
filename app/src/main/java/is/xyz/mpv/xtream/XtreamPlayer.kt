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

    fun showMenu(context: Context, item: XtreamItem, onChanged: () -> Unit) {
        val listed = MyList.contains(context, item)
        val listAction = (if (listed) R.string.my_list_remove else R.string.my_list_add) to
                { MyList.set(context, item, !listed) }
        val url = getUrl(item)
        val actions = mutableListOf(listAction)
        if (isStarted(context, item))
            actions.add(R.string.library_continue_remove to { removeStarted(context, item) })
        if (url != null)
            actions.addAll(watchActions(context, url))
        showMenu(context, item.name, actions, onChanged)
    }

    /** Whether the user can continue to watch this, see [XtreamLibrary.getStarted] */
    private fun isStarted(context: Context, item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> getUrl(item)?.let { WatchProgress.isStarted(context, it.toString()) } == true
        XtreamKind.SERIES -> item.id in XtreamAccountStore.loadStartedSeries(context)
    }

    private fun removeStarted(context: Context, item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> WatchProgress.removeStarted(context, getUrl(item).toString())
        XtreamKind.SERIES -> XtreamAccountStore.removeStartedSeries(context, item.id)
    }

    /** Same menu as for files. */
    fun showMenu(context: Context, url: XtreamUrl, title: String, onChanged: () -> Unit) =
        showMenu(context, title, watchActions(context, url), onChanged)

    private fun watchActions(context: Context, url: XtreamUrl) = listOf(
        R.string.watch_mark_done to { WatchProgress.setDone(context, url.toString(), true) },
        R.string.watch_mark_not_done to { WatchProgress.setDone(context, url.toString(), false) },
    )

    /** @param actions labels and what they do */
    private fun showMenu(context: Context, title: String, actions: List<Pair<Int, () -> Unit>>,
        onChanged: () -> Unit) {
        with (AlertDialog.Builder(context)) {
            setTitle(title)
            setItems(actions.map { context.getString(it.first) }.toTypedArray()) { _, which ->
                actions[which].second()
                onChanged()
            }
            show()
        }
    }
}
