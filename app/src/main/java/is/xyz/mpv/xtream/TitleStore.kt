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
    SQLiteOpenHelper(context, "titles.db", null, 4) {
    private val infos = ConcurrentHashMap<String, TitleInfo>()
    private var loaded = false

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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // since version 2, and with Wikipedia since version 4, more titles are recognized,
        // so the unknown ones are looked up again
        if (oldVersion < 4)
            db.execSQL("DELETE FROM titles WHERE tmdb = 0")
        // in version 3 there are pictures
        if (oldVersion < 3)
            db.execSQL("ALTER TABLE titles ADD COLUMN backdrop TEXT")
    }

    /** Has to be called once before [get], not on the UI thread. */
    @Synchronized
    fun load() {
        if (loaded)
            return
        readableDatabase.rawQuery("SELECT key, tmdb, imdb, words, year, genres, poster, rating, " +
                "votes, checked, rated FROM titles", null).use {
            while (it.moveToNext()) {
                val genres = it.getString(5).split(',')
                infos[it.getString(0)] = TitleInfo(it.getLong(1), it.getString(2), it.getString(3),
                    it.getInt(4), Genre.entries.filter { g -> g.name in genres }.toSet(),
                    it.getString(6), it.getFloat(7), it.getInt(8), it.getLong(9), it.getInt(10) != 0)
            }
        }
        loaded = true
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
        @Volatile
        private var instance: TitleStore? = null

        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: TitleStore(context.applicationContext).also { instance = it }
        }
    }
}
