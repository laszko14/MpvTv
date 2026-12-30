package `is`.xyz.mpv.cda

import android.content.Context
import androidx.core.content.edit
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
     * @param year 0 if unknown
     */
    data class Name(val id: String, val key: String, val name: String, val year: Int)

    fun load(context: Context, kind: XtreamKind): List<Name> {
        val text = prefs(context).getString(getKey(kind), null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                with (array.getJSONObject(it)) {
                    Name(getString("id"), getString("key"), getString("name"), getInt("year"))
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
                if (name == null) item else rename(item, name.name, name.year)
            }
        }
    }

    /** The other name is wrong too, and it would be searched for. */
    fun rename(item: XtreamItem, name: String, year: Int) = item.copy(name = name, year = year, otherName = "")

    /**
     * @param original the title as [CdaCatalog] has it
     * @param new made with [rename], or the original to forget the name
     */
    fun save(context: Context, original: XtreamItem, new: XtreamItem) {
        val catalog = CdaCatalog.load(context)
        val others = load(context, original.kind).filterNot {
            it.id == original.id ||
                    // the name was for a video that isn't there anymore
                    (it.key == original.key && catalog.getItem(original.kind, it.id) == null)
        }
        val names = if (new == original) others else
            others + Name(original.id, original.key, new.name, new.year)
        val array = JSONArray()
        for (name in names)
            array.put(JSONObject().put("id", name.id).put("key", name.key).put("name", name.name)
                .put("year", name.year))
        prefs(context).edit { putString(getKey(original.kind), array.toString()) }
    }

    private fun getKey(kind: XtreamKind) = "names_$kind"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(TitleSource.CDA.prefs, Context.MODE_PRIVATE)
}
