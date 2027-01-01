package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.sync.ProgressSync
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A folder that the user has made, shown below the genres */
data class UserFolder(val id: String, val name: String, val titles: List<Title>) {
    /** @param key see [XtreamLibrary.getStableKey] */
    data class Title(val id: String, val key: String)
}

/** They belong to one kind of titles from one source. They're shown in the order in which they're saved. */
object UserFolders {
    fun load(context: Context, source: TitleSource, kind: XtreamKind): List<UserFolder> {
        val text = prefs(context).getString(getKey(source, kind), null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                with (array.getJSONObject(it)) {
                    // up to version 0.26 they were among the genres, each after one of them
                    val after = optString("after")
                    val position = Genre.entries.indexOfFirst { g -> g.name == after }
                    position to UserFolder(getString("id"), getString("name"), parseTitles(getJSONArray("titles")))
                }
            }.sortedBy { it.first }.map { it.second }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    @Synchronized
    fun save(context: Context, source: TitleSource, kind: XtreamKind, folders: List<UserFolder>) {
        val array = JSONArray()
        for (folder in folders)
            array.put(JSONObject().put("id", folder.id).put("name", folder.name).put("titles", toJson(folder.titles)))
        prefs(context).edit { putString(getKey(source, kind), array.toString()) }
        ProgressSync.onChanged(context)
    }

    private fun toJson(titles: List<UserFolder.Title>): JSONArray {
        val array = JSONArray()
        for (title in titles)
            array.put(JSONArray().put(title.id).put(title.key))
        return array
    }

    private fun parseTitles(array: JSONArray) = List(array.length()) {
        val title = array.getJSONArray(it)
        UserFolder.Title(title.getString(0), title.getString(1))
    }

    // Synchronization

    private const val ORDER = "order"

    /** For [ProgressSync]: each folder by where it is and its ID, and the order of those in the same place */
    fun exportAll(context: Context): Map<String, String> {
        val values = HashMap<String, String>()
        for (source in TitleSource.entries) {
            for (kind in XtreamKind.entries) {
                val folders = load(context, source, kind)
                for (folder in folders)
                    values["$source:$kind:${folder.id}"] = JSONArray().put(folder.name).put(toJson(folder.titles)).toString()
                if (folders.size > 1)
                    values["$source:$kind:$ORDER"] = JSONArray(folders.map { it.id }).toString()
            }
        }
        return values
    }

    /** What it means that something isn't in [exportAll] anymore */
    fun getRemoved(key: String) = if (key.endsWith(":$ORDER")) null else "null"

    /** Opposite of [exportAll] for some folders, the others stay as they are */
    @Synchronized
    fun importAll(context: Context, values: Map<String, String>) {
        for (source in TitleSource.entries) {
            for (kind in XtreamKind.entries) {
                val prefix = "$source:$kind:"
                val changed = values.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.substring(prefix.length) }
                if (changed.isEmpty())
                    continue
                val folders = load(context, source, kind).associateByTo(LinkedHashMap()) { it.id }
                for ((id, value) in changed.toSortedMap()) {
                    if (id == ORDER)
                        continue
                    if (value == "null")
                        folders -= id
                    else try {
                        with (JSONArray(value)) { folders[id] = UserFolder(id, getString(0), parseTitles(getJSONArray(1))) }
                    } catch (_: JSONException) {
                        // not saved by this app
                    }
                }
                val order = try {
                    with (JSONArray(changed[ORDER] ?: "[]")) { List(length()) { optString(it) } }
                } catch (_: JSONException) {
                    emptyList()
                }
                val sorted = if (order.isEmpty()) folders.values.toList() else
                    folders.values.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) order.size else i } }
                save(context, source, kind, sorted)
            }
        }
    }

    @Synchronized
    fun clear(context: Context) = prefs(context).edit {
        for (source in TitleSource.entries)
            XtreamKind.entries.forEach { remove(getKey(source, it)) }
    }

    /** Changes one folder if it's still there. */
    @Synchronized
    fun update(context: Context, source: TitleSource, kind: XtreamKind, id: String,
        change: (UserFolder) -> UserFolder) =
        save(context, source, kind, load(context, source, kind).map { if (it.id == id) change(it) else it })

    fun createId() = System.currentTimeMillis().toString()

    private fun getKey(source: TitleSource, kind: XtreamKind) = "folders_${source}_$kind"

    // unlike what else is saved about an account this isn't lost if the user changes to another one
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("my_list", Context.MODE_PRIVATE)
}
