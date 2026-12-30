package `is`.xyz.mpv.cda

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import `is`.xyz.mpv.R
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.smb.SmbPickerFragment
import `is`.xyz.mpv.tv.TvChannels
import org.json.JSONArray
import org.json.JSONException

/** The user's videos on cda.pl. They come from the site or from a file, a copy is kept in the app. */
object CdaList {
    private const val TAG = "mpv"
    private const val PREFS_NAME = "cda"

    /** What [getSource] is if the list is from the site, see [CdaSync] */
    const val ACCOUNT = "account"

    private var folders: List<CdaFolder>? = null
    /** Also the empty ones */
    private var allFolders = emptyList<CdaFolder>()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** @return empty if there is no list yet */
    @Synchronized
    fun load(context: Context): List<CdaFolder> {
        folders?.let { return it }
        val saved = prefs(context).getString("folders", null)
        allFolders = if (saved == null) emptyList() else parse(saved)
        return removeEmpty(allFolders).also { folders = it }
    }

    /** Like [load] but with folders in which there is nothing */
    @Synchronized
    fun loadAll(context: Context): List<CdaFolder> {
        load(context)
        return allFolders
    }

    private fun removeEmpty(all: List<CdaFolder>) = all.filter { it.videos.isNotEmpty() }

    /** Has to be called if the saved list was changed by something else. */
    @Synchronized
    fun reload() {
        folders = null
    }

    /** Where the list was read from, null if there is none yet */
    fun getSource(context: Context): String? = prefs(context).getString("source", null)

    fun getTitle(context: Context, url: CdaUrl): String? =
        load(context).firstNotNullOfOrNull { folder -> folder.videos.find { it.url == url } }?.title

    /**
     * Reads the list and replaces the old one, unless that fails.
     * Not for the UI thread, any failure is an [java.io.IOException].
     * @param source path or address on a computer
     */
    fun read(context: Context, source: String): List<CdaFolder> {
        val new = if (SmbPath.isSmbUrl(source))
            TvChannels.readSmb(context, source) { CdaListParser.parse(it) }
        else
            TvChannels.openFile(context, source).use { CdaListParser.parse(it) }
        save(context, new, source)
        return new
    }

    @Synchronized
    fun save(context: Context, new: List<CdaFolder>, source: String) {
        load(context)
        if (new != allFolders)
            folders = removeEmpty(new)
        allFolders = new
        prefs(context).edit {
            putString("folders", format(new))
            putString("source", source)
        }
    }

    fun describeError(context: Context, source: String, error: Throwable): String = when {
        error is NoVideosException -> context.getString(R.string.cda_error_no_videos)
        SmbPath.isSmbUrl(source) -> SmbPickerFragment.describeError(
            context, SmbPath.fromUrl(source, false).computer, error)
        else -> context.getString(R.string.tv_error_file)
    }

    private fun format(folders: List<CdaFolder>): String {
        val array = JSONArray()
        for (folder in folders) {
            val videos = JSONArray()
            for (video in folder.videos)
                videos.put(JSONArray().put(video.url.id).put(video.title).put(video.duration))
            array.put(JSONArray().put(folder.name).put(videos).put(folder.key).put(folder.count))
        }
        return array.toString()
    }

    /** Opposite of [format] */
    private fun parse(text: String): List<CdaFolder> = try {
        val array = JSONArray(text)
        List(array.length()) { i ->
            val folder = array.getJSONArray(i)
            val videos = folder.getJSONArray(1)
            CdaFolder(folder.getString(0), List(videos.length()) {
                val video = videos.getJSONArray(it)
                CdaVideo(CdaUrl(video.getString(0)), video.getString(1), video.getLong(2))
            }, folder.optString(2), folder.optInt(3, -1))
        }
    } catch (e: JSONException) {
        Log.w(TAG, "Failed to read the list of videos", e)
        emptyList()
    }
}
