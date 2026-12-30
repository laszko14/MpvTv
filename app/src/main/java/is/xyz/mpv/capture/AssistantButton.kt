package `is`.xyz.mpv.capture

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import `is`.xyz.mpv.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The assistant button of the remote takes screenshots of the app, holding it records the screen.
 *
 * Android doesn't pass this button on to apps, so it's read with [AdbClient], which also makes the
 * pictures. That only happens while the app is visible.
 */
object AssistantButton {
    enum class Result { OK, NOT_ALLOWED, NO_CONNECTION }

    private const val TAG = "mpv"
    const val PREFERENCE = "assistant_button"

    private const val DIRECTORY = "/sdcard/Pictures/MpvTv"
    /** screenrecord doesn't accept more */
    private const val MAX_SECONDS = 180
    private const val HOLD_MS = 800L
    /** Screens are also stopped for a moment when they are created again */
    private const val LEAVE_MS = 2000L
    private const val MIN_RETRY_MS = 5000L
    private const val MAX_RETRY_MS = 60_000L

    private val KEY_EVENT = Regex("""EV_KEY\s+(?:KEY_VOICECOMMAND|KEY_ASSISTANT)\s+(DOWN|UP)\b""")

    private class Recording(val name: String) {
        var pid: Int? = null
        var isStopping = false
        var isSaved = false
    }

    private lateinit var app: Application
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var visibleScreens = 0

