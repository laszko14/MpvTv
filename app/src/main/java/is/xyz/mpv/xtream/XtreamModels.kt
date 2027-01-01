package `is`.xyz.mpv.xtream

import android.net.Uri
import androidx.annotation.StringRes
import `is`.xyz.mpv.R
import `is`.xyz.mpv.cda.CdaCatalog
import `is`.xyz.mpv.cda.VideoSite
import java.io.Serializable

/** @param server address without a trailing slash, see [XtreamAccount.parseServer] */
class XtreamAccount(val server: String, val user: String, val password: String) {
    companion object {
        /**
         * Providers hand out addresses in many forms, sometimes as a complete link to a playlist.
         * @return the part that all requests start with, null if this isn't an address
         */
        fun parseServer(text: String): String? {
            var url = text.trim().substringBefore('?').substringBefore('#').trimEnd('/')
            if (!url.contains("://"))
                url = "http://$url"
            for (page in arrayOf("/player_api.php", "/get.php", "/xmltv.php", "/c"))
                url = url.removeSuffix(page)
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase()
            if ((scheme != "http" && scheme != "https") || uri.host.isNullOrEmpty() || uri.port > 65535)
                return null
            return url.trimEnd('/')
        }
    }
}

enum class XtreamKind { MOVIES, SERIES }

/**
 * Where titles are from. Each has its own order, favorites and list of watched series.
 * @param prefs name of the preferences
 * @param site where the videos are, null for the account
 * @param choicePrefs those for [TitleNames] and [HiddenTitles]. They aren't lost if the address of the account changes.
 */
enum class TitleSource(val prefs: String, val choicePrefs: String, val site: VideoSite? = null) {
    /** The Xtream account */
    ACCOUNT("xtream", "my_list"),
    /** The user's list from cda.pl, see [CdaCatalog] */
    CDA("cda_library", "cda_library", VideoSite.CDA),
    /** The same from vider.info */
    VIDER("vider_library", "vider_library", VideoSite.VIDER);

    /** What to call it */
    @get:StringRes
    val label get() = site?.title ?: R.string.source_online

    @StringRes
    fun getTitle(kind: XtreamKind) = when (this) {
        ACCOUNT -> if (kind == XtreamKind.MOVIES) R.string.xtream_movies else R.string.xtream_series
        CDA -> if (kind == XtreamKind.MOVIES) R.string.cda_movies else R.string.cda_series
        VIDER -> if (kind == XtreamKind.MOVIES) R.string.vider_movies else R.string.vider_series
    }
}

/** Called "folder" everywhere in the UI */
data class XtreamCategory(val id: String, val name: String)

/**
 * A movie or a series as listed by the provider, who may leave out almost everything
 * @param name without the additions of the provider, see [TitleName]
 * @param extension file type of a movie
 * @param year 0 if unknown
 * @param added when the provider added or last changed it, 0 if unknown
 * @param genres names in any language
 * @param tmdbId 0 if unknown
 * @param otherName another name to look for information with, empty if there is none
 * @param searchName what to look for information with instead of [name], empty if that is good
 * @param renamedFrom see [original]
 */
data class XtreamItem(
    val kind: XtreamKind, val id: String, val name: String, val cover: String?, val extension: String,
    val year: Int, val added: Long, val genres: String, val tmdbId: Long,
    val otherName: String = "", val searchName: String = "",
    private val renamedFrom: XtreamItem? = null,
) : Serializable {
    // Slow to make, and needed many times for each of thousands of titles
    @Transient
    private var savedKey: String? = null

    val source get() = when {
        id.startsWith(VideoSite.CDA.itemPrefix) -> TitleSource.CDA
        id.startsWith(VideoSite.VIDER.itemPrefix) -> TitleSource.VIDER
        else -> TitleSource.ACCOUNT
    }

    /** Without the name that the user has given it, see [TitleNames] */
    val original: XtreamItem get() = renamedFrom ?: this

    /** Whether the user has named another title than the provider, who is wrong about the rest then, too */
    val isCorrected get() = renamedFrom != null && renamedFrom.key != key

    /** What the information about this title is saved under */
    val key: String
        get() = savedKey ?: ("${kind.name[0]}|${TitleName.normalize(searchName.ifEmpty { name })}|$year" +
                // it decides what is found
                (if (kind == XtreamKind.SERIES && otherName.isNotEmpty())
                    "|" + TitleName.normalize(otherName) else "")).also { savedKey = it }

    /** @param key what [key] was when this title was saved */
    fun restoreKey(key: String) {
        savedKey = key
    }
}

/**
 * A TV channel
 * @param logo empty if unknown
 * @param guideId what it is called in the TV guide, empty if unknown
 * @param archiveDays for how long everything is kept, 0 if unknown, null if it isn't
 */
data class XtreamLiveStream(val id: String, val name: String, val category: String, val logo: String,
    val guideId: String, val archiveDays: Int?)

/** A programme in the TV guide of the server, times are in ms */
class XtreamProgramme(val start: Long, val end: Long, val title: String, val description: String)

/** What the provider knows about a movie, any of it can be empty */
data class XtreamMovieInfo(val plot: String, val genres: String, val director: String,
    val cast: String, val duration: Long, val tmdbId: Long)

/**
 * @param url what the player is given, see [XtreamUrl] and [is.xyz.mpv.cda.CdaUrl]
 * @param duration in ms, 0 if unknown
 * @param numbers of all episodes in this video, empty if [number] is only its place in the list
 */
data class XtreamEpisode(val url: String, val number: Int, val title: String, val duration: Long,
    val numbers: IntRange = number..number)

data class XtreamSeason(val number: String, val episodes: List<XtreamEpisode>)

data class XtreamSeries(val plot: String, val seasons: List<XtreamSeason>)

/**
 * Identifies a video without giving away the credentials, which are part of the real address.
 * [toString] is what the player is given and what the watch progress is saved under.
 *
 * @param type "movie" or "series"
 */
data class XtreamUrl(val type: String, val id: String, val extension: String) {
    override fun toString() = "$PREFIX$type/$id.$extension"

    /** Real address of the video. Must not be logged. */
    fun resolve(account: XtreamAccount) = account.server + "/$type/" + Uri.encode(account.user) +
            "/" + Uri.encode(account.password) + "/$id.$extension"

    companion object {
        private const val PREFIX = "xtream://"
        const val MOVIE_PREFIX = "${PREFIX}movie/"
        private val REGEX = Regex("$PREFIX(movie|series)/([0-9]{1,18})\\.([A-Za-z0-9]{1,8})")

        /** Other apps can start the player too, so this accepts nothing but well-formed ones. */
        fun parse(text: String): XtreamUrl? {
            val (type, id, extension) = REGEX.matchEntire(text)?.destructured ?: return null
            return XtreamUrl(type, id, extension)
        }

        /** @return null if the provider sent something unusable */
        fun create(type: String, id: String, extension: String) = parse("$PREFIX$type/$id.$extension")
    }
}
