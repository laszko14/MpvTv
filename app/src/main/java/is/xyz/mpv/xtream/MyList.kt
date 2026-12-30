package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Movies and series the user has put on their list, the last added one first.
 * Everything about them is saved, so they stay available if their folder isn't chosen anymore.
 */
object MyList {
    // read for every cover that is shown
    private val cache = mutableMapOf<String, List<XtreamItem>>()

    /** Titles that the current account is known to have */
    fun list(context: Context, source: TitleSource, kind: XtreamKind) =
        load(context, source, kind).filter { it.id.isNotEmpty() }

    fun contains(context: Context, item: XtreamItem) = load(context, item.source, item.kind).any { it.id == item.id }

    @Synchronized
    fun set(context: Context, item: XtreamItem, listed: Boolean) {
        val others = load(context, item.source, item.kind).filter { it.id != item.id }
        save(context, item.source, item.kind, if (listed) listOf(item) + others else others)
        val times = loadTimes(context)
        if (listed) times.put(item.id, System.currentTimeMillis()) else times.remove(item.id)
        prefs(context).edit { putString("times", times.toString()) }
    }

    /**
     * Puts titles from several lists in one order, the last added one first.
     * Those added before 0.28 have no time, they come last in the order in which they're given.
     */
    fun sortByTime(context: Context, items: List<XtreamItem>): List<XtreamItem> {
        val times = loadTimes(context)
        return items.sortedByDescending { times.optLong(it.id) }
    }

    private fun loadTimes(context: Context) = try {
        JSONObject(prefs(context).getString("times", null) ?: "{}")
    } catch (_: JSONException) {
        JSONObject()
    }

    /** To be called when the account changes. Its IDs mean something else to another provider. */
    @Synchronized
    fun forgetIds(context: Context) {
        for (kind in XtreamKind.entries)
            save(context, TitleSource.ACCOUNT, kind,
                load(context, TitleSource.ACCOUNT, kind).map { it.copy(id = "") })
    }

    /** Finds titles from another account by their names. */
    @Synchronized
    fun findIds(context: Context, kind: XtreamKind, available: List<XtreamItem>) {
        val old = load(context, TitleSource.ACCOUNT, kind)
        if (old.none { it.id.isEmpty() })
            return
        val byName = available.groupBy { TitleName.normalize(it.name) }
        val new = old.map { item ->
            if (item.id.isNotEmpty())
                return@map item
            val found = byName[TitleName.normalize(item.name)].orEmpty()
            found.find { it.year == item.year } ?: found.find { it.year == 0 || item.year == 0 } ?: item
        }
        if (new != old)
            save(context, TitleSource.ACCOUNT, kind, new)
    }

    /** To be called when what is saved was replaced. */
    @Synchronized
    fun reload() = cache.clear()

    @Synchronized
    private fun load(context: Context, source: TitleSource, kind: XtreamKind) = cache.getOrPut(getKey(source, kind)) {
        val text = prefs(context).getString(getKey(source, kind), null) ?: return@getOrPut emptyList()
        try {
            val array = JSONArray(text)
            List(array.length()) {
                with (array.getJSONObject(it)) {
                    XtreamItem(kind, getString("id"), getString("name"),
                        optString("cover").ifEmpty { null }, getString("extension"), getInt("year"),
                        getLong("added"), getString("genres"), getLong("tmdb"), optString("other"))
                }
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    private fun save(context: Context, source: TitleSource, kind: XtreamKind, items: List<XtreamItem>) {
        val array = JSONArray()
        for (item in items) {
            array.put(JSONObject().put("id", item.id).put("name", item.name)
                .put("cover", item.cover.orEmpty()).put("extension", item.extension)
                .put("year", item.year).put("added", item.added).put("genres", item.genres)
                .put("tmdb", item.tmdbId).put("other", item.otherName))
        }
        prefs(context).edit { putString(getKey(source, kind), array.toString()) }
        cache[getKey(source, kind)] = items
    }

    private fun getKey(source: TitleSource, kind: XtreamKind) =
        if (source == TitleSource.ACCOUNT) kind.name else "${source}_$kind"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("my_list", Context.MODE_PRIVATE)
}
