package `is`.xyz.mpv.sync

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.XtreamAccountStore
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Keeps what was watched, and the rest of [SyncData], the same on all devices where the user has signed in.
 *
 * The last state that this device and the server had in common is remembered. What differs from it was
 * changed here, so nothing needs to be told about changes. If both sides have changed the same thing,
 * the later one stays.
 */
object ProgressSync {
    enum class Status { SIGNED_OUT, OK, OFFLINE, EXPIRED }

    private const val TAG = "mpv"
    private const val PREFS_NAME = "sync"
    private const val BASE_NAME = "sync_base"
    /** In [BASE_NAME], together with the items because they belong together */
    private const val CURSOR = "cursor"
    private const val FORMAT = "format"
    // changes on the server that are made at the same time could become visible in another order
    private const val OVERLAP = 10_000L
    private const val BATCH = 400
    private const val PICTURES_PER_BATCH = 10

    /** Seconds until a change is sent */
    private const val DELAY_PLAYING = 60L
    private const val DELAY_CHANGED = 2L
    private const val DELAY_OPEN = 120L

    private val SIGNED_OUT_REASONS = setOf("TOKEN_EXPIRED", "USER_DISABLED", "USER_NOT_FOUND", "INVALID_REFRESH_TOKEN")

    private val secrets = SecretStore(PREFS_NAME)
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "sync") }
    private val handler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    private var pending: ScheduledFuture<*>? = null
    private var pendingTime = 0L
    @Volatile
    private var isOpen = false
    /** Guarded by this */
    private var session: SyncClient.Session? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun base(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(BASE_NAME, Context.MODE_PRIVATE)

    // State

    fun isSignedIn(context: Context) = SyncClient.isAvailable && prefs(context).contains("token")

    /** Who has signed in, or was the last one who did */
    fun getLogin(context: Context) = prefs(context).getString("login", "")!!

    /** When everything was the same the last time, 0 if never */
    fun getLastTime(context: Context) = prefs(context).getLong("time", 0)

    /** Called on the UI thread if something from another device was saved here */
    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    // When to do it

    /** The position of a video has changed, which happens all the time */
    fun onPlaying(context: Context) = schedule(context, DELAY_PLAYING)

    /** The user has changed something */
    fun onChanged(context: Context) = schedule(context, DELAY_CHANGED)

    /** A video was paused or closed */
    fun onStopped(context: Context) = schedule(context, 0)

    /** While the main screen is open it regularly asks for news from other devices. */
    fun setOpen(context: Context, open: Boolean) {
        isOpen = open
        if (open)
            schedule(context, 0)
    }

    private fun schedule(context: Context, delay: Long) {
        if (!isSignedIn(context))
            return
        val appContext = context.applicationContext
        synchronized(executor) {
            val time = System.nanoTime() + TimeUnit.SECONDS.toNanos(delay)
            if (pending?.isDone == false && pendingTime - time <= 0)
                return
            pending?.cancel(false)
            pendingTime = time
            pending = executor.schedule({ runScheduled(appContext) }, delay, TimeUnit.SECONDS)
        }
    }

    private fun runScheduled(context: Context) {
        // what is changed from now on needs another run
        synchronized(executor) { pending = null }
        try {
            // there is a connection again
            if (run(context) == Status.OK && isOpen && TitleIndexer.hasFailed)
                NewTitles.start(context)
        } catch (e: RuntimeException) {
            Log.e(TAG, "sync failed", e)
        }
        if (isOpen)
            schedule(context, DELAY_OPEN)
    }

    // Accounts, all of these are blocking

    /**
     * @param isNew whether to create the account
     * @return the session for [start]
     */
    fun signIn(login: String, password: String, isNew: Boolean) =
        if (isNew) SyncClient.signUp(login, password) else SyncClient.signIn(login, password)

    /** Whether what was watched on this device belongs to another account */
    fun isOtherUser(context: Context, session: SyncClient.Session) =
        prefs(context).getString("uid", session.uid) != session.uid

    /**
     * @param keep whether what was watched here is added to the account, if [isOtherUser]
     */
    @Synchronized
    fun start(context: Context, login: String, session: SyncClient.Session, keep: Boolean): Status {
        if (isOtherUser(context, session)) {
            if (!keep)
                SyncData.clear(context)
            forgetBase(context)
        }
        this.session = session
        prefs(context).edit(true) {
            putString("login", login)
            putString("uid", session.uid)
            putString("token", secrets.encrypt(session.refreshToken))
            remove("time")
        }
        return run(context)
    }

    /** What was watched stays here, and it's still known whose it is. */
    @Synchronized
    fun signOut(context: Context) {
        run(context)
        session = null
        prefs(context).edit(true) { remove("token") }
    }

    /**
     * Has to be called around anything that replaces the settings. What is there afterwards is then
     * compared with the server, instead of being taken for changes by the user.
     */
    @Synchronized
    fun <T> whileReplacing(context: Context, block: () -> T): T {
        forgetBase(context)
        return block()
    }

    private fun forgetBase(context: Context) = base(context).edit(true) { clear() }

    // The work itself

    /** Blocks. */
    @Synchronized
    fun run(context: Context): Status {
        if (!isSignedIn(context))
            return Status.SIGNED_OUT
        try {
            try {
                exchange(context, getSession(context))
            } catch (e: SyncException) {
                if (e.status != 401)
                    throw e
                session = null
                exchange(context, getSession(context))
            }
            prefs(context).edit { putLong("time", System.currentTimeMillis()) }
            return Status.OK
        } catch (e: SyncException) {
            Log.w(TAG, "sync refused: ${e.status} ${e.reason}")
            if (e.reason !in SIGNED_OUT_REASONS)
                return Status.OFFLINE
            session = null
            prefs(context).edit { remove("token") }
            return Status.EXPIRED
        } catch (e: IOException) {
            // the message could have the address
            Log.w(TAG, "sync failed: ${e.javaClass.simpleName}")
            return Status.OFFLINE
        }
    }

    private fun getSession(context: Context): SyncClient.Session {
        session?.takeIf { it.expires > System.currentTimeMillis() }?.let { return it }
        val token = prefs(context).getString("token", null)?.let { secrets.decrypt(it) }
            ?: throw SyncException(0, "INVALID_REFRESH_TOKEN")
        val new = SyncClient.refresh(token)
        if (new.refreshToken != token)
            prefs(context).edit { putString("token", secrets.encrypt(new.refreshToken)) }
        session = new
        return new
    }

    private fun exchange(context: Context, session: SyncClient.Session) {
        val base = base(context)
        val cursor = if (base.getInt(FORMAT, 0) == SyncData.FORMAT) base.getLong(CURSOR, 0) else 0
        val remote = SyncClient.load(session, (cursor - OVERLAP).coerceAtLeast(0))
            .filter { SyncData.isKnown(it.key, it.value) }

        val known = HashMap<String, String>()
        for ((key, value) in base.all)
            (value as? String)?.let { known[key] = it }
        // these are read from what is known already, as if they were new
        val needed = SyncData.findNeeded(context, known + remote.associate { it.key to it.value })
            .mapNotNull { key -> known.remove(key)?.let { key to it } }.toMap()
        val news = needed + remote.associate { it.key to it.value }

        // nothing may be saved by others between comparing and replacing it
        val local = synchronized(WatchProgress) {
            synchronized(XtreamAccountStore) {
                val items = SyncData.load(context)
                val accepted = HashMap<String, String>()
                for ((key, value) in news) {
                    val old = known[key]
                    if (SyncData.toBase(key, value) == old)
                        continue
                    val mine = items[key] ?: SyncData.getRemoved(key, items)
                    if (mine != value && !isNewer(key, mine, old, value))
                        accepted[key] = value
                }
                if (accepted.isNotEmpty())
                    SyncData.save(context, accepted)
                news.forEach { (key, value) -> known[key] = SyncData.toBase(key, value) }
                if (accepted.isNotEmpty())
                    handler.post { listeners.forEach { it() } }
                items + accepted
            }
        }
        // needed even if sending fails now, or what was accepted would look like changes from here
        base.edit {
            remote.forEach { putString(it.key, SyncData.toBase(it.key, it.value)) }
            putInt(FORMAT, SyncData.FORMAT)
            putLong(CURSOR, maxOf(cursor, remote.maxOfOrNull { it.changed } ?: 0))
        }

        val changed = local.filterTo(HashMap()) { (key, value) -> known[key] != SyncData.toBase(key, value) }
        for ((key, value) in known) {
            val removed = SyncData.getRemoved(key, local) ?: continue
            if (key !in local && value != removed)
                changed[key] = removed
        }
        val (together, others) = changed.toList().partition { SyncData.belongsTogether(it.first) }
        val (pictures, small) = others.partition { SyncData.isPicture(it.first) }
        // the pictures are last, they can take long
        for (batch in small.chunked(BATCH) + listOf(together).filter { it.isNotEmpty() } +
                pictures.chunked(PICTURES_PER_BATCH)) {
            SyncClient.save(session, batch.associateBy { getId(it.first) })
            base.edit { batch.forEach { (key, value) -> putString(key, SyncData.toBase(key, value)) } }
        }
        if (remote.isNotEmpty() || changed.isNotEmpty())
            Log.v(TAG, "sync: ${changed.size} sent, ${remote.size} read")
    }

    /**
     * Whether what is here should replace what another device has saved
     * @param old what both had before
     */
    private fun isNewer(key: String, mine: String?, old: String?, other: String): Boolean {
        if (mine == null || SyncData.toBase(key, mine) == old)
            return false
        // It's unknown when something was removed. Then it's safer to keep what the other device has.
        val time = SyncData.getTime(mine)
        return time > SyncData.getTime(old) && time > SyncData.getTime(other)
    }

    /** Names on the server can't have all characters. */
    private fun getId(key: String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }
}
