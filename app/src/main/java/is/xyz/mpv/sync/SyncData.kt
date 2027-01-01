package `is`.xyz.mpv.sync

import android.content.Context
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamUrl
import java.io.File

/**
 * What is the same on all devices of a user, as keys and values:
 * - "w:" and a path: the [WatchProgress] of a video
 * - "e:" and an address: [XtreamAccountStore.SeriesEpisode], needed to know which series was watched
 * - "r:", a [TitleSource] and an ID: a series that was watched, whether it's hidden and when
 */
object SyncData {
    private const val PROGRESS = "w:"
    private const val EPISODE = "e:"
    private const val SERIES = "r:"

    /** Files on the device itself aren't anywhere else. */
    private fun isShared(path: String) = !path.startsWith("/") && WatchProgress.isSupported(path)

    fun load(context: Context): Map<String, String> {
        val items = HashMap<String, String>()
        for ((path, value) in WatchProgress.loadAll(context)) {
            if (isShared(path))
                items[PROGRESS + path] = value
        }
        for ((url, value) in XtreamAccountStore.exportEpisodes(context))
            items[EPISODE + url] = value
        for (source in TitleSource.entries) {
            for ((id, value) in XtreamAccountStore.exportRecentSeries(context, source))
                items["$SERIES$source:$id"] = value
        }
        return items
    }

    /**
     * What it means that something isn't there anymore. Progress is gone if a video was left right after
     * its start. The others are only removed to save space.
     */
    fun getRemoved(key: String) = if (key.startsWith(PROGRESS)) WatchProgress.NOTHING else null

    /** Other devices may have a newer version of the app. */
    fun isKnown(key: String, value: String) = when {
        key.startsWith(PROGRESS) -> isShared(key.substring(PROGRESS.length)) && WatchProgress.isValid(value)
        key.startsWith(EPISODE) -> XtreamUrl.parse(key.substring(EPISODE.length)) != null
        else -> TitleSource.entries.any { key.startsWith("$SERIES$it:") }
    }

    /** Takes over what other devices have saved. All of it must be [isKnown]. */
    fun save(context: Context, items: Map<String, String>) {
        fun select(prefix: String) =
            items.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.substring(prefix.length) }

        WatchProgress.import(context, select(PROGRESS))
        XtreamAccountStore.importEpisodes(context, select(EPISODE))
        for (source in TitleSource.entries)
            XtreamAccountStore.importRecentSeries(context, source, select("$SERIES$source:"))
    }

    /** When something was watched or marked, 0 if unknown. Only for values of the same key. */
    fun getTime(value: String?) = value?.substringAfterLast(';', "")?.toLongOrNull() ?: 0L

    /** Forgets everything that was watched, also files on the device. */
    fun clear(context: Context) {
        WatchProgress.clear(context)
        XtreamAccountStore.clearWatched(context)
        // mpv has the positions, too
        File(context.filesDir, "watch_later").deleteRecursively()
    }
}
