package `is`.xyz.mpv.cover

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.xtream.XtreamItem
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException

/**
 * Covers that the user has chosen for movies, series, and files on computers. They replace all others.
 *
 * Each is a small copy of the picture, so the original isn't needed anymore. The name of a file is
 * the ID of what it belongs to and when it was chosen, so a new cover is always another file.
 */
object CustomCovers {
    // the same as the posters from TMDB
    private const val WIDTH = 342
    private const val HEIGHT = 513
    private const val QUALITY = 85
    private const val MAX_SIZE = 1024 * 1024
    private val NAME = Regex("([0-9a-f]{32})-(\\d{1,18})\\.jpg")

    private var files: ConcurrentHashMap<String, File>? = null

    /** The same title has the same cover wherever it's from. Names given by the user don't matter. */
    private fun getId(item: XtreamItem) = hash(item.original.key)

    private fun getId(file: SmbPath) = hash(file.toUrl())

    private fun hash(key: String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

    private fun getDirectory(context: Context) = File(context.applicationContext.filesDir, "covers")

    @Synchronized
    private fun load(context: Context): ConcurrentHashMap<String, File> = files ?: run {
        val found = ConcurrentHashMap<String, File>()
        for (file in getDirectory(context).listFiles().orEmpty().sortedBy { getTime(it) })
            NAME.matchEntire(file.name)?.let { found[it.groupValues[1]] = file }
        found.also { files = it }
    }

    private fun getTime(file: File) = NAME.matchEntire(file.name)?.groupValues?.get(2)?.toLong() ?: 0

    /** @return a file for Glide, null if the usual cover is to be shown */
    fun get(context: Context, item: XtreamItem): File? {
        val files = load(context)
        return if (files.isEmpty()) null else files[getId(item)]
    }

    fun get(context: Context, file: SmbPath): File? {
        val files = load(context)
        return if (files.isEmpty()) null else files[getId(file)]
    }

    /** Like [get], but those of the folders it's in are used, too. */
    fun getNearest(context: Context, file: SmbPath): File? {
        if (load(context).isEmpty())
            return null
        return generateSequence(file) { it.parent }.takeWhile { it.path.isNotEmpty() }
            .firstNotNullOfOrNull { get(context, it) }
    }

    /**
     * Blocks.
     * @param model the picture, as anything that Glide can load
     * @throws IOException if it can't be read or isn't a picture
     */
    fun set(context: Context, item: XtreamItem, model: Any) = set(context, getId(item), model)

    fun set(context: Context, file: SmbPath, model: Any) = set(context, getId(file), model)

    private fun set(context: Context, id: String, model: Any) {
        val manager = Glide.with(context.applicationContext)
        val target = manager.asBitmap().load(model).centerCrop().disallowHardwareConfig()
            .skipMemoryCache(true).diskCacheStrategy(DiskCacheStrategy.NONE).submit(WIDTH, HEIGHT)
        try {
            val bitmap = target.get()
            write(context, id, System.currentTimeMillis()) { file ->
                file.outputStream().use {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it))
                        throw IOException("failed to save a cover")
                }
            }
        } catch (e: ExecutionException) {
            throw IOException("failed to load a picture", e)
        } finally {
            manager.clear(target)
        }
        ProgressSync.onChanged(context)
    }

    fun remove(context: Context, item: XtreamItem) = remove(context, getId(item))

    fun remove(context: Context, file: SmbPath) = remove(context, getId(file))

    private fun remove(context: Context, id: String) {
        delete(context, id)
        ProgressSync.onChanged(context)
    }

    @Synchronized
    private fun delete(context: Context, id: String) {
        load(context).remove(id)?.delete()
    }

    /** @param write called with a file that only gets its name once it's complete */
    @Synchronized
    private fun write(context: Context, id: String, time: Long, write: (File) -> Unit) {
        val directory = getDirectory(context)
        directory.mkdirs()
        val temporary = File(directory, "$id.tmp")
        val file = File(directory, "$id-$time.jpg")
        try {
            write(temporary)
            if (!temporary.renameTo(file))
                throw IOException("failed to save a cover")
        } finally {
            temporary.delete()
        }
        load(context).put(id, file)?.takeIf { it != file }?.delete()
    }

    /** For [ProgressSync] and backups, by ID: the picture and when it was chosen */
    fun exportAll(context: Context): Map<String, String> = load(context).mapNotNull { (id, file) ->
        try {
            id to Base64.encodeToString(file.readBytes(), Base64.NO_WRAP) + ";" + getTime(file)
        } catch (_: IOException) {
            // it was just replaced
            null
        }
    }.toMap()

    /** Opposite of [exportAll] for some covers, "null" stands for those that were taken back */
    fun importAll(context: Context, values: Map<String, String>) {
        for ((id, value) in values) {
            if (value == "null") {
                delete(context, id)
                continue
            }
            val time = value.substringAfterLast(';', "").toLongOrNull()?.takeIf { it >= 0 } ?: continue
            if (value.length > MAX_SIZE || !NAME.matches("$id-$time.jpg"))
                continue
            val data = try {
                Base64.decode(value.substringBeforeLast(';'), Base64.DEFAULT)
            } catch (_: IllegalArgumentException) {
                continue
            }
            write(context, id, time) { it.writeBytes(data) }
        }
    }

    @Synchronized
    fun clear(context: Context) {
        getDirectory(context).deleteRecursively()
        files = null
    }
}
