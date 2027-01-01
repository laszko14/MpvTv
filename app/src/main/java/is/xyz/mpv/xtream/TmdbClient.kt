package `is`.xyz.mpv.xtream

import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import `is`.xyz.mpv.BuildConfig
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/** TMDB doesn't accept the key this app was built with. */
class TmdbKeyException : IOException()

/** Finds titles on themoviedb.org. All requests are blocking. */
object TmdbClient {
    private const val API = "https://api.themoviedb.org/3"
    private const val TIMEOUT = 15_000
    private const val MAX_TRIES = 4
    private const val MAX_WAIT = 10L
    private const val MAX_ACTORS = 6
    // shorter names are too likely to be part of others
    private const val MIN_PARTIAL_NAME = 5

    private const val MAX_NAME_REQUESTS = 3
    /** How many seasons to request at once, TMDB allows 20 */
    private const val SEASONS_PER_REQUEST = 15
    private const val SEASON = "season/"

    private val DOTS = Regex("[._]+")
    private val BRACKETS = Regex("\\([^()]*\\)|\\[[^\\[\\]]*]")
    private val FINAL_YEAR = Regex("(.+?)[\\s,]+((?:19|20)\\d{2})")
    private val CONJUNCTIONS = setOf("and", "i")
    private val ARTICLES = setOf("the", "a", "an")
    private val NUMERALS = mapOf("ii" to "2", "iii" to "3", "iv" to "4", "v" to "5", "vi" to "6",
        "vii" to "7", "viii" to "8", "ix" to "9")

    /** Replaced in tests */
    internal var api = API
    internal var key = BuildConfig.TMDB_KEY

    val isAvailable get() = key.isNotEmpty()

    fun getPosterUrl(path: String) = "https://image.tmdb.org/t/p/w342$path"

    fun getBackdropUrl(path: String) = "https://image.tmdb.org/t/p/w1280$path"

    /** @return path of a wide picture, empty if there is none */
    fun getBackdrop(kind: XtreamKind, id: Long) =
        request("${getType(kind)}/$id")?.text("backdrop_path").orEmpty()

    /** @return information with a [TitleInfo.tmdbId] of 0 if TMDB doesn't know this title */
    fun find(item: XtreamItem): Pair<TitleInfo, TitleDetails> =
        (if (item.tmdbId > 0) get(item.kind, item.tmdbId) else null)
            ?: search(getType(item.kind), item)?.let { get(item.kind, it) }
            ?: unknown()

    /** @return null if there is no title with this ID */
    fun get(kind: XtreamKind, id: Long): Pair<TitleInfo, TitleDetails>? {
        val type = getType(kind)
        return getDetails(type, id, "pl-PL")?.let { parse(type, it) }
    }

    /** @return ID of a title here, null if it's unknown */
    fun findByImdbId(kind: XtreamKind, id: String): Long? =
        request("find/$id", "external_source" to "imdb_id")
            ?.optJSONArray(if (kind == XtreamKind.MOVIES) "movie_results" else "tv_results")
            .objects().firstOrNull()?.optLong("id")?.takeIf { it > 0 }

    /**
     * Names of all episodes of a series
     * @return also whether there may be more of them soon. null if there is no such series.
     */
    fun getEpisodeNames(id: Long): Pair<EpisodeNames, Boolean>? {
        val polish = getEpisodes(id, "pl-PL") ?: return null
        val isMissing = polish.seasons.values.any { season -> season.values.any { it.isEmpty() } }
        val english = if (isMissing) getEpisodes(id, "en-US")?.seasons.orEmpty() else emptyMap()
        return EpisodeNames(polish.seasons.mapValues { (season, names) ->
            names.mapValues { (number, name) ->
                if (name.isNotEmpty()) EpisodeNames.Name(name, true)
                    else EpisodeNames.Name(english[season]?.get(number).orEmpty(), false)
            }
        }) to polish.isOngoing
    }

    /** @param seasons names by season and number, empty ones for episodes without a name */
    private class Episodes(val seasons: MutableMap<Int, Map<Int, String>> = mutableMapOf(),
        val all: MutableSet<Int> = mutableSetOf(), var isOngoing: Boolean = false)

