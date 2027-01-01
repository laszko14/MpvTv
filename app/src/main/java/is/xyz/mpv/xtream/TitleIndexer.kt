package `is`.xyz.mpv.xtream

import android.content.Context
import android.database.SQLException
import android.util.Log
import androidx.core.content.edit
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Collects information about the titles of the account in the background, as long as the app is
 * running. Only names and years of the titles are sent, nothing about the account.
 */
object TitleIndexer {
    private const val TAG = "mpv"
    private const val WORKERS = 3
    private const val MAX_ERRORS = 5
    private const val DAY = 24 * 3600_000L
    // new movies may not be known yet
    private const val RETRY_AFTER = 30 * DAY
    private const val REFRESH_AFTER = 150 * DAY
    private const val RATINGS_AFTER = 7 * DAY

    /** Set while a video is playing */
    @Volatile
    var paused = false

    /** TMDB refused the key, there is no point in trying again */
    @Volatile
    var keyRefused = false
        private set

    // everything below is guarded by the lock on this object
    private val queue = LinkedHashMap<String, XtreamItem>()
    /** Those that are looked up right now */
    private val current = HashSet<String>()
    private var working = 0
    private var total = 0
    private var errors = 0

    /** Whether some titles have to be tried again, most likely there was no connection */
    @Volatile
    var hasFailed = false
        private set

    val isRunning get() = synchronized(this) { working > 0 }

    /** How many titles are done and how many there are, null if there is nothing to look up */
    val progress: Pair<Int, Int>?
        get() = synchronized(this) {
            if (working > 0 && queue.isNotEmpty()) (total - queue.size) to total else null
        }

    /** How many of the titles are still to be looked up */
    fun countPending(items: List<XtreamItem>) = synchronized(this) {
        items.count { it.key in queue || it.key in current }
    }

    /**
     * Looks up those titles that aren't known. [TitleStore.load] must have been called.
     * @param isUrgent whether they come before all others, because the user is looking at them
     */
    fun start(context: Context, items: List<XtreamItem>, isUrgent: Boolean = false) {
        if (!TmdbClient.isAvailable || keyRefused)
            return
        val appContext = context.applicationContext
        val store = TitleStore.get(appContext)
        val now = System.currentTimeMillis()
        val missing = items.filter {
            val info = store[it]
            info == null || now - info.checked > (if (info.tmdbId <= 0L) RETRY_AFTER else REFRESH_AFTER)
        }.sortedByDescending { it.added }
        synchronized(this) {
            val others = if (isUrgent && missing.isNotEmpty()) LinkedHashMap(queue) else emptyMap()
            if (others.isNotEmpty())
                queue.clear()
            for (item in missing)
                if (item.key !in current && queue.put(item.key, item) == null && item.key !in others)
                    total++
            for ((key, item) in others)
                if (key !in queue)
                    queue[key] = item
            errors = 0
            hasFailed = false
            if (working > 0 || (queue.isEmpty() && !needsRatings(appContext, store)))
                return
            total = queue.size
            working = WORKERS
        }
        repeat(WORKERS) {
            thread(name = "titles", priority = Thread.MIN_PRIORITY) { work(appContext, store) }
        }
    }

    /** Information for the page of a title, requested right now if necessary. */
    fun getDetails(context: Context, item: XtreamItem): TitleDetails? {
        val store = TitleStore.get(context)
        store.load()
        if (store[item] == null && TmdbClient.isAvailable && !keyRefused) {
            try {
                lookUp(context, store, item)
            } catch (e: IOException) {
                Log.w(TAG, "Failed to look up a title: ${e.javaClass.simpleName}")
            } catch (e: SQLException) {
                Log.w(TAG, "Failed to save a title", e)
            }
        }
        return store.getDetails(item)
    }

    /**
     * Blocks.
     * @return path of a wide picture for a title of which the details are known, empty if there is none
     */
    fun getBackdrop(context: Context, item: XtreamItem): String {
        val store = TitleStore.get(context)
        val known = store.getDetails(item) ?: return ""
        known.backdrop?.let { return it }
        val id = store[item]?.tmdbId ?: 0
        if (id <= 0L || !TmdbClient.isAvailable || keyRefused)
            return ""
        // it was looked up by an older version, which didn't save this
        return TmdbClient.getBackdrop(item.kind, id).also { store.saveBackdrop(item, it) }
    }

    /**
     * Looks up a title that the user has just named, even if it was unknown before.
     * @return null if that isn't possible, a [TitleInfo.tmdbId] of 0 if there is no such title
     */
    fun lookUpNow(context: Context, item: XtreamItem): Pair<TitleInfo, TitleDetails?>? {
        if (!TmdbClient.isAvailable || keyRefused)
            return null
        val store = TitleStore.get(context)
        store.load()
        if ((store[item]?.tmdbId ?: 0L) == 0L) {
            try {
                lookUp(context, store, item)
            } catch (e: SQLException) {
                Log.w(TAG, "Failed to save a title", e)
            }
        }
        return store[item]?.let { it to store.getDetails(item) }
    }

