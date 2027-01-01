package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.R
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.sync.ProgressSync
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One of the lists of titles */
data class TitlePlace(val source: TitleSource, val kind: XtreamKind) {
    constructor(item: XtreamItem) : this(item.source, item.kind)

    fun getName(context: Context): String = context.getString(R.string.title_place,
        context.getString(source.label),
        context.getString(if (kind == XtreamKind.MOVIES) R.string.xtream_movies else R.string.xtream_series))

    companion object {
        val entries = TitleSource.entries.flatMap { source -> XtreamKind.entries.map { TitlePlace(source, it) } }
    }
}

/**
 * A folder that the user has made. It's shown in all sections and can have titles from everywhere.
 * @param titles by where they are from, a place without any can be missing
 * @param videos files and folders on a computer
 */
data class UserFolder(val name: String, val titles: Map<TitlePlace, List<Title>>, val videos: List<SmbPath>) {
    /** @param key see [XtreamLibrary.getStableKey] */
    data class Title(val id: String, val key: String)

    /** Identifies the folder */
    val key get() = getKey(name)
    val isEmpty get() = videos.isEmpty() && titles.values.all { it.isEmpty() }

    companion object {
        fun getKey(name: String) = TitleName.normalize(name).ifEmpty { name }
    }
}

/**
 * Up to version 0.39 each list of titles had its own folders, and they are still saved like that: a folder is
 * made of all parts that have its name. So nothing had to be converted, and devices with an older version can
 * be synchronized, they only don't show what is from elsewhere.
 */
object UserFolders {
    /** What a folder has from one place */
    private data class Part(val id: String, val name: String, val titles: List<UserFolder.Title>) {
        val key get() = UserFolder.getKey(name)
    }

    /** Place of the videos on computers. Their ID is the address and their key one of those below. */
    private const val COMPUTER = "COMPUTER"
    private const val DIRECTORY = "dir"
    private const val FILE = "file"

    private val TitlePlace.id get() = "$source:$kind"
    private val TITLE_PLACES = TitlePlace.entries.map { it.id }
    private val VIDER_PLACES = TitlePlace.entries.filter { it.source == TitleSource.VIDER }.map { it.id }

    /** In the order that the user has chosen, new ones come last. */
    @Synchronized
    fun load(context: Context): List<UserFolder> {
        val names = LinkedHashMap<String, String>()
        val titles = HashMap<String, MutableMap<TitlePlace, List<UserFolder.Title>>>()
        val videos = HashMap<String, List<SmbPath>>()
        for (place in TitlePlace.entries) {
            for ((key, parts) in loadParts(context, place.id).groupBy { it.key }) {
                names.getOrPut(key) { parts[0].name }
                titles.getOrPut(key) { LinkedHashMap() }[place] = parts.flatMap { it.titles }.distinct()
            }
        }
        for ((key, parts) in loadParts(context, COMPUTER).groupBy { it.key }) {
            names.getOrPut(key) { parts[0].name }
            videos[key] = parts.flatMap { it.titles }.distinct().filter { SmbPath.isSmbUrl(it.id) }
                .map { SmbPath.fromUrl(it.id, it.key == DIRECTORY) }
        }
        val order = loadOrder(context).withIndex().associate { it.value to it.index }
        return names.map { (key, name) -> UserFolder(name, titles[key].orEmpty(), videos[key].orEmpty()) }
            .sortedBy { order[it.key] ?: Int.MAX_VALUE }
    }

    fun find(context: Context, key: String) = load(context).find { it.key == key }

    /**
     * Does nothing if there is one with this name already.
     * @param place where it is made, null for a computer. Only older versions of the app make a difference.
     * @return [UserFolder.key]
     */
    @Synchronized
    fun create(context: Context, name: String, place: TitlePlace?): String {
        val key = UserFolder.getKey(name)
        if (find(context, key) == null) {
            val id = place?.id ?: COMPUTER
            saveParts(context, id, loadParts(context, id) + Part(createId(), name, emptyList()))
            ProgressSync.onChanged(context)
        }
        return key
    }

    /** Changes what is from one place, if the folder is still there. */
    fun updateTitles(context: Context, key: String, place: TitlePlace,
        change: (List<UserFolder.Title>) -> List<UserFolder.Title>) = update(context, key, place.id, change)

    fun setVideo(context: Context, key: String, video: SmbPath, isIn: Boolean) {
        val title = UserFolder.Title(video.toUrl(), if (video.isDir) DIRECTORY else FILE)
        update(context, key, COMPUTER) { old -> old.filter { it.id != title.id } + listOfNotNull(title.takeIf { isIn }) }
    }

    @Synchronized
    private fun update(context: Context, key: String, place: String,
        change: (List<UserFolder.Title>) -> List<UserFolder.Title>) {
        val name = find(context, key)?.name ?: return
        val parts = loadParts(context, place)
        val first = parts.find { it.key == key }
        val old = parts.filter { it.key == key }.flatMap { it.titles }.distinct()
        val new = change(old).distinct()
        if (new == old)
            return
        saveParts(context, place, if (first == null)
            parts + Part(createId(), name, new)
        else
            // there can be several with the same name from before, they become one
            parts.mapNotNull { if (it.id == first.id) it.copy(titles = new) else it.takeIf { part -> part.key != key } })
        ProgressSync.onChanged(context)
    }

