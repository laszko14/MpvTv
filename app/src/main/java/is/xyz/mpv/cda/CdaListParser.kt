package `is`.xyz.mpv.cda

import java.io.IOException
import java.io.InputStream

/** The file could be read, but there are no pages of cda.pl in it. */
class NoVideosException : IOException("no videos")

/** Reads an M3U file with the addresses of pages on cda.pl, folders are given as "group-title". */
object CdaListParser {
    private val GROUP = Regex("group-title=\"([^\"]*)\"")
    private val DURATION = Regex("#EXTINF:\\s*(\\d{1,6})", RegexOption.IGNORE_CASE)

    private const val MAX_VIDEOS = 50_000
    private const val MAX_LINE = 5000

    fun parse(input: InputStream): List<CdaFolder> {
        val folders = linkedMapOf<String, MutableList<CdaVideo>>()
        val seen = hashSetOf<CdaUrl>()
        var info = ""
        val reader = input.bufferedReader()
        while (seen.size < MAX_VIDEOS) {
            val line = (reader.readLine() ?: break).trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.length > MAX_LINE)
                continue
            if (line.startsWith("#EXTINF:", true)) {
                info = line
            } else if (!line.startsWith("#")) {
                val url = CdaUrl.parsePage(line)
                if (url != null && seen.add(url)) {
                    val duration = DURATION.find(info)?.groupValues?.get(1)?.toLong() ?: 0
                    val folder = GROUP.find(info)?.groupValues?.get(1)?.trim().orEmpty()
                    folders.getOrPut(folder) { mutableListOf() }
                        .add(CdaVideo(url, readTitle(info).ifEmpty { url.id }, duration * 1000))
                }
                info = ""
            }
        }
        if (folders.isEmpty())
            throw NoVideosException()
        return folders.map { (name, videos) -> CdaFolder(name, videos) }
    }

    /** It comes after the first comma that isn't part of an attribute. */
    private fun readTitle(info: String): String {
        var quoted = false
        val comma = info.indices.find { i ->
            if (info[i] == '"')
                quoted = !quoted
            info[i] == ',' && !quoted
        } ?: return ""
        return info.substring(comma + 1).trim()
    }
}
