package `is`.xyz.mpv.cda

import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors

/**
 * Reads a folder from vider.info with everything that is in it, which can be more than a thousand pages.
 * @param share what to read
 * @param old folders from before that belong to it, those with as many videos as then aren't opened
 * @param getPage see [ViderClient.getPage]
 */
internal class ViderReader(private val share: CdaShare, private val old: List<CdaFolder>,
    private val getPage: (String) -> ViderPage = ViderClient::getPage) {
    /**
     * @param user whom the folders belong to
     * @param failed names of folders that couldn't be read
     */
    class Result(val folders: List<CdaFolder>, val user: String, val failed: List<String>)

    /** @param page null until it's read, or if it can't be */
    private class Node(val id: String, val path: List<String>, val count: Int) {
        var page: ViderPage? = null
        var known: CdaFolder? = null
        val children = mutableListOf<Node>()
    }

    @Volatile
    private var isCancelled = false
    /** How many folders were read */
    @Volatile
    var done = 0
        private set
    /** How many folders are known yet, it grows */
    @Volatile
    var total = 0
        private set

    /** How many videos were found in what was read */
    @Volatile
    var videos = 0
        private set

    fun cancel() {
        isCancelled = true
    }

    /**
     * Blocks, for minutes if it's a lot. Any failure is an [IOException].
     * The names of the folders can be the same as those of others.
     */
    fun read(): Result {
        val byKey = old.associateBy { it.key }
        val root = Node(share.folder, emptyList(), -1)
        total = 1
        // if this can't be read then nothing can
        root.page = getPage(root.id)
        done = 1
        videos = root.page!!.videos.size
        val path = root.page!!.path
        val user = path.firstOrNull().orEmpty()
        val failed = mutableListOf<Node>()

        val executor = Executors.newFixedThreadPool(THREADS)
        try {
            val service = ExecutorCompletionService<Pair<Node, ViderPage?>>(executor)
            val seen = hashSetOf(root.id)
            var waiting = 0
            var failures = 0

            fun addChildren(node: Node, path: List<String>) {
                for (folder in node.page!!.folders) {
                    // nothing should be read twice, whatever the site says
                    if (!seen.add(folder.id) || path.size > MAX_DEPTH || (folder.folders == 0 && folder.videos == 0))
                        continue
                    if (seen.size > MAX_FOLDERS)
                        throw IOException("too many folders")
                    val child = Node(folder.id, path + folder.name, folder.videos)
                    node.children += child
                    total++
                    val known = byKey[share.prefix + folder.id]
                    if (known != null && folder.folders == 0 && known.count == folder.videos) {
                        child.known = known
                        done++
                        continue
                    }
                    waiting++
                    service.submit(Callable {
                        child to try {
                            if (isCancelled) null else getPage(child.id)
                        } catch (_: IOException) {
                            null
                        }
                    })
                }
            }

            addChildren(root, path)
            while (waiting > 0) {
                val (node, page) = try {
                    service.take().get()
                } catch (e: ExecutionException) {
                    throw IOException(e.cause)
                } catch (e: InterruptedException) {
                    throw IOException(e)
                }
                waiting--
                if (isCancelled)
                    throw IOException("cancelled")
                done++
                node.page = page
                if (page == null) {
                    failed += node
                    // the connection is gone
                    if (++failures >= MAX_FAILURES)
                        throw IOException("too many failures")
                    continue
                }
                failures = 0
                videos += page.videos.size
                addChildren(node, node.path)
            }
        } finally {
            executor.shutdownNow()
        }

        val folders = mutableListOf<CdaFolder>()
        fun collect(node: Node, path: List<String>) {
            val key = share.prefix + node.id
            val page = node.page
            val known = node.known ?: byKey[key].takeIf { page == null }
            // the folder of the link is needed even if it has nothing but other folders, it's what the link is called
            if (known != null || page?.videos?.isNotEmpty() == true || node === root) {
                val name = CdaShare.createName(ViderClient.createName(path), user)
                folders += when {
                    // it's read again the next time
                    known != null -> known.copy(name = name, count = if (node.known == null) -1 else known.count)
                    // the site counts files that can't be played, too
                    else -> CdaFolder(name, page!!.videos, key, if (node === root) page.videos.size else node.count)
                }
            }
            node.children.forEach { collect(it, it.path) }
        }
        collect(root, path)
        return Result(folders, user, failed.map { ViderClient.createName(it.path) })
    }

    companion object {
        // more than that only makes the site answer with errors
        private const val THREADS = 3
        private const val MAX_FAILURES = 8
        private const val MAX_DEPTH = 20
        private const val MAX_FOLDERS = 20_000
    }
}
