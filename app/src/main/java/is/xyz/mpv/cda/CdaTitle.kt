package `is`.xyz.mpv.cda

import `is`.xyz.mpv.xtream.TitleName
import java.util.Calendar

/**
 * What the title of a video says about it. Users number their videos and write years and episodes
 * in many ways: "3. Name (2010)", "(2010) Name", "2010 - Name", "Name S01E02 - Title", "Name odc12".
 */
internal object CdaTitle {
    /** @param otherName what the movie might be known as too, empty if there is nothing better */
    class Movie(val name: String, val year: Int, val otherName: String)

    /**
     * @param season null if it isn't written
     * @param last the same as [number] unless the video has several episodes
     * @param before name of the series, may be empty
     * @param after title of the episode, may be empty
     */
    class Episode(val season: Int?, val number: Int, val last: Int, val before: String, val after: String)

    private const val START = "(?<![\\p{L}\\p{N}])"
    private const val RANGE = "(?:(?:[-,–]E?|E|_E?(?=\\d{2}(?!\\d)))(\\d{1,4})(?![\\p{L}\\p{N}]))?"
    private const val SEASON_WORD = "(?:SEZON|SEASON|SERIA|SERIES|S)"
    private val EPISODES = listOf(
        "${START}$SEASON_WORD[\\s._]*(\\d{1,2})\\s*[.,_]?\\s*-?\\s*(?:EPISODE|EPIZOD|EP|E|ODCINEK|ODC|CZ)\\.?\\s*(\\d{1,4})$RANGE",
        "$START(\\d{1,2})x(\\d{2,3})(?![\\p{L}\\p{N}])()",
        "$START()(?:E(?=\\d{2})|EPISODE\\s*|EPIZOD\\s*|EP\\.?\\s*|ODCINEK\\s*|ODC\\.?\\s*)(\\d{1,4})$RANGE",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /** In the other order: "odc. 5 sezon 2", "5 odcinek, 2 sezon" and "2 sezon 5 odcinek" */
    private val SEASON_LAST = Regex("$START(?:E|EPISODE|EPIZOD|EP|ODCINEK|ODC)[\\s._]*(\\d{1,4})[\\s.,_(\\[-]*$SEASON_WORD[\\s._]*(\\d{1,2})(?![\\p{L}\\p{N}])[)\\]]?",
        RegexOption.IGNORE_CASE)
    private val NUMBERS_FIRST = Regex("$START(\\d{1,2})[\\s._]*(?:SEZON|SEASON|SERIA)[\\s.,_-]*(\\d{1,4})[\\s._]*(?:ODCINEK|ODC|EPISODE|EP)(?![\\p{L}\\p{N}])\\.?",
        RegexOption.IGNORE_CASE)

    /** "Name_1.05", or "Name_1.05_06" for two episodes. Alone it could be anything, see [getParser]. */
    private val DOTTED = Regex("(?<![\\p{L}\\p{N}.])(\\d{1,2})\\.(\\d{2})(?:[-_,–](\\d{2}))?(?![\\p{L}\\p{N}]|\\.\\d)")
    private const val MIN_DOTTED = 3
    private const val MAX_SEASON = 40

    private const val YEAR = "(?:19|20)\\d{2}"
    private val YEAR_FIRST = Regex("^\\s*(?:[(\\[]($YEAR)[)\\]]\\s*[-–.:]?|($YEAR)\\s*[-–]\\s)\\s*(?=\\S)")
    private val YEAR_LAST = Regex("(.*[^\\s,.-])[\\s,.-]+($YEAR)\\s*")
    // such as "(2022)2", which sites add to titles that are used twice
    private val YEAR_AND_COUNTER = Regex("([(\\[]$YEAR[)\\]])\\s*\\d{1,2}\\s*$")
    private val ANY_YEAR = Regex("[(\\[]$YEAR[)\\]]|^\\s*$YEAR\\s*[-–]|\\s$YEAR\\s*$")
    // real titles that begin with a number have no dot after it
    private val COUNTER = Regex("^\\s*\\d{1,3}\\s*(?:[.)]|\\s[-–])\\s*(?=[\\p{L}(\\[])")
    private val PART = Regex("[\\s.,:–-]*\\b(?:część|czesc|cz\\.|part)\\s*[\\dIVX]+\\b[\\s.,:–-]*", RegexOption.IGNORE_CASE)
    private val VERSION = Regex("\\s*\\([^()]*\\bwersja\\b[^()]*\\)", RegexOption.IGNORE_CASE)
    private val SERIES = Regex("[\\s,(–-]*\\bserial(?:\\s+(?:animowany|tv|telewizyjny|dla dzieci))?\\)?\\s*$",
        RegexOption.IGNORE_CASE)
    private val SPECIAL = Regex("[\\s.,-]*\\bodc\\.?\\s*sp(?:ec\\w*)?\\.?\\s*$", RegexOption.IGNORE_CASE)
    private val EXTENSION = Regex("\\.(?:mkv|mp4|avi|ts)$", RegexOption.IGNORE_CASE)
    private val NUMBERED = Regex("^\\s*(\\d{1,3})(?!\\d)\\s*[.)–-]?\\s*(\\S.*)$")
    private val NUMBER_LAST = Regex("(.*\\p{L}.*?)[\\s.,:#–-]+(?!$YEAR$)(\\d{1,4})")
    private val SPACED_DOTS = Regex("(?:[^\\s.]+\\.\\s+){2,}[^\\s.]+\\.?")

    fun parseMovie(text: String): Movie {
        var year = 0
        var rest = EXTENSION.replace(text.trim(), "")
        while (true) {
            val old = rest
            rest = COUNTER.replace(rest, "")
            YEAR_FIRST.find(rest)?.let {
                year = (it.groupValues[1] + it.groupValues[2]).toInt()
                rest = rest.substring(it.range.last + 1)
            }
            if (rest == old)
                break
        }
        val parsed = TitleName.parse(YEAR_AND_COUNTER.replace(rest, "$1"))
        var name = parsed.name
        parsed.year?.let { year = it }
        if (year == 0) {
            YEAR_LAST.matchEntire(name)?.let {
                // "Blade Runner 2049"
                if (it.groupValues[2].toInt() <= Calendar.getInstance().get(Calendar.YEAR) + 1) {
                    name = it.groupValues[1]
                    year = it.groupValues[2].toInt()
                }
            }
        }
        name = VERSION.replace(name, "").trim().ifEmpty { text.trim() }
        val other = PART.replace(name, " ").trim()
        return Movie(name, year, if (other == name) "" else other)
    }

    /**
     * @param titles all in a folder
     * @return a function like [parseEpisode] that also knows what is only clear if most titles are written like that
     */
    fun getParser(titles: List<String>): (String) -> Episode? {
        // each of them is asked for several times
        val known = HashMap<String, Episode?>()
        fun parse(text: String): Episode? {
            if (text !in known)
                known[text] = parseEpisode(text)
            return known[text]
        }
        val count = titles.count { DOTTED.containsMatchIn(it) && parse(it) == null }
        if (count < MIN_DOTTED || count < titles.size * 0.7) {
            val numbered = findSeasonsFirst(titles.filter { parse(it) == null }, titles.size) ?: return ::parse
            return { text -> parse(text) ?: numbered[text] }
        }
        return { text -> parse(text) ?: DOTTED.find(text)?.let { match ->
            val (season, number, last) = match.destructured
            createEpisode(text, match.range, season.toInt(), number.toInt(),
                last.toIntOrNull()?.takeIf { it > number.toInt() } ?: number.toInt())
        } }
    }

    /**
     * "2 Name 11" is the eleventh episode of the second season if there are more like that. Those of the first
     * one can be without it: "Name 11".
     * @param count how many titles there are in the folder
     * @return null if most titles aren't like that
     */
    private fun findSeasonsFirst(titles: List<String>, count: Int): Map<String, Episode>? {
        if (titles.size < count * 0.7 || titles.count { it.trimStart().firstOrNull()?.isDigit() == true } < MIN_DOTTED)
            return null
        class Numbers(val text: String, val season: Int?, val name: String, val number: Int)
        val all = titles.mapNotNull { text ->
            val (season, rest) = parseNumbered(text) ?: (null to text)
            val (name, number) = parseNumberLast(rest) ?: return@mapNotNull null
            Numbers(text, season, name.trim(' ', '.', '-', '–', ':', ',', '#'), number)
        }
        val found = all.groupBy { TitleName.normalize(it.name) }.values.maxByOrNull { it.size } ?: return null
        val seasons = found.mapNotNull { it.season }.distinct()
        if (found.size < count * 0.7 || seasons.isEmpty() || seasons.any { it !in 1..MAX_SEASON } ||
            // otherwise it only counts the videos
            seasons.size * 2 > found.count { it.season != null } ||
            found.distinctBy { it.season to it.number }.size < found.size * 0.7)
            return null
        // the same number everywhere can be a part of the name: "4 Blocks 1"
        val isName = seasons.size == 1 && found.all { it.season != null }
        val first = if (1 in seasons) null else 1
        return found.associate {
            it.text to Episode(if (isName) null else it.season ?: first, it.number, it.number,
                if (isName) "${it.season} ${it.name}" else it.name, "")
        }
    }

    /** @return null if the title doesn't look like an episode */
    fun parseEpisode(text: String): Episode? {
        // much faster than to try all of them
        if (text.none { it.isDigit() })
            return null
        for (regex in arrayOf(SEASON_LAST, NUMBERS_FIRST)) {
            val match = regex.find(text) ?: continue
            val (first, second) = match.destructured.toList().map { it.toInt() }
            val (season, number) = if (regex === SEASON_LAST) second to first else first to second
            return createEpisode(text, match.range, season, number, number)
        }
        val match = EPISODES.firstNotNullOfOrNull { it.find(text) } ?: return null
        val (season, number, last) = match.destructured
        return createEpisode(text, match.range, season.toIntOrNull(), number.toInt(),
            last.toIntOrNull()?.takeIf { it > number.toInt() } ?: number.toInt())
    }

    private fun createEpisode(text: String, range: IntRange, season: Int?, number: Int, last: Int) =
        Episode(season, number, last,
            text.substring(0, range.first).trimEnd(' ', '.', '-', '–', ':', ',', '|', '[', '(', '_'),
            cleanEpisodeTitle(text.substring(range.last + 1)))

    /** @return name of the series if the title says that it is one, otherwise null */
    fun parseSeries(text: String): String? = SERIES.find(text)
        ?.let { COUNTER.replace(text.substring(0, it.range.first), "").trim().ifEmpty { null } }

    /** @return the number that the title begins with and what follows it */
    fun parseNumbered(text: String): Pair<Int, String>? =
        NUMBERED.matchEntire(text)?.let { it.groupValues[1].toInt() to it.groupValues[2] }

    /** @return what comes before the number that the title ends with, like "Name 012", and that number */
    fun parseNumberLast(text: String): Pair<String, Int>? =
        // the expression tries each letter with each separator before it gives up
        EXTENSION.replace(text.trim(), "").takeIf { it.lastOrNull()?.isDigit() == true }
            ?.let { NUMBER_LAST.matchEntire(it) }?.let { it.groupValues[1] to it.groupValues[2].toInt() }

    fun hasYear(text: String) = ANY_YEAR.containsMatchIn(text)

    fun cleanEpisodeTitle(text: String): String {
        val title = SPECIAL.replace(EXTENSION.replace(text.trim(), ""), "").trim(' ', '-', '–', ':', '.', ',', '|', ']', ')')
        // file names with dots instead of spaces get spaces on the site
        return if (SPACED_DOTS.matches(title)) title.replace(".", "") else title
    }
}
