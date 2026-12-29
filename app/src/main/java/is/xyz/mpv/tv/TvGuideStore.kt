package `is`.xyz.mpv.tv

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamClient
import java.io.File
import java.io.IOException
import java.net.URL
import kotlin.math.abs

/** Downloads TV guides and saves the part of them that is needed. Not for the UI thread. */
class TvGuideStore private constructor(context: Context) :
    // big, and can be downloaded again, so it doesn't belong into backups
    SQLiteOpenHelper(context, File(context.noBackupFilesDir, "tv_guide.db").path, null, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        // the old guide can be read while a new one is written
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE programmes (list TEXT, source TEXT, start INTEGER, stop INTEGER, " +
                "title TEXT, description TEXT)")
        db.execSQL("CREATE INDEX programmes_index ON programmes (list, source, start)")
        db.execSQL("CREATE TABLE channels (list TEXT, channel TEXT, source TEXT, PRIMARY KEY (list, channel))")
        db.execSQL("CREATE TABLE guides (list TEXT PRIMARY KEY, time INTEGER, signature INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    /** When a download of this list was last tried, and for what */
    private val tried = mutableMapOf<String, Pair<Long, Int>>()

    /**
     * @param from nothing that starts earlier is returned
     * @return sorted and without overlaps, empty if nothing is known
     */
    fun getProgrammes(list: TvList, channel: TvChannel, from: Long): List<TvProgramme> {
        val found = mutableListOf<TvProgramme>()
        try {
            readableDatabase.rawQuery("SELECT start, stop, title, description FROM programmes " +
                    "WHERE list = ?1 AND source = " +
                    "(SELECT source FROM channels WHERE list = ?1 AND channel = ?2) " +
                    // numbers can only be passed as text
                    "AND start >= CAST(?3 AS INTEGER) ORDER BY start",
                arrayOf(list.id, channel.key, from.toString())).use {
                while (it.moveToNext())
                    found.add(TvProgramme(it.getLong(0), it.getLong(1), it.getString(2), it.getString(3)))
            }
        } catch (e: SQLiteException) {
            Log.w(TAG, "Failed to read the TV guide", e)
        }
        return cleanUp(found)
    }

    /**
     * Downloads the guide if the saved one is too old or was made for other channels.
     * @param force do it in any case
     * @return whether there is something new
     */
    @Synchronized
    fun refresh(context: Context, list: TvList, playlist: TvPlaylist, force: Boolean): Boolean {
        val addresses = getAddresses(context, list, playlist)
        val signature = (addresses.map { it.hashCode() } +
                playlist.channels.map { 31 * it.key.hashCode() + it.guideId.hashCode() + (it.archive?.days ?: 0) }).hashCode()
        val now = System.currentTimeMillis()
        if (!force) {
            if (isUpToDate(list, signature, now))
                return false
            // don't bother the server each time the user comes by
            val last = tried[list.id]
            if (last != null && last.second == signature && abs(now - last.first) < RETRY_INTERVAL)
                return false
        }
        tried[list.id] = now to signature

        val parser = XmltvParser(playlist.channels, now + KEEP_AFTER) {
            minOf(now - KEEP_BEFORE, it.archive?.getStart(now) ?: now)
        }
        val db = try {
            writableDatabase.also { it.beginTransactionNonExclusive() }
        } catch (e: SQLiteException) {
            Log.w(TAG, "Failed to open the TV guide", e)
            return false
        }
        try {
            delete(db, list.id)
            var count = 0
            val insert = db.compileStatement("INSERT INTO programmes VALUES (?, ?, ?, ?, ?, ?)")
            val output = object : XmltvParser.Output {
                override fun add(source: String, start: Long, end: Long, title: String, description: String) {
                    insert.bindString(1, list.id)
                    insert.bindString(2, source)
                    insert.bindLong(3, start)
                    insert.bindLong(4, end)
                    insert.bindString(5, title)
                    insert.bindString(6, description)
                    insert.executeInsert()
                    count++
                }
            }
            var isComplete = true
            for (address in addresses) {
                try {
                    XtreamClient.openAddress(URL(address)) { parser.parse(it, output) }
                } catch (e: IOException) {
                    // the message can contain the address, and that the credentials
                    Log.w(TAG, "Failed to load a TV guide: ${e.javaClass.simpleName}")
                    isComplete = false
                }
            }
            insert.close()
            // keep what there was, unless it is for other channels
            if (count == 0)
                return false

            val mapping = db.compileStatement("INSERT OR REPLACE INTO channels VALUES (?, ?, ?)")
            for (channel in playlist.channels) {
                val source = parser.getSource(channel) ?: continue
                mapping.bindString(1, list.id)
                mapping.bindString(2, channel.key)
                mapping.bindString(3, source)
                mapping.executeInsert()
            }
            mapping.close()
            // try again earlier if only a part of it has arrived
            val time = if (isComplete) now else now - MAX_AGE + RETRY_INTERVAL
            db.execSQL("INSERT INTO guides VALUES (?, ?, ?)", arrayOf<Any>(list.id, time, signature))
            db.setTransactionSuccessful()
        } catch (e: SQLiteException) {
            // e.g. no space left
            Log.w(TAG, "Failed to save the TV guide", e)
            return false
        } finally {
            db.endTransaction()
        }
        return true
    }

    private fun isUpToDate(list: TvList, signature: Int, now: Long): Boolean = try {
        readableDatabase.rawQuery("SELECT time, signature FROM guides WHERE list = ?", arrayOf(list.id)).use {
            it.moveToFirst() && it.getInt(1) == signature && abs(now - it.getLong(0)) < MAX_AGE
        }
    } catch (_: SQLiteException) {
        false
    }

    private fun getAddresses(context: Context, list: TvList, playlist: TvPlaylist): List<String> = when {
        list.guideAddress.isNotEmpty() -> listOf(list.guideAddress)
        list.type == TvListType.XTREAM ->
            XtreamAccountStore.load(context)?.let { listOf(XtreamClient.getGuideAddress(it)) }.orEmpty()
        else -> playlist.guideAddresses
    }

    @Synchronized
    fun remove(list: TvList) {
        tried.remove(list.id)
        try {
            delete(writableDatabase, list.id)
        } catch (e: SQLiteException) {
            Log.w(TAG, "Failed to delete a TV guide", e)
        }
    }

    private fun delete(db: SQLiteDatabase, id: String) {
        for (table in arrayOf("programmes", "channels", "guides"))
            db.delete(table, "list = ?", arrayOf(id))
    }

    companion object {
        private const val TAG = "mpv"
        private const val HOUR = 3600_000L
        private const val MAX_AGE = 12 * HOUR
        private const val RETRY_INTERVAL = HOUR / 2
        // how long something without an end can take
        private const val MAX_GUESS = 6 * HOUR
        private const val KEEP_BEFORE = 6 * HOUR
        private const val KEEP_AFTER = 72 * HOUR

        private var instance: TvGuideStore? = null

        @Synchronized
        fun get(context: Context) = instance ?: TvGuideStore(context.applicationContext).also { instance = it }

        /** @param list sorted by start */
        fun cleanUp(list: List<TvProgramme>): List<TvProgramme> {
            val out = mutableListOf<TvProgramme>()
            for ((i, programme) in list.withIndex()) {
                // several guides can have the same channel
                val next = list.getOrNull(i + 1)?.start ?: Long.MAX_VALUE
                if (next == programme.start)
                    continue
                val end = when {
                    programme.end > programme.start -> minOf(programme.end, next)
                    next - programme.start < MAX_GUESS -> next
                    else -> programme.start + HOUR
                }
                out.add(if (end == programme.end) programme else programme.copy(end = end))
            }
            return out
        }
    }
}
