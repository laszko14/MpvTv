package `is`.xyz.mpv.look

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import `is`.xyz.mpv.databinding.TitlePanelBinding

/** Tells what the focused cover is, above the covers. Only in the new look. */
class TitlePanel(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    /** Any of it can be empty */
    data class Text(val name: String, val rating: String = "", val facts: String = "",
        val genres: String = "", val plot: String = "", val cast: String = "")

    private val binding = TitlePanelBinding.inflate(LayoutInflater.from(context), this)
    private var text: Text? = null

    init {
        orientation = VERTICAL
        show(Text(""))
    }

    fun show(new: Text) {
        if (new == text)
            return
        text = new
        binding.panelName.text = new.name
        set(binding.panelRating, new.rating)
        set(binding.panelFacts, new.facts)
        set(binding.panelGenres, new.genres)
        set(binding.panelPlot, new.plot)
        set(binding.panelCast, new.cast)
    }

    private fun set(view: TextView, text: String) {
        view.text = text
        view.isVisible = text.isNotEmpty()
    }
}
