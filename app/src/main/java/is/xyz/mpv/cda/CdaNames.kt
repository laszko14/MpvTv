package `is`.xyz.mpv.cda

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.TitleSource
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Names that the user has given to movies and series from CDA, because those on the site are wrong.
 * This is kept apart from the list of videos, so updating that one doesn't undo them.
 * IDs stay the same, everything else that is saved about a title belongs to them.
 */
object CdaNames {
    /**
     * @param key what [XtreamItem.key] is without the new name, for when the video has been replaced
     * @param search what to look for information with
     * @param name what to show
     * @param year 0 if unknown
     */
    data class Name(val id: String, val key: String, val search: String, val name: String, val year: Int)

    fun load(context: Context, kind: XtreamKind): List<Name> {
        val text = prefs(context).getString(getKey(kind), null) ?: return emptyList()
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

    /** @param folders all titles of a kind as [CdaCatalog] has them */
    fun apply(folders: Map<String, List<XtreamItem>>, names: List<Name>): Map<String, List<XtreamItem>> {
        if (names.isEmpty())
            return folders
        val ids = folders.values.flatten().mapTo(mutableSetOf()) { it.id }
        val byId = names.associateBy { it.id }
        val byKey = names.filter { it.id !in ids }.associateBy { it.key }
        return folders.mapValues { (_, items) ->
            items.map { item ->
                val name = byId[item.id] ?: byKey[item.key]
                if (name == null) item else rename(item, name.search, name.name, name.year)
            }
        }
    }

    /** @param item as [CdaCatalog] has it */
    fun rename(item: XtreamItem, search: String, name: String, year: Int) =
        item.copy(name = name, year = year, searchName = if (search == name) "" else search,
            // if one of the names is wrong then so is the other, and it would be searched for
            otherName = if (search == item.name) item.otherName else "")

    /**
     * @param original the title as [CdaCatalog] has it
     * @param new made with [rename], or the original to forget the name
     */
    @Synchronized
    fun save(context: Context, original: XtreamItem, new: XtreamItem) {
        val catalog = CdaCatalog.load(context)
        val others = load(context, original.kind).filterNot {
            it.id == original.id ||
                    // the name was for a video that isn't there anymore
                    (it.key == original.key && catalog.getItem(original.kind, it.id) == null)
        }
        val names = if (new == original) others else
            others + Name(original.id, original.key, new.searchName.ifEmpty { new.name }, new.name, new.year)
        save(context, original.kind, names)
        ProgressSync.onChanged(context)
    }

    private fun save(context: Context, kind: XtreamKind, names: List<Name>) {
        val array = JSONArray()
        for (name in names)
            array.put(JSONObject().put("id", name.id).put("key", name.key).put("search", name.search)
                .put("name", name.name).put("year", name.year))
        prefs(context).edit { putString(getKey(kind), array.toString()) }
    }

    /** For [ProgressSync], by kind and ID */
    fun exportAll(context: Context): Map<String, String> {
        val values = HashMap<String, String>()
        for (kind in XtreamKind.entries) {
            for (name in load(context, kind))
                values["$kind:${name.id}"] =
                    JSONArray().put(name.key).put(name.search).put(name.name).put(name.year).toString()
        }
        return values
    }

    /** Opposite of [exportAll] for some names, "null" stands for those that were taken back */
    @Synchronized
    fun importAll(context: Context, values: Map<String, String>) {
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
            save(context, kind, load(context, kind).filter { it.id !in changed } + new)
        }
    }

    @Synchronized
    fun clear(context: Context) = prefs(context).edit { XtreamKind.entries.forEach { remove(getKey(it)) } }

    private fun getKey(kind: XtreamKind) = "names_$kind"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(TitleSource.CDA.prefs, Context.MODE_PRIVATE)
}
