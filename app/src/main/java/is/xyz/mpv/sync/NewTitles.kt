package `is`.xyz.mpv.sync

import android.content.Context
import android.database.SQLException
import android.os.SystemClock
import android.util.Log
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLibrary
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gets covers and everything else about titles that were added on another device or by the provider,
 * without the user having to open the section in which they are. What is known already isn't requested again.
 */
object NewTitles {
    private const val TAG = "mpv"
    /** How often the titles of the account are checked, there can be many thousands */
    private const val ACCOUNT_AFTER = 3600_000L
    /** How long the first run waits in ms, so that the screen is there before */
    private const val START_DELAY = 3000L

    /**
     * @param status whether other devices could be asked
     * @param added how many titles weren't here before
     * @param missing those of which nothing was known, they are being looked up now
     */
    class Result(val status: ProgressSync.Status, val added: Int, val missing: List<XtreamItem>)

    private val executor: ExecutorService = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) {
        // Not with a low priority: others wait for the lists while this loads them, and Android hardly
        // gives any time to such threads. Looking up the titles is done by those of TitleIndexer.
        Thread(it, "new titles")
    }
    /** Only used by the executor */
    private var wasStarted = false
    private val isWaiting = AtomicBoolean()

    /** When the account was checked, null if it wasn't since the app was started */
    @Volatile
    private var accountTime: Long? = null

    /** Looks for new titles in the background. Can be called at any time. */
    fun start(context: Context) {
        if (!isWaiting.compareAndSet(false, true))
            return
        val appContext = context.applicationContext
        executor.execute {
            if (!wasStarted) {
                wasStarted = true
                Thread.sleep(START_DELAY)
            }
            // what is added from now on needs another run
            isWaiting.set(false)
            try {
                TitleStore.get(appContext).load()
                // starting it again forgets this
                val hasFailed = TitleIndexer.hasFailed
                for (source in TitleSource.entries.filter { it.site != null })
                    TitleIndexer.start(appContext, loadItems(appContext, source))
                // it takes longer, the others shouldn't have to wait for it
                if (hasFailed || accountTime?.let { SystemClock.elapsedRealtime() - it < ACCOUNT_AFTER } != true)
                    TitleIndexer.start(appContext, loadItems(appContext, TitleSource.ACCOUNT, true))
            } catch (e: SQLException) {
                Log.w(TAG, "Failed to look for new titles", e)
            }
        }
    }

    /** Asks other devices and the provider right now. Blocks, but not until everything is known about the new ones. */
    fun refresh(context: Context): Result {
        val store = TitleStore.get(context)
        store.load()
        val before = TitleSource.entries.flatMap { loadItems(context, it) }.mapTo(HashSet()) { it.kind to it.id }
        val status = ProgressSync.run(context)
        val items = TitleSource.entries.flatMap { loadItems(context, it, true) }.distinctBy { it.kind to it.id }
        val missing = items.filter { store[it] == null }.distinctBy { it.key }
        TitleIndexer.start(context, missing, isUrgent = true)
        return Result(status, items.count { (it.kind to it.id) !in before }, missing)
    }

    /** @param askProvider whether lists of the account that are out of date are requested again */
    private fun loadItems(context: Context, source: TitleSource, askProvider: Boolean = false): List<XtreamItem> {
        var isComplete = true
        val items = XtreamKind.entries.flatMap { kind ->
            try {
                val library = XtreamLibrary.load(context, source, kind)
                if (askProvider && library.isOutdated) {
                    try {
                        XtreamLibrary.load(context, source, kind, refresh = true)
                    } catch (_: IOException) {
                        isComplete = false
                        library
                    }.items
                } else {
                    library.items
                }
            } catch (e: IOException) {
                // no connection, or there is no account
                Log.w(TAG, "Failed to load titles: ${e.javaClass.simpleName}")
                isComplete = false
                emptyList()
            }
        }
        if (source == TitleSource.ACCOUNT && askProvider && isComplete)
            accountTime = SystemClock.elapsedRealtime()
        return items
    }
}
