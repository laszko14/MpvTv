package `is`.xyz.mpv.xtream

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import android.util.LruCache
import android.util.MalformedJsonException
import `is`.xyz.mpv.R
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.SimpleTimeZone
import java.util.TimeZone

/** @param code HTTP status for [Reason.SERVER] */
class XtreamException(val reason: Reason, val code: Int = 0) : IOException(reason.name) {
    enum class Reason { LOGIN, INACTIVE, SERVER, ANSWER }
}

/**
 * Talks to the server of an Xtream Codes account. All requests are blocking.
 *
 * Every address contains the credentials, so neither they nor exceptions, which can
 * mention them, may be logged.
 */
object XtreamClient {
    private const val CONNECT_TIMEOUT = 15_000
    // some servers take their time to put together long lists
    private const val READ_TIMEOUT = 60_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_LIVE_REQUESTS = 6

    private val categoryCache = LruCache<XtreamKind, List<XtreamCategory>>(2)

    fun clearCache() = categoryCache.evictAll()

    /** Checks the credentials, throws an exception if they can't be used. */
    fun login(account: XtreamAccount) = request(account, null) { reader ->
        var known = false
        var auth: String? = null
        var status: String? = null
        reader.forEachField { name ->
            if (name == "user_info") {
                known = true
                reader.forEachField {
                    when (it) {
                        "auth" -> auth = reader.nextText()
                        "status" -> status = reader.nextText()
                        else -> reader.skipValue()
                    }
                }
            } else {
                reader.skipValue()
            }
        }
        if (!known)
            throw XtreamException(XtreamException.Reason.ANSWER)
        if (auth == "0" || auth == "false")
            throw XtreamException(XtreamException.Reason.LOGIN)
        if (!status.isNullOrEmpty() && !status.equals("Active", ignoreCase = true))
            throw XtreamException(XtreamException.Reason.INACTIVE)
    }

    fun getCategories(account: XtreamAccount, kind: XtreamKind): List<XtreamCategory> {
        categoryCache[kind]?.let { return it }
        val action = if (kind == XtreamKind.MOVIES) "get_vod_categories" else "get_series_categories"
        val list = request(account, action, parse = ::readCategories)
        categoryCache.put(kind, list)
        return list
    }

    private fun readCategories(reader: JsonReader): List<XtreamCategory> {
        val out = mutableListOf<XtreamCategory>()
        reader.forEachObject { fields ->
            val id = fields["category_id"]
            if (!id.isNullOrEmpty())
                out.add(XtreamCategory(id, fields["category_name"]?.trim().orEmpty().ifEmpty { id }))
        }
        return out.distinctBy { it.id }
    }

    /** Can take many seconds, see [XtreamItemCache]. */
    fun getItems(account: XtreamAccount, kind: XtreamKind, category: String): List<XtreamItem> {
        val isMovies = kind == XtreamKind.MOVIES
        val action = if (isMovies) "get_vod_streams" else "get_series"
        return request(account, action, "category_id" to category) { reader ->
            val out = mutableListOf<XtreamItem>()
            reader.forEachObject { fields ->
                val id = fields[if (isMovies) "stream_id" else "series_id"]
                // some servers ignore the filter and send everything
                val inCategory = fields["category_id"].let { it == null || it == category } ||
                        fields["category_ids"]?.split(',')?.contains(category) == true
                if (!id.isNullOrEmpty() && inCategory) {
                    val name = TitleName.parse(fields["name"].orEmpty())
                    val date = fields["releaseDate"] ?: fields["release_date"] ?: fields["releasedate"]
                    out.add(XtreamItem(kind, id, name.name,
                        fields[if (isMovies) "stream_icon" else "cover"]?.trim()?.ifEmpty { null },
                        fields["container_extension"]?.ifEmpty { null } ?: "mp4",
                        parseYear(fields["year"]) ?: name.year ?: parseYear(date) ?: 0,
                        fields[if (isMovies) "added" else "last_modified"]?.toLongOrNull() ?: 0,
                        fields["genre"].orEmpty(),
                        (fields["tmdb"] ?: fields["tmdb_id"])?.toLongOrNull() ?: 0))
                }
            }
            out.distinctBy { it.id }
        }
    }

    // Television

    fun getLiveCategories(account: XtreamAccount): List<XtreamCategory> =
        request(account, "get_live_categories", parse = ::readCategories)

    /**
     * Can take many seconds.
     * @param categories only channels of these are returned
     */
    fun getLiveStreams(account: XtreamAccount, categories: Set<String>): List<XtreamLiveStream> {
        // a few small requests are faster than one for everything, but many aren't
        val requests = if (categories.size > MAX_LIVE_REQUESTS) listOf(null) else categories
        return requests.flatMap { category ->
            val params = if (category == null) emptyArray() else arrayOf("category_id" to category)
            request(account, "get_live_streams", *params) { reader ->
                val out = mutableListOf<XtreamLiveStream>()
                reader.forEachObject { fields ->
                    val id = fields["stream_id"]
                    val from = fields["category_id"] ?: category
                    // some servers ignore the filter and send everything
                    if (!id.isNullOrEmpty() && from != null && from in categories &&
                        (category == null || from == category)) {
                        out.add(XtreamLiveStream(id, fields["name"]?.trim().orEmpty().ifEmpty { id }, from,
                            fields["stream_icon"]?.trim()?.takeIf { it.startsWith("http") && it.length < 1000 }
                                .orEmpty(),
                            fields["epg_channel_id"]?.trim().orEmpty(),
                            if (fields["tv_archive"] == "1" || fields["tv_archive"] == "true")
                                fields["tv_archive_duration"]?.toDoubleOrNull()?.toInt() ?: 0
                            else null))
                    }
                }
                out
            }
        }
    }