    private fun getEpisodes(id: Long, language: String): Episodes? {
        val result = Episodes()
        // those that don't exist are left out of the answer, which also says what seasons there are
        var wanted = (0 until SEASONS_PER_REQUEST).toList()
        val requested = mutableSetOf<Int>()
        while (wanted.isNotEmpty()) {
            requested += wanted
            request("tv/$id", "language" to language,
                "append_to_response" to wanted.joinToString(",") { SEASON + it }) { readSeasons(it, result) }
                ?: return null
            wanted = (result.all - requested).sorted().take(SEASONS_PER_REQUEST)
        }
        return result
    }

    /** The answer can have several MB, mostly about who played in which episode. */
    private fun readSeasons(text: Reader, result: Episodes) = with (JsonReader(text)) {
        forEachField { name ->
            when {
                name == "in_production" && peek() == JsonToken.BOOLEAN -> result.isOngoing = nextBoolean()
                name == "seasons" -> forEachObject { field ->
                    if (field == "season_number" && peek() == JsonToken.NUMBER) result.all += nextInt() else skipValue()
                }
                name.startsWith(SEASON) -> {
                    val episodes = mutableMapOf<Int, String>()
                    forEachField { if (it == "episodes") readEpisodes(episodes) else skipValue() }
                    result.seasons[name.removePrefix(SEASON).toInt()] = episodes
                }
                else -> skipValue()
            }
        }
    }

    private fun JsonReader.readEpisodes(episodes: MutableMap<Int, String>) {
        var number: Int? = null
        var name = ""
        forEachObject(onEnd = {
            number?.let { episodes[it] = EpisodeNames.clean(name) }
            number = null
            name = ""
        }) { field ->
            when {
                field == "episode_number" && peek() == JsonToken.NUMBER -> number = nextInt()
                field == "name" && peek() == JsonToken.STRING -> name = nextString()
                else -> skipValue()
            }
        }
    }

    /** Calls [block] in front of the value of each field, which it has to consume. */
    private inline fun JsonReader.forEachField(block: (name: String) -> Unit) {
        if (peek() != JsonToken.BEGIN_OBJECT) {
            skipValue()
            return
        }
        beginObject()
        while (hasNext())
            block(nextName())
        endObject()
    }

    /** The same for all objects in a list */
    private inline fun JsonReader.forEachObject(onEnd: () -> Unit = {}, block: (name: String) -> Unit) {
        if (peek() != JsonToken.BEGIN_ARRAY) {
            skipValue()
            return
        }
        beginArray()
        while (hasNext()) {
            forEachField(block)
            onEnd()
        }
        endArray()
    }

    /** Names and years to search for elsewhere, the most likely ones first. The year is 0 if unknown. */
    fun getNames(item: XtreamItem): List<Pair<String, Int>> =
        getVariants(item).map { it.name to it.year }.distinctBy { (name, year) -> simplify(name) to year }

    /** What is saved for a title that can't be found */
    fun unknown() = parse("movie", JSONObject())

    private fun getType(kind: XtreamKind) = if (kind == XtreamKind.MOVIES) "movie" else "tv"

    private fun getDetails(type: String, id: Long, language: String) =
        request("$type/$id", "language" to language, "append_to_response" to "credits,external_ids")

    private fun parse(type: String, json: JSONObject): Pair<TitleInfo, TitleDetails> {
        val id = json.optLong("id")
        val name = json.text(if (type == "movie") "title" else "name")
        val original = json.text(if (type == "movie") "original_title" else "original_name")
        var plot = json.text("overview")
        var english = ""
        if (id != 0L && plot.isEmpty()) {
            getDetails(type, id, "en-US")?.let {
                plot = it.text("overview")
                english = it.text(if (type == "movie") "title" else "name")
            }
        }
        val credits = json.optJSONObject("credits")
        val directors = if (type == "movie")
            credits?.optJSONArray("crew").objects().filter { it.text("job") == "Director" }
        else
            json.optJSONArray("created_by").objects()
        val minutes = if (type == "movie") json.optInt("runtime")
            else json.optJSONArray("episode_run_time")?.optInt(0) ?: 0
        val info = TitleInfo(id, json.optJSONObject("external_ids")?.text("imdb_id").orEmpty(),
            listOf(name, original, english).map { TitleName.toWords(it) }.distinct().joinToString(" ").trim(),
            json.text(if (type == "movie") "release_date" else "first_air_date").take(4).toIntOrNull() ?: 0,
            Genre.fromIds(json.optJSONArray("genres").objects().map { it.optInt("id") }.toSet()),
            json.text("poster_path"), 0f, 0, System.currentTimeMillis(), false)
        return info to TitleDetails(original, plot, directors.take(2).joinToString(", ") { it.text("name") },
            credits?.optJSONArray("cast").objects().take(MAX_ACTORS).joinToString(", ") { it.text("name") },
            minutes, json.text("backdrop_path"))
    }

