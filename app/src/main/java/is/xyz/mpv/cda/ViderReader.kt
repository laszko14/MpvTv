package `is`.xyz.mpv.cda

import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Reads a folder from vider.info with everything that is in it, which can be more than a thousand pages.
 * The site gives only a few at once, for more the user has to enter a code or wait.
 * @param share what to read
 * @param old folders from before that belong to it, those with as many videos as then aren't opened
 * @param onPart called with what is there so far before it waits, if that is more than the last time
 * @param askCode blocks until the user has entered the code, false to wait instead. It gets whether that was
 * already done for the same page, which means that the code was wrong.
 * @param getPage see [ViderClient.getPage]
 * @param getParallel how many folders the site would give at the same time
 * @param sleep waits for some ms
 */
internal class ViderReader(private val share: CdaShare, old: List<CdaFolder>,
    private val onPart: (Result) -> Unit = {},
    private val askCode: (ViderClient.LimitException, Boolean) -> Boolean = { _, _ -> false },
    private val getPage: (String) -> ViderPage = ViderClient::getPage,
    private val getParallel: () -> Int = { 1 },
    private val sleep: (Long) -> Unit = Thread::sleep) {
    /**
     * @param user whom the folders belong to
     * @param failed names of folders that couldn't be read, or not yet
     */
    class Result(val folders: List<CdaFolder>, val user: String, val failed: List<String>)

    /** @param page null until it's read, or if it can't be */
    private class Node(val id: String, var path: List<String>, val count: Int) {
        var page: ViderPage? = null
        var wasTried = false
        var known: CdaFolder? = null
        val children = mutableListOf<Node>()
    }

    private val byKey = old.associateBy { it.key }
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

    /** For how many seconds it still waits for the site, 0 if it doesn't */
    @Volatile
    var waiting = 0
        private set

    /** Whether the user would rather wait than enter the code */
    @Volatile
    private var isDeclined = false

    fun cancel() {
        isCancelled = true
    }

    /** Stops waiting, the user wants to enter the code. */
    fun resume() {
        isDeclined = false
    }

    /**
     * Blocks, for hours if it's a lot. Any failure is an [IOException].
     * The names of the folders can be the same as those of others.
     */
    fun read(): Result {
        val root = Node(share.folder, emptyList(), -1)
        val seen = hashSetOf(root.id)
        val queue = ArrayDeque<Node>()
        var failures = 0
        total = 1

        fun addChildren(node: Node, path: List<String>) {
            val children = node.page!!.folders.filter { folder ->
                // nothing should be read twice, whatever the site says
                seen.add(folder.id) && path.size <= MAX_DEPTH && (folder.folders != 0 || folder.videos != 0)
            }.map { Node(it.id, path + it.name, it.videos).apply { known = findKnown(it) } }
            if (seen.size > MAX_FOLDERS)
                throw IOException("too many folders")
            node.children += children
            total += children.size
            done += children.count { it.known != null }
            // in the order in which the user would open them
            queue.addAll(0, children.filter { it.known == null })
        }

        // if this can't be read then nothing can
        root.page = waitForPage(root) {}
        root.path = root.page!!.path
        done = 1
        videos = root.page!!.videos.size
        addChildren(root, root.path)
        var saved = 0
        while (queue.isNotEmpty()) {
            if (readTogether(queue) { node, page ->
                    node.page = page
                    failures = 0
                    videos += page.videos.size
                    addChildren(node, node.path)
                    done++
                })
                continue
            val node = queue.removeFirst()
            try {
                val page = waitForPage(node) {
                    if (videos > saved)
                        onPart(createResult(root))
                    saved = videos
                }
                node.page = page
                failures = 0
                videos += page.videos.size
                addChildren(node, node.path)
            } catch (e: IOException) {
                // the connection is gone, or the site doesn't want to give any more
                if (isCancelled || e is ViderClient.LimitException ||
                    // some folders can't be read by anyone
                    (!(node.wasTried && e is ViderClient.AnswerException) && ++failures >= MAX_FAILURES))
                    throw e
            }
            done++
        }
        return createResult(root)
    }

    /**
     * Reads several folders at the same time. What fails is left for [waitForPage], at the end.
     * @param onRead can add to the queue
     * @return false if nothing was done, because they should be read one by one
     */
    private fun readTogether(queue: ArrayDeque<Node>, onRead: (Node, ViderPage) -> Unit): Boolean {
        var limit = getParallel()
        if (limit <= 1 || queue.first().wasTried)
            return false
        val executor = Executors.newFixedThreadPool(limit)
        val service = ExecutorCompletionService<Pair<Node, kotlin.Result<ViderPage>>>(executor)
        val failed = mutableListOf<Node>()
        var running = 0
        var failures = 0
        try {
            while (true) {
                if (isCancelled)
                    throw IOException("cancelled")
                while (running < limit && queue.isNotEmpty() && !queue.first().wasTried) {
                    val node = queue.removeFirst()
                    service.submit {
                        node to try {
                            kotlin.Result.success(getPage(node.id))
                        } catch (e: IOException) {
                            kotlin.Result.failure(e)
                        }
                    }
                    running++
                }
                if (running == 0)
                    return true
                val (node, result) = service.poll(POLL, TimeUnit.MILLISECONDS)?.get() ?: continue
                running--
                result.onSuccess {
                    failures = 0
                    onRead(node, it)
                }.onFailure {
                    node.wasTried = true
                    if (it is ViderClient.LimitException) {
                        // the code has to be asked for only once, so this is the next one
                        queue.addFirst(node)
                        limit = 0
                    } else {
                        failed += node
                        // it was too much, or the connection is gone
                        limit = minOf(limit, maxOf(1, limit / 2))
                        if (++failures >= MAX_FAILURES_TOGETHER)
                            throw it
                    }
                }
            }
        } catch (e: ExecutionException) {
            throw IOException(e.cause)
        } finally {
            executor.shutdownNow()
            queue.addAll(failed)
        }
    }

    /** What was there before if nothing has changed */
    private fun findKnown(folder: ViderPage.Folder) = byKey[share.prefix + folder.id]
        ?.takeIf { folder.folders == 0 && it.count == folder.videos }

    /**
     * Blocks until the site gives the page.
     * @param onWait called before waiting
     */
    private fun waitForPage(node: Node, onWait: () -> Unit): ViderPage {
        var tries = 0
        var isAnswered = false
        while (true) {
            if (isCancelled)
                throw IOException("cancelled")
            try {
                return getPage(node.id)
            } catch (e: ViderClient.LimitException) {
                if (tries == MAX_WAITS)
                    throw e
                if (tries == 0 && !isAnswered)
                    onWait()
                if (!isDeclined) {
                    if (isCancelled || askCode(e, isAnswered)) {
                        isAnswered = true
                        continue
                    }
                    isDeclined = true
                }
            }
            try {
                for (i in (if (tries++ == 0) FIRST_WAIT else WAIT) downTo 1) {
                    waiting = i
                    if (isCancelled || !isDeclined)
                        break
                    sleep(1000)
                }
            } finally {
                waiting = 0
            }
        }
    }

    private fun createResult(root: Node): Result {
        val user = root.path.firstOrNull().orEmpty()
        val folders = mutableListOf<CdaFolder>()
        val failed = mutableListOf<String>()
        fun collect(node: Node) {
            val key = share.prefix + node.id
            val page = node.page
            if (page == null && node.known == null)
                failed += ViderClient.createName(node.path)
            val known = node.known ?: byKey[key].takeIf { page == null }
            // the folder of the link is needed even if it has nothing but other folders, it's what the link is called
            if (known != null || page?.videos?.isNotEmpty() == true || node === root) {
                val name = CdaShare.createName(ViderClient.createName(node.path), user)
                folders += when {
                    // it's read again the next time
                    known != null -> known.copy(name = name, count = if (node.known == null) -1 else known.count)
                    // the site counts files that can't be played, too
                    else -> CdaFolder(name, page!!.videos, key, if (node === root) page.videos.size else node.count)
                }
            }
            node.children.forEach(::collect)
        }
        collect(root)
        return Result(folders, user, failed)
    }

    companion object {
        private const val MAX_FAILURES = 3
        private const val MAX_FAILURES_TOGETHER = 16
        /** In ms, how often to check whether the user has cancelled it */
        private const val POLL = 200L
        /** In seconds. Asking often could make the site wait even longer. */
        private const val FIRST_WAIT = 120
        private const val WAIT = 300
        /** How often to wait for the same page */
        private const val MAX_WAITS = 12
        private const val MAX_DEPTH = 20
        private const val MAX_FOLDERS = 20_000
    }
}
