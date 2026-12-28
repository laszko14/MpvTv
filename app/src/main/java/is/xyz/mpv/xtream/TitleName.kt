package `is`.xyz.mpv.xtream

import java.text.Normalizer

/** Name of a movie or series without what providers put around it, such as "PL┃ Name (2023) [Lektor]". */
class TitleName private constructor(val name: String, val year: Int?) {
    companion object {
        // Vertical lines come in many forms, all of the box drawing characters are accepted
        private const val LINE = "[|¦ǀ│‖❘❙❚\\u2500-\\u259F]"
        private val PREFIX = Regex("^\\s*[\\p{Lu}0-9+]{2,4}\\s*$LINE+\\s*")
        // other separators are also used by real titles
        private val KNOWN_PREFIX = Regex("^\\s*(?:(?:PL|POL|EN|ENG|4K|UHD|FHD|HD)\\s*(?:\\s-|:|$LINE+)|PL|\\[[A-Z0-9 ]{2,4}])\\s+")
        private const val TAG = "(?:lektor|napisy|dubbing|dub|sub|subs|pl|pol|en|eng|multi|4k|uhd|fhd|hd|" +
                "hdr|hevc|cam|ts|1080p|720p|2160p)"
        private val SUFFIX = Regex("\\s*(?:\\[(?!\\d{4}])[^\\[\\]]*]|\\($TAG(?:[ ,./|+-]+$TAG)*\\))\\s*$",
            RegexOption.IGNORE_CASE)
        // the same without brackets, only what is never the last word of a title
        private val PLAIN_SUFFIX = Regex("[\\s.,_+|/-]+(?:4k|uhd|fhd|hd|hdr|hdr10\\+?|hevc|[hx]\\.?26[45]|" +
                "1080[pi]|720p|2160p|blu-?ray|brrip|bdrip|web-?rip|web-?dl|dvdrip|hdtv|remux|" +
                "lektor|napisy|dubbing|pl|pldub|plsub|dubpl|subpl)\\s*$", RegexOption.IGNORE_CASE)
        private val YEAR = Regex("\\s*(?:[(\\[]((?:19|20)\\d{2})[)\\]]|\\s-\\s+((?:19|20)\\d{2}))\\s*$")
        private val MARKS = Regex("\\p{M}+")
        private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

        fun parse(text: String): TitleName {
            var name = removePrefix(text)
            var year: Int? = null
            while (true) {
                val old = name
                name = KNOWN_PREFIX.replace(name, "")
                name = SUFFIX.replace(name, "")
                name = PLAIN_SUFFIX.replace(name, "")
                YEAR.find(name)?.let {
                    year = (it.groupValues[1] + it.groupValues[2]).toInt()
                    name = name.substring(0, it.range.first)
                }
                if (name == old)
                    break
            }
            // nothing left, so these weren't additions
            return if (name.isBlank()) TitleName(text.trim(), null) else TitleName(name.trim(), year)
        }

        /** Also for names of folders, where anything that follows the first line is meant to be seen. */
        fun removePrefix(text: String) =
            PREFIX.replace(text, "").trim().ifEmpty { text.trim() }

        /** Lower case words without accents, for searching */
        fun toWords(text: String): String =
            Normalizer.normalize(text.lowercase().replace('ł', 'l'), Normalizer.Form.NFD)
                .replace(MARKS, "").replace(SEPARATORS, " ").trim()

        /** Only equal for the same title, no matter how it's written */
        fun normalize(text: String) = toWords(text).replace(" ", "").ifEmpty { text.trim() }
    }
}
