package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import `is`.xyz.mpv.MPVActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaShareDialog
import `is`.xyz.mpv.cda.CdaUrl
import `is`.xyz.mpv.cover.CoverDialog

/** Things that can be done with a title or an episode. */
object XtreamPlayer {
    // The video files are named after their ID, so the player has to get the title from here
    @Volatile
    private var lastPlayed: Pair<String, String>? = null

    fun play(context: Context, url: String, title: String) {
        lastPlayed = url to title
        val intent = Intent(context, MPVActivity::class.java)
        intent.putExtra("filepath", url)
        context.startActivity(intent)
    }

    fun getTitle(url: String) = lastPlayed?.takeIf { it.first == url }?.second

    /** Only movies can be played themselves, series consist of episodes. */
    fun getUrl(item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> item.source.site.let { site ->
            if (site == null) XtreamUrl.create("movie", item.id, item.extension)?.toString()
                else CdaUrl(item.id.removePrefix(site.itemPrefix), site).toString()
        }
        XtreamKind.SERIES -> null
    }

    fun createPageIntent(context: Context, item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> XtreamMovieActivity.createIntent(context, item)
        XtreamKind.SERIES -> XtreamSeriesActivity.createIntent(context, item)
    }

    /**
     * @param context an activity
     * @param library where the title is from, null if it isn't loaded
     * @param onChanged can be called several times, even after some seconds
     */
    fun showMenu(context: Context, item: XtreamItem, library: XtreamLibrary?, onChanged: () -> Unit) {
        val listed = MyList.contains(context, item)
        val listAction = (if (listed) R.string.favorites_remove else R.string.favorites_add) to
                { MyList.set(context, item, !listed) }
        val url = getUrl(item)
        val actions = mutableListOf(listAction)
        // folders can only show what is in the library
        if (library != null && item in library)
            actions.add(R.string.user_folder_add to {
                UserFolderDialogs.chooseFolder(context, item, library, onChanged)
            })
        if (item.source.site != null)
            actions.add(R.string.cda_go_to_list to { CdaShareDialog.showSource(context as AppCompatActivity, item) })
        if (isStarted(context, item))
            actions.add(R.string.library_continue_remove to { removeStarted(context, item) })
        if (url != null)
            actions.addAll(watchActions(context, url))
        actions.add(TitleNameDialog.getLabel(item.kind) to { TitleNameDialog.show(context, item, onChanged) })
        actions.add(R.string.cover_choose to { CoverDialog.show(context, item, onChanged) })
        actions.add(R.string.cda_hide to {
            HiddenTitles.hide(context, item)
            Toast.makeText(context, R.string.cda_hide_done, Toast.LENGTH_LONG).show()
        })
        showMenu(context, item.name, actions, onChanged)
    }

    /** Whether the user can continue to watch this, see [XtreamLibrary.getStarted] */
    private fun isStarted(context: Context, item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> getUrl(item)?.let { WatchProgress.isStarted(context, it) } == true
        XtreamKind.SERIES -> item.id in XtreamAccountStore.loadStartedSeries(context, item.source)
    }

    private fun removeStarted(context: Context, item: XtreamItem) = when (item.kind) {
        XtreamKind.MOVIES -> getUrl(item)?.let { WatchProgress.removeStarted(context, it) } ?: Unit
        XtreamKind.SERIES -> XtreamAccountStore.removeStartedSeries(context, item.source, item.id)
    }

    /** Same menu as for files. */
    fun showMenu(context: Context, url: String, title: String, onChanged: () -> Unit) =
        showMenu(context, title, watchActions(context, url), onChanged)

    /** Same menu for all episodes of a season. */
    fun showSeasonMenu(context: Context, urls: List<String>, title: String, onChanged: () -> Unit) =
        showMenu(context, title, listOf(
            R.string.watch_mark_done to { WatchProgress.setAllDone(context, urls, true) },
            R.string.watch_mark_not_done to { WatchProgress.setAllDone(context, urls, false) },
        ), onChanged)

    private fun watchActions(context: Context, url: String) = listOf(
        R.string.watch_mark_done to { WatchProgress.setDone(context, url, true) },
        R.string.watch_mark_not_done to { WatchProgress.setDone(context, url, false) },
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
