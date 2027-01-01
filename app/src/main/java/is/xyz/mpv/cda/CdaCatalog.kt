package `is`.xyz.mpv.cda

import android.content.Context
import `is`.xyz.mpv.R
import `is`.xyz.mpv.xtream.TitleName
import `is`.xyz.mpv.xtream.XtreamEpisode
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamSeason
import `is`.xyz.mpv.xtream.XtreamSeries

/**
 * Tells movies and series on the list from CDA apart. There is nothing but the names of folders,
 * titles and durations, see [CdaTitle].
 */
class CdaCatalog internal constructor(folders: List<CdaFolder>) {
    /**
     * @param season null if unknown, [SPECIALS] for what isn't part of one
     * @param number 0 if there is none
     */
    internal data class Episode(val season: Int?, val number: Int, val last: Int, val title: String,
        val video: CdaVideo)

    /**
     * Episodes from one folder
     * @param number from the name of the folder if there are several for the series
     */
    private class Part(val folder: String, val number: Int?, val name: String, val otherName: String,
        val episodes: List<Episode>)

    private val movies = LinkedHashMap<String, MutableList<XtreamItem>>()
    private val series = LinkedHashMap<String, MutableList<XtreamItem>>()
    private val episodes = mutableMapOf<String, List<Episode>>()
    private val durations = mutableMapOf<String, Long>()
    private val itemsByVideo = mutableMapOf<CdaUrl, XtreamItem>()
    private val itemsById: Map<Pair<XtreamKind, String>, XtreamItem>

    /** Titles by the name of the folder. The same title can be in several of them. */
    fun getItems(kind: XtreamKind): Map<String, List<XtreamItem>> =
        if (kind == XtreamKind.MOVIES) movies else series

    /** @return null if there is no such title anymore */
    fun getItem(kind: XtreamKind, id: String): XtreamItem? = itemsById[kind to id]

    /** The movie, or the series that this is an episode of */
    fun getItem(url: CdaUrl): XtreamItem? = itemsByVideo[url]

    fun getDuration(item: XtreamItem) = durations[item.id] ?: 0

    init {
        val parts = mutableListOf<Part>()
        val movieVideos = mutableListOf<Pair<String, CdaVideo>>()
        val seriesFolders = folders.filter { it.key != CdaShare.VIDEOS && isSeries(it.videos) }.mapTo(mutableSetOf()) { it.name }
        // "Name 1" and "Name 2" are the same series, but "The 100" alone is a name
        val bases = folders.filter { it.name in seriesFolders }.map { it.title }.distinctBy { TitleName.normalize(it) }
            .groupingBy { TitleName.normalize(splitNumber(it).first) }.eachCount()
        for (folder in folders) {
            if (folder.name in seriesFolders) {
                val (base, number) = splitNumber(folder.title)
                val isShared = bases.getValue(TitleName.normalize(base)) > 1
                val (name, season) = SEASON_FOLDER.matchEntire(folder.title)
                    ?.let { it.groupValues[1] to it.groupValues[2].toInt() }
                    ?: if (isShared) base to number else folder.title to null
                addSeriesFolder(folder, name, season, parts, movieVideos)
            } else {
                addMixedFolder(folder, folder.videos, parts, movieVideos)
            }
        }
        addSeries(parts)
        addMovies(movieVideos)
        itemsById = (movies.values + series.values).flatten().associateBy { it.kind to it.id }
    }

