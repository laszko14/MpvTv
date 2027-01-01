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
 * Movies and series from CDA that the user doesn't want to see here.
 * This is kept apart from the list of videos, so updating that one doesn't bring them back.
 */
object CdaHidden {
    /** @param key see [XtreamItem.key], without a name from [CdaNames]. The ID of a movie depends on which one of its copies is used */
    data class Title(val id: String, val key: String) {
        fun matches(item: XtreamItem) = id == item.id || key == item.key
    }

    fun load(context: Context, kind: XtreamKind): List<Title> {
        val text = prefs(context).getString(getKey(kind), null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                with (array.getJSONObject(it)) {
                    Title(getString("id"), getString("key"))
                }
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    @Synchronized
    fun hide(context: Context, item: XtreamItem) {
        // the user may have changed the name
        val original = CdaCatalog.load(context).getItem(item.kind, item.id) ?: item
        save(context, item.kind, load(context, item.kind).filterNot { it.matches(original) } +
                Title(original.id, original.key))
        ProgressSync.onChanged(context)
    }

    /**
     * @param items everything there is, as [CdaCatalog] has it
     * @param shown IDs of those that aren't hidden
     */
    @Synchronized
    fun setShown(context: Context, kind: XtreamKind, items: List<XtreamItem>, shown: Set<String>) {
        val old = load(context, kind)
        val ids = items.mapTo(mutableSetOf()) { it.id }
        val keys = items.mapTo(mutableSetOf()) { it.key }
        // what isn't on the list right now can come back
        val missing = old.filter { it.id !in ids && it.key !in keys }
        val new = missing + items.filter { it.id !in shown }.map { Title(it.id, it.key) }
        if (new != old) {
            save(context, kind, new)
            ProgressSync.onChanged(context)
        }
    }

    /** For [ProgressSync], by kind and ID */
    fun exportAll(context: Context): Map<String, String> = XtreamKind.entries.flatMap { kind ->
        load(context, kind).map { "$kind:${it.id}" to JSONArray().put(it.key).toString() }
    }.toMap()

    /** Opposite of [exportAll] for some titles, "null" stands for those that are shown again */
    @Synchronized
    fun importAll(context: Context, values: Map<String, String>) {
        for (kind in XtreamKind.entries) {
            val changed = values.filterKeys { it.startsWith("$kind:") }.mapKeys { it.key.substringAfter(':') }
            if (changed.isEmpty())
                continue
            val new = changed.mapNotNull { (id, value) ->
                try {
                    if (value == "null") null else Title(id, JSONArray(value).getString(0))
                } catch (_: JSONException) {
                    null
                }
            }
            save(context, kind, load(context, kind).filter { it.id !in changed } + new)
        }
    }

    @Synchronized
    fun clear(context: Context) = prefs(context).edit { XtreamKind.entries.forEach { remove(getKey(it)) } }

    /** Leaves out what is hidden, and folders in which nothing is left. To be done before [CdaNames.apply]. */
    fun filter(folders: Map<String, List<XtreamItem>>, hidden: List<Title>): Map<String, List<XtreamItem>> {
        if (hidden.isEmpty())
            return folders
        val ids = hidden.mapTo(mutableSetOf()) { it.id }
        val keys = hidden.mapTo(mutableSetOf()) { it.key }
        return folders.mapValues { (_, items) -> items.filter { it.id !in ids && it.key !in keys } }
            .filterValues { it.isNotEmpty() }
    }

    private fun save(context: Context, kind: XtreamKind, titles: List<Title>) {
        val array = JSONArray()
        for (title in titles)
            array.put(JSONObject().put("id", title.id).put("key", title.key))
        prefs(context).edit { putString(getKey(kind), array.toString()) }
    }

    private fun getKey(kind: XtreamKind) = "hidden_$kind"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(TitleSource.CDA.prefs, Context.MODE_PRIVATE)
}
