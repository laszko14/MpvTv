package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A folder that the user has made, shown among the genres
 * @param after the genre that it comes after, null if it comes before all of them
 */
data class UserFolder(val id: String, val name: String, val after: Genre?, val titles: List<Title>) {
    /** @param key see [XtreamLibrary.getStableKey] */
    data class Title(val id: String, val key: String)
}

/** They belong to one kind of titles from one source. Those with the same [UserFolder.after] keep their order. */
object UserFolders {
    fun load(context: Context, source: TitleSource, kind: XtreamKind): List<UserFolder> {
        val text = prefs(context).getString(getKey(source, kind), null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                with (array.getJSONObject(it)) {
                    val titles = getJSONArray("titles")
                    val after = getString("after")
                    UserFolder(getString("id"), getString("name"), Genre.entries.find { g -> g.name == after },
                        List(titles.length()) { i ->
                            val title = titles.getJSONArray(i)
                            UserFolder.Title(title.getString(0), title.getString(1))
                        })
                }
            }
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
            array.put(JSONObject().put("id", folder.id).put("name", folder.name)
                .put("after", folder.after?.name.orEmpty()).put("titles", titles))
        }
        prefs(context).edit { putString(getKey(source, kind), array.toString()) }
    }

    /** Changes one folder if it's still there. */
    fun update(context: Context, source: TitleSource, kind: XtreamKind, id: String,
        change: (UserFolder) -> UserFolder) =
        save(context, source, kind, load(context, source, kind).map { if (it.id == id) change(it) else it })

    fun createId() = System.currentTimeMillis().toString()

    /** @return all genres and folders in the order in which they're shown, either [Genre] or [UserFolder] */
    fun arrange(genres: List<Genre>, folders: List<UserFolder>): List<Any> {
        val rest = folders.sortedBy { getPosition(it.after) }.toMutableList()
        val out = mutableListOf<Any>()
        for (genre in genres) {
            while (rest.isNotEmpty() && getPosition(rest.first().after) < genre.ordinal)
                out.add(rest.removeAt(0))
            out.add(genre)
        }
        return out + rest
    }

    /**
     * Adds a folder or moves it somewhere else.
     * @param others what [arrange] returned, without this folder
     * @param position how many of [others] come before it
     */
    fun insert(others: List<Any>, folder: UserFolder, position: Int): List<UserFolder> {
        // genres that have no titles right now stay between the same folders
        val after = when (val previous = others.getOrNull(position - 1)) {
            is Genre -> previous
            is UserFolder -> previous.after
            else -> null
        }
        return (others.take(position) + folder.copy(after = after) + others.drop(position))
            .filterIsInstance<UserFolder>()
    }

    private fun getPosition(after: Genre?) = after?.ordinal ?: -1

    private fun getKey(source: TitleSource, kind: XtreamKind) = "folders_${source}_$kind"

    // unlike what else is saved about an account this isn't lost if the user changes to another one
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("my_list", Context.MODE_PRIVATE)
}