    /** @return what the clock of the server is set to, null if unknown */
    fun getTimeZone(account: XtreamAccount): TimeZone? = request(account, null) { reader ->
        val info = mutableMapOf<String, String?>()
        reader.forEachField { name ->
            if (name == "server_info")
                reader.forEachField { info[it] = reader.nextText() }
            else
                reader.skipValue()
        }
        val name = info["timezone"]?.trim().orEmpty()
        // unknown names would silently turn into GMT
        if (name in TimeZone.getAvailableIDs())
            return@request TimeZone.getTimeZone(name)
        val local = parseTime(info["time_now"])
        val time = info["timestamp_now"]?.toLongOrNull()
        if (local == null || time == null)
            return@request null
        // real offsets are multiples of a quarter of an hour
        val quarters = Math.round((local - time * 1000) / 900_000.0)
        SimpleTimeZone((quarters * 900_000).toInt(), "server")
    }

    /** @param text as local time, which is treated like UTC here */
    private fun parseTime(text: String?): Long? {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return try {
            format.parse(text ?: return null)?.time
        } catch (_: ParseException) {
            null
        }
    }

    /** The guide of one channel, which often goes back further than the one for all of them. */
    fun getProgrammes(account: XtreamAccount, stream: String): List<XtreamProgramme> =
        request(account, "get_simple_data_table", "stream_id" to stream) { reader ->
            val out = mutableListOf<XtreamProgramme>()
            reader.forEachField { name ->
                if (name != "epg_listings") {
                    reader.skipValue()
                    return@forEachField
                }
                reader.forEachObject { fields ->
                    val start = fields["start_timestamp"]?.toLongOrNull()
                    val end = fields["stop_timestamp"]?.toLongOrNull()
                    if (start != null && end != null && end > start)
                        out.add(XtreamProgramme(start * 1000, end * 1000, decode(fields["title"]),
                            decode(fields["description"])))
                }
            }
            out.sortedBy { it.start }
        }

    private fun decode(text: String?): String = try {
        String(Base64.decode(text.orEmpty(), Base64.DEFAULT)).trim()
    } catch (_: IllegalArgumentException) {
        // some servers send it as it is
        text.orEmpty().trim()
    }

    /** Address of the TV guide in the XMLTV format. Must not be logged. */
    fun getGuideAddress(account: XtreamAccount): String =
        Uri.parse(account.server + "/xmltv.php").buildUpon()
            .appendQueryParameter("username", account.user)
            .appendQueryParameter("password", account.password)
            .build().toString()

