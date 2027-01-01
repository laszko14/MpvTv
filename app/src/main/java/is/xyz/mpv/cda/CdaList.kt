package `is`.xyz.mpv.cda

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import `is`.xyz.mpv.R
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.smb.SmbPickerFragment
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.tv.TvChannels
import org.json.JSONArray
import org.json.JSONException

object CdaList : VideoList(VideoSite.CDA)

object ViderList : VideoList(VideoSite.VIDER)

/**
 * The user's videos on cda.pl. They come from the site or from a file, a copy is kept in the app.
 * After them are the folders of others that the user has added, see [CdaShare]. On other sites there
 * is nothing else.
 */
abstract class VideoList(val site: VideoSite) {
    private var folders: List<CdaFolder>? = null
    /** Also the empty ones */
    private var allFolders = emptyList<CdaFolder>()
    /** Another one after each change, so that nothing has to be read to find out about it */
    @Volatile
    var version = 0
        private set

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(site.prefs, Context.MODE_PRIVATE)

    /** @return empty if there is no list yet */
    @Synchronized
    fun load(context: Context): List<CdaFolder> {
        folders?.let { return it }
        val saved = prefs(context).getString("folders", null)
        allFolders = if (saved == null) emptyList() else parse(saved)
        return select(allFolders).also { folders = it }
    }

    /** Like [load] but with folders in which there is nothing */
    @Synchronized
    fun loadAll(context: Context): List<CdaFolder> {
        load(context)
        return allFolders
    }

    /** Without empty folders, and without videos of others that are also in a folder before */
    private fun select(saved: List<CdaFolder>): List<CdaFolder> {
        val all = guessTimes(saved)
        if (all.any { it.isForeign }) {
            val (foreign, own) = all.partition { it.isForeign }
            val seen = own.flatMapTo(HashSet()) { folder -> folder.videos.map { it.url } }
            // a series that the user has marked is complete, also if everything of that person was added before
            val left = foreign.sortedByDescending { it.isSeries }
                .associate { folder -> folder.key to folder.copy(videos = folder.videos.filter { seen.add(it.url) }) }
            return (own + foreign.mapNotNull { left[it.key] })
                .filter { it.videos.isNotEmpty() }
        }
        return all.filter { it.videos.isNotEmpty() }
    }

    /**
     * Up to version 0.41 it wasn't saved when something was added. But links are in the order in which that
     * was done, and the user's own videos were there before. Any real time is later than these.
     */
    private fun guessTimes(all: List<CdaFolder>): List<CdaFolder> {
        val links = all.filter { it.isForeign }.map(::getLink).distinct()
        return all.map { folder ->
            if (!folder.isForeign || folder.videos.none { it.listed == 0L })
                return@map folder
            val time = links.indexOf(getLink(folder)) + 1L
            folder.copy(videos = folder.videos.map { if (it.listed == 0L) it.copy(listed = time) else it })
        }
    }

    /** What the folder was added with, null if it's from the user's account */
    private fun getLink(folder: CdaFolder): Any? =
        if (folder.key == CdaShare.VIDEOS) CdaShare.VIDEOS else CdaShare.of(folder)

    /**
     * Gives the videos that weren't there before the time at which they were added, the others keep theirs.
     * @param time in minutes, 0 if it isn't known for new ones
     */
    private fun setTimes(new: List<CdaFolder>, time: Long): List<CdaFolder> {
        val known = HashMap<Pair<Any?, CdaUrl>, Long>()
        for (folder in allFolders) {
            val link = getLink(folder)
            folder.videos.forEach { known[link to it.url] = it.listed }
        }
        return new.map { folder ->
            val link = getLink(folder)
            val videos = folder.videos.map {
                if (it.listed != 0L) it else it.copy(listed = known[link to it.url] ?: time)
            }
            if (videos == folder.videos) folder else folder.copy(videos = videos)
        }
    }

    /** Has to be called if the saved list was changed by something else. */
    @Synchronized
    fun reload() {
        folders = null
    }