    private fun addSeriesFolder(folder: CdaFolder, folderName: String, number: Int?,
        parts: MutableList<Part>, movieVideos: MutableList<Pair<String, CdaVideo>>) {
        val names = folder.videos.mapNotNull { CdaTitle.parseEpisode(it.title)?.before }
            .groupingBy { TitleName.normalize(CdaTitle.parseMovie(it).name) }.eachCount()
        val common = names.maxByOrNull { it.value }
        if (common != null && common.value < names.values.sum() * 0.8) {
            // a folder with several series
            addMixedFolder(folder, folder.videos, parts, movieVideos)
            return
        }
        val written = folder.videos.firstNotNullOfOrNull {
            CdaTitle.parseEpisode(it.title)?.before
                ?.takeIf { name -> TitleName.normalize(CdaTitle.parseMovie(name).name) == common?.key }
        }?.let { CdaTitle.parseMovie(it).name }.orEmpty()
        val name = if (isGeneric(folderName) && written.isNotEmpty()) written else folderName
        val episodes = mutableListOf<Episode>()
        for (video in folder.videos) {
            val episode = CdaTitle.parseEpisode(video.title)
            // a movie among the episodes
            if (episode == null && CdaTitle.hasYear(video.title) && video.duration >= MIN_MOVIE) {
                movieVideos.add(folder.name to video)
                continue
            }
            if (episode != null) {
                episodes.add(Episode(episode.season, episode.number, episode.last,
                    removeName(episode.after, name), video))
                continue
            }
            val numbered = CdaTitle.parseNumbered(video.title)
            if (numbered != null)
                episodes.add(Episode(null, numbered.first, numbered.first,
                    CdaTitle.cleanEpisodeTitle(removeName(numbered.second, name)), video))
            else
                episodes.add(Episode(SPECIALS, 0, 0,
                    CdaTitle.cleanEpisodeTitle(removeName(video.title, name)), video))
        }
        val other = if (TitleName.normalize(written) == TitleName.normalize(name)) "" else written
        parts.add(Part(folder.name, number, name, other, episodes))
    }

    /** What the title of each video says is all there is to go by. */
    private fun addMixedFolder(folder: CdaFolder, videos: List<CdaVideo>,
        parts: MutableList<Part>, movieVideos: MutableList<Pair<String, CdaVideo>>) {
        val found = LinkedHashMap<String, Pair<String, MutableList<Episode>>>()
        for (video in videos) {
            val episode = CdaTitle.parseEpisode(video.title)
            val name = (if (episode == null) CdaTitle.parseSeries(video.title)
                else CdaTitle.parseMovie(episode.before.ifEmpty { folder.title }).name)
            if (name == null) {
                movieVideos.add(folder.name to video)
                continue
            }
            found.getOrPut(TitleName.normalize(name)) { name to mutableListOf() }.second.add(
                if (episode == null) Episode(null, 1, 1, "", video) else
                    Episode(episode.season, episode.number, episode.last, removeName(episode.after, name), video))
        }
        found.values.mapTo(parts) { (name, episodes) -> Part(folder.name, null, name, "", episodes) }
    }

    private fun addSeries(parts: List<Part>) {
        // single episodes are often called differently than the folder of the series
        val aliases = parts.filter { it.otherName.isNotEmpty() }
            .associate { TitleName.normalize(it.otherName) to TitleName.normalize(it.name) }
        val groups = parts.groupBy { part -> TitleName.normalize(part.name).let { aliases[it] ?: it } }
        for ((key, group) in groups) {
            val first = group.find { TitleName.normalize(it.name) == key } ?: group.first()
            val list = merge(group)
            val item = XtreamItem(XtreamKind.SERIES, ID_PREFIX + key.replace(',', '_'), first.name, null, "",
                0, list.maxOf { getAdded(it.video) }, "", 0, first.otherName)
            episodes[item.id] = list
            for (part in group)
                part.episodes.forEach { itemsByVideo[it.video.url] = item }
            for (folder in group.map { it.folder }.distinct())
                series.getOrPut(folder) { mutableListOf() }.add(item)
        }
    }

