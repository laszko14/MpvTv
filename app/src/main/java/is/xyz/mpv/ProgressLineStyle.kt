package `is`.xyz.mpv

import android.content.SharedPreferences
import androidx.annotation.StringRes

/** Look of the thin progress line at the edge of the screen, chosen by the user */
data class ProgressLineStyle(
    val visibility: Visibility = Visibility.ALWAYS,
    /** in dp */
    val thickness: Int = 3,
    val color: Color = Color.RED,
    /** in percent, 0 is opaque */
    val transparency: Int = 0,
    /** also show the part that wasn't played yet */
    val background: Boolean = false,
    val position: Position = Position.BOTTOM,
) {
    enum class Visibility(@StringRes val label: Int) {
        ALWAYS(R.string.progress_line_always),
        WITH_CONTROLS(R.string.progress_line_with_controls),
        NEVER(R.string.progress_line_never),
    }

    enum class Color(@StringRes val label: Int, val value: Int) {
        RED(R.string.color_red, 0xFFFF0000.toInt()),
        ORANGE(R.string.color_orange, 0xFFFF8A00.toInt()),
        YELLOW(R.string.color_yellow, 0xFFFFD600.toInt()),
        GREEN(R.string.color_green, 0xFF2ECC40.toInt()),
        TURQUOISE(R.string.color_turquoise, 0xFF00C8B4.toInt()),
        BLUE(R.string.color_blue, 0xFF2F8CFF.toInt()),
        PURPLE(R.string.color_purple, 0xFFA855F7.toInt()),
        PINK(R.string.color_pink, 0xFFFF4FA3.toInt()),
        WHITE(R.string.color_white, 0xFFFFFFFF.toInt()),
    }

    enum class Position(@StringRes val label: Int) {
        BOTTOM(R.string.progress_line_bottom),
        TOP(R.string.progress_line_top),
    }

    fun save(prefs: SharedPreferences) {
        prefs.edit()
            .putString(KEY_VISIBILITY, visibility.name)
            .putInt(KEY_THICKNESS, thickness)
            .putString(KEY_COLOR, color.name)
            .putInt(KEY_TRANSPARENCY, transparency)
            .putBoolean(KEY_BACKGROUND, background)
            .putString(KEY_POSITION, position.name)
            .apply()
    }

    companion object {
        val THICKNESSES = (1..12).toList()
        val TRANSPARENCIES = (0..90 step 10).toList()

        private const val KEY_VISIBILITY = "progress_line_visibility"
        private const val KEY_THICKNESS = "progress_line_thickness"
        private const val KEY_COLOR = "progress_line_color"
        private const val KEY_TRANSPARENCY = "progress_line_transparency"
        private const val KEY_BACKGROUND = "progress_line_background"
        private const val KEY_POSITION = "progress_line_position"

        fun load(prefs: SharedPreferences): ProgressLineStyle {
            val default = ProgressLineStyle()
            val visibility = prefs.getString(KEY_VISIBILITY, null)
            val color = prefs.getString(KEY_COLOR, null)
            val position = prefs.getString(KEY_POSITION, null)
            return ProgressLineStyle(
                Visibility.entries.find { it.name == visibility } ?: default.visibility,
                prefs.getInt(KEY_THICKNESS, default.thickness),
                Color.entries.find { it.name == color } ?: default.color,
                prefs.getInt(KEY_TRANSPARENCY, default.transparency),
                prefs.getBoolean(KEY_BACKGROUND, default.background),
                Position.entries.find { it.name == position } ?: default.position,
            )
        }
    }
}
