package `is`.xyz.mpv

import android.content.Context
import android.content.SharedPreferences
import `is`.xyz.mpv.smb.SmbPath

/**
 * Remembers how much of each video was watched, for the file pickers and for resuming playback.
 * Keys are paths as given to mpv: absolute local paths or SMB URLs.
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

    private const val PREFS_NAME = "watch_progress"
    private const val MAX_ENTRIES = 3000

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Streams and such have no place in the file pickers, so they aren't remembered. */
    fun isSupported(path: String) = path.startsWith("/") || SmbPath.isSmbUrl(path)

    /** The end credits don't need to be watched for a video to count as done. */
    private fun isAtEnd(position: Long, duration: Long) =
        position >= duration * 95 / 100 || duration - position <= 3000

    @JvmStatic
    fun get(context: Context, path: String): Entry? =
        prefs(context).getString(path, null)?.let { parse(it) }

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
    }

    private fun SharedPreferences.Editor.putEntry(prefs: SharedPreferences, path: String, entry: Entry) {
        if (!prefs.contains(path))
            oldestEntries(prefs).forEach { remove(it) }
        val done = if (entry.done) 1 else 0
        putString(path, "${entry.position};${entry.duration};$done;${System.currentTimeMillis()}")
    }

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

    /** Entries that have to go to make space for a new one */
    private fun oldestEntries(prefs: SharedPreferences): List<String> {
        val all = prefs.all
        if (all.size < MAX_ENTRIES)
            return emptyList()
        return all.entries
            .sortedBy { (it.value as? String)?.substringAfterLast(';')?.toLongOrNull() ?: 0L }
            .take(all.size - MAX_ENTRIES + 1)
            .map { it.key }
    }

    /** Text such as "5min / 22min" */
    @JvmStatic
    fun format(context: Context, entry: Entry): String {
        fun time(minutes: Long) = if (minutes < 60)
            context.getString(R.string.watch_time_minutes, minutes)
        else
            context.getString(R.string.watch_time_hours, minutes / 60, minutes % 60)
        return context.getString(R.string.watch_progress,
            time(entry.position / 60_000), time((entry.duration + 30_000) / 60_000))
    }
}
