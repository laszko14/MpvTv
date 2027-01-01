package `is`.xyz.mpv.xtream

import android.content.Context
import android.util.Log
import android.util.LruCache
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.abs

/**
 * Remembers the titles in each folder of the account, also after the app was closed, since
 * providers take long to send them.
 */
object XtreamItemCache {
    /** @param time when the list was requested, in ms */
    class Entry(val items: List<XtreamItem>, private val time: Long) {
        // the clock of a TV can be wrong for a while after it's turned on
        val isOutdated get() = abs(System.currentTimeMillis() - time) > MAX_AGE

        fun copy(items: List<XtreamItem>) = Entry(items, time)
    }

    private const val TAG = "mpv"
    // to be increased when the contents of the files change, or how names are cleaned (TitleName)
    private const val FORMAT = 1
    private const val MAX_AGE = 3600_000L
    private const val MAX_IN_MEMORY = 200
    private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,40}")

    private val memory = LruCache<Pair<XtreamKind, String>, Entry>(MAX_IN_MEMORY)

    /** Changes when the lists of another account are no longer wanted, see [put] */
    @get:Synchronized
    var generation = 0
        private set

    @Synchronized
    fun get(context: Context, kind: XtreamKind, folder: String): Entry? {
        memory[kind to folder]?.let { return it }
        val file = getFile(context, kind, folder)?.takeIf { it.exists() } ?: return null
        return try {
            read(file, kind)?.also { memory.put(kind to folder, it) }
        } catch (e: IOException) {
            Log.w(TAG, "Failed to read a saved list", e)
            null
        }
    }

    /** @param generation as it was before the list was requested */
    @Synchronized
    fun put(context: Context, kind: XtreamKind, folder: String, items: List<XtreamItem>, generation: Int) {
        if (generation != this.generation)
            return
        val file = getFile(context, kind, folder)
        // could also be a problem of the server, so ask again the next time
        if (items.isEmpty()) {
            memory.remove(kind to folder)
            file?.delete()
            return
        }
        val time = System.currentTimeMillis()
        memory.put(kind to folder, Entry(items, time))
        if (file == null)
            return
        try {
            file.parentFile?.mkdirs()
            // never leave half of a list behind
            val temporary = File(file.path + ".tmp")
            write(temporary, items, time)
            if (!temporary.renameTo(file))
                temporary.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Failed to save a list", e)
        }
    }

    @Synchronized
    fun clear(context: Context) {
        generation++
        memory.evictAll()
        getDirectory(context).deleteRecursively()
    }

    private fun getDirectory(context: Context) = File(context.noBackupFilesDir, "xtream_lists")

    /** @return null if the provider uses an ID that can't be part of a file name */
    private fun getFile(context: Context, kind: XtreamKind, folder: String) =
        if (SAFE_ID.matches(folder)) File(getDirectory(context), "${kind}_$folder") else null

    private fun write(file: File, items: List<XtreamItem>, time: Long) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(FORMAT)
            out.writeLong(time)
            out.writeInt(items.size)
            for (item in items) {
                out.writeUTF(item.id)
                out.writeUTF(item.name)
                out.writeUTF(item.cover.orEmpty())
                out.writeUTF(item.extension)
                out.writeInt(item.year)
                out.writeLong(item.added)
                out.writeUTF(item.genres)
                out.writeLong(item.tmdbId)
                out.writeUTF(item.key)
            }
        }
    }

    private fun read(file: File, kind: XtreamKind): Entry? =
        DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readInt() != FORMAT)
                return null
            val time = input.readLong()
            val items = mutableListOf<XtreamItem>()
            repeat(input.readInt()) {
                val item = XtreamItem(kind, input.readUTF(), input.readUTF(),
                    input.readUTF().ifEmpty { null }, input.readUTF(), input.readInt(),
                    input.readLong(), input.readUTF(), input.readLong())
                item.restoreKey(input.readUTF())
                items.add(item)
            }
            Entry(items, time)
        }
}