    private class Candidate(val id: Long, val names: List<String>, val year: Int, val votes: Int)

    /** @param certain whether both the name and year are what the provider wrote */
    private data class Variant(val name: String, val year: Int, val certain: Boolean)

    /** Prefers finding nothing over finding the wrong title. */
    private fun search(type: String, item: XtreamItem): Long? {
        val answers = mutableMapOf<Triple<String, Int, String>, List<Candidate>>()
        fun request(name: String, year: Int, language: String) =
            answers.getOrPut(Triple(name, year, language)) { search(type, name, year, language) }

        val variants = getVariants(item)
        for ((name, year) in variants) {
            val wanted = simplify(name)
            val polish = request(name, year, "pl-PL")
            findExact(polish, wanted, year)?.let { return it.id }
            // the answer has only the name in the requested language and the original one
            if (polish.isNotEmpty())
                findExact(request(name, year, "en-US"), wanted, year)?.let { return it.id }
            // years often differ by one between countries
            if (year != 0)
                findExact(request(name, 0, "pl-PL"), wanted, year)?.let { return it.id }
        }
        // no title has exactly this name, so these are less reliable
        for ((name, year) in variants.filter { it.certain }) {
            val wanted = simplify(name)
            val list = request(name, year, "pl-PL")
            findByOtherNames(type, (list + request(name, 0, "pl-PL")).distinctBy { it.id }, wanted, year)
                ?.let { return it }
            findSimilar(list, wanted, year)?.let { return it.id }
        }
        return null
    }

    /** What to search for, the most likely ones first */
    private fun getVariants(item: XtreamItem): List<Variant> {
        val name = item.searchName.ifEmpty { item.name }
        // the user named the folder of a series, but the episodes are named by whoever uploaded them
        val out = mutableListOf<Variant>()
        if (item.kind == XtreamKind.SERIES && item.otherName.isNotEmpty())
            out.add(Variant(item.otherName, item.year, true))
        out += listOf(Variant(name, item.year, true), Variant(name.replace(DOTS, " "), item.year, true))
        var plain = out.last().name
        var year = item.year
        // The year can also be a part of the title
        if (year == 0) {
            FINAL_YEAR.matchEntire(plain)?.let {
                plain = it.groupValues[1]
                year = it.groupValues[2].toInt()
                out.add(Variant(plain, year, false))
            }
        }
        out.add(Variant(plain.replace(BRACKETS, " "), year, false))
        // some providers write the names in two languages
        var parts = plain.split(" / ", " | ")
        // a part of the name could be a different movie, the year makes that unlikely
        if (year != 0)
            parts = parts + plain.split(" - ")
        parts.mapTo(out) { Variant(it, year, false) }
        if (item.kind == XtreamKind.MOVIES)
            out.add(Variant(item.otherName, year, false))
        return out.map { it.copy(name = it.name.trim()) }.filter { it.name.isNotEmpty() }
            .distinctBy { it.name to it.year }
    }

    /** Like [TitleName.normalize] but also the same for "Rocky II" and "Rocky 2", or "and" and "&" */
    fun simplify(name: String): String {
        val words = TitleName.toWords(name).split(' ')
        val kept = words.filterIndexed { i, word -> word !in CONJUNCTIONS && (i > 0 || word !in ARTICLES) }
            .map { NUMERALS[it] ?: it }
        return kept.joinToString("").ifEmpty { TitleName.normalize(name) }
    }

