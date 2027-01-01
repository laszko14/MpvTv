package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.sync.ProgressSync
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Movies and series that the user doesn't want to see here.
 * This is kept apart from the lists of titles, so updating those doesn't bring them back.
 */
object HiddenTitles {
    /** @param key see [XtreamItem.key], without a name from [TitleNames] */
    data class Title(val id: String, val key: String)

    /** Finds out which titles are hidden, all of them have to be an [XtreamItem.original] from the same source */
    class Matcher(private val source: TitleSource, hidden: List<Title>) {
        private val titles = hidden.toSet()
        private val ids = hidden.mapTo(mutableSetOf()) { it.id }
        private val keys = hidden.mapTo(mutableSetOf()) { it.key }

        operator fun contains(item: XtreamItem) = titles.isNotEmpty() && when (source) {
            // the ID of a movie depends on which one of its copies is used
            TitleSource.CDA, TitleSource.VIDER -> item.id in ids || item.key in keys
            // here each copy is a title, and at another provider the same ID can be another one
            TitleSource.ACCOUNT -> item.id in ids && Title(item.id, item.key) in titles
        }
    }

    fun load(context: Context, source: TitleSource, kind: XtreamKind): List<Title> {
        val text = prefs(context, source).getString(getKey(kind), null) ?: return emptyList()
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
        val title = Title(item.id, item.original.key)
        save(context, item.source, item.kind, load(context, item.source, item.kind).filter {
            it.id != title.id && (it.key != title.key || item.source == TitleSource.ACCOUNT)
        } + title)
        ProgressSync.onChanged(context)
    }

    /**
     * @param items everything there is, each as its [XtreamItem.original]
     * @param shown IDs of those that aren't hidden
     */
    @Synchronized
    fun setShown(context: Context, source: TitleSource, kind: XtreamKind, items: List<XtreamItem>, shown: Set<String>) {
        val old = load(context, source, kind)
        val ids = items.mapTo(mutableSetOf()) { it.id }
        val keys = items.mapTo(mutableSetOf()) { it.key }
        // what isn't on the list right now can come back
        val missing = old.filter { it.id !in ids && (it.key !in keys || source == TitleSource.ACCOUNT) }
        val new = missing + items.filter { it.id !in shown }.map { Title(it.id, it.key) }
        if (new.toSet() != old.toSet()) {
            save(context, source, kind, new)
            ProgressSync.onChanged(context)
        }
    }

    /** For [ProgressSync], by kind and ID */
    fun exportAll(context: Context, source: TitleSource): Map<String, String> = XtreamKind.entries.flatMap { kind ->
        load(context, source, kind).map { "$kind:${it.id}" to JSONArray().put(it.key).toString() }
    }.toMap()

    /** Opposite of [exportAll] for some titles, "null" stands for those that are shown again */
    @Synchronized
    fun importAll(context: Context, source: TitleSource, values: Map<String, String>) {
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
            save(context, source, kind, load(context, source, kind).filter { it.id !in changed } + new)
        }
    }

    @Synchronized
    fun clear(context: Context) {
        for (source in TitleSource.entries)
            prefs(context, source).edit { XtreamKind.entries.forEach { remove(getKey(it)) } }
    }

    private fun save(context: Context, source: TitleSource, kind: XtreamKind, titles: List<Title>) {
        val array = JSONArray()
        for (title in titles)
            array.put(JSONObject().put("id", title.id).put("key", title.key))
        prefs(context, source).edit { putString(getKey(kind), array.toString()) }
    }

    private fun getKey(kind: XtreamKind) = "hidden_$kind"

    private fun prefs(context: Context, source: TitleSource) =
        context.applicationContext.getSharedPreferences(source.choicePrefs, Context.MODE_PRIVATE)
}
