package `is`.xyz.mpv.tv

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.preference.PreferenceManager
import android.view.LayoutInflater
import android.view.SurfaceHolder
import android.view.ViewGroup
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPVLib
import `is`.xyz.mpv.MPVLib.MpvEvent
import `is`.xyz.mpv.MPVView
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.xtream.TitleIndexer
import java.util.concurrent.Executors

/**
 * Plays channels. libmpv exists only while there is something to play, since everything in the app
 * has to share it.
 * @param container gets the view with the picture
 * @param onProgrammeEnded something from the archive was watched to its end, or up to the current time
 */
internal class TvPlayer(private val container: ViewGroup, private val onStateChanged: (State) -> Unit,
    private val onProgrammeEnded: () -> Unit) :
    MPVLib.EventObserver {
    enum class State {
        STOPPED,
        LOADING,
        PLAYING,
        /** gave up on this channel */
        FAILED,
        /** a video that was put in the background is still being played */
        BUSY
    }

    private val context: Context = container.context
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequestCompat? = null

    /** null unless there is something to play */
    var view: MPVView? = null
        private set
    private var hasSurface = false

    private var channel: TvChannel? = null
    private var addresses = emptyList<String>()
    /** which of them is used, stays the same as long as it works */
    private var addressIndex = 0
    private var failures = 0
    private var busyTries = 0
    /** when the picture appeared, 0 if it hasn't */
    private var playingSince = 0L

    // Only for the archive

    /** null if this is live */
    private var programme: TvProgramme? = null
    /** where in the programme the stream starts, since not all servers allow seeking */
    private var offset = 0L
    /** where in the programme the user is, in ms */
    var position = 0L
        private set
    var isPaused = false
        private set
    /** changes when something else is to be played */
    private var request = 0
    private var isResolving = false

    var state = State.STOPPED
        private set(value) {
            if (field == value)
                return
            field = value
            onStateChanged(value)
        }

    private val startRunnable = Runnable { start() }
    private val endRunnable = Runnable { checkEnd() }

    /**
     * @param programme from the archive of the channel, null for what is on now
     * @param position where to start in the programme, in ms
     */
    fun play(channel: TvChannel, programme: TvProgramme? = null, position: Long = 0) {
        this.channel = channel
        this.programme = programme
        this.position = position
        setPaused(false)
        request++
        isResolving = false
        addressIndex = 0
        failures = 0
        busyTries = 0
        playingSince = 0
        handler.removeCallbacks(startRunnable)
        handler.removeCallbacks(endRunnable)
        state = State.LOADING
        if (programme != null)
            return openArchive(position)
        addresses = TvChannels.resolve(context, channel)
        if (addresses.isEmpty())
            state = State.FAILED
        else
            start()
    }

    /**
     * Asks for the rest of the programme.
     * @param from in ms, already as exact as the server can take it
     */
    private fun openArchive(from: Long) {
        val channel = channel ?: return
        val programme = programme ?: return
        offset = from
        position = from
        playingSince = 0
        isResolving = true
        handler.removeCallbacks(startRunnable)
        handler.removeCallbacks(endRunnable)
        state = State.LOADING
        val current = ++request
        executor.execute {
            val found = TvArchiveUrls.get(context, channel, programme.start + from, programme.end)
            handler.post {
                if (current != request)
                    return@post
                isResolving = false
                addresses = found
                if (found.isEmpty())
                    state = State.FAILED
                else
                    start()
            }
        }
    }

    fun setPaused(paused: Boolean) {
        isPaused = paused
        if (view != null)
            MPVLib.setPropertyBoolean("pause", paused)
    }

    /** Only for the archive. @param target in ms from the start of the programme */
    fun seekTo(target: Long) {
        val channel = channel ?: return
        if (programme == null)
            return
        val canSeek = playingSince != 0L && target >= offset &&
                MPVLib.getPropertyBoolean("seekable") == true &&
                MPVLib.getPropertyBoolean("partially-seekable") != true
        if (canSeek) {
            position = target
            MPVLib.command(arrayOf("seek", ((target - offset) / 1000).toString(), "absolute"))
            return
        }
        failures = 0
        openArchive(round(target, channel, target > position))
    }

    /** The server may take only whole minutes, but a step must not lead into the other direction. */
    private fun round(target: Long, channel: TvChannel, up: Boolean): Long {
        val precision = channel.archive?.let { TvArchiveUrls.getPrecision(it) } ?: 1
        val length = programme?.let { minOf(it.end, System.currentTimeMillis()) - it.start } ?: 0
        val limit = (length - 1).coerceAtLeast(0) / precision
        return ((if (up) target + precision - 1 else target) / precision).coerceAtMost(limit) * precision
    }

    fun stop() {
        channel = null
        programme = null
        isPaused = false
        isResolving = false
        request++
        handler.removeCallbacksAndMessages(null)
        release()
        state = State.STOPPED
    }

    private fun start() {
        val channel = channel ?: return
        if (view == null && !create()) {
            // A video that was just closed can take a moment
            if (++busyTries > MAX_BUSY_TRIES)
                state = State.BUSY
            else
                handler.postDelayed(startRunnable, BUSY_INTERVAL)
            return
        }
        // a provider can offer the same in several ways
        val address = addresses[addressIndex % addresses.size]
        MPVLib.setPropertyString("user-agent", channel.userAgent.ifEmpty { DEFAULT_USER_AGENT })
        MPVLib.setPropertyString("referrer", channel.referrer)
        if (hasSurface)
            MPVLib.command(arrayOf("loadfile", address))
        else
            view!!.playFile(address)
    }

    private fun create(): Boolean {
        if (BaseMPVView.isInUse)
            return false
        Utils.copyAssets(context)
        val new = LayoutInflater.from(context).inflate(R.layout.tv_player_view, container, false) as MPVView
        MPVLib.addObserver(this)
        new.initialize(context.filesDir.path, context.cacheDir.path)
        // The addresses contain credentials and mpv logs them in many places
        MPVLib.setPropertyString("msg-level", "all=fatal")
        // would ask again for every address that fails
        MPVLib.setPropertyString("ytdl", "no")
        // stay around when a stream breaks off
        MPVLib.setPropertyString("idle", "yes")
        MPVLib.setPropertyString("keep-open", "no")
        MPVLib.setPropertyString("resume-playback", "no")
        MPVLib.setPropertyString("osd-level", "0")
        MPVLib.setPropertyString("network-timeout", NETWORK_TIMEOUT)
        // other channels have other tracks
        MPVLib.setPropertyString("reset-on-next-file", "aid,sid,secondary-sid,audio-delay,sub-delay")
        // called after the callback of the view itself
        new.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (view === new)
                    hasSurface = true
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (view === new)
                    hasSurface = false
            }
        })
        view = new
        container.addView(new, 0)
        requestAudioFocus()
        // leaves the network and CPU to the video
        TitleIndexer.paused = true
        return true
    }

    private fun release() {
        val old = view ?: return
        view = null
        MPVLib.removeObserver(this)
        // the surface is still there, but has to be given back before
        if (hasSurface)
            old.surfaceDestroyed(old.holder)
        hasSurface = false
        old.destroy()
        container.removeView(old)
        focusRequest?.let { AudioManagerCompat.abandonAudioFocusRequest(audioManager, it) }
        focusRequest = null
        TitleIndexer.paused = false
    }

    /** Called if no file is open anymore, unless the next one is already being opened. */
    private fun checkEnd() {
        if (view == null || state == State.FAILED || MPVLib.getPropertyBoolean("idle-active") != true)
            return
        if (isResolving)
            return
        val programme = programme
        if (programme != null && playingSince != 0L) {
            val reached = programme.start + position
            if (minOf(programme.end, System.currentTimeMillis()) - reached < END_TOLERANCE)
                return onProgrammeEnded()
        }
        val now = SystemClock.elapsedRealtime()
        if (playingSince != 0L && now - playingSince > STABLE_AFTER)
            failures = 0
        else {
            failures++
            addressIndex++
        }
        playingSince = 0
        if (failures >= MAX_FAILURES) {
            // the recording may be shorter than announced
            if (programme != null && position > 0 && programme.end - programme.start - position < MAX_MISSING)
                return onProgrammeEnded()
            state = State.FAILED
            return
        }
        state = State.LOADING
        if (programme != null && position != offset) {
            // go on where it broke off
            openArchive(round(position, channel ?: return, false))
            return
        }
        // the other address can be tried right away
        val delay = if (failures in 1 until addresses.size) 0 else RETRY_INTERVAL
        handler.postDelayed(startRunnable, delay)
    }

    private fun requestAudioFocus() {
        if (PreferenceManager.getDefaultSharedPreferences(context).getBoolean("ignore_audio_focus", false))
            return
        val attributes = AudioAttributesCompat.Builder()
            .setUsage(AudioAttributesCompat.USAGE_MEDIA)
            .setContentType(AudioAttributesCompat.CONTENT_TYPE_MOVIE)
            .build()
        val request = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { onAudioFocusChange(it) }
            .build()
        AudioManagerCompat.requestAudioFocus(audioManager, request)
        focusRequest = request
    }

    private fun onAudioFocusChange(change: Int) {
        if (view == null)
            return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> stop()
            // pausing would mean missing out on something
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> MPVLib.setPropertyBoolean("mute", true)
            AudioManager.AUDIOFOCUS_GAIN -> MPVLib.setPropertyBoolean("mute", false)
        }
    }

    // These are called on the event thread

    override fun event(eventId: Int) {
        when (eventId) {
            MpvEvent.MPV_EVENT_END_FILE -> {
                handler.removeCallbacks(endRunnable)
                handler.postDelayed(endRunnable, END_DELAY)
            }
            MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> handler.post {
                if (view != null && channel != null) {
                    if (playingSince == 0L)
                        playingSince = SystemClock.elapsedRealtime()
                    state = State.PLAYING
                }
            }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        if (property != "paused-for-cache")
            return
        handler.post {
            if (view != null && playingSince != 0L && state != State.FAILED)
                state = if (value) State.LOADING else State.PLAYING
        }
    }

    override fun eventProperty(property: String) {}
    override fun eventProperty(property: String, value: Long) {
        if (property != "time-pos")
            return
        handler.post {
            // could still be about what was played before
            if (programme != null && playingSince != 0L && !isResolving)
                position = offset + value * 1000
        }
    }

    override fun eventProperty(property: String, value: Double) {}
    override fun eventProperty(property: String, value: String) {}

    companion object {
        private const val DEFAULT_USER_AGENT = "libmpv"
        private const val NETWORK_TIMEOUT = "15" // seconds
        // the next file is opened within this time if there is one
        private const val END_DELAY = 300L
        private const val RETRY_INTERVAL = 2000L
        private const val STABLE_AFTER = 10_000L
        private const val MAX_FAILURES = 6
        private const val BUSY_INTERVAL = 250L
        private const val MAX_BUSY_TRIES = 12
        // recordings aren't cut exactly
        private const val END_TOLERANCE = 60_000L
        private const val MAX_MISSING = 5 * 60_000L

        private val executor = Executors.newCachedThreadPool()
    }
}
