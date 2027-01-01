package `is`.xyz.mpv.cda

import android.content.Context
import `is`.xyz.filepicker.AbstractFilePickerFragment.naturalCompare
import `is`.xyz.mpv.R
import `is`.xyz.mpv.xtream.TitleName
import `is`.xyz.mpv.xtream.XtreamEpisode
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamSeason
import `is`.xyz.mpv.xtream.XtreamSeries
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * Tells movies and series on the list from a [VideoSite] apart. There is nothing but the names of folders,
 * titles and durations, see [CdaTitle].
 */
class CdaCatalog internal constructor(folders: List<CdaFolder>, private val site: VideoSite) {
    /**
     * @param season null if unknown, [SPECIALS] for what isn't part of one
     * @param number 0 if there is none
     */
    internal data class Episode(val season: Int?, val number: Int, val last: Int, val title: String,
        val video: CdaVideo) {
        /** To compare it with many others */
        val normalizedTitle by lazy(LazyThreadSafetyMode.NONE) { TitleName.normalize(title) }
    }

    /**
     * Episodes from one folder
     * @param number from the name of the folder if there are several for the series
     * @param isMerged whether the user has said that it belongs to the series
     */
    internal data class Part(val folder: String, val number: Int?, val name: String, val otherName: String,
        val episodes: List<Episode>, val isMerged: Boolean = false)

    private val movies = LinkedHashMap<String, MutableList<XtreamItem>>()
    private val series = LinkedHashMap<String, MutableList<XtreamItem>>()
    private val episodes = mutableMapOf<String, List<Episode>>()
    private val durations = mutableMapOf<String, Long>()
    private val itemsByVideo = mutableMapOf<CdaUrl, XtreamItem>()
    /** By the videos of a folder, only needed while this is made */
    private val parsers = IdentityHashMap<List<CdaVideo>, (String) -> CdaTitle.Episode?>()
    private val itemsById: Map<Pair<XtreamKind, String>, XtreamItem>

    /** Titles by the name of the folder. The same title can be in several of them. */
    fun getItems(kind: XtreamKind): Map<String, List<XtreamItem>> =
        if (kind == XtreamKind.MOVIES) movies else series

    /** @return null if there is no such title anymore */
    fun getItem(kind: XtreamKind, id: String): XtreamItem? = itemsById[kind to id]

    /** The movie, or the series that this is an episode of */
    fun getItem(url: CdaUrl): XtreamItem? = itemsByVideo[url]

    /** All videos in the folders that belong to this title, also copies */
    fun getVideos(item: XtreamItem, folders: List<CdaFolder>): Set<CdaUrl> =
        folders.flatMapTo(mutableSetOf()) { folder -> folder.videos.map { it.url } }.filterTo(mutableSetOf()) { url ->
            getItem(url)?.let { it.kind == item.kind && it.id == item.id } == true
        }

    /**
     * Like [getItems] for a part of the list.
     * @param all folders with all of their videos, [load] may have left out some that are in others too
     */
    fun getItems(kind: XtreamKind, all: List<CdaFolder>): Map<String, List<XtreamItem>> = all.associate { folder ->
        folder.name to folder.videos.mapNotNull { getItem(it.url) }.filter { it.kind == kind }.distinctBy { it.id }
    }.filterValues { it.isNotEmpty() }

    fun getDuration(item: XtreamItem) = durations[item.id] ?: 0

