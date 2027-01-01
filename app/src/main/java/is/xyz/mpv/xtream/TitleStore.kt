package `is`.xyz.mpv.xtream

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import java.util.concurrent.ConcurrentHashMap

/**
 * What the lists need to know about a title
 * @param tmdbId 0 if nobody knows it, [WikiClient.TMDB_ID] if only Wikipedia does
 * @param words all of its names, see [TitleName.toWords]
 * @param rating from IMDb, 0 if unknown
 * @param checked when this was requested, in ms
 * @param rated whether the rating was looked up
 */
data class TitleInfo(val tmdbId: Long, val imdbId: String, val words: String, val year: Int,
    val genres: Set<Genre>, val poster: String, val rating: Float, val votes: Int,
    val checked: Long, val rated: Boolean)

/**
 * What is only shown on the page of a title. Any text can be empty.
 * @param backdrop path of a wide picture, null if it wasn't asked for yet
 */
data class TitleDetails(val originalName: String, val plot: String, val director: String,
    val cast: String, val minutes: Int, val backdrop: String?)

/**
 * Saves information about movies and series. It is independent of the account, and there is
 * nothing in here that isn't public.
 */
class TitleStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "titles.db", null, 5) {
    private val infos = ConcurrentHashMap<String, TitleInfo>()
    private val episodes = ConcurrentHashMap<Long, EpisodeState>()
    /** Not this object, which is also needed to open the database */
    private val loadLock = Any()
    @Volatile
    private var loaded = false

    /**
     * @param checked when the names of the episodes were requested, in ms
     * @param isOngoing whether there may be new ones
     */
    private class EpisodeState(val checked: Long, val isOngoing: Boolean)

