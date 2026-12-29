package `is`.xyz.mpv.tv

import android.content.Context
import android.net.Uri
import `is`.xyz.mpv.xtream.XtreamAccount
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamClient
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * How programmes that are already over can be watched. The names of the modes come from M3U lists.
 * @param days how far back this goes
 * @param source template for the address or for what is appended to it, can contain credentials
 * @param correction added to all times, in ms
 */
data class TvArchive(val mode: Mode, val days: Int, val source: String = "", val correction: Long = 0) {
    enum class Mode {
        /** [source] is the whole address */
        DEFAULT,
        /** [source] is added to the address of the channel */
        APPEND,
        SHIFT,
        FLUSSONIC,
        XTREAM
    }

    override fun toString() = "TvArchive($mode)"

    /** Start of what can be watched */
    fun getStart(now: Long) = now - days * DAY

    companion object {
        const val DAY = 24 * 3600_000L
        private const val MAX_DAYS = 14
        // for lists that say only that there is an archive
        private const val DEFAULT_DAYS = 7

        /** @param days as said by the provider, null or 0 if it doesn't */
        fun limitDays(days: Int?) = (days?.takeIf { it > 0 } ?: DEFAULT_DAYS).coerceAtMost(MAX_DAYS)
    }
}

/** Puts together the addresses for programmes from the archive. */
object TvArchiveUrls {
    private const val MINUTE = 60_000L
    private val PLACEHOLDER = Regex("\\$?\\{([A-Za-z-]+)(?::([^}]*))?\\}")
    private val XTREAM_ADDRESS = Regex("(https?://[^/]+)/(?:live/)?([^/]+)/([^/]+)/(\\d+)(?:\\.(?:ts|m3u8?))?(?:\\?.*)?",
        RegexOption.IGNORE_CASE)
    private val FLUSSONIC_ADDRESS = Regex("(https?://[^/]+/.+)/([^/?]*?)(mpegts|\\.m3u8|\\.ts)(\\?.*)?",
        RegexOption.IGNORE_CASE)

    private val zones = mutableMapOf<String, TimeZone>()

    /** Whether the address of this channel looks like it comes from an Xtream server */
    fun isXtream(url: String) = XTREAM_ADDRESS.matches(url)

    /** With how many ms the start can be given */
    fun getPrecision(archive: TvArchive) = if (archive.mode == TvArchive.Mode.XTREAM) MINUTE else 1000L

    /**
     * Not for the UI thread.
     * @return in the order in which they should be tried, empty if impossible. Must not be logged.
     */
    fun get(context: Context, channel: TvChannel, start: Long, end: Long): List<String> {
        val archive = channel.archive ?: return emptyList()
        if (archive.mode != TvArchive.Mode.XTREAM)
            return build(channel.url, archive, start, end, System.currentTimeMillis())
        val id = TvChannels.getXtreamId(channel)
        if (id != null) {
            val account = XtreamAccountStore.load(context) ?: return emptyList()
            return buildXtream(account, id, archive, start, end)
        }
        val match = XTREAM_ADDRESS.matchEntire(channel.url) ?: return emptyList()
        val (server, user, password, stream) = match.destructured
        return buildXtream(XtreamAccount(server, Uri.decode(user), Uri.decode(password)), stream, archive, start, end)
    }

    private fun buildXtream(account: XtreamAccount, id: String, archive: TvArchive, start: Long, end: Long): List<String> {
        // it takes the times on its own clock
        return buildXtream(account, id, start + archive.correction, end + archive.correction, getZone(account))
    }

    fun buildXtream(account: XtreamAccount, id: String, start: Long, end: Long, zone: TimeZone): List<String> {
        val format = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.ROOT)
        format.timeZone = zone
        val time = format.format(Date(start))
        val minutes = (end - start + MINUTE - 1) / MINUTE
        val user = Uri.encode(account.user)
        val password = Uri.encode(account.password)
        val base = "${account.server}/timeshift/$user/$password/$minutes/$time/${Uri.encode(id)}"
        return listOf("$base.ts",
            "${account.server}/streaming/timeshift.php?username=$user&password=$password" +
                "&stream=${Uri.encode(id)}&start=$time&duration=$minutes",
            "$base.m3u8")
    }

    private fun getZone(account: XtreamAccount): TimeZone {
        synchronized(zones) { zones[account.server] }?.let { return it }
        val zone = try {
            XtreamClient.getTimeZone(account)
        } catch (_: IOException) {
            null
        }
            // most likely to be right, but ask again the next time
            ?: return TimeZone.getDefault()
        synchronized(zones) { zones[account.server] = zone }
        return zone
    }

    fun build(url: String, archive: TvArchive, start: Long, end: Long, now: Long): List<String> {
        val from = start + archive.correction
        val until = end + archive.correction
        return when (archive.mode) {
            TvArchive.Mode.DEFAULT -> listOf(fill(archive.source, from, until, now))
            TvArchive.Mode.APPEND -> listOf(url + fill(archive.source, from, until, now))
            TvArchive.Mode.SHIFT ->
                listOf(url + (if ('?' in url) "&" else "?") + "utc=${from / 1000}&lutc=${now / 1000}")
            TvArchive.Mode.FLUSSONIC -> {
                val match = FLUSSONIC_ADDRESS.matchEntire(url) ?: return emptyList()
                val (base, name, type, query) = match.destructured
                val time = from / 1000
                val isPlaylist = type.equals(".m3u8", true)
                val extension = if (isPlaylist) "m3u8" else "ts"
                val prefix = if (isPlaylist && !name.equals("index", true) && name.isNotEmpty()) "$name-" else ""
                // the first one ends with the programme and usually allows seeking
                listOf("$base/archive-$time-${(until - from) / 1000}.$extension$query",
                    if (isPlaylist) "$base/${prefix}timeshift_rel-${(now - from) / 1000}.m3u8$query"
                    else "$base/timeshift_abs-$time.ts$query")
            }
            TvArchive.Mode.XTREAM -> emptyList()
        }
    }

    /** Whether [fill] knows everything in there */
    fun isSupported(source: String) = PLACEHOLDER.findAll(source).all { getValue(it, 0, 0, 0) != null }

    private fun fill(source: String, start: Long, end: Long, now: Long) =
        PLACEHOLDER.replace(source) { Regex.escapeReplacement(getValue(it, start, end, now) ?: it.value) }

    private fun getValue(match: MatchResult, start: Long, end: Long, now: Long): String? {
        val option = match.groupValues[2]
        fun time(time: Long): String =
            if (option.isEmpty()) (time / 1000).toString()
            else option.map { formatPart(it, time) ?: it.toString() }.joinToString("")
        fun divided(time: Long) = (time / 1000 / (option.toLongOrNull()?.takeIf { it > 0 } ?: 1)).toString()
        return when (val name = match.groupValues[1]) {
            "utc", "start" -> time(start)
            "utcend", "end" -> time(end)
            "lutc", "now", "timestamp" -> time(now)
            "duration" -> divided(end - start)
            "offset" -> divided(now - start)
            else -> if (name.length == 1) formatPart(name[0], start) else null
        }
    }

    private fun formatPart(part: Char, time: Long): String? {
        val pattern = when (part) {
            'Y' -> "yyyy"
            'm' -> "MM"
            'd' -> "dd"
            'H' -> "HH"
            'M' -> "mm"
            'S' -> "ss"
            else -> return null
        }
        return SimpleDateFormat(pattern, Locale.ROOT).format(Date(time))
    }
}
