package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Saves the [XtreamAccount] and which of its folders the user wants to see. */
object XtreamAccountStore {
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
        prefs(context).edit {
            // other accounts have other folders
            if (isOther)
                clear()
            putString("server", account.server)
            putString("user", account.user)
            putString("password", secrets.encrypt(account.password))
        }
        XtreamClient.clearCache()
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

    /** ID of the folder that was open last */
    fun loadLastFolder(context: Context, kind: XtreamKind) =
        prefs(context).getString("last_folder_$kind", null)

    fun saveLastFolder(context: Context, kind: XtreamKind, id: String) =
        prefs(context).edit { putString("last_folder_$kind", id) }

    private fun prefs(context: Context) =
        context.getSharedPreferences("xtream", Context.MODE_PRIVATE)

    private val secrets = SecretStore("xtream")
}
