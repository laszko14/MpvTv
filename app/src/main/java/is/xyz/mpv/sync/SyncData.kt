package `is`.xyz.mpv.sync

import android.content.Context
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaNames
import `is`.xyz.mpv.tv.TvListStore
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.UserFolders
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamUrl
import java.io.File

/**
 * What is the same on all devices of a user, as keys and values:
 * - "w:" and a path: the [WatchProgress] of a video
 * - "e:" and an address: [XtreamAccountStore.SeriesEpisode], needed to know which series was watched
 * - "r:", a [TitleSource] and an ID: a series that was watched, whether it's hidden and when
 * - "c:", what it is and a list: the order of channels, or the favorites, see [TvListStore.exportChannels]
 * - "d:", where it is and an ID: a folder of the user, or the order of them, see [UserFolders.exportAll]
 * - "n:", a kind and an ID: the name of a title from CDA, see [CdaNames.exportAll]
 */
object SyncData {
    private const val PROGRESS = "w:"
    private const val EPISODE = "e:"
    private const val SERIES = "r:"
    private const val CHANNELS = "c:"
    private const val FOLDER = "d:"
    private const val NAME = "n:"

    /** To be increased with each new kind of data, so that what an older version has left out is read then */
    const val FORMAT = 2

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
        for ((prefix, values) in arrayOf(CHANNELS to TvListStore.exportChannels(context),
            FOLDER to UserFolders.exportAll(context), NAME to CdaNames.exportAll(context))) {
            for ((key, value) in values)
                items[prefix + key] = value
        }
        return items
    }

    /**
     * To be called before [load], not on the UI thread.
     * @param known everything from other devices
     * @return keys of what wasn't needed here until now
     */
    fun findNeeded(context: Context, known: Map<String, String>) = TvListStore.findSynced(context,
        known.filterKeys { it.startsWith(CHANNELS) }.mapKeys { it.key.substring(CHANNELS.length) })
        .map { CHANNELS + it }.filter { it in known }

    /**
     * What it means that something isn't there anymore. Progress is gone if a video was left right after
     * its start, folders and names if the user has deleted them. The others are only removed to save space,
     * or together with a list of channels.
     */
    fun getRemoved(key: String) = when {
        key.startsWith(PROGRESS) -> WatchProgress.NOTHING
        key.startsWith(FOLDER) -> UserFolders.getRemoved(key)
        key.startsWith(NAME) -> "null"
        else -> null
    }

    /** Other devices may have a newer version of the app. */
    fun isKnown(key: String, value: String) = when {
        key.startsWith(PROGRESS) -> isShared(key.substring(PROGRESS.length)) && WatchProgress.isValid(value)
        key.startsWith(EPISODE) -> XtreamUrl.parse(key.substring(EPISODE.length)) != null
        key.startsWith(CHANNELS) || key.startsWith(FOLDER) || key.startsWith(NAME) -> true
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
        TvListStore.importChannels(context, select(CHANNELS))
        UserFolders.importAll(context, select(FOLDER))
        CdaNames.importAll(context, select(NAME))
    }

    /** When something was watched or marked, 0 if unknown. Only for values of the same key. */
    fun getTime(value: String?) = value?.substringAfterLast(';', "")?.toLongOrNull() ?: 0L

    /** Forgets all of it, also the progress of files on the device. */
    fun clear(context: Context) {
        WatchProgress.clear(context)
        XtreamAccountStore.clearWatched(context)
        TvListStore.clearChannels(context)
        UserFolders.clear(context)
        CdaNames.clear(context)
        // mpv has the positions, too
        File(context.filesDir, "watch_later").deleteRecursively()
    }
}
