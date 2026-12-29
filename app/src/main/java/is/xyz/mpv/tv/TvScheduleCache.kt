package `is`.xyz.mpv.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.util.concurrent.Executors

/** Gets the programmes of the channels on the screen from the database, without blocking the UI thread. */
internal class TvScheduleCache(private val context: Context, private val onChanged: () -> Unit) {
    private val programmes = LruCache<String, List<TvProgramme>>(MAX_CHANNELS)
    private val requested = mutableSetOf<String>()
    private var list: TvList? = null
    private var generation = 0

    private val changeRunnable = Runnable { onChanged() }

    /** Forgets everything, because of another list or because the guide has changed. */
    fun reset(list: TvList?) {
        this.list = list
        generation++
        programmes.evictAll()
        requested.clear()
    }

    /** @return null if it has to be loaded first */
    fun get(channel: TvChannel): List<TvProgramme>? {
        programmes[channel.key]?.let { return it }
        val list = list ?: return null
        if (!requested.add(channel.key))
            return null
        val current = generation
        executor.execute {
            val result = TvGuideStore.get(context).getProgrammes(list, channel,
                System.currentTimeMillis() - KEEP_BEFORE)
            handler.post {
                if (current != generation)
                    return@post
                requested.remove(channel.key)
                programmes.put(channel.key, result)
                // all rows on the screen usually come at once
                handler.removeCallbacks(changeRunnable)
                handler.post(changeRunnable)
            }
        }
        return null
    }

    companion object {
        private const val MAX_CHANNELS = 500
        // there can be much more for channels with an archive, but it isn't shown in the grid
        private const val KEEP_BEFORE = 12 * 3600_000L
        private val executor = Executors.newSingleThreadExecutor()
        private val handler = Handler(Looper.getMainLooper())
    }
}
