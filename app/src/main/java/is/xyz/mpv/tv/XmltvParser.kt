package `is`.xyz.mpv.tv

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Reads TV guides in the XMLTV format. These can have hundreds of megabytes and cover thousands of
 * channels, so only what is needed is picked out while reading.
 * @param getStart from when on the programmes of a channel are needed
 */
class XmltvParser(channels: List<TvChannel>, private val until: Long, getStart: (TvChannel) -> Long) {
    interface Output {
        /** @param end 0 if unknown */
        fun add(source: String, start: Long, end: Long, title: String, description: String)
    }

    /** Each with the time from when on it's needed */
    private val wantedIds = HashMap<String, Long>()
    private val wantedNames = HashMap<String, Long>()

    private val foundIds = HashSet<String>()
    /** Normalized name to channel in the guide */
    private val foundNames = HashMap<String, String>()
    private val sourcesByName = HashMap<String, Long>()

    init {
        for (channel in channels) {
            val start = getStart(channel)
            channel.guideId.lowercase().ifEmpty { null }?.let { wantedIds.merge(it, start, ::minOf) }
            normalizeName(channel.name).ifEmpty { null }?.let { wantedNames.merge(it, start, ::minOf) }
        }
    }

    /** @return under which source the programmes of this channel were added, null if there are none */
    fun getSource(channel: TvChannel): String? =
        channel.guideId.lowercase().takeIf { it in foundIds } ?: foundNames[normalizeName(channel.name)]

    /**
     * May be called for several guides.
     * @throws IOException if it's incomplete or not a guide, everything up to there was still added
     */
    fun parse(stream: InputStream, output: Output) {
        try {
            val parser = Xml.newPullParser()
            parser.setInput(decompress(stream), null)
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG)
                    continue
                when (parser.name) {
                    "channel" -> readChannel(parser)
                    "programme" -> readProgramme(parser, output)
                }
            }
        } catch (e: XmlPullParserException) {
            throw IOException("invalid TV guide", e)
        }
    }

    private fun decompress(stream: InputStream): InputStream {
        val buffered = BufferedInputStream(stream, 64 * 1024)
        buffered.mark(2)
        val isGzip = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        return if (isGzip) BufferedInputStream(GZIPInputStream(buffered, 64 * 1024), 64 * 1024) else buffered
    }

    private fun readChannel(parser: XmlPullParser) {
        val id = parser.getAttributeValue(null, "id")?.trim()?.lowercase().orEmpty()
        forEachChild(parser) { name ->
            if (name != "display-name" || id.isEmpty())
                return@forEachChild false
            val normalized = normalizeName(readText(parser))
            val from = wantedNames[normalized]
            if (from != null && normalized !in foundNames) {
                foundNames[normalized] = id
                sourcesByName.merge(id, from, ::minOf)
            }
            true
        }
    }

    private fun readProgramme(parser: XmlPullParser, output: Output) {
        val source = parser.getAttributeValue(null, "channel")?.trim()?.lowercase().orEmpty()
        val isWanted = source in wantedIds
        val from = minOf(wantedIds[source] ?: Long.MAX_VALUE, sourcesByName[source] ?: Long.MAX_VALUE)
        val start = parseTime(parser.getAttributeValue(null, "start"))
        val end = parseTime(parser.getAttributeValue(null, "stop")) ?: 0
        if (from == Long.MAX_VALUE || start == null || start >= until ||
            (if (end != 0L) end else start) <= from) {
            forEachChild(parser) { false }
            return
        }
        var title = ""
        var description = ""
        forEachChild(parser) { name ->
            when {
                name == "title" && title.isEmpty() -> title = readText(parser)
                name == "desc" && description.isEmpty() -> description = readText(parser)
                else -> return@forEachChild false
            }
            true
        }
        if (isWanted)
            foundIds.add(source)
        output.add(source, start, end, title, description.take(MAX_DESCRIPTION))
    }

    /** @param onChild gets the name, returns whether it has read the whole element */
    private inline fun forEachChild(parser: XmlPullParser, onChild: (String) -> Boolean) {
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> if (!onChild(parser.name)) skip(parser)
                XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private fun skip(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    /** Text of the current element without that of others inside it */
    private fun readText(parser: XmlPullParser): String {
        val text = StringBuilder()
        while (true) {
            when (parser.next()) {
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.START_TAG -> skip(parser)
                XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> return text.trim().toString()
            }
        }
    }

    companion object {
        private const val MAX_DESCRIPTION = 1500

        private val NOT_NAME = Regex("[^\\p{L}\\p{N}+]+")
        // say nothing about which channel it is
        private val FILLERS = setOf("hd", "fhd", "uhd", "sd", "4k", "hq", "raw", "hevc", "h265", "h264",
            "1080p", "720p", "pl", "vip", "backup")

        /** "PL: TVP 1 FHD" -> "tvp1" */
        fun normalizeName(name: String) = name.lowercase(Locale.ROOT).split(NOT_NAME)
            .filter { it !in FILLERS }.joinToString("")

        /** "20261229013000 +0100" -> time in ms, the time zone and anything after the day can be missing */
        fun parseTime(text: String?): Long? {
            if (text == null)
                return null
            val digits = text.trim().takeWhile { it in '0'..'9' }
            if (digits.length < 8)
                return null
            fun part(index: Int, length: Int) =
                if (digits.length >= index + length) digits.substring(index, index + length).toInt() else 0
            val days = daysSinceEpoch(part(0, 4), part(4, 2), part(6, 2))
            val seconds = days * 86400 + part(8, 2) * 3600 + part(10, 2) * 60 + part(12, 2)
            val zone = text.trim().drop(digits.length).trim()
            var offset = 0
            if (zone.length >= 5 && (zone[0] == '+' || zone[0] == '-')) {
                val number = zone.substring(1).filter { it in '0'..'9' }.take(4).toIntOrNull() ?: 0
                offset = (number / 100 * 60 + number % 100) * 60
                if (zone[0] == '-')
                    offset = -offset
            }
            return (seconds - offset) * 1000
        }

        // Calendar would be too slow for this many
        private fun daysSinceEpoch(year: Int, month: Int, day: Int): Long {
            val y = if (month <= 2) year - 1 else year
            val era = y / 400
            val yearOfEra = y - era * 400
            val dayOfYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
            val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
            return era * 146097L + dayOfEra - 719468
        }
    }
}