    // Everything below is only used on this thread
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "assistant-button") }
    private var isActive = false
    private var leaving: ScheduledFuture<*>? = null
    private var client: AdbClient? = null
    private var isConnecting = false
    private var retry: ScheduledFuture<*>? = null
    private var retryDelay = MIN_RETRY_MS
    private var wasWarned = false
    private var hold: ScheduledFuture<*>? = null
    private var recording: Recording? = null

    // main thread
    private var toast: Toast? = null

    fun init(application: Application) {
        app = application
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (++visibleScreens == 1)
                    executor.execute { enter() }
            }
            override fun onActivityStopped(activity: Activity) {
                if (--visibleScreens == 0)
                    executor.execute {
                        leaving?.cancel(false)
                        leaving = schedule(LEAVE_MS) { leave() }
                    }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun isEnabled() =
        PreferenceManager.getDefaultSharedPreferences(app).getBoolean(PREFERENCE, false)

    /** The system asks the user for permission if necessary. [onResult] is called on the main thread. */
    fun turnOn(onResult: (Result) -> Unit) = executor.execute {
        if (client != null) {
            main.post { onResult(Result.OK) }
            return@execute
        }
        connect(true) { result -> main.post { onResult(result) } }
    }

    /** Call it after the setting was changed */
    fun turnOff() = executor.execute {
        if (recording != null) stopRecording() else disconnect()
    }

    // Connection

    private fun schedule(delay: Long, action: () -> Unit): ScheduledFuture<*> =
        executor.schedule(action, delay, TimeUnit.MILLISECONDS)

    private fun enter() {
        leaving?.cancel(false)
        leaving = null
        if (isActive)
            return
        isActive = true
        retryDelay = MIN_RETRY_MS
        connectIfNeeded()
    }

    private fun leave() {
        if (visibleScreens > 0)
            return
        isActive = false
        // the connection is closed once it's saved
        if (recording != null) stopRecording() else disconnect()
    }

    private fun disconnect() {
        retry?.cancel(false)
        hold?.cancel(false)
        client?.close()
        client = null
    }

    private fun connectIfNeeded() {
        if (!isActive || !isEnabled() || client != null || isConnecting)
            return
        connect(false) { result ->
            if (result == Result.OK)
                return@connect
            if (!wasWarned) {
                wasWarned = true
                show(if (result == Result.NOT_ALLOWED) R.string.assistant_button_not_allowed
                    else R.string.assistant_button_no_connection)
            }
            // it can be right after the TV was turned on
            if (result == Result.NO_CONNECTION)
                retryLater()
        }
    }

    private fun retryLater() {
        retry?.cancel(false)
        retry = schedule(retryDelay) { connectIfNeeded() }
        retryDelay = (retryDelay * 2).coerceAtMost(MAX_RETRY_MS)
    }

    private fun connect(ask: Boolean, onResult: (Result) -> Unit) {
        if (isConnecting) {
            // it doesn't take long, unless the system is asking already
            schedule(500) { if (client != null) onResult(Result.OK) else connect(ask, onResult) }
            return
        }
        isConnecting = true
        thread(name = "adb-connect") {
            var new: AdbClient? = null
            val result = try {
                // not in the settings, so that it can't get into any backup
                new = AdbClient.connect(File(app.noBackupFilesDir, "adb_key"), ask) {
                    executor.execute { onDisconnected(it) }
                }
                Result.OK
            } catch (_: AdbClient.NotAllowedException) {
                Result.NOT_ALLOWED
            } catch (e: Exception) {
                Log.w(TAG, "No connection for the assistant button: $e")
                Result.NO_CONNECTION
            }
            executor.execute {
                isConnecting = false
                if (new?.isClosed == true) {
                    onResult(Result.NO_CONNECTION)
                    return@execute
                }
                client = new
                new?.let { listen(it) }
                onResult(result)
                if (!isActive)
                    disconnect()
            }
        }
    }

    private fun listen(client: AdbClient) {
        client.run("getevent -l", { line ->
            KEY_EVENT.find(line)?.let { match ->
                val isDown = match.groupValues[1] == "DOWN"
                executor.execute { if (isDown) onDown() else onUp() }
            }
        }, { client.close() })
        wasWarned = false
        retryDelay = MIN_RETRY_MS
    }

    private fun onDisconnected(closed: AdbClient) {
        // it isn't this one anymore if it was closed on purpose
        if (client !== closed)
            return
        hold?.cancel(false)
        hold = null
        client = null
        if (isActive && isEnabled())
            retryLater()
    }

    // Button

    private fun onDown() {
        if (recording != null) {
            stopRecording()
            return
        }
        if (visibleScreens == 0 || !isEnabled())
            return
        // so that it isn't in the next picture
        main.post { toast?.cancel() }
        hold?.cancel(false)
        hold = schedule(HOLD_MS) {
            hold = null
            startRecording()
        }
    }

    private fun onUp() {
        // otherwise it was already used for something else
        if (hold?.cancel(false) == true)
            takeScreenshot()
        hold = null
    }

    // Pictures

    private fun newName(extension: String) =
        "MpvTv-${SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date())}.$extension"

    private fun takeScreenshot() {
        val client = client ?: return
        val name = newName("png")
        var isSaved = false
        client.run("mkdir -p $DIRECTORY && screencap -p $DIRECTORY/$name && echo SAVED",
            { if (it == "SAVED") isSaved = true },
            { if (isSaved) show(R.string.assistant_button_screenshot, name) else show(R.string.assistant_button_failed) })
    }

    private fun startRecording() {
        val client = client ?: return
        val new = Recording(newName("mp4"))
        recording = new
        show(R.string.assistant_button_recording)
        val path = "$DIRECTORY/${new.name}"
        val record = "echo PID $$; exec screenrecord --time-limit $MAX_SECONDS $path"
        client.run("mkdir -p $DIRECTORY; sh -c '$record'; [ -s $path ] && echo SAVED", { line ->
            executor.execute {
                if (line == "SAVED") {
                    new.isSaved = true
                } else if (line.startsWith("PID ")) {
                    new.pid = line.removePrefix("PID ").toIntOrNull()
                    if (new.isStopping)
                        new.pid?.let { interrupt(it) }
                }
            }
        }, { executor.execute { onRecorded(new) } })
    }

    private fun stopRecording() {
        val recording = recording ?: return
        if (recording.isStopping)
            return
        recording.isStopping = true
        recording.pid?.let { interrupt(it) }
    }

    /** It finishes the file then */
    private fun interrupt(pid: Int) {
        client?.run("kill -INT $pid", {}, {})
    }

    private fun onRecorded(ended: Recording) {
        recording = null
        if (ended.isSaved)
            show(R.string.assistant_button_recorded, ended.name)
        else
            show(R.string.assistant_button_failed)
        if (!isActive || !isEnabled())
            disconnect()
    }

    private fun show(@StringRes text: Int, vararg args: Any) = main.post {
        toast?.cancel()
        toast = Toast.makeText(app, app.getString(text, *args), Toast.LENGTH_LONG).also { it.show() }
    }
}
