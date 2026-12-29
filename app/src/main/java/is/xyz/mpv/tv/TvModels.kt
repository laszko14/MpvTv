package `is`.xyz.mpv.tv

import android.content.Context
import `is`.xyz.mpv.R

enum class TvListType { XTREAM, URL, SMB, FILE }

/**
 * Where channels come from, as entered by the user
 * @param name empty for the default one
 * @param address of the M3U file, often contains credentials. Must not be logged.
 * @param guideAddress of an XMLTV file, empty to use what the list itself says
 */
data class TvList(val id: String, val type: TvListType, val name: String = "",
    val address: String = "", val guideAddress: String = "") {
    fun getTitle(context: Context) = name.ifEmpty {
        context.getString(if (type == TvListType.XTREAM) R.string.tv_xtream_account else R.string.tv_list)
    }

    override fun toString() = "TvList($type)"
}

/**
 * @param key identifies the channel in its list, also after the list was loaded again. Is free of
 *            credentials.
 * @param logo address of a picture
 * @param group ID of a [TvGroup]
 * @param guideId what the provider calls this channel in the TV guide, can be empty
 * @param url of the stream, see [TvChannels.resolve]. Must not be logged.
 * @param archive null if only what is on now can be watched
 */
data class TvChannel(val key: String, val name: String, val logo: String, val group: String,
    val guideId: String, val url: String, val userAgent: String = "", val referrer: String = "",
    val archive: TvArchive? = null) {
    override fun toString() = "TvChannel($key)"
}

data class TvGroup(val id: String, val name: String)

/** @param guideAddresses XMLTV files that the list mentions */
class TvPlaylist(val groups: List<TvGroup>, val channels: List<TvChannel>,
    val guideAddresses: List<String> = emptyList()) {
    fun isSameAs(other: TvPlaylist) = groups == other.groups && channels == other.channels &&
            guideAddresses == other.guideAddresses
}

/** Times are in ms */
data class TvProgramme(val start: Long, val end: Long, val title: String, val description: String)
