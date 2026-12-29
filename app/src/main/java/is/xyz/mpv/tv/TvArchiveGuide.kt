package `is`.xyz.mpv.tv

import android.content.Context
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamClient
import java.io.IOException
import java.util.Calendar

/** What was on a channel, for choosing from its archive. */
object TvArchiveGuide {
    private const val HOUR = 3600_000L
    // how much may be missing at the start before the provider is asked for more
    private const val MAX_MISSING = 12 * HOUR

    /** Not for the UI thread. @return everything that has started and can be watched, sorted */
    fun load(context: Context, list: TvList, channel: TvChannel): List<TvProgramme> {
        val now = System.currentTimeMillis()
        val from = channel.archive?.getStart(now) ?: return emptyList()
        var found = TvGuideStore.get(context).getProgrammes(list, channel, from)
        val first = found.firstOrNull()?.start ?: now
        if (first - from > MAX_MISSING)
            found = loadMore(context, channel).filter { it.start in from until first && it.end <= first } + found
        return fillGaps(found.filter { it.start <= now }, from, now, channel.name)
    }

    private fun loadMore(context: Context, channel: TvChannel): List<TvProgramme> {
        val id = TvChannels.getXtreamId(channel) ?: return emptyList()
        val account = XtreamAccountStore.load(context) ?: return emptyList()
        return try {
            TvGuideStore.cleanUp(XtreamClient.getProgrammes(account, id).map {
                TvProgramme(it.start, it.end, it.title, it.description)
            })
        } catch (_: IOException) {
            // there is something to choose from in any case
            emptyList()
        }
    }

    /** Offers whole hours for days that nothing is known about. */
    fun fillGaps(programmes: List<TvProgramme>, from: Long, now: Long, name: String): List<TvProgramme> {
        val known = programmes.mapTo(HashSet()) { getDay(it.start) }
        val out = programmes.toMutableList()
        var time = from - from.mod(HOUR) + HOUR
        while (time <= now) {
            if (getDay(time) !in known)
                out.add(TvProgramme(time, time + HOUR, name, ""))
            time += HOUR
        }
        return out.sortedBy { it.start }
    }

    /** @return when the day began that this is a part of */
    fun getDay(time: Long): Long = with (Calendar.getInstance()) {
        timeInMillis = time
        for (field in intArrayOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND))
            set(field, 0)
        timeInMillis
    }
}
