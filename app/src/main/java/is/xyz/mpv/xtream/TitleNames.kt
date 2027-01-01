package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.cda.CdaCatalog
import `is`.xyz.mpv.sync.ProgressSync
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Names that the user has given to movies and series, because those from CDA or the provider are wrong.
 * This is kept apart from the lists of titles, so updating those doesn't undo them.
 * IDs stay the same, everything else that is saved about a title belongs to them.
 */
object TitleNames {
    /**
     * @param key what [XtreamItem.key] is without the new name, for when the ID has changed
     * @param search what to look for information with
     * @param name what to show
     * @param year 0 if unknown
     */
    data class Name(val id: String, val key: String, val search: String, val name: String, val year: Int)

    fun load(context: Context, source: TitleSource, kind: XtreamKind): List<Name> {
        val text = prefs(context, source).getString(getKey(kind), null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                with (array.getJSONObject(it)) {
                    val name = getString("name")
                    // in version 0.25 there was only one name
                    Name(getString("id"), getString("key"), optString("search", name), name, getInt("year"))
                }
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    /** @param folders all titles of a kind, each as its [XtreamItem.original] */
    fun apply(folders: Map<String, List<XtreamItem>>, names: List<Name>): Map<String, List<XtreamItem>> {
        if (names.isEmpty())
            return folders
        val byId = names.associateBy { it.id }
        fun find(item: XtreamItem) = byId[item.id]?.takeIf { isSame(item, it.key) }
        val found = folders.values.flatten().mapNotNullTo(mutableSetOf()) { item -> find(item)?.id }
        val byKey = names.filter { it.id !in found }.associateBy { it.key }
        return folders.mapValues { (_, items) ->
            items.map { item ->
                val name = find(item) ?: byKey[item.key]
                if (name == null) item else rename(item, name.search, name.name, name.year)
            }
        }
    }

    /**
     * Whether an item with the same ID is also the same title. At another provider it can be another one.
     * @param key what [XtreamItem.key] was
     */
    private fun isSame(item: XtreamItem, key: String) = item.source.site != null || item.key == key

    /** @param item an [XtreamItem.original] */
    fun rename(item: XtreamItem, search: String, name: String, year: Int): XtreamItem {
        val isSearched = search == item.name && year == item.year
        val new = item.copy(name = name, year = year, searchName = if (search == name) "" else search,
            // if one of the names is wrong then so is the other, and it would be searched for
            otherName = if (search == item.name) item.otherName else "",
            // the user wants another title than the provider
            tmdbId = if (isSearched) item.tmdbId else 0)
        return if (new == item) item else new.copy(renamedFrom = item)
    }

    /** @param new made with [rename], or an [XtreamItem.original] to forget its name */
    @Synchronized
    fun save(context: Context, new: XtreamItem) {
        val original = new.original
        val source = original.source
        /** Whether a name for the same key was for a title that isn't there anymore */
        fun isGone(id: String) =
            if (source.site != null)
                CdaCatalog.load(context, source.site).getItem(original.kind, id) == null
            else
                // its folder may just not be chosen, but otherwise the name could not be forgotten
                new == original
        val others = load(context, source, original.kind).filterNot {
            it.id == original.id || (it.key == original.key && isGone(it.id))
        }
        val names = if (new == original) others else
            others + Name(original.id, original.key, new.searchName.ifEmpty { new.name }, new.name, new.year)
        save(context, source, original.kind, names)
        ProgressSync.onChanged(context)
    }

    private fun save(context: Context, source: TitleSource, kind: XtreamKind, names: List<Name>) {
        val array = JSONArray()
        for (name in names)
            array.put(JSONObject().put("id", name.id).put("key", name.key).put("search", name.search)
                .put("name", name.name).put("year", name.year))
        prefs(context, source).edit { putString(getKey(kind), array.toString()) }
    }

    /** For [ProgressSync], by kind and ID */
    fun exportAll(context: Context, source: TitleSource): Map<String, String> {
        val values = HashMap<String, String>()
        for (kind in XtreamKind.entries) {
            for (name in load(context, source, kind))
                values["$kind:${name.id}"] =
                    JSONArray().put(name.key).put(name.search).put(name.name).put(name.year).toString()
        }
        return values
    }

    /** Opposite of [exportAll] for some names, "null" stands for those that were taken back */
    @Synchronized
    fun importAll(context: Context, source: TitleSource, values: Map<String, String>) {
        for (kind in XtreamKind.entries) {
            val changed = values.filterKeys { it.startsWith("$kind:") }.mapKeys { it.key.substringAfter(':') }
            if (changed.isEmpty())
                continue
            val new = changed.mapNotNull { (id, value) ->
                try {
                    if (value == "null") null else
                        with (JSONArray(value)) { Name(id, getString(0), getString(1), getString(2), getInt(3)) }
                } catch (_: JSONException) {
                    null
                }
            }
            save(context, source, kind, load(context, source, kind).filter { it.id !in changed } + new)
        }
    }

    @Synchronized
    fun clear(context: Context) {
        for (source in TitleSource.entries)
            prefs(context, source).edit { XtreamKind.entries.forEach { remove(getKey(it)) } }
    }

    private fun getKey(kind: XtreamKind) = "names_$kind"

    private fun prefs(context: Context, source: TitleSource) =
        context.applicationContext.getSharedPreferences(source.choicePrefs, Context.MODE_PRIVATE)
}
