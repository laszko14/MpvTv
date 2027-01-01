package `is`.xyz.mpv.recent

import android.content.Context
import android.util.Log
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * Keeps what [RecentHistory] has found, so that it can be shown right after the start of the app.
 * It's only a copy, nothing is lost without it.
 */
internal object RecentCache {
    private const val TAG = "mpv"
    // to be increased when the contents of the file change
    private const val FORMAT = 1

    private var saved: List<RecentItem>? = null

    private fun getFile(context: Context) = File(context.noBackupFilesDir, "recent")

    /** @return empty if there is nothing */
    @Synchronized
    fun load(context: Context): List<RecentItem> {
        saved?.let { return it }
        val file = getFile(context)
        if (!file.exists())
            return emptyList()
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() == FORMAT) List(input.readInt()) { readItem(input) } else emptyList()
            }.also { saved = it }
        } catch (e: IOException) {
            Log.w(TAG, "Failed to read what was watched", e)
            emptyList()
        }
    }

    @Synchronized
    fun save(context: Context, items: List<RecentItem>) {
        if (items == saved)
            return
        val file = getFile(context)
        try {
            // never leave half of it behind
            val temporary = File(file.path + ".tmp")
            DataOutputStream(temporary.outputStream().buffered()).use { out ->
                out.writeInt(FORMAT)
                out.writeInt(items.size)
                items.forEach { writeItem(out, it) }
            }
            if (temporary.renameTo(file))
                saved = items
            else
                temporary.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Failed to save what was watched", e)
        }
    }

    // The progress isn't there, WatchProgress knows it better

    private fun writeItem(out: DataOutputStream, item: RecentItem) {
        out.writeBoolean(item is RecentItem.Title)
        when (item) {
            is RecentItem.Title -> {
                writeTitle(out, item.item)
                val original = item.item.original
                out.writeBoolean(original !== item.item)
                if (original !== item.item)
                    writeTitle(out, original)
                writePaths(out, item.paths)
            }
            is RecentItem.Video -> {
                out.writeUTF(item.path)
                writePaths(out, item.paths)
            }
        }
    }

    private fun readItem(input: DataInputStream): RecentItem {
        if (input.readBoolean()) {
            val title = readTitle(input)
            // the user may have given it another name
            val item = if (input.readBoolean()) title.copy(renamedFrom = readTitle(input)) else title
            return RecentItem.Title(item, readPaths(input), null, 0)
        }
        val path = input.readUTF()
        return RecentItem.Video(path, readPaths(input), WatchProgress.Entry(0, 0, false), 0, null)
    }

    private fun writePaths(out: DataOutputStream, paths: List<String>) {
        out.writeInt(paths.size)
        paths.forEach { out.writeUTF(it) }
    }

    private fun readPaths(input: DataInputStream) = List(input.readInt()) { input.readUTF() }

    private fun writeTitle(out: DataOutputStream, item: XtreamItem) = with (out) {
        writeUTF(item.kind.name)
        writeUTF(item.id)
        writeUTF(item.name)
        writeUTF(item.cover.orEmpty())
        writeUTF(item.extension)
        writeInt(item.year)
        writeLong(item.added)
        writeUTF(item.genres)
        writeLong(item.tmdbId)
        writeUTF(item.otherName)
        writeUTF(item.searchName)
    }

    private fun readTitle(input: DataInputStream) = with (input) {
        val kind = readUTF().let { name -> XtreamKind.entries.find { it.name == name } } ?: throw IOException("unknown kind")
        XtreamItem(kind, readUTF(), readUTF(), readUTF().ifEmpty { null }, readUTF(), readInt(), readLong(),
            readUTF(), readLong(), readUTF(), readUTF())
    }
}
