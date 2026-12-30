package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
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
                    val titles = getJSONArray("titles")
                    // up to version 0.26 they were among the genres, each after one of them
                    val after = optString("after")
                    val position = Genre.entries.indexOfFirst { g -> g.name == after }
                    position to UserFolder(getString("id"), getString("name"), List(titles.length()) { i ->
                        val title = titles.getJSONArray(i)
                        UserFolder.Title(title.getString(0), title.getString(1))
                    })
                }
            }.sortedBy { it.first }.map { it.second }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    fun save(context: Context, source: TitleSource, kind: XtreamKind, folders: List<UserFolder>) {
        val array = JSONArray()
        for (folder in folders) {
            val titles = JSONArray()
            for (title in folder.titles)
                titles.put(JSONArray().put(title.id).put(title.key))
            array.put(JSONObject().put("id", folder.id).put("name", folder.name).put("titles", titles))
        }
        prefs(context).edit { putString(getKey(source, kind), array.toString()) }
    }

    /** Changes one folder if it's still there. */
    fun update(context: Context, source: TitleSource, kind: XtreamKind, id: String,
        change: (UserFolder) -> UserFolder) =
        save(context, source, kind, load(context, source, kind).map { if (it.id == id) change(it) else it })

    fun createId() = System.currentTimeMillis().toString()

    private fun getKey(source: TitleSource, kind: XtreamKind) = "folders_${source}_$kind"

    // unlike what else is saved about an account this isn't lost if the user changes to another one
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("my_list", Context.MODE_PRIVATE)
}
