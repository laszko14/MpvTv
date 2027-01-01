package `is`.xyz.mpv.cda

/**
 * Identifies a video on cda.pl. The address of the file itself expires after some hours, so this is
 * what is saved, given to the player and what the watch progress is saved under.
 */
data class CdaUrl(val id: String) {
    val page get() = "https://www.cda.pl/video/$id"

    override fun toString() = "$PREFIX$id"

    companion object {
        const val PREFIX = "cda://"
        private const val ID = "([0-9a-z]{1,20})"
        private val REGEX = Regex("$PREFIX$ID")
        private val PAGE_REGEX = Regex("(?:https?://)?(?:(?:www\\.|m\\.)?cda\\.pl/video|ebd\\.cda\\.pl/\\d+x\\d+)/$ID(?:[/?#].*)?")

        /** Other apps can start the player too, so this accepts nothing but well-formed ones. */
        fun parse(text: String) = REGEX.matchEntire(text)?.let { CdaUrl(it.groupValues[1]) }

        /** @param text address of the page with the video */
        fun parsePage(text: String) = PAGE_REGEX.matchEntire(text)?.let { CdaUrl(it.groupValues[1]) }
    }
}

/** @param duration in ms, 0 if unknown */
data class CdaVideo(val url: CdaUrl, val title: String, val duration: Long)

/**
 * @param name unique
 * @param key identifies the folder on the site, empty if the list is from a file
 * @param count how many videos the site says there are, -1 if unknown,
 * [CHOSEN] if only some of them are wanted
 */
data class CdaFolder(val name: String, val videos: List<CdaVideo>, val key: String = "", val count: Int = -1) {
    /** Whether it belongs to somebody else, see [CdaShare] */
    val isForeign get() = key.startsWith(CdaShare.FOREIGN)
    /** What the folder is called on the site, others can have the same */
    val title get() = if (isForeign) CdaShare.getTitle(name) else name

    companion object {
        const val CHOSEN = -2
    }
}