    /** Where the list was read from, null if there is none yet, empty if that is a file on another device */
    fun getSource(context: Context): String? = prefs(context).getString("source", null)

    /** The file that the list can be read from again, null if there is none */
    fun getFile(context: Context) = getSource(context)?.takeIf { it != ACCOUNT && it.isNotEmpty() }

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

    /** Folders of others stay. */
    fun save(context: Context, new: List<CdaFolder>, source: String) {
        synchronized(this) {
            save(context, new + loadAll(context).filter { it.isForeign }, source, System.currentTimeMillis())
        }
        ProgressSync.onChanged(context)
    }

    /**
     * @param new all folders of the share, empty to remove it
     * @param isSeries see [CdaFolder.isSeries], null to leave it as it was. Not for folders with a name in [series].
     * @param series see [CdaFolder.series], by the key of the folder. null to leave it as it was.
     * @param fixes see [CdaFolder.fixes], in the same way
     */
    fun saveShare(context: Context, share: CdaShare, new: List<CdaFolder>, isSeries: Boolean? = null,
        series: Map<String, String>? = null, fixes: Map<String, EpisodeFixes>? = null) {
        synchronized(this) {
            // in the order in which they were added
            val groups = loadAll(context).groupByTo(LinkedHashMap()) { CdaShare.of(it) }
            val old = groups[share].orEmpty()
            val mark = isSeries ?: old.any { it.isMarked }
            val names = series ?: old.associate { it.key to it.series }
            val corrections = fixes ?: old.associate { it.key to it.fixes }
            groups[share] = new.mapTo(mutableListOf()) {
                val name = names[it.key].orEmpty()
                it.copy(isSeries = mark || name.isNotEmpty(), series = name,
                    fixes = corrections[it.key]?.takeIf { name.isNotEmpty() } ?: EpisodeFixes.NONE)
            }
            val own = groups.remove(null).orEmpty()
            save(context, own + groups.values.flatten(), getSource(context).orEmpty(), System.currentTimeMillis())
        }
        ProgressSync.onChanged(context)
    }

    /** Videos that were added one by one */
    fun loadVideos(context: Context): List<CdaVideo> =
        loadAll(context).find { it.key == CdaShare.VIDEOS }?.videos.orEmpty()

    /** @param new all that [loadVideos] should return */
    fun saveVideos(context: Context, new: List<CdaVideo>) {
        synchronized(this) {
            val (own, foreign) = loadAll(context).filter { it.key != CdaShare.VIDEOS }.partition { !it.isForeign }
            val name = CdaShare.createName(context.getString(R.string.cda_videos), context.getString(site.title))
            val folder = if (new.isEmpty()) emptyList() else listOf(CdaFolder(name, new, CdaShare.VIDEOS))
            save(context, own + folder + foreign, getSource(context).orEmpty(), System.currentTimeMillis())
        }
        ProgressSync.onChanged(context)
    }

    /** @param isImported whether another device has made the list, which then knows when something was added */
    @Synchronized
    private fun save(context: Context, list: List<CdaFolder>, source: String, time: Long, isImported: Boolean = false) {
        load(context)
        val new = setTimes(list, if (isImported) 0 else time / 60_000)
        if (new != allFolders) {
            folders = select(new)
            version++
        }
        allFolders = new
        prefs(context).edit {
            putString("folders", format(new))
            putString("source", source)
            putLong("time", time)
        }
    }

    // Synchronization

    /** What [exportAll] has made of a list, which can be a lot to do again each time */
    private var exported: Pair<List<CdaFolder>, Map<String, String>>? = null

    /** On all devices, whoever has read the list from the site */
    private fun getId(folder: CdaFolder) = folder.key.ifEmpty { folder.name }

