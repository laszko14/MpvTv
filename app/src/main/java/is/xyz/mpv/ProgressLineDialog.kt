package `is`.xyz.mpv

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDialog
import androidx.core.view.isVisible
import `is`.xyz.mpv.databinding.DialogProgressLineBinding
import `is`.xyz.mpv.databinding.ProgressLineRowBinding

/**
 * Panel with the look of the progress line. Changes take effect right away, so that the line
 * itself serves as the preview.
 */
class ProgressLineDialog(
    context: Context,
    private var style: ProgressLineStyle,
    private val onChange: (ProgressLineStyle) -> Unit,
) : AppCompatDialog(context, R.style.SidePanel) {
    private lateinit var binding: DialogProgressLineBinding
    private val rowUpdates = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = DialogProgressLineBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window?.setLayout(context.resources.getDimensionPixelSize(R.dimen.side_panel_width),
            ViewGroup.LayoutParams.MATCH_PARENT)
        window?.setGravity(Gravity.END)
        // keep the real colors of the line
        window?.setDimAmount(0f)

        addRow(R.string.progress_line_visibility, ProgressLineStyle.Visibility.entries,
            { context.getString(it.label) }, { it.visibility }, { s, v -> s.copy(visibility = v) })
        addRow(R.string.progress_line_thickness, ProgressLineStyle.THICKNESSES,
            { it.toString() }, { it.thickness }, { s, v -> s.copy(thickness = v) })
        addRow(R.string.progress_line_color, ProgressLineStyle.Color.entries,
            { context.getString(it.label) }, { it.color }, { s, v -> s.copy(color = v) }) { it.value }
        addRow(R.string.progress_line_transparency, ProgressLineStyle.TRANSPARENCIES,
            { if (it == 0) context.getString(R.string.progress_line_off) else "$it%" },
            { it.transparency }, { s, v -> s.copy(transparency = v) })
        addRow(R.string.progress_line_background, listOf(false, true),
            { context.getString(if (it) R.string.progress_line_on else R.string.progress_line_off) },
            { it.background }, { s, v -> s.copy(background = v) })
        addRow(R.string.progress_line_position, ProgressLineStyle.Position.entries,
            { context.getString(it.label) }, { it.position }, { s, v -> s.copy(position = v) })

        binding.resetBtn.setOnClickListener { change(ProgressLineStyle()) }
        binding.rows.getChildAt(0).requestFocus()
    }

    private fun change(newStyle: ProgressLineStyle) {
        style = newStyle
        rowUpdates.forEach { it() }
        onChange(newStyle)
    }

    /** Adds a row whose value is changed with the left and right keys, or with OK */
    private fun <T> addRow(
        label: Int, values: List<T>, format: (T) -> String,
        get: (ProgressLineStyle) -> T, set: (ProgressLineStyle, T) -> ProgressLineStyle,
        swatch: ((T) -> Int)? = null
    ) {
        val row = ProgressLineRowBinding.inflate(layoutInflater, binding.rows, true)
        row.label.setText(label)
        row.swatch.isVisible = swatch != null

        val update = {
            val value = get(style)
            row.value.text = format(value)
            swatch?.let { row.swatch.drawable.mutate().setTint(it(value)) }
            Unit
        }
        val step = { by: Int ->
            val index = values.indexOf(get(style)).coerceAtLeast(0)
            change(set(style, values[(index + by).mod(values.size)]))
        }
        row.root.setOnClickListener { step(1) }
        row.root.setOnKeyListener { _, keyCode, event ->
            val by = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                else -> return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_DOWN)
                step(by)
            true
        }
        rowUpdates.add(update)
        update()
    }
}
