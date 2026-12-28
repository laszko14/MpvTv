package `is`.xyz.mpv.smb

import java.io.InterruptedIOException

/**
 * Blocking work that can be aborted from another thread.
 */
open class Cancellable {
    @Volatile
    protected var cancelled = false
        private set
    private var worker: Thread? = null

    protected fun <T> interruptibly(block: () -> T): T {
        synchronized(this) {
            if (cancelled)
                throw InterruptedIOException("cancelled")
            worker = Thread.currentThread()
        }
        synchronized(active) { active.add(this) }
        try {
            return block()
        } finally {
            synchronized(active) { active.remove(this) }
            synchronized(this) {
                worker = null
                // the thread isn't ours, so don't leave the flag set
                Thread.interrupted()
            }
        }
    }

    @Synchronized
    fun cancel() {
        cancelled = true
        worker?.interrupt()
    }

    companion object {
        private val active = mutableSetOf<Cancellable>()

        /** Abort everything that is currently blocking. */
        fun cancelAll() {
            synchronized(active) { active.toList() }.forEach { it.cancel() }
        }
    }
}