    /** @param name must not belong to another folder */
    @Synchronized
    fun rename(context: Context, key: String, name: String) {
        for (place in TITLE_PLACES + COMPUTER)
            saveParts(context, place, loadParts(context, place).map { if (it.key == key) it.copy(name = name) else it })
        saveOrder(context, loadOrder(context).map { if (it == key) UserFolder.getKey(name) else it })
        ProgressSync.onChanged(context)
    }

    @Synchronized
    fun delete(context: Context, key: String) {
        for (place in TITLE_PLACES + COMPUTER)
            saveParts(context, place, loadParts(context, place).filter { it.key != key })
        saveOrder(context, loadOrder(context) - key)
        ProgressSync.onChanged(context)
    }

    /** @param after key of the folder that should come before this one, null for none */
    @Synchronized
    fun move(context: Context, key: String, after: String?) {
        val others = load(context).map { it.key } - key
        val index = others.indexOf(after) + 1
        saveOrder(context, others.take(index) + key + others.drop(index))
        ProgressSync.onChanged(context)
    }

    private fun createId() = System.currentTimeMillis().toString()

    // How it's saved

    private fun loadParts(context: Context, place: String): List<Part> {
        val text = prefs(context).getString(getPrefsKey(place), null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                with (array.getJSONObject(it)) {
                    // up to version 0.26 they were among the genres, each after one of them
                    val after = optString("after")
                    val position = Genre.entries.indexOfFirst { g -> g.name == after }
                    position to Part(getString("id"), getString("name"), parseTitles(getJSONArray("titles")))
                }
            }.sortedBy { it.first }.map { it.second }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    private fun saveParts(context: Context, place: String, parts: List<Part>) {
        val array = JSONArray()
        for (part in parts)
            array.put(JSONObject().put("id", part.id).put("name", part.name).put("titles", toJson(part.titles)))
        prefs(context).edit { putString(getPrefsKey(place), array.toString()) }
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

    private fun loadOrder(context: Context) = parseStrings(prefs(context).getString(ORDER_KEY, null))

    private fun saveOrder(context: Context, keys: List<String>) =
        prefs(context).edit { putString(ORDER_KEY, JSONArray(keys).toString()) }

    private fun parseStrings(text: String?) = try {
        with (JSONArray(text ?: "[]")) { List(length()) { optString(it) } }
    } catch (_: JSONException) {
        emptyList()
    }

    // Synchronization

    private const val ORDER = "order"
    private const val ALL = "ALL"

    /** For [ProgressSync]: each folder by where it is and its ID, and the order of those in the same place */
    fun exportAll(context: Context) = export(context, TITLE_PLACES - VIDER_PLACES)

    /** Same for what versions up to 0.40 don't know */
    fun exportVider(context: Context) = export(context, VIDER_PLACES)

    /** Same for what versions up to 0.39 don't know: videos on computers, and the order of all folders */
    fun exportCommon(context: Context): Map<String, String> {
        val order = loadOrder(context)
        return export(context, listOf(COMPUTER)) +
                if (order.isEmpty()) emptyMap() else mapOf("$ALL:$ORDER" to JSONArray(order).toString())
    }

    private fun export(context: Context, places: List<String>): Map<String, String> {
        val values = HashMap<String, String>()
        for (place in places) {
            val parts = loadParts(context, place)
            for (part in parts)
                values["$place:${part.id}"] = JSONArray().put(part.name).put(toJson(part.titles)).toString()
            if (parts.size > 1)
                values["$place:$ORDER"] = JSONArray(parts.map { it.id }).toString()
        }
        return values
    }

    /** What it means that something isn't in [exportAll], [exportVider] or [exportCommon] anymore */
    fun getRemoved(key: String) = if (key.endsWith(":$ORDER")) null else "null"

    /** Opposite of [exportAll], [exportVider] and [exportCommon] for some folders, the others stay as they are */
    @Synchronized
    fun importAll(context: Context, values: Map<String, String>) {
        for (place in TITLE_PLACES + COMPUTER) {
            val prefix = "$place:"
            val changed = values.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.substring(prefix.length) }
            if (changed.isEmpty())
                continue
            val parts = loadParts(context, place).associateByTo(LinkedHashMap()) { it.id }
            for ((id, value) in changed.toSortedMap()) {
                if (id == ORDER)
                    continue
                if (value == "null")
                    parts -= id
                else try {
                    with (JSONArray(value)) { parts[id] = Part(id, getString(0), parseTitles(getJSONArray(1))) }
                } catch (_: JSONException) {
                    // not saved by this app
                }
            }
            val order = parseStrings(changed[ORDER])
            saveParts(context, place, if (order.isEmpty()) parts.values.toList() else
                parts.values.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) order.size else i } })
        }
        values["$ALL:$ORDER"]?.let { saveOrder(context, parseStrings(it)) }
        ProgressSync.onChanged(context)
    }

    @Synchronized
    fun clear(context: Context) = prefs(context).edit {
        (TITLE_PLACES + COMPUTER).forEach { remove(getPrefsKey(it)) }
        remove(ORDER_KEY)
    }

    private const val ORDER_KEY = "folders_order"

    private fun getPrefsKey(place: String) = "folders_" + place.replace(':', '_')

    // unlike what else is saved about an account this isn't lost if the user changes to another one
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("my_list", Context.MODE_PRIVATE)
}
