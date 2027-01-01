package `is`.xyz.mpv.tv

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamCategory
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/** Saves the lists of channels that were added, and what the user has chosen in each of them. */
object TvListStore {
    const val XTREAM_ID = "xtream"

    fun load(context: Context): List<TvList> {
        val saved = prefs(context).getString("lists", null)
        val lists = if (saved == null) {
            // the account that is already used for movies doesn't have to be added
            listOf(TvList(XTREAM_ID, TvListType.XTREAM))
        } else {
            // addresses can contain credentials
            parse(secrets.decrypt(saved) ?: "[]")
        }
        return lists.filter { it.type != TvListType.XTREAM || XtreamAccountStore.load(context) != null }
    }

    private fun parse(text: String): List<TvList> = try {
        val array = JSONArray(text)
        List(array.length()) {
            with (array.getJSONObject(it)) {
                TvList(getString("id"), TvListType.valueOf(getString("type")), getString("name"),
                    getString("address"), getString("guide"))
            }
        }
    } catch (_: JSONException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }

    private fun save(context: Context, lists: List<TvList>) {
        val array = JSONArray()
        for (list in lists) {
            array.put(JSONObject().put("id", list.id).put("type", list.type.name).put("name", list.name)
                .put("address", list.address).put("guide", list.guideAddress))
        }
        prefs(context).edit { putString("lists", secrets.encrypt(array.toString())) }
    }

    fun add(context: Context, type: TvListType, name: String, address: String): TvList {
        val id = if (type == TvListType.XTREAM) XTREAM_ID else UUID.randomUUID().toString()
        val list = TvList(id, type, name, address)
        save(context, load(context).filter { it.id != id } + list)
        return list
    }

    fun update(context: Context, list: TvList) =
        save(context, load(context).map { if (it.id == list.id) list else it })

    fun remove(context: Context, list: TvList) {
        save(context, load(context).filter { it.id != list.id })
        forget(context, list.id)
    }

    /** What was chosen makes no sense anymore with another account. */
    fun onAccountChanged(context: Context) = forget(context, XTREAM_ID)

    private fun forget(context: Context, id: String) {
        prefs(context).edit {
            for (field in SYNCED + arrayOf("channel", "group", "sync"))
                remove("${field}_$id")
        }
        TvChannels.forget(context, id)
    }

    // Groups

