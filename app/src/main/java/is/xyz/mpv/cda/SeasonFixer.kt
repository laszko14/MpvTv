package `is`.xyz.mpv.cda

import `is`.xyz.filepicker.AbstractFilePickerFragment.naturalCompare
import `is`.xyz.mpv.xtream.TitleName

/**
 * Corrects the seasons of a series that the user has made of several folders. People often put several
 * seasons into one of them, or copy names without changing the season.
 */
internal object SeasonFixer {
    private const val MIN_HUNDREDS = 3
    private const val MAX_EPISODES = 40
    /** In ms, copies of the same video have almost the same duration */
    private const val SAME_DURATION = 3000L

    /** Episodes that belong together */
    private class Cluster(val folder: String, val episodes: List<CdaCatalog.Episode>)

    /** @return the same parts with other seasons in their episodes */
    fun fix(parts: List<CdaCatalog.Part>): List<CdaCatalog.Part> =
        separate(useFolders(parts.map { it.copy(episodes = splitNumbers(it.episodes, it.number)) }))

    private fun isRegular(episode: CdaCatalog.Episode) = episode.season != CdaCatalog.SPECIALS

    /** "205" is the fifth episode of the second season if all are like that. */
    private fun splitNumbers(episodes: List<CdaCatalog.Episode>, season: Int?): List<CdaCatalog.Episode> {
        val regular = episodes.filter(::isRegular)
        if (regular.size < MIN_HUNDREDS || regular.any { it.season != season || it.number !in 101..9999 || it.number % 100 !in 1..MAX_EPISODES } ||
            regular.all { it.number / 100 == 1 } && season != 1)
            return episodes
        return episodes.map {
            if (isRegular(it)) it.copy(season = it.number / 100, number = it.number % 100, last = it.last % 100) else it
        }
    }

    private fun findMain(part: CdaCatalog.Part) = part.episodes.filter(::isRegular).groupingBy { it.season }.eachCount()
        .maxByOrNull { it.value }?.takeIf { it.value >= part.episodes.size * 0.8 }?.key

    /** If the titles in two folders claim to be the same season, the names of the folders decide. */
    private fun useFolders(parts: List<CdaCatalog.Part>): List<CdaCatalog.Part> {
        val main = parts.map(::findMain)
        return parts.mapIndexed { i, part ->
            val season = main[i]
            val isWrong = season != null && part.number != null && season != part.number && part.number !in main &&
                    parts.indices.any { it != i && main[it] == season && parts[it].number == season }
            if (!isWrong) part else
                part.copy(episodes = part.episodes.map { if (it.season == season) it.copy(season = part.number) else it })
        }
    }

    /** Finds seasons in which every number is there several times, and makes several of them if some are missing. */
    private fun separate(parts: List<CdaCatalog.Part>): List<CdaCatalog.Part> {
        var result = parts
        for (season in parts.flatMap { it.episodes }.filter(::isRegular).mapNotNull { it.season }.distinct().sorted()) {
            val used = result.flatMapTo(mutableSetOf()) { part -> part.episodes.filter(::isRegular).mapNotNull { it.season } }
            val all = result.flatMap { part -> part.episodes.filter { it.season == season } }
            if (!hasOthers(all))
                continue
            val clusters = result.flatMap { split(it, season) }
                .sortedWith { a, b -> naturalCompare(TitleName.toWords(a.folder), TitleName.toWords(b.folder)) }
            val free = (season..used.max()).filter { it !in used }
            val needed = clusters.size - 1
            // without a gap these are seasons only if they were in one folder, others can have the same one twice
            val isLast = season == used.max() && clusters.all { it.folder == clusters[0].folder }
            if (needed == 0 || (needed > free.size && !isLast))
                continue
            val seasons = listOf(season) + if (needed <= free.size) free.take(needed) else List(needed) { season + 1 + it }
            val changed = HashMap<CdaUrl, Int>()
            for ((cluster, number) in clusters.zip(seasons))
                cluster.episodes.forEach { changed[it.video.url] = number }
            result = result.map { part ->
                part.copy(episodes = part.episodes.map { episode ->
                    changed[episode.video.url]?.takeIf { episode.season == season }?.let { episode.copy(season = it) } ?: episode
                })
            }
        }
        return result
    }

    /** Whether most numbers are there several times and these aren't just copies. */
    private fun hasOthers(episodes: List<CdaCatalog.Episode>): Boolean {
        val numbers = episodes.distinctBy { it.video.url }.groupBy { it.number }.values
        val repeated = numbers.filter { it.size > 1 }
        return repeated.size >= MIN_HUNDREDS && repeated.size * 2 >= numbers.size &&
                repeated.count(::isOther) * 2 > repeated.size
    }

    private fun isOther(copies: List<CdaCatalog.Episode>): Boolean {
        val titles = copies.map { TitleName.normalize(it.title) }
        if (titles.none { it.isEmpty() })
            return titles.distinct().size > 1
        val durations = copies.map { it.video.duration }.filter { it > 0 }
        return durations.isNotEmpty() && durations.max() - durations.min() > SAME_DURATION
    }

    /** What one folder has of a season. It's several if the numbers begin again. */
    private fun split(part: CdaCatalog.Part, season: Int): List<Cluster> {
        val episodes = part.episodes.filter { it.season == season }.distinctBy { it.video.url }
        if (episodes.isEmpty())
            return emptyList()
        val copies = episodes.groupBy { it.number }.values
        val count = copies.maxOf { it.size }
        // people upload one season after the other, and IDs are growing numbers
        val sorted = episodes.sortedBy { getNumber(it.video.url) }
        val runs = mutableListOf(mutableListOf(sorted[0]))
        for ((a, b) in sorted.zipWithNext())
            if (b.number <= a.number) runs.add(mutableListOf(b)) else runs.last().add(b)
        val groups = if (copies.count { it.size > 1 } < MIN_HUNDREDS) listOf(episodes)
            else if (runs.size == count) runs
            // not in the order of the episodes, but it's still likely that earlier seasons came first
            else List(count) { i -> copies.mapNotNull { list -> list.sortedBy { getNumber(it.video.url) }.getOrNull(i) } }
        return groups.map { Cluster(part.folder, it) }
    }

    private fun getNumber(url: CdaUrl): Long =
        (if (url.site == VideoSite.VIDER) ViderClient.decodeId(url.id) else url.id.dropLast(2)).toLongOrNull() ?: 0
}
