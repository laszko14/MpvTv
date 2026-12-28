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

    /** Replaced in tests */
    internal var api = API
    internal var key = BuildConfig.TMDB_KEY

    val isAvailable get() = key.isNotEmpty()

    fun getPosterUrl(path: String) = "https://image.tmdb.org/t/p/w342$path"

    /** @return information with a [TitleInfo.tmdbId] of 0 if TMDB doesn't know this title */
    fun find(item: XtreamItem): Pair<TitleInfo, TitleDetails> {
        val type = if (item.kind == XtreamKind.MOVIES) "movie" else "tv"
        var json = if (item.tmdbId > 0) getDetails(type, item.tmdbId, "pl-PL") else null
        if (json == null)
            json = search(type, item)?.let { getDetails(type, it, "pl-PL") }
        try {
            return parse(type, json ?: JSONObject())
        } catch (_: JSONException) {
            throw IOException("unexpected answer")
        }
    }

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
            minutes)
    }

    private class Candidate(val id: Long, val names: List<String>, val year: Int, val votes: Int)

    /** Prefers finding nothing over finding the wrong title. */
    private fun search(type: String, item: XtreamItem): Long? {
        // some providers write the names in two languages
        val names = (listOf(item.name) + item.name.split(" / ")).distinct()
        for (name in names) {
            val wanted = TitleName.normalize(name)
            val polish = search(type, name, item.year, "pl-PL")
            findExact(polish, wanted, item.year)?.let { return it.id }
            // the answer has only the name in the requested language and the original one
            if (polish.isNotEmpty())
                findExact(search(type, name, item.year, "en-US"), wanted, item.year)?.let { return it.id }
            findSimilar(polish, wanted, item.year)?.let { return it.id }
            // years often differ by one between countries
            if (item.year != 0)
                findExact(search(type, name, 0, "pl-PL"), wanted, item.year)?.let { return it.id }
        }
        return null
    }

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
                    .map { text -> TitleName.normalize(text) },
                it.text(if (type == "movie") "release_date" else "first_air_date").take(4).toIntOrNull() ?: 0,
                it.optInt("vote_count"))
        }.filter { it.id != 0L }
    }

    /** @return null if there is no such title */
    private fun request(path: String, vararg params: Pair<String, String>): JSONObject? {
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
                    // reading to the end lets the connection be used again
                    val text = connection.inputStream.bufferedReader().use { it.readText() }
                    try {
                        return JSONObject(text)
                    } catch (_: JSONException) {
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
