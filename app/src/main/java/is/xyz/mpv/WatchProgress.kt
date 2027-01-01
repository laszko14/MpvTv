package `is`.xyz.mpv

import android.content.Context
import android.content.SharedPreferences
import `is`.xyz.mpv.cda.CdaUrl
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.XtreamUrl

/**
 * Remembers how much of each video was watched, for the file pickers and for resuming playback.
 * Keys are paths as given to mpv: absolute local paths, SMB URLs, [XtreamUrl]s or [CdaUrl]s.
 */
object WatchProgress {
    /**
     * @param position where to resume in ms, 0 to start from the beginning
     * @param duration length of the video in ms
     * @param done whether the video was ever watched to the end
     */
    data class Entry(val position: Long, val duration: Long, val done: Boolean)

    // Positions below this are treated as "not started"
    const val MIN_POSITION = 10_000L

    /** Saved value of a video that wasn't watched, its time is unknown */
    const val NOTHING = "0;0;0;0"

    private const val PREFS_NAME = "watch_progress"
    private const val MAX_ENTRIES = 6000

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Other streams and such aren't shown in any list of the app, so they aren't remembered. */
    fun isSupported(path: String) = path.startsWith("/") || SmbPath.isSmbUrl(path) ||
            XtreamUrl.parse(path) != null || CdaUrl.parse(path) != null

    /** The end credits don't need to be watched for a video to count as done. */
    private fun isAtEnd(position: Long, duration: Long) =
        position >= duration * 95 / 100 || duration - position <= 3000

    @JvmStatic
    fun get(context: Context, path: String): Entry? =
        prefs(context).getString(path, null)?.let { parse(it) }

    /** Videos that were started but not finished, the last watched one first */
    fun listStarted(context: Context, prefix: String): List<String> =
        prefs(context).all.entries
            .filter { it.key.startsWith(prefix) && isListed(it.value) }
            .sortedByDescending { getTime(it.value) }
            .map { it.key }

    /** Videos that were started or finished, the last watched one first */
    fun listWatched(context: Context, prefix: String): List<String> =
        prefs(context).all.entries
            .filter { it.key.startsWith(prefix) && (isListed(it.value) || isWatched(it.value)) }
            .sortedByDescending { getTime(it.value) }
            .map { it.key }

    /** Everything that was played, also from outside the lists of the app, the last one first */
    fun listRecent(context: Context): List<Triple<String, Entry, Long>> =
        prefs(context).all.entries.mapNotNull { (path, value) ->
            val entry = (value as? String)?.let { parse(it) }
            val time = getTime(value)
            // without a duration it was only marked by the user
            if (entry == null || time == 0L || entry.duration == 0L || (entry.position == 0L && !entry.done))
                null
            else
                Triple(path, entry, time)
        }.sortedByDescending { it.third }

    /**
     * Finds the episode to go on with: the last one that was watched, or the one after it if it's done.
     * @param paths all episodes in their order
     * @return its index, -1 if nothing was watched
     */
    @JvmStatic
    fun findNext(context: Context, paths: List<String>): Int {
        val prefs = prefs(context)
        val values = paths.map { prefs.getString(it, null) }
        val entries = values.map { value -> value?.let { parse(it) } }
        // the time is unknown for those that were removed from a list
        val last = entries.indices.filter { i -> entries[i].let { it != null && (it.done || it.position > 0) } }
            .maxWithOrNull(compareBy({ getTime(values[it]) }, { it })) ?: return -1
        if (entries[last]!!.position > 0)
            return last
        // the user may have marked some more as watched
        return (last + 1..entries.lastIndex).firstOrNull { entries[it]?.done != true }
            ?: (last + 1).coerceAtMost(entries.lastIndex)
    }

    private fun isWatched(value: Any?) = (value as? String)?.let { parse(it) }?.done == true

    /** Whether [listStarted] has this video */
    fun isStarted(context: Context, path: String) = isListed(prefs(context).getString(path, null))

    /**
     * Takes a video out of [listStarted] and [listRecent] until it's played again. It can still be resumed.
     * Such entries have no time, which also makes them the first ones to go if there are too many.
     */
    @Synchronized
    fun removeStarted(context: Context, path: String) {
        val prefs = prefs(context)
        val entry = get(context, path) ?: return
        prefs.edit().putString(path, format(entry, 0)).apply()
        ProgressSync.onChanged(context)
    }

    private fun isListed(value: Any?) =
        getTime(value) > 0 && (parse(value as String)?.position ?: 0) > 0

    /** When this was saved, 0 if unknown */
    private fun getTime(value: Any?) =
        (value as? String)?.substringAfterLast(';')?.toLongOrNull() ?: 0L

