package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import `is`.xyz.mpv.tv.TvListStore
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Saves the [XtreamAccount] and which of its folders the user wants to see. */
object XtreamAccountStore {
    private const val MAX_RECENT_SERIES = 200
    private const val MAX_EPISODES = 500

    fun load(context: Context): XtreamAccount? {
        val prefs = prefs(context)
        val password = prefs.getString("password", null)?.let { secrets.decrypt(it) } ?: return null
        return XtreamAccount(loadField(context, "server"), loadField(context, "user"), password)
    }

    /** Values for the login form, which are available even if the password isn't. */
    fun loadField(context: Context, key: String) = prefs(context).getString(key, "")!!

    fun save(context: Context, account: XtreamAccount) {
        val isOther = loadField(context, "server") != account.server ||
                loadField(context, "user") != account.user
        if (isOther) {
            MyList.forgetIds(context)
            TvListStore.onAccountChanged(context)
        }
        prefs(context).edit {
            // other accounts have other folders
            if (isOther)
                clear()
            putString("server", account.server)
            putString("user", account.user)
            putString("password", secrets.encrypt(account.password))
        }
        XtreamClient.clearCache()
        XtreamItemCache.clear(context)
    }

    /** @return null if the user hasn't chosen yet */
    fun loadFolders(context: Context, kind: XtreamKind): List<XtreamCategory>? {
        val text = prefs(context).getString("folders_$kind", null) ?: return null
        return try {
            val array = JSONArray(text)
            List(array.length()) {
                val folder = array.getJSONObject(it)
                XtreamCategory(folder.getString("id"), folder.getString("name"))
            }
        } catch (_: JSONException) {
            null
        }
    }

    fun saveFolders(context: Context, kind: XtreamKind, folders: List<XtreamCategory>) {
        val array = JSONArray()
        for (folder in folders)
            array.put(JSONObject().put("id", folder.id).put("name", folder.name))
        prefs(context).edit { putString("folders_$kind", array.toString()) }
    }

    /** IDs of the series that were watched last, newest first */
    fun loadRecentSeries(context: Context, source: TitleSource) =
        prefs(context, source).getString("recent_series", "")!!.split(',').filter { it.isNotEmpty() }

    fun addRecentSeries(context: Context, source: TitleSource, id: String) {
        val list = (listOf(id) + (loadRecentSeries(context, source) - id)).take(MAX_RECENT_SERIES)
        prefs(context, source).edit {
            putString("recent_series", list.joinToString(","))
            putStringSet("hidden_series", loadHiddenSeries(context, source) - id)
        }
    }

    /** Which episode of a series is behind an [XtreamUrl], the provider doesn't tell */
    class SeriesEpisode(val series: String, val season: String, val number: Int)

    /** Episodes of the account that were played, by their address */
    fun loadEpisodes(context: Context): Map<String, SeriesEpisode> = try {
        val array = JSONArray(prefs(context).getString("episodes", null) ?: "[]")
        List(array.length()) {
            with (array.getJSONArray(it)) {
                getString(0) to SeriesEpisode(getString(1), getString(2), getInt(3))
            }
        }.toMap()
    } catch (_: JSONException) {
        emptyMap()
    }

    fun addEpisode(context: Context, url: String, episode: SeriesEpisode) {
        val list = listOf(url to episode) + (loadEpisodes(context) - url).toList()
        val array = JSONArray()
        for ((address, it) in list.take(MAX_EPISODES))
            array.put(JSONArray().put(address).put(it.series).put(it.season).put(it.number))
        prefs(context).edit { putString("episodes", array.toString()) }
    }

    /** Like [loadRecentSeries], without those the user doesn't want to continue */
    fun loadStartedSeries(context: Context, source: TitleSource) =
        loadRecentSeries(context, source) - loadHiddenSeries(context, source)

    /** Takes a series out of [loadStartedSeries] until it's played again. */
    fun removeStartedSeries(context: Context, source: TitleSource, id: String) =
        prefs(context, source).edit { putStringSet("hidden_series", loadHiddenSeries(context, source) + id) }

    private fun loadHiddenSeries(context: Context, source: TitleSource) =
        prefs(context, source).getStringSet("hidden_series", null).orEmpty()

    /** In which order the user wants to see the titles */
    fun loadOrder(context: Context, source: TitleSource, kind: XtreamKind) = prefs(context, source)
        .getString("order_$kind", null)
        .let { name -> TitleOrder.GENERAL.find { it.name == name } } ?: TitleOrder.ADDED

    fun saveOrder(context: Context, source: TitleSource, kind: XtreamKind, order: TitleOrder) =
        prefs(context, source).edit { putString("order_$kind", order.name) }

    /** Same for My List, which has its own order */
    fun loadMyListOrder(context: Context, source: TitleSource, kind: XtreamKind) = prefs(context, source)
        .getString("my_list_order_$kind", null)
        .let { name -> TitleOrder.entries.find { it.name == name } }
        ?: if (kind == XtreamKind.SERIES) TitleOrder.WATCHED else TitleOrder.ADDED

    fun saveMyListOrder(context: Context, source: TitleSource, kind: XtreamKind, order: TitleOrder) =
        prefs(context, source).edit { putString("my_list_order_$kind", order.name) }

    private fun prefs(context: Context, source: TitleSource = TitleSource.ACCOUNT) =
        context.getSharedPreferences(source.prefs, Context.MODE_PRIVATE)

    private val secrets = SecretStore("xtream")
}
