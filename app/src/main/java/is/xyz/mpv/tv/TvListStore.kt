package `is`.xyz.mpv.tv

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamCategory
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/** Saves the lists of channels that were added, and what the user has chosen in each of them. */
object TvListStore {
    const val XTREAM_ID = "xtream"
    private const val MAX_RECENT = 30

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
            for (field in arrayOf("chosen", "hidden", "order", "favorites", "channel", "group"))
                remove("${field}_$id")
        }
        saveRecentChannels(context, loadRecentChannels(context).filter { it.list != id })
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
    }

    /** Other lists were usually put together by the user, there everything is shown at first. */
    fun loadHiddenGroups(context: Context, list: TvList) = loadStrings(context, "hidden_${list.id}").toSet()

    fun saveHiddenGroups(context: Context, list: TvList, ids: Collection<String>) =
        saveStrings(context, "hidden_${list.id}", ids)

    // Channels

    /** Keys of channels */
    fun loadFavorites(context: Context, list: TvList) = loadStrings(context, "favorites_${list.id}")

    fun saveFavorites(context: Context, list: TvList, keys: List<String>) =
        saveStrings(context, "favorites_${list.id}", keys)

    /** @return see [TvOrder.arrange], empty if the user hasn't changed anything */
    fun loadOrder(context: Context, list: TvList) = loadStrings(context, "order_${list.id}")

    fun saveOrder(context: Context, list: TvList, keys: List<String>) =
        saveStrings(context, "order_${list.id}", keys)

    /** @return whether it is one now */
    fun toggleFavorite(context: Context, list: TvList, channel: TvChannel): Boolean {
        val old = loadFavorites(context, list)
        val add = channel.key !in old
        saveFavorites(context, list, if (add) old + channel.key else old - channel.key)
        return add
    }

    /** ID of the list that is open */
    fun loadActive(context: Context) = prefs(context).getString("active", null)

    fun saveActive(context: Context, list: TvList) = prefs(context).edit { putString("active", list.id) }

    /** Key of the channel that was watched last */
    fun loadLastChannel(context: Context, list: TvList) = prefs(context).getString("channel_${list.id}", null)

    fun saveLastChannel(context: Context, list: TvList, channel: TvChannel) =
        prefs(context).edit { putString("channel_${list.id}", channel.key) }

    /** @param list ID of its [TvList] */
    data class RecentChannel(val list: String, val key: String, val name: String, val logo: String, val time: Long)

    /** Channels that were watched for a while, the last one first */
    fun loadRecentChannels(context: Context): List<RecentChannel> = try {
        val array = JSONArray(prefs(context).getString("recent", null) ?: "[]")
        List(array.length()) {
            with (array.getJSONObject(it)) {
                RecentChannel(getString("list"), getString("key"), getString("name"), getString("logo"),
                    getLong("time"))
            }
        }
    } catch (_: JSONException) {
        emptyList()
    }

    fun addRecentChannel(context: Context, list: TvList, channel: TvChannel) {
        val others = loadRecentChannels(context).filter { it.list != list.id || it.key != channel.key }
        val new = RecentChannel(list.id, channel.key, channel.name, channel.logo, System.currentTimeMillis())
        saveRecentChannels(context, (listOf(new) + others).take(MAX_RECENT))
    }

    fun removeRecentChannel(context: Context, list: String, key: String) =
        saveRecentChannels(context, loadRecentChannels(context).filter { it.list != list || it.key != key })

    private fun saveRecentChannels(context: Context, channels: List<RecentChannel>) {
        val array = JSONArray()
        for (it in channels) {
            array.put(JSONObject().put("list", it.list).put("key", it.key).put("name", it.name)
                .put("logo", it.logo).put("time", it.time))
        }
        prefs(context).edit { putString("recent", array.toString()) }
    }

    /** @return null for all channels */
    fun loadLastGroup(context: Context, list: TvList) = prefs(context).getString("group_${list.id}", null)

    fun saveLastGroup(context: Context, list: TvList, group: String?) =
        prefs(context).edit { putString("group_${list.id}", group) }

    private fun loadStrings(context: Context, name: String): List<String> {
        val array = try {
            JSONArray(prefs(context).getString(name, null) ?: return emptyList())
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
