package `is`.xyz.mpv.sync

import android.content.Context
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaList
import `is`.xyz.mpv.cover.CustomCovers
import `is`.xyz.mpv.tv.TvListStore
import `is`.xyz.mpv.xtream.HiddenTitles
import `is`.xyz.mpv.xtream.MyList
import `is`.xyz.mpv.xtream.TitleNames
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.UserFolders
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamUrl
import java.io.File
import java.security.MessageDigest

/**
 * What is the same on all devices of a user, as keys and values:
 * - "w:" and a path: the [WatchProgress] of a video
 * - "e:" and an address: [XtreamAccountStore.SeriesEpisode], needed to know which series was watched
 * - "r:", a [TitleSource] and an ID: a series that was watched, whether it's hidden and when
 * - "c:", what it is and a list: the order of channels, the favorites or groups, see [TvListStore.exportChannels]
 * - "d:", where it is and an ID: a folder of the user, or the order of them, see [UserFolders.exportAll]
 * - "fc:": the same for videos on computers in these folders, and the order of all folders, see
 *   [UserFolders.exportCommon]. Up to version 0.39 the app would have taken them for removed.
 * - "n:", a kind and an ID: the name of a title from CDA, see [TitleNames.exportAll]
 * - "h:", a kind and an ID: a title from CDA that is hidden, see [HiddenTitles.exportAll]
 * - "an:" and "ah:": the same for titles of the account. Up to version 0.37 the app would have taken them for removed.
 * - "l:": the list of videos on CDA, see [CdaList.exportAll]
 * - "m:", where it is and an ID: a title on My List, see [MyList.exportAll]
 * - "o:", a [TitleSource] and a name: folders and orders, see [XtreamAccountStore.exportChoices]
 * - "p:" and an ID: a cover that the user has chosen, see [CustomCovers.exportAll]
 */
object SyncData {
    private const val PROGRESS = "w:"
    private const val EPISODE = "e:"
    private const val SERIES = "r:"
    private const val CHANNELS = "c:"
    private const val FOLDER = "d:"
    private const val FOLDER_COMMON = "fc:"
    private const val NAME = "n:"
    private const val HIDDEN = "h:"
    private const val ACCOUNT_NAME = "an:"
    private const val ACCOUNT_HIDDEN = "ah:"
    private const val VIDEOS = "l:"
    private const val MY_LIST = "m:"
    private const val CHOICE = "o:"
    private const val COVER = "p:"

    private val OTHERS = arrayOf(CHANNELS, FOLDER, FOLDER_COMMON, NAME, HIDDEN, ACCOUNT_NAME, ACCOUNT_HIDDEN, VIDEOS, MY_LIST, CHOICE, COVER)
    /** Those where "null" stands for what was taken back */
    private val CHANGES = arrayOf(NAME, HIDDEN, ACCOUNT_NAME, ACCOUNT_HIDDEN, COVER)

    /** To be increased with each new kind of data, so that what an older version has left out is read then */
    const val FORMAT = 5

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
            FOLDER to UserFolders.exportAll(context), FOLDER_COMMON to UserFolders.exportCommon(context),
            NAME to TitleNames.exportAll(context, TitleSource.CDA),
            HIDDEN to HiddenTitles.exportAll(context, TitleSource.CDA),
            ACCOUNT_NAME to TitleNames.exportAll(context, TitleSource.ACCOUNT),
            ACCOUNT_HIDDEN to HiddenTitles.exportAll(context, TitleSource.ACCOUNT), VIDEOS to CdaList.exportAll(context),
            MY_LIST to MyList.exportAll(context), CHOICE to XtreamAccountStore.exportChoices(context),
            COVER to CustomCovers.exportAll(context))) {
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
     * or together with a list of channels. My List says by itself what was removed.
     * @param items everything there is, see [load]
     */
    fun getRemoved(key: String, items: Map<String, String>) = when {
        key.startsWith(PROGRESS) -> WatchProgress.NOTHING
        key.startsWith(FOLDER) || key.startsWith(FOLDER_COMMON) -> UserFolders.getRemoved(key)
        CHANGES.any { key.startsWith(it) } -> "null"
        // without any list nothing was removed from it
        key.startsWith(VIDEOS + CdaList.FOLDER) && VIDEOS + CdaList.ORDER in items -> "null"
        else -> null
    }

    /** Other devices may have a newer version of the app. */
    fun isKnown(key: String, value: String) = when {
        key.startsWith(PROGRESS) -> isShared(key.substring(PROGRESS.length)) && WatchProgress.isValid(value)
        key.startsWith(EPISODE) -> XtreamUrl.parse(key.substring(EPISODE.length)) != null
        OTHERS.any { key.startsWith(it) } -> true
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
        UserFolders.importAll(context, select(FOLDER) + select(FOLDER_COMMON))
        TitleNames.importAll(context, TitleSource.CDA, select(NAME))
        HiddenTitles.importAll(context, TitleSource.CDA, select(HIDDEN))
        TitleNames.importAll(context, TitleSource.ACCOUNT, select(ACCOUNT_NAME))
        HiddenTitles.importAll(context, TitleSource.ACCOUNT, select(ACCOUNT_HIDDEN))
        CdaList.importAll(context, select(VIDEOS))
        MyList.importAll(context, select(MY_LIST))
        XtreamAccountStore.importChoices(context, select(CHOICE))
        CustomCovers.importAll(context, select(COVER))
    }

    /** Whether all changes of this kind have to arrive together: a list without its folders would lose them. */
    fun belongsTogether(key: String) = key.startsWith(VIDEOS)

    /**
     * What has to be remembered of a value to notice changes. That is saved again each time something is
     * watched, and a folder can have thousands of videos. Covers are big, too.
     */
    fun toBase(key: String, value: String): String =
        if (!isBig(key) || value == "null") value else
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun isBig(key: String) = key.startsWith(VIDEOS + CdaList.FOLDER) || key.startsWith(COVER)

    /** Whether only some of these can be sent at once */
    fun isPicture(key: String) = key.startsWith(COVER)

    /** When something was watched or marked, 0 if unknown. Only for values of the same key. */
    fun getTime(value: String?) = value?.substringAfterLast(';', "")?.toLongOrNull() ?: 0L

    /** Forgets all of it, also the progress of files on the device. */
    fun clear(context: Context) {
        WatchProgress.clear(context)
        XtreamAccountStore.clearWatched(context)
        TvListStore.clearChannels(context)
        UserFolders.clear(context)
        TitleNames.clear(context)
        HiddenTitles.clear(context)
        CdaList.clear(context)
        MyList.clear(context)
        XtreamAccountStore.clearChoices(context)
        CustomCovers.clear(context)
        // mpv has the positions, too
        File(context.filesDir, "watch_later").deleteRecursively()
    }
}