    /** Reads any file. Must not be called with addresses that aren't http or https. */
    fun <T> openAddress(address: URL, read: (InputStream) -> T): T {
        val connection = open(address)
        try {
            return connection.inputStream.use(read)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseYear(text: String?) =
        text?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1880..2100 }

    fun getMovieInfo(account: XtreamAccount, id: String) =
        request(account, "get_vod_info", "vod_id" to id) { reader ->
            val info = mutableMapOf<String, String?>()
            reader.forEachField { name ->
                if (name == "info")
                    reader.forEachField { info[it] = reader.nextText() }
                else
                    reader.skipValue()
            }
            fun get(vararg names: String) =
                names.firstNotNullOfOrNull { name -> info[name]?.trim()?.ifEmpty { null } }.orEmpty()
            XtreamMovieInfo(get("plot", "description"), get("genre"), get("director"),
                get("cast", "actors"), (get("duration_secs").toDoubleOrNull()?.toLong() ?: 0) * 1000,
                get("tmdb_id", "tmdb").toLongOrNull() ?: 0)
        }

    fun getSeries(account: XtreamAccount, id: String) =
        request(account, "get_series_info", "series_id" to id) { reader ->
            var plot = ""
            val episodes = mutableListOf<Pair<String, XtreamEpisode>>()
            reader.forEachField { name ->
                when (name) {
                    "info" -> reader.forEachField {
                        if (it == "plot")
                            plot = reader.nextText()?.trim().orEmpty()
                        else
                            reader.skipValue()
                    }
                    // Either an object with a list for each season or a list of such lists
                    "episodes" -> reader.forEachValue { season ->
                        reader.forEachValue { readEpisode(reader, season)?.let(episodes::add) }
                    }
                    else -> reader.skipValue()
                }
            }
            val seasons = episodes.groupBy({ it.first }, { it.second })
                .map { (number, list) -> XtreamSeason(number, list.sortedBy { it.number }) }
                .sortedBy { it.number.toIntOrNull() ?: Int.MAX_VALUE }
            XtreamSeries(plot, seasons)
        }

    private fun readEpisode(reader: JsonReader, outerSeason: String?): Pair<String, XtreamEpisode>? {
        var id = ""
        var season = outerSeason
        var number = 0
        var title = ""
        var extension = "mp4"
        var seconds = 0L
        reader.forEachField { name ->
            when (name) {
                "id" -> id = reader.nextText().orEmpty()
                "season" -> reader.nextText()?.let { if (it.isNotEmpty()) season = it }
                "episode_num" -> number = reader.nextText()?.toDoubleOrNull()?.toInt() ?: 0
                "title" -> title = reader.nextText()?.trim().orEmpty()
                "container_extension" -> reader.nextText()?.let { if (it.isNotEmpty()) extension = it }
                "info" -> reader.forEachField {
                    if (it == "duration_secs")
                        seconds = reader.nextText()?.toDoubleOrNull()?.toLong() ?: 0
                    else
                        reader.skipValue()
                }
                else -> reader.skipValue()
            }
        }
        val url = XtreamUrl.create("series", id, extension) ?: return null
        return (season ?: "1") to XtreamEpisode(url.toString(), number, title, seconds * 1000)
    }

    /** @param action null to get information about the account */
    private fun <T> request(account: XtreamAccount, action: String?,
        vararg params: Pair<String, String>, parse: (JsonReader) -> T): T {
        val uri = Uri.parse(account.server + "/player_api.php").buildUpon()
            .appendQueryParameter("username", account.user)
            .appendQueryParameter("password", account.password)
        if (action != null)
            uri.appendQueryParameter("action", action)
        for ((key, value) in params)
            uri.appendQueryParameter(key, value)

        val connection = open(URL(uri.build().toString()))
        try {
            return JsonReader(connection.inputStream.bufferedReader()).use {
                it.isLenient = true
                parse(it)
            }
        } catch (_: MalformedJsonException) {
            throw XtreamException(XtreamException.Reason.ANSWER)
        } catch (_: EOFException) {
            throw XtreamException(XtreamException.Reason.ANSWER)
        } catch (_: IllegalStateException) {
            // unexpected structure
            throw XtreamException(XtreamException.Reason.ANSWER)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(address: URL): HttpURLConnection {
        var url = address
        repeat(MAX_REDIRECTS) {
            val connection = url.openConnection() as? HttpURLConnection
                ?: throw XtreamException(XtreamException.Reason.ANSWER)
            connection.connectTimeout = CONNECT_TIMEOUT
            connection.readTimeout = READ_TIMEOUT
            // done here since the platform doesn't follow redirects from http to https
            connection.instanceFollowRedirects = false
            val code = connection.responseCode
            if (code == 200)
                return connection
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            when (code) {
                301, 302, 303, 307, 308 ->
                    url = URL(url, location ?: throw XtreamException(XtreamException.Reason.ANSWER))
                401, 403 -> throw XtreamException(XtreamException.Reason.LOGIN)
                404 -> throw XtreamException(XtreamException.Reason.ANSWER)
                else -> throw XtreamException(XtreamException.Reason.SERVER, code)
            }
        }
        throw XtreamException(XtreamException.Reason.ANSWER)
    }

    fun describeError(context: Context, error: Throwable): String {
        if (error !is XtreamException)
            return context.getString(R.string.xtream_error_connect)
        return when (error.reason) {
            XtreamException.Reason.LOGIN -> context.getString(R.string.xtream_error_login)
            XtreamException.Reason.INACTIVE -> context.getString(R.string.xtream_error_inactive)
            XtreamException.Reason.SERVER -> context.getString(R.string.xtream_error_server, error.code)
            XtreamException.Reason.ANSWER -> context.getString(R.string.xtream_error_answer)
        }
    }

    // The servers are PHP scripts that mix up numbers and strings, and send an empty list in place
    // of an object. These helpers accept all of that.

    /** @return null if the value isn't a simple one */
    private fun JsonReader.nextText(): String? = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        JsonToken.BEGIN_ARRAY -> {
            val parts = mutableListOf<String>()
            forEachValue { nextText()?.let(parts::add) }
            parts.joinToString(",").ifEmpty { null }
        }
        else -> { skipValue(); null }
    }

    /** Calls [block] in front of each value of an object or list, which it has to consume. */
    private inline fun JsonReader.forEachValue(block: (name: String?) -> Unit) {
        when (peek()) {
            JsonToken.BEGIN_ARRAY -> {
                beginArray()
                while (hasNext())
                    block(null)
                endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                beginObject()
                while (hasNext())
                    block(nextName())
                endObject()
            }
            else -> skipValue()
        }
    }

    /** Like [forEachValue] for objects, anything else is skipped. */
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

    /** Reads a list of objects that have only simple values. */
    private inline fun JsonReader.forEachObject(block: (Map<String, String?>) -> Unit) {
        forEachValue {
            val fields = mutableMapOf<String, String?>()
            forEachField { fields[it] = nextText() }
            block(fields)
        }
    }
}
