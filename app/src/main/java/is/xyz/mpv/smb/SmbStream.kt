package `is`.xyz.mpv.smb

import com.hierynomus.smbj.share.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.min

/**
 * An open file, as needed by mpv's stream callback API.
 *
 * Called from native code (smb.cpp), so none of the public methods may throw.
 * Except for [cancel] these are never called concurrently.
 */
class SmbStream private constructor(private val path: SmbPath) : Cancellable() {
    private lateinit var file: File

    var size = 0L
        private set
    private var pos = 0L

    // Every request costs a network round trip, so more than what mpv asks for is read at once.
    private var block = ByteArray(MIN_BLOCK)
    private var blockStart = 0L
    private var blockLength = 0
    private var nextLength = MIN_BLOCK

    private fun open() = interruptibly {
        file = SmbClient.open(path)
        size = file.fileInformation.standardInformation.endOfFile
    }

    /** @return number of bytes put into the buffer, 0 on end of file, -1 on error */
    fun read(dst: ByteBuffer): Int {
        try {
            if (pos !in blockStart until blockStart + blockLength && !fillBlock())
                return 0
            val offset = (pos - blockStart).toInt()
            val n = min(blockLength - offset, dst.remaining())
            dst.put(block, offset, n)
            pos += n
            return n
        } catch (e: Exception) {
            if (!cancelled)
                logger.log(Level.WARNING, "SMB read failed", e)
            return -1
        }
    }

    fun seek(newPos: Long): Boolean {
        if (newPos < 0)
            return false
        pos = newPos
        return true
    }

    fun close() {
        // may have to wait for a reply, which mpv shouldn't be held up by
        closer.execute { file.closeSilently() }
    }

    private fun fillBlock(): Boolean {
        // Read small pieces while mpv is jumping around and larger ones during playback
        val sequential = blockLength > 0 && pos == blockStart + blockLength
        nextLength = if (sequential) min(nextLength * 2, MAX_BLOCK) else MIN_BLOCK
        blockLength = 0

        val want = min(nextLength.toLong(), size - pos).toInt()
        if (want <= 0)
            return false
        if (block.size < want)
            block = ByteArray(nextLength)
        val n = interruptibly { readWithRetry(want) }
        if (n <= 0)
            return false
        blockStart = pos
        blockLength = n
        return true
    }

    private fun readWithRetry(length: Int): Int {
        for (delay in RETRY_DELAYS_MS) {
            try {
                return file.read(block, pos, 0, length)
            } catch (e: Exception) {
                if (cancelled || !SmbClient.isConnectionLost(e))
                    throw e
                logger.log(Level.WARNING, "SMB connection lost, reconnecting: $e")
            }
            Thread.sleep(delay)
            try {
                file = SmbClient.open(path)
            } catch (e: Exception) {
                if (cancelled || !SmbClient.isConnectionLost(e))
                    throw e
                // next read fails right away and leads back here
            }
        }
        return file.read(block, pos, 0, length)
    }

    companion object {
        private const val MIN_BLOCK = 128 * 1024
        private const val MAX_BLOCK = 1024 * 1024
        private val RETRY_DELAYS_MS = longArrayOf(0, 1000, 3000)

        private val logger = Logger.getLogger("mpv")

        private val closer = Executors.newSingleThreadExecutor {
            Thread(it, "smb-close").apply { isDaemon = true }
        }

        /** @return null on error */
        @JvmStatic
        fun open(url: String): SmbStream? {
            return try {
                SmbStream(SmbPath.fromUrl(url, false)).apply { open() }
            } catch (e: Exception) {
                logger.log(Level.WARNING, "SMB open failed", e)
                null
            }
        }
    }
}
