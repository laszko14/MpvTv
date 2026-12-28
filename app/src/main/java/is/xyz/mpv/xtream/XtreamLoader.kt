package `is`.xyz.mpv.xtream

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Runs requests in the background. Only the result of the latest one is delivered, and only
 * as long as the owner exists.
 */
class XtreamLoader(private val owner: LifecycleOwner) {
    private var latest = 0

    /** @param onDone called on the UI thread, a failure is always an [IOException] */
    fun <T> load(work: () -> T, onDone: (Result<T>) -> Unit) {
        val id = ++latest
        executor.execute {
            val result = try {
                Result.success(work())
            } catch (e: IOException) {
                Result.failure(e)
            }
            handler.post {
                if (id == latest && owner.lifecycle.currentState != Lifecycle.State.DESTROYED)
                    onDone(result)
            }
        }
    }

    fun cancel() {
        latest++
    }

    companion object {
        private val executor = Executors.newCachedThreadPool()
        private val handler = Handler(Looper.getMainLooper())
    }
}