    /** The provider often knows more about a single movie than what is in the list. */
    private fun lookUpAtProvider(context: Context, item: XtreamItem): Pair<TitleInfo, TitleDetails>? {
        val provided = try {
            XtreamAccountStore.load(context)?.let { XtreamClient.getMovieInfo(it, item.id) }
        } catch (_: IOException) {
            null
        } ?: return null
        val found = if (provided.tmdbId > 0) TmdbClient.get(item.kind, provided.tmdbId) else null
        if (found != null)
            return found
        val (info, details) = TmdbClient.unknown()
        return info.copy(genres = Genre.fromNames(provided.genres)) to details
    }

    /** @param unknown what is known without it */
    private fun lookUpInWiki(item: XtreamItem, unknown: Pair<TitleInfo, TitleDetails>) = try {
        WikiClient.find(item)?.let { (info, details) ->
            info.copy(genres = info.genres.ifEmpty { unknown.first.genres }) to details
        } ?: unknown
    } catch (e: TmdbKeyException) {
        throw e
    } catch (e: IOException) {
        // the others shouldn't have to wait for it, so this title is tried again tomorrow
        Log.w(TAG, "Failed to ask Wikipedia: ${e.javaClass.simpleName}")
        unknown.first.copy(checked = System.currentTimeMillis() - RETRY_AFTER + DAY) to unknown.second
    }

    private fun lookUp(context: Context, store: TitleStore, item: XtreamItem) {
        try {
            var found = TmdbClient.find(item)
            if (found.first.tmdbId == 0L && item.kind == XtreamKind.MOVIES &&
                item.source == TitleSource.ACCOUNT && !item.isCorrected)
                found = lookUpAtProvider(context, item) ?: found
            if (found.first.tmdbId == 0L)
                found = lookUpInWiki(item, found)
            val (info, details) = found
            // keep showing the old rating until there is a new one
            val old = store[item]?.takeIf { it.imdbId == info.imdbId }
            store.save(item, if (old == null) info else
                info.copy(rating = old.rating, votes = old.votes, rated = old.rated), details)
        } catch (e: TmdbKeyException) {
            keyRefused = true
            throw e
        }
    }

    private fun takeNext(): XtreamItem? = synchronized(this) {
        if (errors >= MAX_ERRORS || keyRefused)
            queue.clear()
        val key = queue.keys.firstOrNull() ?: return null
        current += key
        queue.remove(key)
    }

    private fun waitWhilePaused() {
        while (paused)
            Thread.sleep(500)
    }

    private fun work(context: Context, store: TitleStore) {
        while (true) {
            waitWhilePaused()
            val item = takeNext()
            if (item == null) {
                // The last one stays to get the ratings. More titles may arrive in the meantime.
                val isLast = synchronized(this) {
                    if (working > 1) {
                        working--
                        return
                    }
                    true
                }
                if (isLast && needsRatings(context, store))
                    updateRatings(context, store)
                synchronized(this) {
                    if (queue.isEmpty()) {
                        working = 0
                        return
                    }
                }
                continue
            }
            try {
                lookUp(context, store, item)
                synchronized(this) { errors = 0 }
            } catch (e: IOException) {
                // tried again when the list is opened the next time
                Log.w(TAG, "Failed to look up a title: ${e.javaClass.simpleName}")
                hasFailed = true
                synchronized(this) { errors++ }
            } catch (e: SQLException) {
                // no space left
                Log.w(TAG, "Failed to save a title", e)
                synchronized(this) { errors++ }
            } finally {
                synchronized(this) { current -= item.key }
            }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("titles", Context.MODE_PRIVATE)

    private fun needsRatings(context: Context, store: TitleStore): Boolean {
        val age = System.currentTimeMillis() - prefs(context).getLong("ratings_time", 0)
        return if (store.hasUnrated()) true else age > RATINGS_AFTER && store.getImdbIds().isNotEmpty()
    }

    private fun updateRatings(context: Context, store: TitleStore) {
        try {
            val ids = store.getImdbIds()
            store.saveRatings(ids, ImdbRatings.load(ids, ::waitWhilePaused))
            prefs(context).edit { putLong("ratings_time", System.currentTimeMillis()) }
        } catch (e: IOException) {
            Log.w(TAG, "Failed to get ratings: ${e.javaClass.simpleName}")
        } catch (e: SQLException) {
            Log.w(TAG, "Failed to save ratings", e)
        }
    }
}
