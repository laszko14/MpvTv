package `is`.xyz.mpv.recent

import android.content.Context
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaCatalog
import `is`.xyz.mpv.cda.CdaTitle
import `is`.xyz.mpv.cda.CdaUrl
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.tv.TvListStore
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLibrary
import `is`.xyz.mpv.xtream.XtreamUrl
import java.io.File
import java.io.IOException

/** Something that was watched */
sealed interface RecentItem {
    /** Stays the same when it's watched again */
    val id: String
    /** 0 if unknown */
    val time: Long

    /**
     * A movie, or a series with the episode that was watched last
     * @param paths of everything that belongs to it, see [WatchProgress]
     */
    data class Title(val item: XtreamItem, val details: String, val paths: List<String>,
        val progress: WatchProgress.Entry?, override val time: Long) : RecentItem {
        override val id get() = "${item.kind} ${item.id}"
    }

    /** @param path what was watched last, on the TV or another computer */
    data class Video(val path: String, val paths: List<String>, val progress: WatchProgress.Entry,
        override val time: Long, override val id: String) : RecentItem {
        val smb get() = if (SmbPath.isSmbUrl(path)) SmbPath.fromUrl(path, false) else null
        val name get() = (smb?.name ?: path.substringAfterLast('/')).substringBeforeLast('.')
    }

    data class Channel(val channel: TvListStore.RecentChannel) : RecentItem {
        override val id get() = "tv ${channel.list} ${channel.key}"
        override val time get() = channel.time
    }
}

/** What was watched in all sections of the app. Nothing is saved here, it's put together from what they save. */
object RecentHistory {
    private const val MAX_ITEMS = 70

    /** Blocks. The last one comes first. */
    fun load(context: Context): List<RecentItem> {
        TitleStore.get(context).load()
        return Loader(context).load()
    }

    /** Takes it out until it's watched again. Videos still continue where they were left. */
    fun remove(context: Context, item: RecentItem) {
        when (item) {
            is RecentItem.Title -> {
                item.paths.forEach { WatchProgress.removeStarted(context, it) }
                if (item.item.kind == XtreamKind.SERIES)
                    XtreamAccountStore.removeStartedSeries(context, item.item.source, item.item.id)
            }
            is RecentItem.Video -> item.paths.forEach { WatchProgress.removeStarted(context, it) }
            is RecentItem.Channel -> TvListStore.removeRecentChannel(context, item.channel.list, item.channel.key)
        }
    }

    private class Loader(private val context: Context) {
        private class Watched(val path: String, val entry: WatchProgress.Entry, val time: Long)

        private val libraries = mutableMapOf<Pair<TitleSource, XtreamKind>, XtreamLibrary?>()
        private val catalog by lazy { CdaCatalog.load(context) }
        private val episodes by lazy { XtreamAccountStore.loadEpisodes(context) }

        fun load(): List<RecentItem> {
            // episodes of the same series belong together
            val groups = LinkedHashMap<Any, MutableList<Watched>>()
            for ((path, entry, time) in WatchProgress.listRecent(context))
                groups.getOrPut(getGroup(path) ?: continue) { mutableListOf() } += Watched(path, entry, time)
            val channels = TvListStore.loadRecentChannels(context).map { RecentItem.Channel(it) }
            val videos = groups.asSequence().mapNotNull { (group, list) -> createItem(group, list) }
                .take(MAX_ITEMS).toList()
            val known = videos.mapTo(mutableSetOf()) { it.id }
            // for those that were watched before 0.28 there is only their order
            val older = if (videos.size >= MAX_ITEMS) emptyList() else
                XtreamAccountStore.loadStartedSeries(context, TitleSource.ACCOUNT)
                    .mapNotNull { getItem(TitleSource.ACCOUNT, XtreamKind.SERIES, it) }
                    .map { RecentItem.Title(it, "", emptyList(), null, 0) }
                    .filter { it.id !in known }
            return ((videos + channels).sortedByDescending { it.time } + older).take(MAX_ITEMS)
        }

        /** @return kind and ID of a title, or a text for other videos. null if it can't be shown. */
        private fun getGroup(path: String): Any? {
            CdaUrl.parse(path)?.let { url ->
                return catalog.getItem(url)?.let { Triple(TitleSource.CDA, it.kind, it.id) }
            }
            XtreamUrl.parse(path)?.let { url ->
                return if (url.type == "movie") Triple(TitleSource.ACCOUNT, XtreamKind.MOVIES, url.id)
                    else episodes[path]?.let { Triple(TitleSource.ACCOUNT, XtreamKind.SERIES, it.series) }
            }
            // A folder with episodes is a series. Others are collections, where every video counts.
            val name = if (SmbPath.isSmbUrl(path)) SmbPath.fromUrl(path, false).name else path.substringAfterLast('/')
            val isEpisode = CdaTitle.parseEpisode(name.substringBeforeLast('.')) != null
            return if (isEpisode) path.substringBeforeLast('/') + "/" else path
        }

        private fun createItem(group: Any, list: List<Watched>): RecentItem? {
            val last = list.first()
            val paths = list.map { it.path }
            if (group !is Triple<*, *, *>) {
                if (last.path.startsWith("/") && !File(last.path).exists())
                    return null
                return RecentItem.Video(last.path, paths, last.entry, last.time, group as String)
            }
            val item = getItem(group.first as TitleSource, group.second as XtreamKind, group.third as String)
                ?: return null
            val details = if (item.kind == XtreamKind.SERIES) describeEpisode(item, last.path) else ""
            return RecentItem.Title(item, details, paths, last.entry, last.time)
        }

        /** @return null if it isn't available anymore, or the user has hidden it */
        private fun getItem(source: TitleSource, kind: XtreamKind, id: String): XtreamItem? =
            libraries.getOrPut(source to kind) {
                try {
                    XtreamLibrary.load(context, source, kind)
                } catch (_: IOException) {
                    null
                }
            }?.get(id)

        private fun describeEpisode(item: XtreamItem, path: String): String {
            val (season, number) = if (item.source == TitleSource.CDA) {
                catalog.getSeries(context, item).seasons.firstNotNullOfOrNull { season ->
                    season.episodes.find { it.url == path }?.let { season.number to it.number }
                }
            } else {
                episodes[path]?.let { it.season to it.number }
            } ?: return ""
            return if ((season.toIntOrNull() ?: 0) > 0)
                context.getString(R.string.recent_episode, season, number)
            else
                context.getString(R.string.recent_episode_only, number)
        }
    }
}