    private fun addMovies(videos: List<Pair<String, CdaVideo>>) {
        val byKey = mutableMapOf<String, XtreamItem>()
        val byVideo = mutableMapOf<CdaUrl, XtreamItem>()
        // of two copies the one that is complete is better
        for ((_, video) in videos.sortedByDescending { it.second.duration > 0 }) {
            val movie = CdaTitle.parseMovie(video.title)
            val item = XtreamItem(XtreamKind.MOVIES, ID_PREFIX + video.url.id, movie.name, null, "", movie.year,
                getAdded(video), "", 0, movie.otherName)
            byVideo[video.url] = byKey.getOrPut(item.key) {
                durations[item.id] = video.duration
                item
            }
        }
        for ((folder, video) in videos) {
            val item = byVideo.getValue(video.url)
            val list = movies.getOrPut(folder) { mutableListOf() }
            itemsByVideo[video.url] = item
            if (item !in list)
                list.add(item)
        }
    }

    fun getSeries(context: Context, item: XtreamItem): XtreamSeries {
        val seasons = episodes[item.id].orEmpty().groupBy { it.season }.map { (season, list) ->
            XtreamSeason(season.toString(), list.mapIndexed { i, it ->
                val title = it.title.ifEmpty {
                    if (it.last > it.number)
                        context.getString(R.string.cda_episodes, it.number, it.last)
                    else
                        ""
                }
                XtreamEpisode(it.video.url.toString(), if (it.number > 0) it.number else i + 1, title,
                    it.video.duration)
            })
        }
        return XtreamSeries("", seasons)
    }