    /**
     * Accounts often have hundreds of groups from all over the world, so nothing is shown until chosen.
     * @return null if the user hasn't chosen yet
     */
    fun loadChosenGroups(context: Context, list: TvList): List<XtreamCategory>? {
        val text = prefs(context).getString("chosen_${list.id}", null) ?: return null
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                val group = array.getJSONObject(it)
                XtreamCategory(group.getString("id"), group.getString("name"))
            }
        } catch (_: JSONException) {
            null
        }
    }

    fun saveChosenGroups(context: Context, list: TvList, groups: List<XtreamCategory>) {
        val array = JSONArray()
        for (group in groups)
            array.put(JSONObject().put("id", group.id).put("name", group.name))
        prefs(context).edit { putString("chosen_${list.id}", array.toString()) }
        ProgressSync.onChanged(context)
    }

    /** Other lists were usually put together by the user, there everything is shown at first. */
    fun loadHiddenGroups(context: Context, list: TvList) = loadStrings(context, "hidden_${list.id}").toSet()

    fun saveHiddenGroups(context: Context, list: TvList, ids: Collection<String>) =
        saveStrings(context, "hidden_${list.id}", ids).also { ProgressSync.onChanged(context) }

    // Channels

    /** Keys of channels */
    fun loadFavorites(context: Context, list: TvList) = loadStrings(context, "favorites_${list.id}")

    fun saveFavorites(context: Context, list: TvList, keys: List<String>) =
        saveStrings(context, "favorites_${list.id}", keys).also { ProgressSync.onChanged(context) }

    /** @return see [TvOrder.arrange], empty if the user hasn't changed anything */
    fun loadOrder(context: Context, list: TvList) = loadStrings(context, "order_${list.id}")

    fun saveOrder(context: Context, list: TvList, keys: List<String>) =
        saveStrings(context, "order_${list.id}", keys).also { ProgressSync.onChanged(context) }

    /** @return whether it is one now */
    fun toggleFavorite(context: Context, list: TvList, channel: TvChannel): Boolean {
        val old = loadFavorites(context, list)
        val add = channel.key !in old
        saveFavorites(context, list, if (add) old + channel.key else old - channel.key)
        return add
    }

    // Synchronization. The same file can be added on several devices, where each gives it another ID.

    /** What the list is called on all devices, null if that isn't known yet */
    private fun getSyncId(context: Context, list: TvList) = if (list.type == TvListType.XTREAM) XTREAM_ID
        else prefs(context).getString("sync_${list.id}", null)

    /** These have keys of channels, a list can be recognized by them. */
    private val WITH_CHANNELS = arrayOf("order", "favorites", "sample")
    private val SYNCED = WITH_CHANNELS + arrayOf("chosen", "hidden")

    /** Also if there is no account on this device yet */
    private fun loadSynced(context: Context) =
        load(context).filter { it.type != TvListType.XTREAM } + TvList(XTREAM_ID, TvListType.XTREAM)

    /** Everything that was chosen in the lists, for [ProgressSync], such as "order:xtream" */
    fun exportChannels(context: Context): Map<String, String> {
        val values = HashMap<String, String>()
        for (list in loadSynced(context)) {
            val id = getSyncId(context, list) ?: continue
            for (field in SYNCED)
                prefs(context).getString("${field}_${list.id}", null)
                    // leaving the screen for groups without choosing any shouldn't hide those on other devices
                    ?.takeIf { field != "chosen" || it != "[]" }?.let { values["$field:$id"] = it }
        }
        return values
    }

    /** Opposite of [exportChannels]. Lists that aren't on this device are left out. */
    fun importChannels(context: Context, values: Map<String, String>) {
        if (values.isEmpty())
            return
        val lists = loadSynced(context).associateBy { getSyncId(context, it) }
        prefs(context).edit {
            for ((key, value) in values)
                lists[key.substringAfter(':')]?.let { putString("${key.substringBefore(':')}_${it.id}", value) }
        }
    }

    /**
     * Finds out which lists here are the same as those on other devices: they have the same channels.
     * Not for the UI thread.
     * @param values everything that is known from [exportChannels] of other devices
     * @return keys of the values that are needed here because of that
     */
    fun findSynced(context: Context, values: Map<String, String>): Set<String> {
        val lists = load(context).filter { it.type != TvListType.XTREAM }
        val (linked, others) = lists.partition { getSyncId(context, it) != null }
        if (others.isEmpty())
            return emptySet()
        val available = values.entries.filter { it.key.substringBefore(':') in WITH_CHANNELS }.groupBy({ it.key.substringAfter(':') }, { parseStrings(it.value) })
            .mapValues { it.value.flatten().toSet() }.filterValues { it.isNotEmpty() }.toMutableMap()
        available -= linked.map { getSyncId(context, it)!! }.toSet() + XTREAM_ID
        val found = mutableSetOf<String>()
        for (list in others) {
            var id: String? = null
            val isChanged = SYNCED.any { loadStrings(context, "${it}_${list.id}").isNotEmpty() }
            if (available.isEmpty() && !isChanged)
                continue
            // it's found later if it wasn't loaded yet
            val channels = TvChannels.getSaved(context, list)?.playlist?.channels ?: continue
            if (available.isNotEmpty()) {
                val keys = channels.mapTo(HashSet()) { it.key }
                id = available.mapValues { (_, known) -> known.count { it in keys }.toFloat() / known.size }
                    .filterValues { it >= MIN_SAME }.maxByOrNull { it.value }?.key
            }
            if (id != null) {
                available -= id
                SYNCED.mapTo(found) { "$it:$id" }
            } else if (isChanged) {
                id = list.id
                // the user may only have hidden groups
                val step = channels.size / SAMPLE + 1
                saveStrings(context, "sample_$id", channels.filterIndexed { i, _ -> i % step == 0 }.map { it.key })
            }
            if (id != null)
                prefs(context).edit { putString("sync_${list.id}", id) }
        }
        return found
    }

    /** Which part of the channels must be the same in two versions of a list */
    private const val MIN_SAME = 0.5f
    /** How many channels are enough to recognize a list */
    private const val SAMPLE = 100

    fun clearChannels(context: Context) = prefs(context).edit {
        for (list in loadSynced(context)) {
            for (field in SYNCED + "sync")
                remove("${field}_${list.id}")
        }
    }

    /** ID of the list that is open */
    fun loadActive(context: Context) = prefs(context).getString("active", null)

    fun saveActive(context: Context, list: TvList) = prefs(context).edit { putString("active", list.id) }

    /** Key of the channel that was watched last */
    fun loadLastChannel(context: Context, list: TvList) = prefs(context).getString("channel_${list.id}", null)

    fun saveLastChannel(context: Context, list: TvList, channel: TvChannel) =
        prefs(context).edit { putString("channel_${list.id}", channel.key) }

    /** @return null for all channels */
    fun loadLastGroup(context: Context, list: TvList) = prefs(context).getString("group_${list.id}", null)

    fun saveLastGroup(context: Context, list: TvList, group: String?) =
        prefs(context).edit { putString("group_${list.id}", group) }

    private fun loadStrings(context: Context, name: String) =
        parseStrings(prefs(context).getString(name, null) ?: "[]")

    private fun parseStrings(text: String): List<String> {
        val array = try {
            JSONArray(text)
        } catch (_: JSONException) {
            return emptyList()
        }
        return List(array.length()) { array.optString(it) }
    }

    private fun saveStrings(context: Context, name: String, values: Collection<String>) =
        prefs(context).edit { putString(name, JSONArray(values).toString()) }

    private fun prefs(context: Context) = context.getSharedPreferences("tv", Context.MODE_PRIVATE)

    private val secrets = SecretStore("tv")
}
