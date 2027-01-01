package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import `is`.xyz.mpv.sync.ProgressSync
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
        // without an account before, what is there already is from other devices
        val isOther = loadField(context, "server").isNotEmpty() &&
                (loadField(context, "server") != account.server || loadField(context, "user") != account.user)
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
        saveChoice(context, TitleSource.ACCOUNT, "folders_$kind", array.toString())
    }

    private fun saveChoice(context: Context, source: TitleSource, name: String, value: String) {
        prefs(context, source).edit { putString(name, value) }
        ProgressSync.onChanged(context)
    }

    /** Names of what [exportChoices] has */
    private val CHOICES = XtreamKind.entries.flatMap { listOf("folders_$it", "order_$it", "my_list_order_$it") }

    /** For [ProgressSync]: the chosen folders and the orders of titles, such as "ACCOUNT:order_MOVIES" */
    fun exportChoices(context: Context): Map<String, String> {
        val values = HashMap<String, String>()
        for (source in TitleSource.entries) {
            for (name in CHOICES)
                // leaving the screen for folders without choosing any shouldn't hide those on other devices
                prefs(context, source).getString(name, null)?.takeIf { it != "[]" }?.let { values["$source:$name"] = it }
        }
        return values
    }

    /** Opposite of [exportChoices] */
    fun importChoices(context: Context, values: Map<String, String>) {
        for (source in TitleSource.entries) {
            val changed = CHOICES.mapNotNull { name -> values["$source:$name"]?.let { name to it } }
            if (changed.isNotEmpty())
                prefs(context, source).edit { changed.forEach { (name, value) -> putString(name, value) } }
        }
    }

    fun clearChoices(context: Context) {
        for (source in TitleSource.entries)
            prefs(context, source).edit { CHOICES.forEach { remove(it) } }
    }

    /** IDs of the series that were watched last, newest first */
    fun loadRecentSeries(context: Context, source: TitleSource) =
        prefs(context, source).getString("recent_series", "")!!.split(',').filter { it.isNotEmpty() }

    @Synchronized
    fun addRecentSeries(context: Context, source: TitleSource, id: String) {
        val list = (listOf(id) + (loadRecentSeries(context, source) - id)).take(MAX_RECENT_SERIES)
        prefs(context, source).edit {
            putString("recent_series", list.joinToString(","))
            putStringSet("hidden_series", loadHiddenSeries(context, source) - id)
            putSeriesTimes(loadSeriesTimes(context, source) + (id to System.currentTimeMillis()), list)
        }
        ProgressSync.onChanged(context)
    }

    /** When the series in [loadRecentSeries] were watched, unknown for those from before 0.34 */
    private fun loadSeriesTimes(context: Context, source: TitleSource): Map<String, Long> =
        prefs(context, source).getString("recent_series_times", "")!!.split(',').mapNotNull {
            it.substringAfterLast(':', "").toLongOrNull()?.let { time -> it.substringBeforeLast(':') to time }
        }.toMap()

    private fun SharedPreferences.Editor.putSeriesTimes(times: Map<String, Long>, series: Collection<String>) {
        val known = series.toSet()
        putString("recent_series_times",
            times.filterKeys { it in known }.entries.joinToString(",") { "${it.key}:${it.value}" })
    }

    /** [loadRecentSeries] for [ProgressSync]: whether it's hidden, and the time */
    fun exportRecentSeries(context: Context, source: TitleSource): Map<String, String> {
        val hidden = loadHiddenSeries(context, source)
        val times = loadSeriesTimes(context, source)
        return loadRecentSeries(context, source).associateWith { "${if (it in hidden) 1 else 0};${times[it] ?: 0}" }
    }

    /** Opposite of [exportRecentSeries] for some series, they get their place among the others */
    @Synchronized
    fun importRecentSeries(context: Context, source: TitleSource, series: Map<String, String>) {
        // the list is separated by commas
        val values = series.filterKeys { it.isNotEmpty() && ',' !in it }
        if (values.isEmpty())
            return
        val times = loadSeriesTimes(context, source) +
                values.mapValues { it.value.substringAfter(';').toLongOrNull() ?: 0 }
        val list = (loadRecentSeries(context, source) + values.keys).distinct()
            .sortedByDescending { times[it] ?: 0 }.take(MAX_RECENT_SERIES)
        val (hidden, shown) = values.keys.partition { values.getValue(it).startsWith("1;") }
        prefs(context, source).edit {
            putString("recent_series", list.joinToString(","))
            putStringSet("hidden_series", loadHiddenSeries(context, source) - shown.toSet() + hidden)
            putSeriesTimes(times, list)
        }
    }

    /** Forgets what was watched. */
    @Synchronized
    fun clearWatched(context: Context) {
        for (source in TitleSource.entries) {
            prefs(context, source).edit {
                for (key in arrayOf("recent_series", "recent_series_times", "hidden_series", "episodes"))
                    remove(key)
            }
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

    fun addEpisode(context: Context, url: String, episode: SeriesEpisode) =
        addEpisodes(context, mapOf(url to episode))

    @Synchronized
    private fun addEpisodes(context: Context, episodes: Map<String, SeriesEpisode>) {
        val list = episodes.toList() + (loadEpisodes(context) - episodes.keys).toList()
        val array = JSONArray()
        for ((address, it) in list.take(MAX_EPISODES))
            array.put(JSONArray().put(address).put(it.series).put(it.season).put(it.number))
        prefs(context).edit { putString("episodes", array.toString()) }
    }

    /** [loadEpisodes] for [ProgressSync] */
    fun exportEpisodes(context: Context): Map<String, String> = loadEpisodes(context).mapValues { (_, it) ->
        JSONArray().put(it.series).put(it.season).put(it.number).toString()
    }

    /** Opposite of [exportEpisodes] for some episodes */
    fun importEpisodes(context: Context, values: Map<String, String>) {
        val episodes = values.mapNotNull { (url, value) ->
            try {
                with (JSONArray(value)) { url to SeriesEpisode(getString(0), getString(1), getInt(2)) }
            } catch (_: JSONException) {
                null
            }
        }.toMap()
        if (episodes.isNotEmpty())
            addEpisodes(context, episodes)
    }

    /** Like [loadRecentSeries], without those the user doesn't want to continue */
    fun loadStartedSeries(context: Context, source: TitleSource) =
        loadRecentSeries(context, source) - loadHiddenSeries(context, source)

    /** Takes a series out of [loadStartedSeries] until it's played again. */
    @Synchronized
    fun removeStartedSeries(context: Context, source: TitleSource, id: String) {
        prefs(context, source).edit { putStringSet("hidden_series", loadHiddenSeries(context, source) + id) }
        ProgressSync.onChanged(context)
    }

    private fun loadHiddenSeries(context: Context, source: TitleSource) =
        prefs(context, source).getStringSet("hidden_series", null).orEmpty()

    /** In which order the user wants to see the titles */
    fun loadOrder(context: Context, source: TitleSource, kind: XtreamKind) = prefs(context, source)
        .getString("order_$kind", null)
        .let { name -> TitleOrder.GENERAL.find { it.name == name } } ?: TitleOrder.ADDED

    fun saveOrder(context: Context, source: TitleSource, kind: XtreamKind, order: TitleOrder) =
        saveChoice(context, source, "order_$kind", order.name)

    /** Same for My List, which has its own order */
    fun loadMyListOrder(context: Context, source: TitleSource, kind: XtreamKind) = prefs(context, source)
        .getString("my_list_order_$kind", null)
        .let { name -> TitleOrder.entries.find { it.name == name } }
        ?: if (kind == XtreamKind.SERIES) TitleOrder.WATCHED else TitleOrder.ADDED

    fun saveMyListOrder(context: Context, source: TitleSource, kind: XtreamKind, order: TitleOrder) =
        saveChoice(context, source, "my_list_order_$kind", order.name)

    private fun prefs(context: Context, source: TitleSource = TitleSource.ACCOUNT) =
        context.getSharedPreferences(source.prefs, Context.MODE_PRIVATE)

    private val secrets = SecretStore("xtream")
}
