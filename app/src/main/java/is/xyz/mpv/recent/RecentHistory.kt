package `is`.xyz.mpv.recent

import android.content.Context
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaCatalog
import `is`.xyz.mpv.cda.CdaUrl
import `is`.xyz.mpv.cda.VideoSite
import `is`.xyz.mpv.smb.SmbPath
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
     * A movie or a series
     * @param paths of everything that belongs to it, see [WatchProgress]
     * @param progress null for a series
     */
    data class Title(val item: XtreamItem, val paths: List<String>,
        val progress: WatchProgress.Entry?, override val time: Long) : RecentItem {
        override val id get() = "${item.kind} ${item.id}"
    }

    /**
     * A video on the TV or another computer, or a series there
     * @param path what was watched last
     * @param series null if it isn't an episode
     */
    data class Video(val path: String, val paths: List<String>, val progress: WatchProgress.Entry,
        override val time: Long, val series: VideoSeries?) : RecentItem {
        override val id get() = series?.id ?: path
        val smb get() = if (SmbPath.isSmbUrl(path)) SmbPath.fromUrl(path, false) else null
        /** The folder of the series */
        val smbSeries get() = series?.top?.takeIf { SmbPath.isSmbUrl(it) }?.let { SmbPath.fromUrl(it, true) }
        val name get() = series?.name ?: (smb?.name ?: path.substringAfterLast('/')).substringBeforeLast('.')
    }
}

/** The movies, series and videos that were watched in all sections of the app. Nothing is saved here, it's put together from what they save. */
object RecentHistory {
    private const val MAX_ITEMS = 70

    /** Blocks. The last one comes first. */
    fun load(context: Context): List<RecentItem> {
        TitleStore.get(context).load()
        return Loader(context).load().also { RecentCache.save(context, it) }
    }

    /**
     * What [load] has found the last time, with the current progress. That one needs all lists of titles,
     * which takes long after the app was started.
     * @return empty if nothing is known
     */
    fun loadSaved(context: Context): List<RecentItem> {
        val saved = RecentCache.load(context)
        if (saved.isEmpty())
            return saved
        val watched = WatchProgress.listRecent(context).associateBy { it.first }
        val items = saved.mapNotNull { item ->
            // those without a path are from before 0.28
            if (item is RecentItem.Title && item.paths.isEmpty())
                return@mapNotNull item
            val paths = if (item is RecentItem.Title) item.paths else (item as RecentItem.Video).paths
            // what was removed since then has no time
            val (path, entry, time) = paths.mapNotNull { watched[it] }.maxByOrNull { it.third }
                ?: return@mapNotNull null
            when (item) {
                is RecentItem.Title -> item.copy(progress = entry.takeIf { item.item.kind == XtreamKind.MOVIES }, time = time)
                is RecentItem.Video -> item.copy(path = path, progress = entry, time = time, series = VideoSeries.find(path))
            }
        }.sortedByDescending { it.time }
        TitleStore.get(context).load(items.filterIsInstance<RecentItem.Title>().map { it.item })
        return items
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
        }
    }

    private class Loader(private val context: Context) {
        private class Watched(val path: String, val entry: WatchProgress.Entry, val time: Long)

        private val libraries = mutableMapOf<Pair<TitleSource, XtreamKind>, XtreamLibrary?>()
        private val catalogs = mutableMapOf<VideoSite, CdaCatalog>()
        private val episodes by lazy { XtreamAccountStore.loadEpisodes(context) }

        fun load(): List<RecentItem> {
            // episodes of the same series belong together
            val groups = LinkedHashMap<Any, MutableList<Watched>>()
            for ((path, entry, time) in WatchProgress.listRecent(context))
                groups.getOrPut(getGroup(path) ?: continue) { mutableListOf() } += Watched(path, entry, time)
            val videos = groups.asSequence().mapNotNull { (group, list) -> createItem(group, list) }
                .take(MAX_ITEMS).toList()
            val known = videos.mapTo(mutableSetOf()) { it.id }
            // for those that were watched before 0.28 there is only their order
            val older = if (videos.size >= MAX_ITEMS) emptyList() else
                XtreamAccountStore.loadStartedSeries(context, TitleSource.ACCOUNT)
                    .mapNotNull { getItem(TitleSource.ACCOUNT, XtreamKind.SERIES, it) }
                    .map { RecentItem.Title(it, emptyList(), null, 0) }
                    .filter { it.id !in known }
            return (videos + older).take(MAX_ITEMS)
        }

        /** @return kind and ID of a title, or [VideoSeries.id] or the path for other videos. null if it can't be shown. */
        private fun getGroup(path: String): Any? {
            CdaUrl.parse(path)?.let { url ->
                val catalog = catalogs.getOrPut(url.site) { CdaCatalog.load(context, url.site) }
                return catalog.getItem(url)?.let { Triple(it.source, it.kind, it.id) }
            }
            XtreamUrl.parse(path)?.let { url ->
                return if (url.type == "movie") Triple(TitleSource.ACCOUNT, XtreamKind.MOVIES, url.id)
                    else episodes[path]?.let { Triple(TitleSource.ACCOUNT, XtreamKind.SERIES, it.series) }
            }
            return VideoSeries.find(path)?.id ?: path
        }

        private fun createItem(group: Any, list: List<Watched>): RecentItem? {
            val last = list.first()
            val paths = list.map { it.path }
            if (group !is Triple<*, *, *>) {
                val series = VideoSeries.find(last.path)
                // of a series other episodes may still be there
                val file = series?.folder ?: last.path
                if (file.startsWith("/") && !File(file).exists())
                    return null
                return RecentItem.Video(last.path, paths, last.entry, last.time, series)
            }
            val item = getItem(group.first as TitleSource, group.second as XtreamKind, group.third as String)
                ?: return null
            return RecentItem.Title(item, paths, last.entry.takeIf { item.kind == XtreamKind.MOVIES }, last.time)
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
    }
}
