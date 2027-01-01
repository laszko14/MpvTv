package `is`.xyz.mpv

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Settings of the current video.
 * @param onClosed called once the menu is gone, unless something else is opened from it
 */
internal class PlayerMenu(
    context: Context,
    private val player: MPVView,
    private val host: Host,
    private var onClosed: (() -> Unit)?,
) : SidePanelMenu(context) {
    interface Host {
        val isPlayingAudio: Boolean
        /** nothing but audio is being played */
        val audioOnly: Boolean
        var progressLineStyle: ProgressLineStyle
        /** a TV channel, for which not everything makes sense */
        val isLive: Boolean get() = false

        /** Called before the decoder is changed */
        fun onDecoderPicked(decoder: String) {}
        fun onTrackPicked(type: String, id: Int)
        /** Let the user pick a file and pass it to an mpv command, calls [onDone] in any case */
        fun addExternalFile(@StringRes title: Int, command: String, onDone: () -> Unit)
        fun addPlaylistFile(onDone: () -> Unit)
        fun addPlaylistUrl(onDone: () -> Unit)
        fun playInBackground()
    }

    init {
        setOnDismissListener { onClosed?.invoke() }
    }

    fun show(page: PlayerMenu.() -> MenuPage) {
        show()
        openPage { page() }
    }

    private fun str(@StringRes id: Int) = context.getString(id)

    /** Row that opens another page */
    private fun link(@StringRes label: Int, icon: Int = 0, value: String? = null, page: () -> MenuPage) =
        MenuRow.Item(str(label), icon, value, opensPage = true) { openPage(page) }

    /** Row that does something and closes the menu */
    private fun action(@StringRes label: Int, icon: Int = 0, onClick: () -> Unit) =
        MenuRow.Item(str(label), icon) { onClick(); dismiss() }

    /** Rows of which one is chosen, choosing closes the menu */
    private fun <T> choices(values: List<T>, current: T?, label: (T) -> String, onPick: (T) -> Unit) =
        values.map {
            MenuRow.Item(label(it), checked = it == current) { onPick(it); dismiss() }
        }

    /** Setting that goes through a list of values and starts over at the end */
    private fun <T> cycle(
        @StringRes label: Int, values: List<T>, format: (T) -> String, get: () -> T,
        swatch: ((T) -> Int)? = null, set: (T) -> Unit
    ) = MenuRow.Setting(str(label), { format(get()) }, swatch = swatch?.let { { it(get()) } }) { by ->
        val index = values.indexOf(get()).coerceAtLeast(0)
        // long lists aren't worth skipping values
        set(values[(index + by.coerceIn(-1, 1)).mod(values.size)])
    }

    /** Page with choices, starts at the current one */
    private fun choicePage(@StringRes title: Int, rows: List<MenuRow>) =
        MenuPage(str(title), rows, rows.indexOfFirst { it is MenuRow.Item && it.checked == true })

    fun mainPage(): MenuPage {
        val rows = mutableListOf<MenuRow>()
        rows += link(R.string.track_audio, R.drawable.ic_menu_audio, trackName("audio", player.aid), ::audioPage)
        if (!host.audioOnly)
            rows += link(R.string.menu_subtitles, R.drawable.ic_menu_subs, trackName("sub", player.sid), ::subtitlePage)
        rows += link(R.string.menu_speed, R.drawable.ic_menu_speed, formatSpeed(speed), ::speedPage)
        if (player.vid != -1)
            rows += link(R.string.menu_picture, R.drawable.ic_menu_picture, page = ::picturePage)
        rows += MenuRow.Divider
        rows += link(R.string.action_playlist, R.drawable.ic_menu_playlist, page = ::playlistPage)
        if ((MPVLib.getPropertyInt("chapter-list/count") ?: 0) > 0)
            rows += link(R.string.menu_chapters, R.drawable.ic_menu_chapters, page = ::chapterPage)
        if (!host.audioOnly)
            rows += link(R.string.progress_line_title, R.drawable.ic_progress_line_settings,
                str(host.progressLineStyle.visibility.label), ::progressLinePage)
        rows += link(R.string.menu_more, R.drawable.ic_main_settings, page = ::morePage)
        return MenuPage(str(R.string.player_menu_title), rows)
    }

    /**
     * Start page for a TV channel
     * @param actions shown first
     */
    fun livePage(actions: List<MenuRow>) = MenuPage(str(R.string.tv_menu_title),
        actions + (if (actions.isEmpty()) emptyList() else listOf(MenuRow.Divider)) + listOf(
        link(R.string.track_audio, R.drawable.ic_menu_audio, trackName("audio", player.aid), ::audioPage),
        link(R.string.menu_subtitles, R.drawable.ic_menu_subs, trackName("sub", player.sid), ::subtitlePage),
        link(R.string.menu_picture, R.drawable.ic_menu_picture, page = ::picturePage),
        link(R.string.menu_more, R.drawable.ic_main_settings, page = ::morePage),
    ))

    // Audio and subtitles

    private fun trackName(type: String, id: Int) =
        player.tracks.getValue(type).firstOrNull { it.mpvId == id }?.name ?: str(R.string.track_off)

    /** @param exclude track that can't be picked because it is in use already */
    private fun trackRows(type: String, current: Int, exclude: Int = -1, set: (Int) -> Unit): List<MenuRow> {
        val tracks = player.tracks.getValue(type).filter { it.mpvId == -1 || it.mpvId != exclude }
        return choices(tracks, tracks.find { it.mpvId == current }, { it.name }) {
            set(it.mpvId)
            host.onTrackPicked(type, it.mpvId)
        }
    }

    private fun externalFile(@StringRes title: Int, command: String) =
        action(R.string.menu_load_file, R.drawable.ic_menu_file) {
            // playback goes on after the file was picked
            val onDone = onClosed
            onClosed = null
            host.addExternalFile(title, command) { onDone?.invoke() }
        }

    private fun delay(@StringRes label: Int, get: () -> Double?, set: (Double) -> Unit) =
        MenuRow.Setting(str(label), { context.getString(R.string.format_seconds, get() ?: 0.0) },
            onReset = { set(0.0) }) { by ->
            val tenths = ((get() ?: 0.0) * 10).roundToInt() + by
            set((tenths / 10.0).coerceIn(-MAX_DELAY, MAX_DELAY))
        }

    fun audioPage(): MenuPage {
        val rows = trackRows("audio", player.aid) { player.aid = it }.toMutableList()
        rows += MenuRow.Divider
        if (!host.isLive)
            rows += externalFile(R.string.open_external_audio, "audio-add")
        if (player.aid != -1 && player.vid != -1)
            rows += delay(R.string.menu_delay, { MPVLib.getPropertyDouble("audio-delay") }) {
                MPVLib.setPropertyDouble("audio-delay", it)
            }
        return choicePage(R.string.track_audio, rows)
    }

    private fun subtitlePage(): MenuPage {
        val rows = trackRows("sub", player.sid, player.secondarySid) { player.sid = it }.toMutableList()
        rows += MenuRow.Divider
        if (!host.isLive)
            rows += externalFile(R.string.open_external_sub, "sub-add")
        val hasSecondary = player.secondarySid != -1
        if (player.sid != -1 || hasSecondary) {
            rows += delay(R.string.menu_delay, { player.subDelay }) { player.subDelay = it }
            rows += MenuRow.Setting(str(R.string.menu_sub_line), { str(R.string.menu_prev_next) }) { by ->
                MPVLib.command(arrayOf("sub-seek", by.coerceIn(-1, 1).toString()))
            }
        }
        // besides the entry for no subtitles
        if (hasSecondary || player.tracks.getValue("sub").size > 2)
            rows += link(R.string.menu_second_subtitles, value = trackName("sub", player.secondarySid),
                page = ::secondSubtitlePage)
        if (hasSecondary)
            rows += delay(R.string.menu_second_delay, { player.secondarySubDelay }) { player.secondarySubDelay = it }
        return choicePage(R.string.menu_subtitles, rows)
    }

    private fun secondSubtitlePage() = choicePage(R.string.menu_second_subtitles,
        trackRows("sub", player.secondarySid, player.sid) { player.secondarySid = it })

    // Speed

    private var speed: Double
        get() = player.playbackSpeed ?: 1.0
        set(v) { player.playbackSpeed = v }

    private fun formatSpeed(value: Double) = context.getString(R.string.ui_speed, value)

    fun speedPage(): MenuPage {
        val current = MPVView.SPEEDS.find { abs(it - speed) < 0.001 }
        val rows = choices(MPVView.SPEEDS, current, ::formatSpeed) { speed = it }.toMutableList<MenuRow>()
        rows += MenuRow.Divider
        rows += MenuRow.Setting(str(R.string.menu_speed_exact), { formatSpeed(speed) }, onReset = { speed = 1.0 }) { by ->
            speed = (((speed * 20).roundToInt() + by) / 20.0).coerceIn(MIN_SPEED, MAX_SPEED)
        }
        // the exact speed if it is not one of the choices
        return MenuPage(str(R.string.menu_speed), rows,
            if (current != null) MPVView.SPEEDS.indexOf(current) else rows.lastIndex)
    }

    // Picture

    private fun currentAspect(): Int {
        val ratios = context.resources.getStringArray(R.array.aspect_ratios)
        if ((MPVLib.getPropertyDouble("panscan") ?: 0.0) > 0.0)
            return ratios.indexOf("panscan")
        val current = MPVLib.getPropertyDouble("video-aspect-override") ?: return 0
        return ratios.indexOfFirst {
            val parts = it.split(':').map { n -> n.toDoubleOrNull() ?: return@indexOfFirst false }
            abs(parts[0] / (parts.getOrNull(1) ?: 1.0) - current) < 0.01
        }.coerceAtLeast(0)
    }

    private fun setAspect(index: Int) {
        val ratio = context.resources.getStringArray(R.array.aspect_ratios)[index]
        val panscan = ratio == "panscan"
        MPVLib.setPropertyString("video-aspect-override", if (panscan) "-1" else ratio)
        MPVLib.setPropertyDouble("panscan", if (panscan) 1.0 else 0.0)
    }

    private fun picturePage(): MenuPage {
        val aspectNames = context.resources.getStringArray(R.array.aspect_ratio_names)
        val adjustments = listOf(
            R.string.menu_brightness to "brightness",
            R.string.contrast to "contrast",
            R.string.saturation to "saturation",
            R.string.gamma to "gamma",
        )
        val rows = mutableListOf<MenuRow>()
        rows += cycle(R.string.aspect_ratio, aspectNames.indices.toList(), { aspectNames[it] }, ::currentAspect, set = ::setAspect)
        rows += MenuRow.Divider
        adjustments.mapTo(rows) { (label, property) ->
            val get = { MPVLib.getPropertyInt(property) ?: 0 }
            MenuRow.Setting(str(label), { get().toString() }, slider = { get() / 100f },
                onReset = { MPVLib.setPropertyInt(property, 0) }) { by ->
                MPVLib.setPropertyInt(property, (get() + by.coerceIn(-1, 1) * PICTURE_STEP).coerceIn(-100, 100))
            }
        }
        rows += MenuRow.Divider
        rows += MenuRow.Item(str(R.string.progress_line_reset)) {
            setAspect(0)
            adjustments.forEach { (_, property) -> MPVLib.setPropertyInt(property, 0) }
            reloadPage()
        }
        return MenuPage(str(R.string.menu_picture), rows)
    }

    // Playlist and chapters

    fun playlistPage(): MenuPage {
        val items = player.loadPlaylist()
        val current = MPVLib.getPropertyInt("playlist-pos") ?: -1
        val repeatLabels = listOf(R.string.track_off, R.string.menu_repeat_all, R.string.menu_repeat_one)

        val rows = mutableListOf<MenuRow>()
        if (items.size > 1) {
            rows += MenuRow.Item(str(R.string.menu_shuffle),
                value = str(if (player.getShuffle()) R.string.progress_line_on else R.string.progress_line_off)) {
                player.changeShuffle(true)
                reloadPage()
            }
        }
        rows += MenuRow.Setting(str(R.string.menu_repeat), { str(repeatLabels[player.getRepeat()]) }) { by ->
            // there are three states and only a way forward
            repeat(by.mod(3)) { player.cycleRepeat() }
        }
        rows += MenuRow.Item(str(R.string.action_pick_file), R.drawable.ic_menu_file) {
            host.addPlaylistFile { reloadPage() }
        }
        rows += MenuRow.Item(str(R.string.action_open_url)) {
            host.addPlaylistUrl { reloadPage() }
        }
        rows += MenuRow.Divider
        val first = rows.size
        rows += choices(items, items.find { it.index == current },
            { Utils.removeVideoExtension(it.title ?: Utils.fileBasename(it.filename)) }) {
            MPVLib.setPropertyInt("playlist-pos", it.index)
        }
        return MenuPage(str(R.string.action_playlist), rows, first + current.coerceAtLeast(0))
    }

    private fun chapterPage(): MenuPage {
        val chapters = player.loadChapters()
        val current = MPVLib.getPropertyInt("chapter") ?: 0
        return choicePage(R.string.menu_chapters, choices(chapters, chapters.find { it.index == current }, {
            val timecode = Utils.prettyTime(it.time.roundToInt())
            if (!it.title.isNullOrEmpty())
                context.getString(R.string.ui_chapter, it.title, timecode)
            else
                context.getString(R.string.ui_chapter_fallback, it.index + 1, timecode)
        }) {
            MPVLib.setPropertyInt("chapter", it.index)
        })
    }

    // Thin progress line

    private fun progressLinePage(): MenuPage {
        fun <T> row(
            @StringRes label: Int, values: List<T>, format: (T) -> String, get: (ProgressLineStyle) -> T,
            swatch: ((T) -> Int)? = null, set: ProgressLineStyle.(T) -> ProgressLineStyle
        ) = cycle(label, values, format, { get(host.progressLineStyle) }, swatch) {
            host.progressLineStyle = host.progressLineStyle.set(it)
        }
        return MenuPage(str(R.string.progress_line_title), listOf(
            row(R.string.progress_line_visibility, ProgressLineStyle.Visibility.entries,
                { str(it.label) }, { it.visibility }) { copy(visibility = it) },
            row(R.string.progress_line_thickness, ProgressLineStyle.THICKNESSES,
                { it.toString() }, { it.thickness }) { copy(thickness = it) },
            row(R.string.progress_line_color, ProgressLineStyle.Color.entries,
                { str(it.label) }, { it.color }, { it.value }) { copy(color = it) },
            row(R.string.progress_line_transparency, ProgressLineStyle.TRANSPARENCIES,
                { if (it == 0) str(R.string.progress_line_off) else "$it%" },
                { it.transparency }) { copy(transparency = it) },
            row(R.string.progress_line_background, listOf(false, true),
                { str(if (it) R.string.progress_line_on else R.string.progress_line_off) },
                { it.background }) { copy(background = it) },
            row(R.string.progress_line_position, ProgressLineStyle.Position.entries,
                { str(it.label) }, { it.position }) { copy(position = it) },
            MenuRow.Divider,
            MenuRow.Item(str(R.string.progress_line_reset)) {
                host.progressLineStyle = ProgressLineStyle()
                reloadPage()
            },
        ))
    }

    // Things that are rarely needed

    private fun morePage(): MenuPage {
        val rows = mutableListOf<MenuRow>()
        if (!host.audioOnly) {
            val decoder = when (player.hwdecActive) {
                "mediacodec" -> "HW+"
                "no" -> "SW"
                else -> "HW"
            }
            rows += link(R.string.menu_decoder, value = decoder, page = ::decoderPage)
        }
        rows += link(R.string.menu_stats, page = ::statsPage)
        if (host.isPlayingAudio && !host.isLive)
            rows += action(R.string.resume_bg_playback) { host.playInBackground() }
        return MenuPage(str(R.string.menu_more), rows)
    }

    private fun decoderPage(): MenuPage {
        val decoders = mutableListOf(
            "HW (mediacodec-copy)" to "mediacodec-copy",
            "SW" to "no",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            decoders.add(0, "HW+ (mediacodec)" to "mediacodec")
        val current = player.hwdecActive
        return choicePage(R.string.menu_decoder,
            choices(decoders, decoders.find { it.second == current }, { it.first }) {
                host.onDecoderPicked(it.second)
                MPVLib.setPropertyString("hwdec", it.second)
            })
    }

    private fun statsPage(): MenuPage {
        val rows = mutableListOf(action(R.string.toggle_stats) {
            MPVLib.command(arrayOf("script-binding", "stats/display-stats-toggle"))
        })
        (1..3).mapTo(rows) { page ->
            MenuRow.Item(context.getString(R.string.menu_stats_page, page)) {
                MPVLib.command(arrayOf("script-binding", "stats/display-page-$page"))
                dismiss()
            }
        }
        return MenuPage(str(R.string.menu_stats), rows)
    }

    companion object {
        private const val MAX_DELAY = 600.0 // seconds
        private const val MIN_SPEED = 0.2
        private const val MAX_SPEED = 6.0
        private const val PICTURE_STEP = 5
    }
}
