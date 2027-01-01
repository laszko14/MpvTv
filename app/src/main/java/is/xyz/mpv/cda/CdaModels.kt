package `is`.xyz.mpv.cda

/**
 * Identifies a video on a [VideoSite]. The address of the file itself can expire after some hours, so this
 * is what is saved, given to the player and what the watch progress is saved under.
 */
data class CdaUrl(val id: String, val site: VideoSite = VideoSite.CDA) {
    val page get() = if (site == VideoSite.CDA) "https://www.cda.pl/video/$id" else "${ViderClient.SITE}/vid/+f$id"

    override fun toString() = "${site.urlPrefix}$id"

    companion object {
        private const val ID = "([0-9a-z]{1,20})"
        private val REGEX = Regex("(cda|vider)://$ID")
        private val PAGE_REGEX = Regex("(?:https?://)?(?:(?:www\\.|m\\.)?cda\\.pl/video|ebd\\.cda\\.pl/\\d+x\\d+)/$ID(?:[/?#].*)?")

        // the "f" says that it's a file, the player has the address without it
        private val VIDER_REGEX = Regex("(?:https?://)?(?:www\\.)?vider\\.(?:info|pl)/(?:vid/\\+f|embed/video/)$ID(?:[/?#].*)?")

        /** Other apps can start the player too, so this accepts nothing but well-formed ones. */
        fun parse(text: String) = REGEX.matchEntire(text)?.let { match ->
            CdaUrl(match.groupValues[2], VideoSite.entries.first { it.id == match.groupValues[1] })
        }

        /** @param text address of the page with the video */
        fun parsePage(text: String, site: VideoSite = VideoSite.CDA) =
            (if (site == VideoSite.CDA) PAGE_REGEX else VIDER_REGEX).matchEntire(text)?.let { CdaUrl(it.groupValues[1], site) }
    }
}

/**
 * @param duration in ms, 0 if unknown
 * @param added when it was uploaded, 0 if unknown. On CDA the ID says what is newer.
 * @param listed when it came to the list of the user, in minutes, see [VideoList]. 0 if that was before 0.42.
 */
data class CdaVideo(val url: CdaUrl, val title: String, val duration: Long, val added: Long = 0, val listed: Long = 0)

/**
 * @param name unique
 * @param key identifies the folder on the site, empty if the list is from a file
 * @param count how many videos the site says there are, -1 if unknown,
 * [CHOSEN] if only some of them are wanted
 * @param isSeries whether the user has said that this is a series, otherwise [CdaCatalog] finds out
 * @param series name of the series that the user has made of this folder and maybe others, then
 * [isSeries] is true. Empty if it's called like the folder.
 * @param fixes only used if there is a name in [series]
 */
data class CdaFolder(val name: String, val videos: List<CdaVideo>, val key: String = "", val count: Int = -1,
    val isSeries: Boolean = false, val series: String = "",
    val fixes: EpisodeFixes = EpisodeFixes.NONE) {
    /** Whether it belongs to somebody else, see [CdaShare] */
    val isForeign get() = key.startsWith(CdaShare.FOREIGN)
    /** Whether it's a series because the whole link is one */
    val isMarked get() = isSeries && series.isEmpty()
    /** What the folder is called on the site, others can have the same */
    val title get() = if (isForeign) CdaShare.getTitle(name) else name

    companion object {
        const val CHOSEN = -2
    }
}