    /** Compares with the names in all languages, which have to be requested for each title. */
    private fun findByOtherNames(type: String, list: List<Candidate>, name: String, year: Int): Long? =
        list.filter { year == 0 || abs(it.year - year) <= 1 }.take(MAX_NAME_REQUESTS).firstOrNull {
            val json = request("$type/${it.id}", "append_to_response" to "alternative_titles,translations")
            val other = json?.optJSONObject("alternative_titles")
            val names = (other?.optJSONArray("titles") ?: other?.optJSONArray("results")).objects()
                .map { title -> title.text("title") } +
                json?.optJSONObject("translations")?.optJSONArray("translations").objects()
                    .mapNotNull { translation -> translation.optJSONObject("data") }
                    .map { data -> data.text("title").ifEmpty { data.text("name") } }
            names.any { it.isNotEmpty() && simplify(it) == name }
        }?.id

    private fun findExact(list: List<Candidate>, name: String, year: Int): Candidate? {
        val matching = list.filter { name in it.names }
        if (year == 0)
            return matching.maxByOrNull { it.votes }
        return matching.filter { abs(it.year - year) <= 1 }.minByOrNull { abs(it.year - year) }
    }

    private fun findSimilar(list: List<Candidate>, name: String, year: Int): Candidate? {
        val candidates = list.filter { year == 0 || it.year == year }
        // Names in other languages are found as well, but aren't part of the answer
        if (year != 0 && list.size == 1)
            return candidates.firstOrNull()
        if (name.length < MIN_PARTIAL_NAME || (year == 0 && list.size != 1))
            return null
        return candidates.firstOrNull { candidate ->
            candidate.names.any { it.length >= MIN_PARTIAL_NAME && (name in it || it in name) }
        }
    }

    private fun search(type: String, name: String, year: Int, language: String): List<Candidate> {
        val params = mutableListOf("query" to name, "language" to language)
        if (year != 0)
            params.add((if (type == "movie") "year" else "first_air_date_year") to year.toString())
        val json = request("search/$type", *params.toTypedArray())
        return json?.optJSONArray("results").objects().map {
            Candidate(it.optLong("id"),
                listOf("title", "original_title", "name", "original_name")
                    .map { field -> it.text(field) }.filter { text -> text.isNotEmpty() }
                    .map { text -> simplify(text) },
                it.text(if (type == "movie") "release_date" else "first_air_date").take(4).toIntOrNull() ?: 0,
                it.optInt("vote_count"))
        }.filter { it.id != 0L }
    }

    /** @return null if there is no such title */
    private fun request(path: String, vararg params: Pair<String, String>): JSONObject? =
        request(path, *params) { JSONObject(it.readText()) }

    /** @param parse turns the answer into what is needed of it */
    private fun <T : Any> request(path: String, vararg params: Pair<String, String>, parse: (Reader) -> T): T? {
        val uri = Uri.parse("$api/$path").buildUpon()
        for ((name, value) in params)
            uri.appendQueryParameter(name, value)
        // there are two kinds of keys, the long one is a token
        val isToken = key.length > 40
        if (!isToken)
            uri.appendQueryParameter("api_key", key)
        repeat(MAX_TRIES) {
            val connection = URL(uri.build().toString()).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            if (isToken)
                connection.setRequestProperty("Authorization", "Bearer $key")
            when (val code = connection.responseCode) {
                200 -> {
                    try {
                        // reading to the end lets the connection be used again
                        return connection.inputStream.bufferedReader().use { parse(it) }
                    } catch (_: JSONException) {
                        throw IOException("unexpected answer")
                    } catch (_: IllegalStateException) {
                        throw IOException("unexpected answer")
                    }
                }
                404 -> {
                    connection.disconnect()
                    return null
                }
                401, 403 -> {
                    connection.disconnect()
                    throw TmdbKeyException()
                }
                429 -> {
                    val seconds = connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 2
                    connection.disconnect()
                    Thread.sleep(seconds.coerceIn(1, MAX_WAIT) * 1000)
                }
                else -> {
                    connection.disconnect()
                    throw IOException("HTTP $code")
                }
            }
        }
        throw IOException("too many requests")
    }

    /** Like optString() but without turning null into "null" */
    private fun JSONObject.text(name: String) = if (isNull(name)) "" else optString(name).trim()

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
