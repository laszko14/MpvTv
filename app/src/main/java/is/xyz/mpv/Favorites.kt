package `is`.xyz.mpv

import android.content.Context
import `is`.xyz.mpv.smb.SmbPath
import org.json.JSONArray
import java.io.File

/**
 * Folders the user wants to have on the main screen, in the order they were added.
 * They are identified by absolute local paths or SMB URLs.
 */
object Favorites {
    private const val PREFS_NAME = "favorites"
    private const val KEY_FOLDERS = "folders"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun list(context: Context): List<String> {
        val array = JSONArray(prefs(context).getString(KEY_FOLDERS, null) ?: return emptyList())
        return List(array.length()) { array.getString(it) }
    }

    @JvmStatic
    fun contains(context: Context, path: String) = path in list(context)

    @JvmStatic
    fun set(context: Context, path: String, favorite: Boolean) {
        val old = list(context)
        if ((path in old) == favorite)
            return
        val new = if (favorite) old + path else old - path
        prefs(context).edit().putString(KEY_FOLDERS, JSONArray(new).toString()).apply()
    }

    fun displayName(path: String) =
        if (SmbPath.isSmbUrl(path)) SmbPath.fromUrl(path, true).name else File(path).name
}
