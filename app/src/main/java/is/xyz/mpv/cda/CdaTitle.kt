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
    private const val RANGE = "(?:(?:[-,–]E?|E)(\\d{1,4})(?![\\p{L}\\p{N}]))?"
    private val EPISODES = listOf(
        "${START}S(?:ezon)?\\s*(\\d{1,2})\\s*[.,]?\\s*-?\\s*(?:EP|E|ODCINEK|ODC|CZ)\\.?\\s*(\\d{1,4})$RANGE",
        "$START(\\d{1,2})x(\\d{2,3})(?![\\p{L}\\p{N}])()",
        "$START()(?:E(?=\\d{2})|EP\\.?\\s*|ODCINEK\\s*|ODC\\.?\\s*)(\\d{1,4})$RANGE",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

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

    /** @return null if the title doesn't look like an episode */
    fun parseEpisode(text: String): Episode? {
        val match = EPISODES.firstNotNullOfOrNull { it.find(text) } ?: return null
        val (season, number, last) = match.destructured
        return Episode(season.toIntOrNull(), number.toInt(),
            last.toIntOrNull()?.takeIf { it > number.toInt() } ?: number.toInt(),
            text.substring(0, match.range.first).trimEnd(' ', '.', '-', '–', ':', ',', '|', '[', '('),
            cleanEpisodeTitle(text.substring(match.range.last + 1)))
    }

    /** @return name of the series if the title says that it is one, otherwise null */
    fun parseSeries(text: String): String? = SERIES.find(text)
        ?.let { COUNTER.replace(text.substring(0, it.range.first), "").trim().ifEmpty { null } }

    /** @return the number that the title begins with and what follows it */
    fun parseNumbered(text: String): Pair<Int, String>? =
        NUMBERED.matchEntire(text)?.let { it.groupValues[1].toInt() to it.groupValues[2] }

    /** @return what comes before the number that the title ends with, like "Name 012", and that number */
    fun parseNumberLast(text: String): Pair<String, Int>? =
        NUMBER_LAST.matchEntire(EXTENSION.replace(text.trim(), ""))?.let { it.groupValues[1] to it.groupValues[2].toInt() }

    fun hasYear(text: String) = ANY_YEAR.containsMatchIn(text)

    fun cleanEpisodeTitle(text: String): String {
        val title = SPECIAL.replace(EXTENSION.replace(text.trim(), ""), "").trim(' ', '-', '–', ':', '.', ',', '|', ']', ')')
        // file names with dots instead of spaces get spaces on the site
        return if (SPACED_DOTS.matches(title)) title.replace(".", "") else title
    }
}
