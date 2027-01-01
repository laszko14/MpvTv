package `is`.xyz.mpv.xtream

/**
 * What the episodes of a series are called.
 * @param seasons all episodes that TMDB knows by season and number, 0 is the season with the specials
 */
class EpisodeNames(private val seasons: Map<Int, Map<Int, Name>>) {
    /**
     * @param text empty if nobody has named it
     * @param isPolish false if there is only the English name
     */
    data class Name(val text: String, val isPolish: Boolean)

    /** Whether there is no name at all */
    val isEmpty get() = seasons.values.all { season -> season.values.all { it.text.isEmpty() } }

    /** Puts the names into the lists of episodes. Those that aren't known stay as they are. */
    fun apply(series: String, seasons: List<XtreamSeason>): List<XtreamSeason> {
        val continuous = if (isContinuous(seasons)) getContinuous() else null
        return seasons.map { season ->
            val names = continuous ?: season.number.toIntOrNull()?.let(::getSeason)
            if (names == null) season else season.copy(episodes = season.episodes.map { rename(series, it, names) })
        }
    }

    private fun rename(series: String, episode: XtreamEpisode, names: Map<Int, Name>): XtreamEpisode {
        val found = episode.numbers.map { names[it]?.takeIf { name -> name.text.isNotEmpty() } ?: return episode }
        // a title in another language isn't better than what is there
        if (found.isEmpty() || (found.any { !it.isPolish } && !isPlain(series, episode.title)))
            return episode
        return episode.copy(title = found.map { it.text }.distinct().joinToString(" / "))
    }

    /** In some series the numbers go on from one season to the next, but not everybody writes them like that. */
    private fun getSeason(number: Int): Map<Int, Name>? {
        val season = seasons[number] ?: return null
        val offset = (season.keys.minOrNull() ?: return null) - 1
        if (number <= 1 || offset <= 0)
            return season
        return season.mapKeys { it.key - offset } + season
    }

    private fun getRegular() = seasons.filterKeys { it > 0 }.toSortedMap().values.filter { it.isNotEmpty() }

    /** Whether everything is in one season although there are several, which often happens with anime. */
    private fun isContinuous(own: List<XtreamSeason>): Boolean {
        val season = own.singleOrNull { it.number != "0" }?.takeIf { it.number == "1" } ?: return false
        val last = season.episodes.maxOfOrNull { it.numbers.lastOrNull() ?: 0 } ?: return false
        val known = getRegular()
        // a few more than in the first one could also be counted in another way
        return known.size > 1 && last >= known[0].size + known[1].size && last <= known.sumOf { it.size }
    }

    private fun getContinuous(): Map<Int, Name> {
        val regular = getRegular()
        val isNumbered = regular.zipWithNext().all { (a, b) -> b.keys.min() > a.keys.max() }
        if (isNumbered)
            return regular.fold(emptyMap()) { all, season -> all + season }
        return regular.flatMap { it.toSortedMap().values }.withIndex().associate { (i, name) -> i + 1 to name }
    }

    /** One line for each episode */
    override fun toString() = seasons.entries.joinToString("\n") { (season, names) ->
        names.entries.joinToString("\n") { (number, name) ->
            "$season\t$number\t${if (name.isPolish) 1 else 0}\t${name.text}"
        }
    }

    companion object {
        private val SPACE = Regex("\\s+")
        /** What TMDB answers if there is no name */
        private val PLACEHOLDER = Regex("(?:odcinek|epizod|episode)\\s*\\d+|\\d+\\.?\\s*(?:odcinek|epizod|episode)",
            RegexOption.IGNORE_CASE)
        /** These say nothing about an episode */
        private val PLAIN_WORD = Regex("\\d+|[se]\\d+|s\\d+e\\d+|odcinek|odc|epizod|episode|ep|sezon|season|" +
                "lektor|napisy|dubbing|pl|hd|fhd|uhd|4k|\\d+p")

        /** @param text what [toString] made */
        fun parse(text: String): EpisodeNames {
            val seasons = mutableMapOf<Int, MutableMap<Int, Name>>()
            for (line in text.lineSequence()) {
                val parts = line.split('\t', limit = 4)
                if (parts.size == 4)
                    seasons.getOrPut(parts[0].toInt()) { mutableMapOf() }[parts[1].toInt()] =
                        Name(parts[3], parts[2] == "1")
            }
            return EpisodeNames(seasons)
        }

        /** @return empty if it isn't a real name */
        fun clean(name: String): String {
            val text = name.trim().replace(SPACE, " ")
            return if (PLACEHOLDER.matches(text)) "" else text
        }

        /** Whether the title says nothing more than which episode this is */
        private fun isPlain(series: String, title: String): Boolean {
            val words = TitleName.toWords(title)
            val name = TitleName.toWords(series)
            val rest = if (name.isEmpty()) words else " $words ".replace(" $name ", " ")
            return rest.split(' ').all { it.isEmpty() || PLAIN_WORD.matches(it) }
        }
    }
}