    /** For [ProgressSync]: each folder, and where the list is from, which folders it has and since when */
    @Synchronized
    fun exportAll(context: Context): Map<String, String> {
        val all = loadAll(context)
        // nothing was ever here, which is not the same as if the user has removed all of it
        if (all.isEmpty() && prefs(context).getString("folders", null) != "[]")
            return emptyMap()
        val folders = exported?.takeIf { it.first === all }?.second
            ?: all.associate { FOLDER + getId(it) to format(listOf(it)) }.also { exported = all to it }
        val source = getSource(context)?.takeIf(::isShared).orEmpty()
        val order = JSONArray().put(source).put(JSONArray(all.map(::getId)))
        return folders + (ORDER to "$order;${prefs(context).getLong("time", 0)}")
    }

    /** Whether other devices can read from there */
    private fun isShared(source: String) = source == ACCOUNT || SmbPath.isSmbUrl(source)

    /** Opposite of [exportAll] for what has changed */
    @Synchronized
    fun importAll(context: Context, values: Map<String, String>) {
        if (values.isEmpty())
            return
        val old = loadAll(context)
        val folders = old.associateByTo(HashMap(), ::getId)
        for ((key, value) in values) {
            if (!key.startsWith(FOLDER))
                continue
            val id = key.substring(FOLDER.length)
            // empty for "null", which stands for a folder that is gone
            val folder = if (value == "null") null else parse(value).singleOrNull() ?: continue
            if (folder != null) folders[id] = folder else folders -= id
        }
        var ids = old.map(::getId)
        var source = getSource(context).orEmpty()
        var time = prefs(context).getLong("time", 0)
        var isCleared = false
        values[ORDER]?.let { value ->
            try {
                with (JSONArray(value.substringBeforeLast(';'))) {
                    val new = getString(0)
                    // a file that is only here can still be read again
                    if (new.isNotEmpty() || isShared(source))
                        source = new
                    ids = getJSONArray(1).let { array -> List(array.length()) { array.getString(it) } }
                    isCleared = ids.isEmpty()
                }
                time = value.substringAfterLast(';').toLongOrNull() ?: 0
            } catch (_: JSONException) {
                // not saved by this app
            }
        }
        val new = ids.distinct().mapNotNull { folders[it] }
        if (new.isNotEmpty() || isCleared)
            save(context, new, source, time, isImported = true)
    }

    @Synchronized
    fun clear(context: Context) {
        prefs(context).edit { clear() }
        folders = null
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
            for (video in folder.videos) {
                val values = JSONArray().put(video.url.id).put(video.title).put(video.duration)
                if (video.added != 0L || video.listed != 0L)
                    values.put(video.added)
                videos.put(if (video.listed == 0L) values else values.put(video.listed))
            }
            val values = JSONArray().put(folder.name).put(videos).put(folder.key).put(folder.count)
            if (folder.isSeries)
                values.put(true)
            if (folder.series.isNotEmpty()) {
                values.put(folder.series)
                if (folder.fixes != EpisodeFixes.NONE)
                    values.put(folder.fixes.format())
            }
            array.put(values)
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
                CdaVideo(CdaUrl(video.getString(0), site), video.getString(1), video.getLong(2),
                    video.optLong(3), video.optLong(4).coerceIn(0, MAX_TIME))
            }, folder.optString(2), folder.optInt(3, -1), folder.optBoolean(4), folder.optString(5),
                folder.optJSONArray(6)?.let(EpisodeFixes::parse) ?: EpisodeFixes.NONE)
        }
    } catch (e: JSONException) {
        Log.w(TAG, "Failed to read the list of videos", e)
        emptyList()
    }

    companion object {
        private const val TAG = "mpv"

        /** In minutes, more wouldn't fit into what [CdaCatalog] makes of it */
        private const val MAX_TIME = (1L shl 26) - 1

        /** What [getSource] is if the list is from the site, see [CdaSync] */
        const val ACCOUNT = "account"
        /** Key of the value that says which folders there are */
        const val ORDER = "order"
        /** What the keys of folders start with */
        const val FOLDER = "f:"
    }
}