    init {
        val parts = mutableListOf<Part>()
        val movieVideos = mutableListOf<Pair<String, CdaVideo>>()
        val seriesFolders = folders.filter { it.isSeries || (it.key != CdaShare.VIDEOS && isSeries(it.videos, findParser(it.videos))) }.mapTo(mutableSetOf()) { it.name }
        // "Name 1" and "Name 2" are the same series, but "The 100" alone is a name
        val bases = folders.filter { it.name in seriesFolders }.map { it.title }.distinctBy { TitleName.normalize(it) }
            .groupingBy { TitleName.normalize(splitNumber(it).first) }.eachCount()
        val merged = folders.filter { it.series.isNotEmpty() }
            .groupBy { TitleName.normalize(it.series) }.values
            .flatMap { group ->
                group.map { it.key }.zip(createParts(group, group[0].series))
            }.toMap()
        for (folder in folders) {
            if (folder.series.isNotEmpty()) {
                parts.add(merged.getValue(folder.key))
            } else if (folder.isSeries) {
                addMarkedFolder(folder, folders, parts)
            } else if (folder.name in seriesFolders) {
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
        parsers.clear()
        itemsById = (movies.values + series.values).flatten().associateBy { it.kind to it.id }
    }

    private fun findParser(videos: List<CdaVideo>) = parsers.getOrPut(videos) { getParser(videos) }

    /** The user knows better: everything in it is an episode, and the series is called like the folder. */
    private fun addMarkedFolder(folder: CdaFolder, folders: List<CdaFolder>, parts: MutableList<Part>) {
        val season = SEASON_FOLDER.matchEntire(folder.title)
        val onlySeason = ONLY_SEASON.matchEntire(folder.title)
        val name = when {
            season != null -> season.groupValues[1]
            onlySeason != null -> CdaShare.of(folder)?.let { share ->
                folders.find { it.key == share.prefix + share.folder }?.title
            } ?: folder.title
            else -> folder.title
        }
        val number = season?.groupValues?.get(2)?.toInt() ?: onlySeason?.groupValues?.get(1)?.toInt()
        parts.add(createPart(folder, name, number, false))
    }

    private fun addSeriesFolder(folder: CdaFolder, folderName: String, number: Int?,
        parts: MutableList<Part>, movieVideos: MutableList<Pair<String, CdaVideo>>) {
        val parse = findParser(folder.videos)
        val names = folder.videos.mapNotNull { parse(it.title)?.before }
            .groupingBy { TitleName.normalize(CdaTitle.parseMovie(it).name) }.eachCount()
        val common = names.maxByOrNull { it.value }
        if (common != null && common.value < names.values.sum() * 0.8) {
            // a folder with several series
            addMixedFolder(folder, folder.videos, parts, movieVideos)
            return
        }
        val written = folder.videos.firstNotNullOfOrNull {
            parse(it.title)?.before
                ?.takeIf { name -> TitleName.normalize(CdaTitle.parseMovie(name).name) == common?.key }
        }?.let { CdaTitle.parseMovie(it).name }.orEmpty()
        val name = if (isGeneric(folderName) && written.isNotEmpty()) written else folderName
        val episodes = mutableListOf<Episode>()
        val isCounted = hasCounter(folder.videos)
        for (video in folder.videos) {
            val episode = parse(video.title)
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
            val last = if (isCounted) CdaTitle.parseNumberLast(video.title)?.second else null
            if (numbered != null)
                episodes.add(Episode(null, numbered.first, numbered.first,
                    CdaTitle.cleanEpisodeTitle(removeName(numbered.second, name)), video))
            else if (last != null)
                episodes.add(Episode(null, last, last, "", video))
            else
                episodes.add(Episode(SPECIALS, 0, 0,
                    CdaTitle.cleanEpisodeTitle(removeName(video.title, name)), video))
        }
        // on Vider folders have the year, without it another series with this name could be found
        val plain = if (site == VideoSite.VIDER) CdaTitle.parseMovie(name).name else name
        val other = if (TitleName.normalize(written) == TitleName.normalize(plain)) "" else written
        parts.add(Part(folder.name, number, name, other, episodes))
    }

    /** What the title of each video says is all there is to go by. */
    private fun addMixedFolder(folder: CdaFolder, videos: List<CdaVideo>,
        parts: MutableList<Part>, movieVideos: MutableList<Pair<String, CdaVideo>>) {
        val parse = findParser(videos)
        val found = LinkedHashMap<String, Pair<String, MutableList<Episode>>>()
        for (video in videos) {
            val episode = parse(video.title)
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
            val item = XtreamItem(XtreamKind.SERIES, site.itemPrefix + key.replace(',', '_'), first.name, null, "",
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
            val item = XtreamItem(XtreamKind.MOVIES, site.itemPrefix + video.url.id, movie.name, null, "", movie.year,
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
                    it.video.duration, if (it.number > 0) it.number..maxOf(it.number, it.last) else IntRange.EMPTY)
            })
        }
        return XtreamSeries("", seasons)
    }

    companion object {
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
        private val ONLY_SEASON = Regex("(?:sezon|season|s)\\s*(\\d{1,2})", RegexOption.IGNORE_CASE)
        private val FOLDER_NUMBER = Regex("(.*\\S)\\s+(\\d{1,2})")
        private val GENERIC = setOf("", "folderglowny", "seriale", "serial", "inne", "pozostale", "rozne",
            "bajki", "anime", "pojedyncze", "series")

        private val last = mutableMapOf<VideoSite, Pair<List<CdaFolder>, CdaCatalog>>()

        /** Blocks for a moment if the list has changed. */
        fun load(context: Context, site: VideoSite): CdaCatalog = synchronized(this) {
            val folders = site.list.load(context)
            last[site]?.let { if (it.first === folders) return it.second }
            CdaCatalog(folders, site).also { last[site] = folders to it }
        }

        /** ID of a movie that is saved under this in the watch progress */
        fun getId(url: String) = CdaUrl.parse(url)?.let { it.site.itemPrefix + it.id }

        private const val UPLOADED_BITS = 36

        /** What the user has added last is the newest. Among what was added together it's what was uploaded last. */
        private fun getAdded(video: CdaVideo): Long {
            // IDs on CDA are a growing number and two digits that depend on it
            val uploaded = if (video.added != 0L) video.added else video.url.id.dropLast(2).toLongOrNull() ?: 0
            return (video.listed shl UPLOADED_BITS) + uploaded.coerceIn(0, (1L shl UPLOADED_BITS) - 1)
        }

        private fun isGeneric(name: String) = TitleName.toWords(name).replace(" ", "") in GENERIC

        private fun splitNumber(name: String): Pair<String, Int?> =
            FOLDER_NUMBER.matchEntire(name)?.let { it.groupValues[1] to it.groupValues[2].toInt() } ?: (name to null)

        private fun isSeries(videos: List<CdaVideo>, parse: (String) -> CdaTitle.Episode?): Boolean {
            if (videos.count { parse(it.title) != null } * 2 >= videos.size)
                return true
            // collections of movies are numbered too, but there are fewer and they have a year
            val durations = videos.map { it.duration }.filter { it > 0 }.sorted()
            return videos.size >= MIN_NUMBERED &&
                    (videos.count { CdaTitle.parseNumbered(it.title) != null } >= videos.size * 0.8 || hasCounter(videos)) &&
                    videos.count { CdaTitle.hasYear(it.title) } <= videos.size * 0.2 &&
                    (durations.isEmpty() || durations[durations.size / 2] < MAX_EPISODE)
        }

        /** Whether the titles are the same but for the number at the end: "Name 001", "Name 002" */
        private fun hasCounter(videos: List<CdaVideo>): Boolean {
            val names = videos.mapNotNull { CdaTitle.parseNumberLast(it.title)?.first }
                .groupingBy { TitleName.normalize(it) }.eachCount()
            return (names.values.maxOrNull() ?: 0) >= videos.size * 0.8
        }

        /** @param number the season, null if unknown */
        private fun createPart(folder: CdaFolder, name: String, number: Int?, isMerged: Boolean): Part {
            // the titles can have that of the folder instead
            val otherName = if (isMerged) findSeriesName(folder.title) else name
            fun removeName(title: String, name: String) =
                removeName(title, name, otherName)
            val parse = getParser(folder.videos)
            val found = folder.videos.map { video ->
                val episode = parse(video.title)
                val numbered = CdaTitle.parseNumbered(video.title)
                val last = CdaTitle.parseNumberLast(video.title)
                when {
                    episode != null -> Episode(episode.season ?: number, episode.number, episode.last,
                        removeName(episode.after, name), video)
                    numbered != null -> Episode(number, numbered.first, numbered.first,
                        CdaTitle.cleanEpisodeTitle(removeName(numbered.second, name)), video)
                    last != null -> Episode(number, last.second, last.second, "", video)
                    else -> Episode(SPECIALS, 0, 0, CdaTitle.cleanEpisodeTitle(removeName(video.title, name)), video)
                }
            }
            val episodes = if (folder.fixes.reading != EpisodeFixes.Reading.AUTO)
                folder.fixes.read(folder.videos, number) { CdaTitle.cleanEpisodeTitle(removeName(it, name)) }
            else if (found.count { it.season != SPECIALS } * 2 > found.size)
                found
            else
                // in the order of the folder
                found.mapIndexed { i, it -> it.copy(season = number, number = i + 1, last = i + 1,
                    title = CdaTitle.cleanEpisodeTitle(removeName(it.video.title, name))) }
            val season = folder.fixes.season
            return Part(folder.name, number, name, "", if (season == null) episodes else
                episodes.map { if (it.season == SPECIALS) it else it.copy(season = season) }, isMerged)
        }

        private fun getParser(videos: List<CdaVideo>) = CdaTitle.getParser(videos.map { it.title })

        private fun removeName(title: String, name: String, otherName: String): String {
            val rest = removeName(title, name)
            return if (rest == title) removeName(title, otherName) else rest
        }

        private const val SEASON_WORD = "(?:sezon|season|seria|series)"
        /** Where the season can be in the name of a folder, the surest first */
        private val SEASONS = listOf(
            "\\b$SEASON_WORD[\\s._-]*(\\d{1,2})(?!\\d)",
            "(?<!\\d)(\\d{1,2})[\\s._-]*$SEASON_WORD\\b",
            "(?<![\\p{L}\\p{N}])s[\\s._-]?(\\d{1,2})(?![\\p{L}\\p{N}])",
            "(?<=\\S)[\\s._-]+(\\d{1,2})\\s*$",
        ).map { Regex(it, RegexOption.IGNORE_CASE) }

        private fun findSeason(title: String): MatchResult? = SEASONS.firstNotNullOfOrNull { it.find(title) }

        /** What the series is called if the folder is one season of it. */
        fun findSeriesName(title: String): String {
            val match = findSeason(title) ?: return title
            val before = title.substring(0, match.range.first)
            return before.ifBlank { title.substring(match.range.last + 1) }
                .trim(' ', '-', '–', ',', ':', '.', '_', '|', '(', '[', ')', ']').ifEmpty { title }
        }

        /** For folders that the user wants as one series */
        private fun createParts(folders: List<CdaFolder>, name: String): List<Part> {
            val parts = findSeasons(folders.map { it.fixes.rename(it) })
                .map { (folder, season) -> createPart(folder, name, season, true) }
            // what the user has said isn't changed again
            val (known, others) = parts.indices.partition { folders[it].fixes.hasSeasons }
            val corrected = known.associateWith { parts[it] } + others.zip(SeasonFixer.fix(others.map { parts[it] }))
            return folders.mapIndexed { i, folder ->
                corrected.getValue(i).let { it.copy(episodes = it.episodes.map(folder.fixes::correct)) }
            }
        }

        /** All episodes of each folder if they were the series with this name, also copies */
        internal fun listEpisodes(folders: List<CdaFolder>, name: String): List<Pair<CdaFolder, List<Episode>>> =
            folders.zip(createParts(folders, name)) { folder, part -> folder to part.episodes }

        /** Whether the same video was uploaded twice */
        internal fun isCopy(a: Episode, b: Episode) = a.number > 0 && a.number == b.number && a.season == b.season &&
                a.normalizedTitle == b.normalizedTitle && a.video.duration > 0 && b.video.duration > 0 &&
                abs(a.video.duration - b.video.duration) <= SeasonFixer.SAME_DURATION

        private fun removeCopies(episodes: List<Episode>): List<Episode> = episodes.groupBy { it.season to it.number }.values
            .flatMap { list ->
                list.filterIndexed { i, episode -> list.subList(0, i).none { isCopy(it, episode) } }
            }

        /** Which seasons would be in each of the folders if they were the series with this name, sorted */
        fun listSeasons(folders: List<CdaFolder>, name: String): List<Pair<CdaFolder, List<Int>>> =
            folders.zip(createParts(folders, name)) { folder, part ->
                folder to part.episodes.mapNotNull { it.season }.filter { it != SPECIALS }.distinct().sorted()
            }

        /**
         * Which season each folder of a series is. Those that don't tell get the numbers that are left,
         * in the order of their names.
         */
        private fun findSeasons(folders: List<CdaFolder>): List<Pair<CdaFolder, Int?>> {
            val written = folders.associateWith { folder ->
                val parse = getParser(folder.videos)
                folder.videos.mapNotNull { parse(it.title)?.season }
            }
            val found = folders.associateWith { folder ->
                folder.fixes.season ?: findSeason(folder.title)?.groupValues?.get(1)?.toInt()
                    // the titles can say it, then it's not needed
                    ?: written.getValue(folder)
                        .takeIf { it.size * 2 > folder.videos.size }
                        ?.groupingBy { it }?.eachCount()?.maxByOrNull { it.value }?.key
            }
            val used = (found.values.filterNotNull() + written.values.flatten()).toMutableSet()
            val others = folders.filter { found[it] == null }
                .sortedWith { a, b -> naturalCompare(TitleName.toWords(a.title), TitleName.toWords(b.title)) }
                .associateWith { generateSequence(1) { it + 1 }.first(used::add) }
            return folders.map { it to (found[it] ?: others[it]) }
        }

        /** Removes the name of the series and what comes before it. */
        private fun removeName(title: String, name: String): String {
            val index = title.indexOf("$name -", ignoreCase = true)
            return if (index == -1) title else title.substring(index + name.length + 2).trim()
        }

        /** The largest folder is taken as it is, the others only add what it doesn't have. */
        private fun merge(parts: List<Part>): List<Episode> {
            val sorted = parts.sortedByDescending { it.episodes.size }
            // seasons can have episodes with the same titles
            val isStrict = parts.any { it.isMerged }
            fun isSame(a: Episode, b: Episode) = !(isStrict && differs(a, b)) && Companion.isSame(a, b)
            fun isSimilar(a: Episode, b: Episode) = !(isStrict && differs(a, b)) && Companion.isSimilar(a, b)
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
            return removeCopies(result.map { if (it.season == null) it.copy(season = 1) else it })
                .sortedWith(compareBy({ it.season == SPECIALS }, { it.season }, { it.number }))
        }

        private fun differs(a: Episode, b: Episode) =
            a.season != b.season && a.season != null && b.season != null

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
            val titles = b.episodes.mapTo(mutableSetOf()) { it.normalizedTitle } - ""
            val numbers = b.episodes.mapTo(mutableSetOf()) { it.number }
            return a.episodes.count { it.normalizedTitle in titles } < a.episodes.size * 0.3 &&
                    a.episodes.count { it.number in numbers } > a.episodes.size * 0.5
        }

        private fun isSame(a: Episode, b: Episode) = if (a.title.isEmpty() || b.title.isEmpty())
            a.number > 0 && a.number == b.number && (a.season ?: 1) == (b.season ?: 1)
        else
            a.normalizedTitle == b.normalizedTitle

        /** The same title with a mistake or shortened */
        private fun isSimilar(a: Episode, b: Episode): Boolean {
            val x = a.normalizedTitle
            val y = b.normalizedTitle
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