    companion object {
        /** IDs of items from here begin with this, those from an account are numbers */
        const val ID_PREFIX = "cda:"
        /** Season with everything that isn't a regular episode */
        const val SPECIALS = 0

        private const val MINUTE = 60_000L
        private const val MIN_MOVIE = 50 * MINUTE
        private const val MAX_EPISODE = 60 * MINUTE
        private const val MIN_NUMBERED = 10
        // shorter titles are too similar to each other
        private const val MIN_SIMILAR = 8
        private const val BROKEN = MINUTE

        private val SEASON_FOLDER = Regex("(.*\\p{L}.*?)[\\s,:–-]+(?:sezon|season|s)\\s*(\\d{1,2})", RegexOption.IGNORE_CASE)
        private val FOLDER_NUMBER = Regex("(.*\\S)\\s+(\\d{1,2})")
        private val GENERIC = setOf("", "folderglowny", "seriale", "serial", "inne", "pozostale", "rozne",
            "bajki", "anime", "pojedyncze", "series")

        private var last: Pair<List<CdaFolder>, CdaCatalog>? = null

        /** Blocks for a moment if the list has changed. */
        fun load(context: Context): CdaCatalog = synchronized(this) {
            val folders = CdaList.load(context)
            last?.let { if (it.first === folders) return it.second }
            CdaCatalog(folders).also { last = folders to it }
        }

        /** ID of a movie that is saved under this in the watch progress */
        fun getId(url: String) = CdaUrl.parse(url)?.let { ID_PREFIX + it.id }

        /** IDs on CDA are a growing number and two digits that depend on it. */
        private fun getAdded(video: CdaVideo) = video.url.id.dropLast(2).toLongOrNull() ?: 0

        private fun isGeneric(name: String) = TitleName.toWords(name).replace(" ", "") in GENERIC

        private fun splitNumber(name: String): Pair<String, Int?> =
            FOLDER_NUMBER.matchEntire(name)?.let { it.groupValues[1] to it.groupValues[2].toInt() } ?: (name to null)

        private fun isSeries(videos: List<CdaVideo>): Boolean {
            if (videos.count { CdaTitle.parseEpisode(it.title) != null } * 2 >= videos.size)
                return true
            // collections of movies are numbered too, but there are fewer and they have a year
            val durations = videos.map { it.duration }.filter { it > 0 }.sorted()
            return videos.size >= MIN_NUMBERED &&
                    videos.count { CdaTitle.parseNumbered(it.title) != null } >= videos.size * 0.8 &&
                    videos.count { CdaTitle.hasYear(it.title) } <= videos.size * 0.2 &&
                    (durations.isEmpty() || durations[durations.size / 2] < MAX_EPISODE)
        }

        /** Removes the name of the series and what comes before it. */
        private fun removeName(title: String, name: String): String {
            val index = title.indexOf("$name -", ignoreCase = true)
            return if (index == -1) title else title.substring(index + name.length + 2).trim()
        }

        /** The largest folder is taken as it is, the others only add what it doesn't have. */
        private fun merge(parts: List<Part>): List<Episode> {
            val sorted = parts.sortedByDescending { it.episodes.size }
            val result = sorted.first().let { part ->
                if (sorted.size > 1 && isSeason(part, sorted[1])) withSeason(part) else part.episodes
            }.toMutableList()
            for (part in sorted.drop(1)) {
                if (isSeason(part, sorted.first())) {
                    result.addAll(withSeason(part))
                    continue
                }
                // indices in the result that were already matched with something from this folder
                val used = mutableSetOf<Int>()
                val left = part.episodes.filterNot { matchCopy(result, used, it, ::isSame) }
                    .filterNot { matchCopy(result, used, it, ::isSimilar) }
                val numbers = result.mapTo(mutableSetOf()) { (it.season ?: 1) to it.number }
                left.mapTo(result) {
                    if (it.season == null && (1 to it.number) in numbers)
                        // the folders are numbered in another way
                        it.copy(season = SPECIALS, number = 0, last = 0)
                    else
                        it
                }
            }
            return result.map { if (it.season == null) it.copy(season = 1) else it }
                .sortedWith(compareBy({ it.season == SPECIALS }, { it.season }, { it.number }))
        }

        private fun matchCopy(result: MutableList<Episode>, used: MutableSet<Int>, episode: Episode,
            isCopy: (Episode, Episode) -> Boolean): Boolean {
            val index = result.indices.find { it !in used && isCopy(result[it], episode) } ?: return false
            used.add(index)
            if (result[index].video.duration < BROKEN && episode.video.duration >= BROKEN)
                result[index] = result[index].copy(video = episode.video)
            return true
        }

        private fun withSeason(part: Part) = part.episodes.map {
            if (it.season == null) it.copy(season = part.number) else it
        }

        /** Whether the numbers of the folders are seasons, because both count from the beginning */
        private fun isSeason(a: Part, b: Part): Boolean {
            if (a.number == null || b.number == null || a.number == b.number ||
                a.episodes.any { it.season != null && it.season != SPECIALS })
                return false
            val titles = b.episodes.mapTo(mutableSetOf()) { TitleName.normalize(it.title) } - ""
            val numbers = b.episodes.mapTo(mutableSetOf()) { it.number }
            return a.episodes.count { TitleName.normalize(it.title) in titles } < a.episodes.size * 0.3 &&
                    a.episodes.count { it.number in numbers } > a.episodes.size * 0.5
        }

        private fun isSame(a: Episode, b: Episode) = if (a.title.isEmpty() || b.title.isEmpty())
            a.number > 0 && a.number == b.number && (a.season ?: 1) == (b.season ?: 1)
        else
            TitleName.normalize(a.title) == TitleName.normalize(b.title)

        /** The same title with a mistake or shortened */
        private fun isSimilar(a: Episode, b: Episode): Boolean {
            val x = TitleName.normalize(a.title)
            val y = TitleName.normalize(b.title)
            if (minOf(x.length, y.length) < MIN_SIMILAR ||
                x.filter { it.isDigit() } != y.filter { it.isDigit() })
                return false
            return x.startsWith(y) || y.startsWith(x) || countChanges(x, y) <= 2
        }

        /** Levenshtein distance */
        private fun countChanges(a: String, b: String): Int {
            var row = IntArray(b.length + 1) { it }
            for (i in a.indices) {
                val next = IntArray(b.length + 1)
                next[0] = i + 1
                for (j in b.indices)
                    next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
                row = next
            }
            return row[b.length]
        }
    }
}
