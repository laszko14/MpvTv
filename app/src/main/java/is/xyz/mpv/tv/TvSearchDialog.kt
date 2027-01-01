package `is`.xyz.mpv.tv

import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AppCompatDialog
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.DialogTvSearchBinding
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.TitleName

/**
 * Finds channels by their name. This is not an activity, so that the current channel goes on playing.
 * @param getGroupName gets the ID of a group
 */
internal class TvSearchDialog(context: Context, private val channels: List<TvChannel>,
    getProgrammes: (TvChannel) -> List<TvProgramme>?, private val getGroupName: (String) -> String,
    private val onPicked: (TvChannel) -> Unit) : AppCompatDialog(context, R.style.SidePanel) {
    private val binding = DialogTvSearchBinding.inflate(layoutInflater)
    private val adapter = TvChannelAdapter(getProgrammes, {}, ::onClick) { _, _ -> false }
    private val names = channels.map { TitleName.toWords(it.name) }
    private var found = emptyList<TvChannel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)
        with (binding) {
            list.layoutManager = FocusLinearLayoutManager(context)
            list.adapter = adapter
            list.itemAnimator = null
            field.doAfterTextChanged { search() }
            field.setOnEditorActionListener { view, action, event ->
                // a real keyboard only sends the key
                if (action != EditorInfo.IME_ACTION_SEARCH && event?.keyCode != KeyEvent.KEYCODE_ENTER)
                    return@setOnEditorActionListener false
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    context.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(view.windowToken, 0)
                    list.requestFocus()
                }
                true
            }
            field.requestFocus()
        }
    }

    /** The programmes have changed. */
    fun update() = adapter.update()

    private fun search() {
        val text = binding.field.text.toString()
        val positions = find(names, text)
        found = positions.map { channels[it] }
        adapter.set(found, positions.map { it + 1 }, found.map { getGroupName(it.group) })
        binding.list.scrollToPosition(0)
        binding.message.isVisible = text.isNotBlank() && found.isEmpty()
        binding.count.text = if (text.isBlank()) "" else
            context.resources.getQuantityString(R.plurals.tv_channels, found.size, found.size)
    }

    private fun onClick(position: Int) {
        val channel = found.getOrNull(position) ?: return
        dismiss()
        onPicked(channel)
    }

    companion object {
        private const val MAX_RESULTS = 200

        /**
         * @param names see [TitleName.toWords]
         * @return positions, the best ones first
         */
        fun find(names: List<String>, text: String): List<Int> {
            val query = TitleName.toWords(text)
            if (query.isEmpty())
                return emptyList()
            val words = query.split(' ')
            // "tvp1" is the same as "TVP 1"
            val joined = query.replace(" ", "")
            fun rate(name: String) = when {
                name == query -> 0
                " $name".contains(" $query") -> 1
                words.all { " $name".contains(" $it") } -> 2
                words.all { it in name } || joined in name.replace(" ", "") -> 3
                else -> null
            }
            return names.indices.mapNotNull { i -> rate(names[i])?.let { i to it } }
                .sortedBy { it.second }.take(MAX_RESULTS).map { it.first }
        }
    }
}
