package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.sync.ProgressSync
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Movies and series in the favorites (up to 0.48 also a tab called My List), the last added one first.
 * Everything about them is saved, so they stay available if their folder isn't chosen anymore.
 * Names from the user aren't part of it, see [XtreamLibrary.loadMyList].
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
        save(context, item.source, item.kind, if (listed) listOf(item.original) + others else others)
        setTimes(context, mapOf(getTimeKey(item) to (listed to System.currentTimeMillis())))
        ProgressSync.onChanged(context)
    }

    /** @param changes whether a title is on the list now, and since when it is or isn't */
    private fun setTimes(context: Context, changes: Map<String, Pair<Boolean, Long>>) {
        val times = loadTimes(context)
        val removed = loadTimes(context, REMOVED)
        for ((key, change) in changes) {
            val (listed, time) = change
            (if (listed) times else removed).put(key, time)
            (if (listed) removed else times).remove(key)
        }
        prefs(context).edit {
            putString(TIMES, times.toString())
            putString(REMOVED, removed.toString())
        }
    }

    /**
     * Puts titles from several lists in one order, the last added one first.
     * Those added before 0.28 have no time, they come last in the order in which they're given.
     */
    fun sortByTime(context: Context, items: List<XtreamItem>): List<XtreamItem> {
        val times = loadTimes(context)
        return items.sortedByDescending { getTime(times, it) }
    }

    private const val TIMES = "times"
    /** When titles were taken off the list, other devices have to know */
    private const val REMOVED = "removed"

    private fun getTimeKey(item: XtreamItem) = "${getKey(item.source, item.kind)}:${item.id}"

    /** Up to version 0.36 only the ID was saved, which a movie and a series can have in common */
    private fun getTime(times: JSONObject, item: XtreamItem) =
        times.optLong(getTimeKey(item), times.optLong(item.id))

    private fun loadTimes(context: Context, name: String = TIMES) = try {
        JSONObject(prefs(context).getString(name, null) ?: "{}")
    } catch (_: JSONException) {
        JSONObject()
    }

    /** To be called when the account changes. Its IDs mean something else to another provider. */
    @Synchronized
    fun forgetIds(context: Context) {
        for (kind in XtreamKind.entries)
            save(context, TitleSource.ACCOUNT, kind,
                load(context, TitleSource.ACCOUNT, kind).map { it.copy(id = "") })
        val removed = loadTimes(context, REMOVED)
        for (key in removed.keys().asSequence().toList()) {
            if (XtreamKind.entries.any { key.startsWith(getKey(TitleSource.ACCOUNT, it) + ":") })
                removed.remove(key)
        }
        prefs(context).edit { putString(REMOVED, removed.toString()) }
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
        }.let { all ->
            // another device may have added it already
            val ids = mutableSetOf<String>()
            all.filter { it.id.isEmpty() || ids.add(it.id) }
        }
        if (new != old)
            save(context, TitleSource.ACCOUNT, kind, new)
    }

    // Synchronization

    /**
     * For [ProgressSync], by where it is and the ID: everything about a title, or "null" if it was taken
     * off the list, and when that was
     */
    @Synchronized
    fun exportAll(context: Context): Map<String, String> {
        val values = HashMap<String, String>()
        val removed = loadTimes(context, REMOVED)
        for (key in removed.keys())
            values[key] = "null;${removed.optLong(key)}"
        val times = loadTimes(context)
        // providers can put the login into any address
        val login by lazy {
            XtreamAccountStore.load(context)?.let { listOf(it.user, it.password) }.orEmpty().filter { it.isNotEmpty() }
        }
        for (source in TitleSource.entries) {
            for (kind in XtreamKind.entries) {
                for (item in list(context, source, kind)) {
                    val cover = item.cover?.takeIf { source.site != null || login.none(it::contains) }
                    values[getTimeKey(item)] = JSONArray().put(item.name).put(cover.orEmpty()).put(item.extension)
                        .put(item.year).put(item.added).put(item.genres).put(item.tmdbId).put(item.otherName)
                        .toString() + ";" + getTime(times, item)
                }
            }
        }
        return values
    }

    /** Opposite of [exportAll] for some titles, the others stay as they are */
    @Synchronized
    fun importAll(context: Context, values: Map<String, String>) {
        val changes = HashMap<String, Pair<Boolean, Long>>()
        val lists = TitleSource.entries.flatMap { source -> XtreamKind.entries.map { source to it } }
        for ((source, kind) in lists) {
            val prefix = getKey(source, kind) + ":"
            val items = load(context, source, kind).toMutableList()
            val changed = values.filterKeys { it.startsWith(prefix) && it.length > prefix.length }
            if (changed.isEmpty())
                continue
            for ((key, value) in changed) {
                val id = key.substring(prefix.length)
                val text = value.substringBeforeLast(';')
                val item = if (text == "null") null else try {
                    with (JSONArray(text)) {
                        XtreamItem(kind, id, getString(0), getString(1).ifEmpty { null }, getString(2), getInt(3),
                            getLong(4), getString(5), getLong(6), getString(7))
                    }
                } catch (_: JSONException) {
                    // not saved by this app
                    continue
                }
                // it has no ID yet if the account was changed here
                items.removeAll { it.id == id || (it.id.isEmpty() && it.key == item?.key) }
                item?.let { items.add(it) }
                changes[key] = (item != null) to (value.substringAfterLast(';').toLongOrNull() ?: 0)
            }
            val times = loadTimes(context)
            save(context, source, kind, items.sortedByDescending {
                changes[getTimeKey(it)]?.second ?: getTime(times, it)
            })
        }
        if (changes.isNotEmpty())
            setTimes(context, changes)
    }

    @Synchronized
    fun clear(context: Context) {
        prefs(context).edit {
            for (source in TitleSource.entries)
                XtreamKind.entries.forEach { remove(getKey(source, it)) }
            remove(TIMES)
            remove(REMOVED)
        }
        cache.clear()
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
