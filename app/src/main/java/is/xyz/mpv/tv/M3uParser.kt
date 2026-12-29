package `is`.xyz.mpv.tv

import android.net.Uri
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException

/** The file could be read, but there are no channels in it. */
class NoChannelsException : IOException("no channels")

/** Reads lists of channels in the extended M3U format. */
object M3uParser {
    private val ATTRIBUTE = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

    // The player supports much more than that, but a list may come from anywhere
    private val SCHEMES = setOf("http", "https", "rtmp", "rtmps", "rtsp", "rtp", "udp", "srt", "mms", "mmsh")

    private const val MAX_CHANNELS = 50_000
    private const val MAX_LINE = 20_000
    // pictures can also be embedded, which would take too much space
    private const val MAX_LOGO = 1000

    /** @param base address of the list, null if it's a file */
    fun parse(input: InputStream, base: String?): TvPlaylist = parse(input.bufferedReader(), base)

    private fun parse(reader: BufferedReader, base: String?): TvPlaylist {
        val groups = linkedMapOf<String, TvGroup>()
        val channels = mutableListOf<TvChannel>()
        val guides = linkedSetOf<String>()
        var defaults = emptyMap<String, String>()
        val usedKeys = mutableMapOf<String, Int>()

        var info: Info? = null
        // stays in effect for the channels that follow, unlike group-title
        var extGroup = ""
        var userAgent = ""
        var referrer = ""

        while (channels.size < MAX_CHANNELS) {
            val line = (reader.readLine() ?: break).trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.length > MAX_LINE)
                continue
            when {
                line.startsWith("#EXTM3U", true) -> {
                    val attributes = readAttributes(line)
                    defaults = attributes
                    for (name in arrayOf("url-tvg", "x-tvg-url", "tvg-url"))
                        attributes[name]?.split(',')?.map { it.trim() }
                            ?.filterTo(guides) { it.startsWith("http://", true) || it.startsWith("https://", true) }
                }
                line.startsWith("#EXTINF:", true) -> info = readInfo(line)
                line.startsWith("#EXTGRP:", true) -> extGroup = line.substringAfter(':').trim()
                line.startsWith("#EXTVLCOPT:", true) -> {
                    val value = line.substringAfter('=', "").trim()
                    when (line.substringAfter(':').substringBefore('=').trim().lowercase()) {
                        "http-user-agent" -> userAgent = value
                        "http-referrer", "http-referer" -> referrer = value
                    }
                }
                // This isn't a list but a single channel, whose address was entered
                line.startsWith("#EXT-X-STREAM-INF", true) || line.startsWith("#EXT-X-TARGETDURATION", true) -> {
                    if (base == null)
                        throw NoChannelsException()
                    val name = Uri.parse(base).host.orEmpty()
                    return TvPlaylist(listOf(TvGroup("", "")),
                        listOf(TvChannel(name, name, "", "", "", base)))
                }
                line.startsWith("#") -> {}
                else -> {
                    val current = info
                    val address = resolve(line.substringBefore('|'), base)
                    if (address != null && !isVideoFile(address)) {
                        for (option in line.substringAfter('|', "").split('&')) {
                            val value = Uri.decode(option.substringAfter('=', ""))
                            when (option.substringBefore('=').lowercase()) {
                                "user-agent" -> userAgent = value
                                "referer", "referrer" -> referrer = value
                            }
                        }
                        val name = current?.name?.ifEmpty { null }
                            ?: Uri.parse(address).lastPathSegment?.substringBeforeLast('.') ?: "?"
                        val group = current?.group?.ifEmpty { null } ?: extGroup
                        groups.getOrPut(group) { TvGroup(group, group) }
                        // not the address, since that contains the credentials
                        val id = name + "|" + current?.guideId.orEmpty()
                        val count = usedKeys.merge(id, 1, Int::plus)!!
                        channels.add(TvChannel(if (count == 1) id else "$id|$count", name,
                            current?.logo.orEmpty(), group, current?.guideId.orEmpty(), address,
                            cleanHeader(userAgent), cleanHeader(referrer),
                            readArchive(address, current?.attributes.orEmpty(), defaults)))
                    }
                    info = null
                    userAgent = ""
                    referrer = ""
                }
            }
        }
        if (channels.isEmpty())
            throw NoChannelsException()
        return TvPlaylist(groups.values.toList(), channels, guides.toList())
    }

    private class Info(val name: String, val guideId: String, val logo: String, val group: String,
        val attributes: Map<String, String>)

    private fun readAttributes(line: String) =
        ATTRIBUTE.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }

    private fun readInfo(line: String): Info {
        val attributes = readAttributes(line)
        // the name comes after the first comma that isn't part of an attribute
        var quoted = false
        var comma = line.indices.find { i ->
            if (line[i] == '"')
                quoted = !quoted
            line[i] == ',' && !quoted
        }
        if (comma == null)
            comma = line.lastIndexOf(',')
        val name = if (comma < 0) "" else line.substring(comma + 1).trim()
        val logo = attributes["tvg-logo"].orEmpty()
        return Info(name.ifEmpty { attributes["tvg-name"].orEmpty() }, attributes["tvg-id"].orEmpty(),
            if (logo.startsWith("http", true) && logo.length <= MAX_LOGO) logo else "",
            attributes["group-title"].orEmpty(), attributes)
    }

    /** @param defaults from the start of the list, for all channels */
    private fun readArchive(address: String, attributes: Map<String, String>, defaults: Map<String, String>): TvArchive? {
        fun get(vararg names: String) = names.firstNotNullOfOrNull { attributes[it]?.ifEmpty { null } }
            ?: names.firstNotNullOfOrNull { defaults[it]?.ifEmpty { null } }
        val source = get("catchup-source").orEmpty()
        val days = get("catchup-days", "tvg-rec", "timeshift")?.toDoubleOrNull()?.toInt()
        val isWebSource = source.substringBefore("://", "").lowercase() in SCHEMES
        val sourceMode = if (isWebSource) TvArchive.Mode.DEFAULT else TvArchive.Mode.APPEND
        val mode = when (val name = get("catchup", "catchup-type")?.lowercase()) {
            null -> when {
                source.isNotEmpty() -> sourceMode
                days == null || days <= 0 -> return null
                TvArchiveUrls.isXtream(address) -> TvArchive.Mode.XTREAM
                else -> TvArchive.Mode.SHIFT
            }
            "default", "append", "vod" -> if (source.isEmpty()) return null else sourceMode
            "shift", "timeshift" -> TvArchive.Mode.SHIFT
            "xc", "xtream", "xstream" -> TvArchive.Mode.XTREAM
            else -> when {
                name == "fs" || name.startsWith("flussonic") -> TvArchive.Mode.FLUSSONIC
                source.isNotEmpty() && name != "0" && name != "disabled" -> sourceMode
                else -> return null
            }
        }
        if ("://" in source && !isWebSource || !TvArchiveUrls.isSupported(source) || !address.startsWith("http", true))
            return null
        if (mode == TvArchive.Mode.XTREAM && !TvArchiveUrls.isXtream(address))
            return null
        val correction = get("catchup-correction")?.toDoubleOrNull()?.takeIf { it in -14.0..14.0 } ?: 0.0
        return TvArchive(mode, TvArchive.limitDays(days), source, (correction * 3600_000).toLong())
    }

    /** @return null if this can't be played */
    private fun resolve(text: String, base: String?): String? {
        val address = text.trim()
        val scheme = address.substringBefore("://", "").lowercase()
        if (scheme.isNotEmpty())
            return if (scheme in SCHEMES) address else null
        if (base == null)
            return null
        return try {
            URI(base).resolve(address).toString()
        } catch (_: URISyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Lists made from an Xtream account also contain all of its movies and series. */
    private fun isVideoFile(address: String) = "/movie/" in address || "/series/" in address

    private fun cleanHeader(text: String) = text.filter { it >= ' ' }
}
