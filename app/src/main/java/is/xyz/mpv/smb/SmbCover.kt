package `is`.xyz.mpv.smb

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Picture named "Cover" in a folder, shown on the tile of the folder.
 *
 * @param modified when the file was changed, so that a replaced picture isn't taken from the cache
 */
data class SmbCover(val file: SmbPath, val modified: Long, val size: Long) {
    private class Fetcher(private val cover: SmbCover) : DataFetcher<InputStream> {
        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            val data = try {
                SmbClient.open(cover.file).use { file -> file.inputStream.use { it.readBytes() } }
            } catch (e: IOException) {
                return callback.onLoadFailed(e)
            } catch (e: RuntimeException) {
                // what smbj throws if the computer refuses something
                return callback.onLoadFailed(e)
            }
            callback.onDataReady(ByteArrayInputStream(data))
        }

        override fun cleanup() {}
        override fun cancel() {}
        override fun getDataClass() = InputStream::class.java
        override fun getDataSource() = DataSource.REMOTE
    }

    private class Loader : ModelLoader<SmbCover, InputStream> {
        override fun buildLoadData(model: SmbCover, width: Int, height: Int, options: Options) =
            ModelLoader.LoadData(ObjectKey(model), Fetcher(model))

        override fun handles(model: SmbCover) = true
    }

    private class Factory : ModelLoaderFactory<SmbCover, InputStream> {
        override fun build(factory: MultiModelLoaderFactory) = Loader()
        override fun teardown() {}
    }

    companion object {
        private const val NAME = "cover"
        val EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
        // nobody needs more for a tile, and it has to fit into the memory
        private const val MAX_SIZE = 30 * 1024 * 1024L

        private var isRegistered = false

        /** Teaches Glide to load these. Must be called on the UI thread. */
        fun register(context: Context) {
            if (isRegistered)
                return
            isRegistered = true
            Glide.get(context).registry.append(SmbCover::class.java, InputStream::class.java, Factory())
        }

        fun isCover(file: SmbPath) = !file.isDir &&
                file.name.substringBefore('.').equals(NAME, ignoreCase = true) &&
                file.name.substringAfterLast('.', "").lowercase() in EXTENSIONS

        /**
         * Blocks on the network. Any picture, which can have another name.
         * @throws IOException if it can't be used
         */
        fun get(file: SmbPath): SmbCover = SmbClient.find(file.parent, file.name)
            .firstOrNull { it.size in 1..MAX_SIZE } ?: throw IOException("no such picture, or it's too big")

        /**
         * Blocks on the network. Folders that can't be read are treated as if they had no cover.
         * @throws IOException if the connection was lost
         */
        fun find(folders: List<SmbPath>): Map<SmbPath, SmbCover> {
            val found = mutableMapOf<SmbPath, SmbCover>()
            for (folder in folders) {
                try {
                    SmbClient.find(folder, "$NAME.*")
                        .filter { isCover(it.file) && it.size in 1..MAX_SIZE }
                        .minByOrNull { it.file.name }
                        ?.let { found[folder] = it }
                } catch (e: Exception) {
                    if (SmbClient.isConnectionLost(e))
                        throw IOException(e.message, e)
                }
            }
            return found
        }

        /**
         * Finds a picture for files and folders: from the folder itself, or else from those above it, but not
         * from the top of the share. Otherwise like [find].
         */
        fun findNearest(files: Collection<SmbPath>): Map<SmbPath, SmbCover> {
            val folders = files.associateWith { file ->
                generateSequence(if (file.isDir) file else file.parent) { it.parent }
                    .takeWhile { it.path.isNotEmpty() }.toList()
            }
            val covers = find(folders.values.flatten().distinct())
            return folders.mapNotNull { (file, parents) ->
                parents.firstNotNullOfOrNull { covers[it] }?.let { file to it }
            }.toMap()
        }
    }
}
