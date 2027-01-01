package `is`.xyz.mpv.backup

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import `is`.xyz.mpv.SecretStore
import `is`.xyz.mpv.cda.ViderList
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.tv.TvChannels
import `is`.xyz.mpv.tv.TvGuideStore
import `is`.xyz.mpv.tv.TvListStore
import `is`.xyz.mpv.cda.CdaList
import `is`.xyz.mpv.cover.CustomCovers
import `is`.xyz.mpv.xtream.MyList
import `is`.xyz.mpv.xtream.XtreamClient
import `is`.xyz.mpv.xtream.XtreamItemCache
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Everything the user has set up or done in the app, as text.
 *
 * Passwords are in there as they are, because the key they're saved with never leaves the device.
 * The account for [ProgressSync] isn't part of it, every device has to sign in on its own.
 * What can be downloaded again (lists, covers, TV guide, descriptions) isn't part of it.
 */
object BackupData {
    private const val TAG = "mpv"
    private const val FORMAT = 1

    /** Stands for the settings from the settings screen, whose real name depends on the application ID */
    private const val DEFAULT = "default"

    /** All settings that are saved, with the encrypted value in them. [SecretStore] uses the same names. */
    private val PREFS = mapOf(
        DEFAULT to null,
        SmbComputer.HOME.key to "password",
        SmbComputer.CLOUD.key to "password",
        "xtream" to "password",
        "tv" to "lists",
        "my_list" to null,
        "watch_progress" to null,
        "cda" to "password",
        "cda_library" to null,
        "cda_shared" to "passwords",
        "vider" to "password",
        "vider_library" to null,
    )

    /** Those that older backups don't have */
    private val NEW_PREFS = setOf("cda", "cda_library", "cda_shared", "vider", "vider_library")

    private val CONFIG_FILES = listOf("mpv.conf", "input.conf")

    /** What the user has chosen, see [CustomCovers]. Backups from before 0.40 don't have it. */
    private const val COVERS = "covers"

    /** Where mpv remembers the chosen audio track and such for each video */
    private const val WATCH_LATER = "watch_later"
    private val WATCH_LATER_NAME = Regex("[0-9A-Fa-f]{32}")

    private fun prefs(context: Context, name: String): SharedPreferences = context.getSharedPreferences(
        if (name == DEFAULT) "${context.packageName}_preferences" else name, Context.MODE_PRIVATE)

    fun export(context: Context): String {
        val allPrefs = JSONObject()
        for ((name, secret) in PREFS) {
            val values = JSONObject()
            for ((key, value) in prefs(context, name).all) {
                if (key == secret)
                    // it's of no use to the app either if it can't be decrypted
                    SecretStore(name).decrypt(value as String)?.let { values.put(key, toJson(it)) }
                else if (value != null)
                    values.put(key, toJson(value))
            }
            allPrefs.put(name, values)
        }

        val files = JSONObject()
        for (name in CONFIG_FILES)
            File(context.filesDir, name).takeIf { it.isFile }?.let { files.put(name, it.readText()) }
        val positions = JSONObject()
        for (file in File(context.filesDir, WATCH_LATER).listFiles().orEmpty()) {
            if (file.isFile && WATCH_LATER_NAME.matches(file.name))
                positions.put(file.name, file.readText())
        }
        return JSONObject().put("format", FORMAT).put("prefs", allPrefs).put("files", files)
            .put(WATCH_LATER, positions).put(COVERS, JSONObject(CustomCovers.exportAll(context))).toString()
    }

    /**
     * Replaces everything. Nothing is changed if the text can't be used, which is an [IOException].
     * Screens that are open don't know about it, so they have to be closed afterwards.
     */
    fun restore(context: Context, text: String) {
        val prefs: Map<String, Map<String, Any>>
        val files: Map<String, String?>
        val positions: Map<String, String>
        val covers: Map<String, String>
        try {
            val json = JSONObject(text)
            if (json.getInt("format") != FORMAT)
                throw IOException("unknown format")
            val allPrefs = json.getJSONObject("prefs")
            prefs = PREFS.mapValues { (name, secret) ->
                // backups from before 0.21, 0.22, 0.40 and 0.41 don't have these
                val values = if (name in NEW_PREFS && !allPrefs.has(name)) JSONObject()
                    else allPrefs.getJSONObject(name)
                values.keys().asSequence().associateWith { key ->
                    val value = fromJson(values.getJSONArray(key))
                    if (key == secret) SecretStore(name).encrypt(value as String) else value
                }
            }
            val allFiles = json.getJSONObject("files")
            files = CONFIG_FILES.associateWith { if (allFiles.has(it)) allFiles.getString(it) else null }
            val allPositions = json.getJSONObject(WATCH_LATER)
            positions = allPositions.keys().asSequence().filter { WATCH_LATER_NAME.matches(it) }
                .associateWith { allPositions.getString(it) }
            val allCovers = json.optJSONObject(COVERS) ?: JSONObject()
            covers = allCovers.keys().asSequence().associateWith { allCovers.getString(it) }
        } catch (e: JSONException) {
            throw IOException("not a backup", e)
        } catch (e: ClassCastException) {
            throw IOException("not a backup", e)
        }

        forgetChannels(context)
        ProgressSync.whileReplacing(context) {
            for ((name, values) in prefs) {
                val editor = prefs(context, name).edit().clear()
                for ((key, value) in values)
                    put(editor, key, value)
                if (!editor.commit())
                    throw IOException("failed to save settings")
            }
            CustomCovers.clear(context)
            CustomCovers.importAll(context, covers)
        }
        for ((name, content) in files) {
            val file = File(context.filesDir, name)
            if (content != null) file.writeText(content) else file.delete()
        }
        val directory = File(context.filesDir, WATCH_LATER)
        directory.deleteRecursively()
        if (positions.isNotEmpty())
            directory.mkdirs()
        for ((name, content) in positions)
            File(directory, name).writeText(content)

        // everything that is still in memory or was loaded with the old accounts
        forgetChannels(context)
        MyList.reload()
        CdaList.reload()
        ViderList.reload()
        XtreamClient.clearCache()
        XtreamItemCache.clear(context)
        SmbAccountStore.applyAll(context)
        Log.v(TAG, "restored a backup")
    }

    private fun forgetChannels(context: Context) {
        for (list in TvListStore.load(context)) {
            TvChannels.forget(context, list.id)
            TvGuideStore.get(context).remove(list)
        }
    }

    // The type of each value has to be kept, reading it as another one is an error

    private fun toJson(value: Any): JSONArray = when (value) {
        is String -> JSONArray().put("s").put(value)
        is Boolean -> JSONArray().put("b").put(value)
        is Int -> JSONArray().put("i").put(value)
        is Long -> JSONArray().put("l").put(value)
        is Float -> JSONArray().put("f").put(value.toDouble())
        is Set<*> -> JSONArray().put("set").put(JSONArray(value))
        else -> throw IllegalStateException("unknown type of setting")
    }

    private fun fromJson(json: JSONArray): Any = when (json.getString(0)) {
        "s" -> json.getString(1)
        "b" -> json.getBoolean(1)
        "i" -> json.getInt(1)
        "l" -> json.getLong(1)
        "f" -> json.getDouble(1).toFloat()
        "set" -> json.getJSONArray(1).let { array -> List(array.length()) { array.getString(it) }.toSet() }
        else -> throw JSONException("unknown type of setting")
    }

    private fun put(editor: SharedPreferences.Editor, key: String, value: Any) {
        when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
        }
    }
}
