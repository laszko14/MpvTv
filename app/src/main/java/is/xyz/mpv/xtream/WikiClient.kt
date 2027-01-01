package `is`.xyz.mpv.xtream

import android.net.Uri
import `is`.xyz.mpv.BuildConfig
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/**
 * Finds titles in the Polish Wikipedia and in Wikidata, for those that TMDB doesn't find by their name.
 * They know many Polish movies and series, and often also which ID those have at TMDB or IMDb.
 * All requests are blocking, and made one after the other because that is what the servers ask for.
 */
object WikiClient {
    /** What [TitleInfo.tmdbId] is for titles that only Wikipedia knows */
    const val TMDB_ID = -1L

    private const val TIMEOUT = 15_000
    private const val INTERVAL = 1000L
    private const val MAX_NAMES = 3
    private const val MAX_RESULTS = 10
    private const val MAX_PLOT = 900
    private const val DEFAULT_WAIT = 60L
    private const val MAX_WAIT = 3600L

    private const val MINUTES = "http://www.wikidata.org/entity/Q7727"
    private const val SOURCE = "Źródło: Wikipedia, CC BY-SA"

    private val FINAL_BRACKETS = Regex("\\s*\\([^()]*\\)$")
    private val YEAR = Regex("\\b(?:18[89]|19\\d|20\\d)\\d\\b")
    private val IMDB_ID = Regex("tt\\d{5,}")

    /** Replaced in tests */
    internal var wikipedia = "https://pl.wikipedia.org/w/api.php"
    internal var wikidata = "https://www.wikidata.org/w/api.php"

    // both guarded by the lock on this object
    private var lastRequest = 0L
    /** The server has asked to wait until then */
    private var blockedUntil = 0L

    private class Page(val title: String, val id: String, val description: String, val text: String)

    /** @param years all that are mentioned, they can differ between countries */
    private class Match(val page: Page, val claims: JSONObject, val years: List<Int>)

    /** @return null if there is no such title, or if it isn't certain which one it is */
    fun find(item: XtreamItem): Pair<TitleInfo, TitleDetails>? {
        val templates = if (item.kind == XtreamKind.MOVIES) listOf("Film infobox") else
            listOf("Serial infobox", "Program telewizyjny infobox")
        for ((name, year) in TmdbClient.getNames(item).take(MAX_NAMES)) {
            for (template in templates) {
                val pages = search(name, template)
                if (pages.isEmpty())
                    continue
                val matches = load(pages).filter { match ->
                    year == 0 || match.years.any { abs(it - year) <= 1 }
                }
                val match = (if (year == 0) matches.singleOrNull() else
                    matches.minByOrNull { found -> found.years.minOf { abs(it - year) } }) ?: continue
                return describe(item.kind, match)
            }
        }
        return null
    }

    /** @return articles with exactly this name */
    private fun search(name: String, template: String): List<Page> {
        val wanted = TmdbClient.simplify(name)
        // the rest would be taken for part of the query
        val words = name.replace(Regex("[\"\\\\~*?]"), " ").trim()
        if (wanted.isEmpty() || words.isEmpty())
            return emptyList()
        val json = request(wikipedia, "action" to "query", "generator" to "search",
            "gsrsearch" to "intitle:\"$words\" hastemplate:\"$template\"", "gsrlimit" to MAX_RESULTS.toString(),
            "prop" to "extracts|description|pageprops", "ppprop" to "wikibase_item",
            "exintro" to "1", "explaintext" to "1", "exlimit" to MAX_RESULTS.toString())
        return json.optJSONObject("query")?.optJSONArray("pages").objects().map {
            Page(it.optString("title"), it.optJSONObject("pageprops")?.optString("wikibase_item").orEmpty(),
                it.optString("description"), it.optString("extract").trim())
        }.filter { it.id.isNotEmpty() && TmdbClient.simplify(it.title.replace(FINAL_BRACKETS, "")) == wanted }
    }