    @Synchronized
    fun save(context: Context, path: String, position: Long, duration: Long) {
        val prefs = prefs(context)
        val atEnd = isAtEnd(position, duration)
        val done = atEnd || get(context, path)?.done == true
        val resumeAt = if (atEnd || position < MIN_POSITION) 0L else position

        with (prefs.edit()) {
            if (resumeAt == 0L && !done)
                remove(path)
            else
                putEntry(prefs, path, Entry(resumeAt, duration, done))
            apply()
        }
        ProgressSync.onPlaying(context)
    }

    /**
     * Marks a video as (not) watched, either way it will start from the beginning next time.
     * An entry is kept even if not watched, so that the position in mpv's watch-later config
     * isn't used.
     */
    @JvmStatic
    @Synchronized
    fun setDone(context: Context, path: String, done: Boolean) {
        val prefs = prefs(context)
        with (prefs.edit()) {
            putEntry(prefs, path, Entry(0, 0, done))
            apply()
        }
        ProgressSync.onChanged(context)
    }

    /**
     * Like [setDone] for all episodes of a season. What was played keeps its length, so that the
     * series stays in [listRecent].
     */
    @Synchronized
    fun setAllDone(context: Context, paths: Collection<String>, done: Boolean) {
        val prefs = prefs(context)
        val time = System.currentTimeMillis()
        val changed = paths.distinct().mapNotNull { path ->
            val old = get(context, path)
            when {
                // it already starts from the beginning
                old == null && !done -> null
                old != null && old.done == done && old.position == 0L -> null
                else -> path to Entry(0, if (done) old?.duration ?: 0 else 0, done)
            }
        }
        with (prefs.edit()) {
            val added = changed.count { it.first !in prefs }
            if (added > 0)
                oldestEntries(prefs, added, paths.toSet()).forEach { remove(it) }
            changed.forEach { (path, entry) -> putString(path, format(entry, time)) }
            apply()
        }
        ProgressSync.onChanged(context)
    }

    /** Everything as it's saved, by path. For [ProgressSync]. */
    fun loadAll(context: Context): Map<String, String> {
        val result = HashMap<String, String>()
        for ((path, value) in prefs(context).all)
            (value as? String)?.let { result[path] = it }
        return result
    }

    fun isValid(value: String) = parse(value) != null

    /** Opposite of [loadAll] for some videos, the others stay as they are */
    @Synchronized
    fun import(context: Context, values: Map<String, String>) {
        val prefs = prefs(context)
        with (prefs.edit()) {
            val added = values.keys.count { it !in prefs }
            if (added > 0)
                oldestEntries(prefs, added, values.keys).forEach { remove(it) }
            values.forEach { (path, value) -> putString(path, value) }
            apply()
        }
    }

    @Synchronized
    fun clear(context: Context) = prefs(context).edit().clear().apply()

    /** Whether all of these were watched to the end, or marked so */
    fun isAllDone(context: Context, paths: Collection<String>) =
        paths.isNotEmpty() && paths.all { get(context, it)?.done == true }

    private fun SharedPreferences.Editor.putEntry(prefs: SharedPreferences, path: String, entry: Entry) {
        if (!prefs.contains(path))
            oldestEntries(prefs).forEach { remove(it) }
        putString(path, format(entry, System.currentTimeMillis()))
    }

    /** Opposite of [parse] */
    private fun format(entry: Entry, time: Long) =
        "${entry.position};${entry.duration};${if (entry.done) 1 else 0};$time"

    private fun parse(value: String): Entry? {
        val parts = value.split(';')
        if (parts.size != 4)
            return null
        return Entry(
            parts[0].toLongOrNull() ?: return null,
            parts[1].toLongOrNull() ?: return null,
            parts[2] == "1"
        )
    }

    /**
     * Entries that have to go to make space for new ones
     * @param keep paths that must stay
     */
    private fun oldestEntries(prefs: SharedPreferences, added: Int = 1, keep: Set<String> = emptySet()): List<String> {
        val all = prefs.all
        val excess = all.size + added - MAX_ENTRIES
        if (excess <= 0)
            return emptyList()
        return all.entries
            .filter { it.key !in keep }
            .sortedBy { getTime(it.value) }
            .take(excess)
            .map { it.key }
    }

    /** Text such as "5min / 22min" */
    @JvmStatic
    fun format(context: Context, entry: Entry): String =
        context.getString(R.string.watch_progress, formatMinutes(context, entry.position / 60_000),
            formatDuration(context, entry.duration))

    /** Text such as "1h 22min" */
    fun formatDuration(context: Context, duration: Long): String =
        formatMinutes(context, (duration + 30_000) / 60_000)

    private fun formatMinutes(context: Context, minutes: Long) = if (minutes < 60)
        context.getString(R.string.watch_time_minutes, minutes)
    else
        context.getString(R.string.watch_time_hours, minutes / 60, minutes % 60)
}