    /** Increases when something new is known */
    @Volatile
    var version = 0
        private set

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE titles (key TEXT PRIMARY KEY, tmdb INTEGER, imdb TEXT, words TEXT, " +
                "year INTEGER, genres TEXT, poster TEXT, rating REAL, votes INTEGER, checked INTEGER, " +
                "rated INTEGER, original TEXT, plot TEXT, director TEXT, cast_ TEXT, minutes INTEGER, backdrop TEXT)")
        createEpisodes(db)
    }

    private fun createEpisodes(db: SQLiteDatabase) = db.execSQL("CREATE TABLE episodes " +
            "(tmdb INTEGER PRIMARY KEY, checked INTEGER, ongoing INTEGER, names TEXT)")

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // since version 2, and with Wikipedia since version 4, more titles are recognized,
        // so the unknown ones are looked up again
        if (oldVersion < 4)
            db.execSQL("DELETE FROM titles WHERE tmdb = 0")
        // in version 3 there are pictures
        if (oldVersion < 3)
            db.execSQL("ALTER TABLE titles ADD COLUMN backdrop TEXT")
        if (oldVersion < 5)
            createEpisodes(db)
    }

    /** Has to be called once before [get], not on the UI thread. */
    fun load(): Unit = synchronized(loadLock) {
        if (loaded)
            return
        readInfos("", null)
        readableDatabase.rawQuery("SELECT tmdb, checked, ongoing FROM episodes", null).use {
            while (it.moveToNext())
                episodes[it.getLong(0)] = EpisodeState(it.getLong(1), it.getInt(2) != 0)
        }
        loaded = true
    }

    /**
     * Enough for [get] with just these titles. Takes no time, while [load] can need several seconds on a TV.
     * Not for the UI thread.
     */
    fun load(items: List<XtreamItem>) {
        if (loaded)
            return
        for (keys in items.map { it.key }.distinct().filterNot(infos::containsKey).chunked(MAX_KEYS))
            readInfos("WHERE key IN (${keys.joinToString(",") { "?" }})", keys.toTypedArray())
    }

    private fun readInfos(where: String, args: Array<String>?) {
        readableDatabase.rawQuery("SELECT key, tmdb, imdb, words, year, genres, poster, rating, " +
                "votes, checked, rated FROM titles $where", args).use {
            while (it.moveToNext()) {
                val genres = it.getString(5).split(',')
                // what is there already may have been saved after this was read
                infos.putIfAbsent(it.getString(0), TitleInfo(it.getLong(1), it.getString(2), it.getString(3),
                    it.getInt(4), Genre.entries.filter { g -> g.name in genres }.toSet(),
                    it.getString(6), it.getFloat(7), it.getInt(8), it.getLong(9), it.getInt(10) != 0))
            }
        }
    }

    operator fun get(item: XtreamItem): TitleInfo? = infos[item.key]

    fun getDetails(item: XtreamItem): TitleDetails? =
        readableDatabase.rawQuery("SELECT original, plot, director, cast_, minutes, backdrop FROM titles " +
                "WHERE key = ? AND tmdb != 0", arrayOf(item.key)).use {
            if (!it.moveToFirst())
                return null
            TitleDetails(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getInt(4),
                it.getString(5))
        }

    fun save(item: XtreamItem, info: TitleInfo, details: TitleDetails) {
        val values = ContentValues().apply {
            put("key", item.key)
            put("tmdb", info.tmdbId)
            put("imdb", info.imdbId)
            put("words", info.words)
            put("year", info.year)
            put("genres", info.genres.joinToString(",") { it.name })
            put("poster", info.poster)
            put("rating", info.rating)
            put("votes", info.votes)
            put("checked", info.checked)
            put("rated", info.rated)
            put("original", details.originalName)
            put("plot", details.plot)
            put("director", details.director)
            put("cast_", details.cast)
            put("minutes", details.minutes)
            put("backdrop", details.backdrop)
        }
        writableDatabase.insertWithOnConflict("titles", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        infos[item.key] = info
        synchronized(infos) { version++ }
    }

    fun saveBackdrop(item: XtreamItem, path: String) {
        val values = ContentValues().apply { put("backdrop", path) }
        writableDatabase.update("titles", values, "key = ?", arrayOf(item.key))
    }

    /**
     * @param id of a series at TMDB
     * @return whether the names of its episodes have to be requested
     */
    fun needsEpisodeNames(id: Long, ongoingAfter: Long, endedAfter: Long): Boolean {
        val state = episodes[id] ?: return true
        return System.currentTimeMillis() - state.checked > (if (state.isOngoing) ongoingAfter else endedAfter)
    }

    /** @return null if they weren't requested yet */
    fun getEpisodeNames(id: Long): EpisodeNames? =
        readableDatabase.rawQuery("SELECT names FROM episodes WHERE tmdb = ?", arrayOf(id.toString())).use {
            if (it.moveToFirst()) EpisodeNames.parse(it.getString(0)) else null
        }

    fun saveEpisodeNames(id: Long, names: EpisodeNames, isOngoing: Boolean) {
        val state = EpisodeState(System.currentTimeMillis(), isOngoing)
        val values = ContentValues().apply {
            put("tmdb", id)
            put("checked", state.checked)
            put("ongoing", isOngoing)
            put("names", names.toString())
        }
        writableDatabase.insertWithOnConflict("episodes", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        episodes[id] = state
    }

    /** IDs of all titles that can have a rating */
    fun getImdbIds() = infos.values.mapNotNull { it.imdbId.ifEmpty { null } }.toSet()

    fun hasUnrated() = infos.values.any { !it.rated && it.imdbId.isNotEmpty() }

    /**
     * @param looked IDs for which ratings were looked up
     * @param ratings what was found: average and number of votes
     */
    fun saveRatings(looked: Set<String>, ratings: Map<String, Pair<Float, Int>>) {
        writableDatabase.transaction {
            for ((key, info) in infos) {
                if (info.imdbId !in looked)
                    continue
                val (rating, votes) = ratings[info.imdbId] ?: (0f to 0)
                val values = ContentValues().apply {
                    put("rating", rating)
                    put("votes", votes)
                    put("rated", true)
                }
                update("titles", values, "key = ?", arrayOf(key))
                infos[key] = info.copy(rating = rating, votes = votes, rated = true)
            }
        }
        synchronized(infos) { version++ }
    }

    companion object {
        /** SQLite can't have more than 999 in a query */
        private const val MAX_KEYS = 500

        @Volatile
        private var instance: TitleStore? = null

        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: TitleStore(context.applicationContext).also { instance = it }
        }
    }
}