    private fun load(pages: List<Page>): List<Match> {
        val entities = request(wikidata, "action" to "wbgetentities", "props" to "claims",
            "ids" to pages.joinToString("|") { it.id }).optJSONObject("entities")
        return pages.map { page ->
            val claims = entities?.optJSONObject(page.id)?.optJSONObject("claims") ?: JSONObject()
            // when it was published, or when a series has started
            val years = (claims.values("P577") + claims.values("P580")).mapNotNull {
                (it as? JSONObject)?.optString("time")?.drop(1)?.take(4)?.toIntOrNull()
            }
            Match(page, claims, years.ifEmpty {
                listOfNotNull(YEAR.find(page.description.ifEmpty { getFirstSentence(page.text) })?.value?.toInt())
            })
        }
    }

    private fun describe(kind: XtreamKind, match: Match): Pair<TitleInfo, TitleDetails> {
        val claims = match.claims
        val imdbId = claims.values("P345").map { it.toString() }.firstOrNull { IMDB_ID.matches(it) }.orEmpty()
        val tmdbId = claims.values(if (kind == XtreamKind.MOVIES) "P4947" else "P4983")
            .firstNotNullOfOrNull { it.toString().toLongOrNull() }
            ?: if (imdbId.isEmpty()) null else TmdbClient.findByImdbId(kind, imdbId)
        // it has a poster and knows more
        tmdbId?.let { id -> TmdbClient.get(kind, id)?.let { return it } }

        val page = match.page
        val name = page.title.replace(FINAL_BRACKETS, "")
        val minutes = claims.values("P2047").mapNotNull { it as? JSONObject }
            .firstOrNull { it.optString("unit") == MINUTES }?.optString("amount")?.toDoubleOrNull()?.toInt() ?: 0
        val info = TitleInfo(TMDB_ID, imdbId, TitleName.toWords(name), match.years.minOrNull() ?: 0,
            getGenres(page), "", 0f, 0, System.currentTimeMillis(), false)
        val plot = shorten(page.text)
        return info to TitleDetails("", if (plot.isEmpty()) "" else "$plot\n$SOURCE", "", "", minutes, "")
    }

    /** From something like "polski film komediowy". Names of people could look like genres. */
    private fun getGenres(page: Page) = Genre.fromNames(
        page.description.ifEmpty { getFirstSentence(page.text).substringBefore("reżys") }
            .split(' ').filter { it.firstOrNull()?.isLowerCase() == true }.joinToString(","))

    private fun getFirstSentence(text: String) = text.lineSequence().first().substringBefore(". ")

    private fun shorten(text: String): String {
        if (text.length <= MAX_PLOT)
            return text
        val start = text.take(MAX_PLOT)
        val end = start.lastIndexOf(". ")
        return if (end > 0) start.take(end + 1) else "$start…"
    }

    /** Each has to be read as the type that the property has. */
    private fun JSONObject.values(property: String): List<Any> = optJSONArray(property).objects().mapNotNull {
        it.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.opt("value")
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    @Synchronized
    private fun request(api: String, vararg params: Pair<String, String>): JSONObject {
        val now = System.currentTimeMillis()
        if (now < blockedUntil)
            throw IOException("too many requests")
        val wait = lastRequest + INTERVAL - now
        if (wait in 1..INTERVAL)
            Thread.sleep(wait)
        val uri = Uri.parse(api).buildUpon()
        for ((name, value) in params)
            uri.appendQueryParameter(name, value)
        uri.appendQueryParameter("format", "json").appendQueryParameter("formatversion", "2")
        val connection = URL(uri.build().toString()).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            connection.setRequestProperty("User-Agent", "VideoPlayer/${BuildConfig.VERSION_NAME} (Android)")
            val code = connection.responseCode
            if (code == 429 || code == 503) {
                val seconds = connection.getHeaderField("Retry-After")?.toLongOrNull() ?: DEFAULT_WAIT
                blockedUntil = System.currentTimeMillis() + seconds.coerceIn(1, MAX_WAIT) * 1000
            }
            if (code != 200)
                throw IOException("HTTP $code")
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            if (json.has("error"))
                throw IOException("refused")
            return json
        } catch (_: JSONException) {
            throw IOException("unexpected answer")
        } finally {
            connection.disconnect()
            lastRequest = System.currentTimeMillis()
        }
    }
}
