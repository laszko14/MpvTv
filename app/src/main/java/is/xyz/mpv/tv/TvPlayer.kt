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

/**
 * Plays channels. libmpv exists only while there is something to play, since everything in the app
 * has to share it.
 * @param container gets the view with the picture
 */
internal class TvPlayer(private val container: ViewGroup, private val onStateChanged: (State) -> Unit) :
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
    private var failures = 0
    private var busyTries = 0
    /** when the picture appeared, 0 if it hasn't */
    private var playingSince = 0L

    var state = State.STOPPED
        private set(value) {
            if (field == value)
                return
            field = value
            onStateChanged(value)
        }

    private val startRunnable = Runnable { start() }
    private val endRunnable = Runnable { checkEnd() }

    fun play(channel: TvChannel) {
        this.channel = channel
        addresses = TvChannels.resolve(context, channel)
        failures = 0
        busyTries = 0
        playingSince = 0
        handler.removeCallbacks(startRunnable)
        handler.removeCallbacks(endRunnable)
        state = State.LOADING
        if (addresses.isEmpty())
            state = State.FAILED
        else
            start()
    }

    fun stop() {
        channel = null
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
        val address = addresses[failures % addresses.size]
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
        val now = SystemClock.elapsedRealtime()
        if (playingSince != 0L && now - playingSince > STABLE_AFTER)
            failures = 0
        else
            failures++
        playingSince = 0
        if (failures >= MAX_FAILURES) {
            state = State.FAILED
            return
        }
        state = State.LOADING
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
    override fun eventProperty(property: String, value: Long) {}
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
    }
}
