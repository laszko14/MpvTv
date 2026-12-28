package `is`.xyz.mpv

import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatDialog
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.databinding.DialogPlayerMenuBinding
import `is`.xyz.mpv.databinding.PlayerMenuRowBinding

sealed interface MenuRow {
    data object Divider : MenuRow

    /** Does something when clicked */
    class Item(
        val label: String,
        @DrawableRes val icon: Int = 0,
        val value: String? = null,
        /** opens another page */
        val opensPage: Boolean = false,
        /** null if this is not one of several choices */
        val checked: Boolean? = null,
        val onClick: () -> Unit,
    ) : MenuRow

    /** Has a value that is changed with the left and right keys, takes effect right away */
    class Setting(
        val label: String,
        val value: () -> String,
        /** color to show next to the value */
        val swatch: (() -> Int)? = null,
        /** position to show next to the value, -1 to 1 */
        val slider: (() -> Float)? = null,
        /** what OK does, by default the same as the right key */
        val onReset: (() -> Unit)? = null,
        /** gets -1 or 1, or a multiple while the key is held for long */
        val step: (Int) -> Unit,
    ) : MenuRow
}

/** @param focus index of the row to start at */
class MenuPage(val title: String, val rows: List<MenuRow>, val focus: Int = 0)

/** Menu on the right side of the screen, whose pages can lead to other pages */
open class SidePanelMenu(context: Context) : AppCompatDialog(context, R.style.SidePanel) {
    private class OpenPage(val build: () -> MenuPage, var focus: Int? = null)

    private val binding = DialogPlayerMenuBinding.inflate(layoutInflater)
    private val openPages = mutableListOf<OpenPage>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // keep the real colors of the video
        window?.setDimAmount(0f)

        binding.outside.setOnClickListener { dismiss() }
        binding.header.setOnClickListener { goBack() }
        // only for touch, there is a back key otherwise
        binding.header.isFocusable = false
        binding.list.itemAnimator = null
        Utils.handleInsetsAsPadding(binding.panel)
        onBackPressedDispatcher.addCallback(this) { goBack() }
    }

    fun openPage(build: () -> MenuPage) {
        openPages.lastOrNull()?.focus = focusedRow()
        openPages.add(OpenPage(build))
        showPage()
    }

    /** Rebuild the current page, e.g. because it has different rows now */
    protected fun reloadPage() {
        openPages.lastOrNull()?.focus = focusedRow()
        showPage()
    }

    private fun goBack() {
        if (openPages.size <= 1)
            return dismiss()
        openPages.removeAt(openPages.lastIndex)
        showPage()
    }

    private fun focusedRow(): Int? {
        val view = binding.list.focusedChild ?: return null
        return binding.list.getChildAdapterPosition(view).takeIf { it != RecyclerView.NO_POSITION }
    }

    private fun showPage() {
        val current = openPages.last()
        val page = current.build()
        val focus = (current.focus ?: page.focus).coerceIn(0, page.rows.lastIndex)

        binding.title.text = page.title
        binding.back.isVisible = openPages.size > 1
        val list = binding.list
        list.adapter = Adapter(page.rows)
        // leave some of the previous rows visible
        val offset = list.resources.getDimensionPixelSize(R.dimen.player_menu_row_height) * 3
        (list.layoutManager as LinearLayoutManager)
            .scrollToPositionWithOffset(focus, if (focus > 3) offset else 0)
        if (focus <= 3)
            list.scrollToPosition(0)
        list.doOnPreDraw {
            list.findViewHolderForAdapterPosition(focus)?.itemView?.requestFocus()
        }
    }

    private fun updateRows() {
        val list = binding.list
        for (i in 0 until list.childCount)
            (list.getChildViewHolder(list.getChildAt(i)) as? RowHolder)?.update()
    }

    private inner class Adapter(private val rows: List<MenuRow>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) =
            if (rows[position] is MenuRow.Divider) TYPE_DIVIDER else TYPE_ROW

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == TYPE_DIVIDER) {
                val view = layoutInflater.inflate(R.layout.player_menu_divider, parent, false)
                return object : RecyclerView.ViewHolder(view) {}
            }
            return RowHolder(PlayerMenuRowBinding.inflate(layoutInflater, parent, false))
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder as? RowHolder)?.bind(rows[position])
        }
    }

    private inner class RowHolder(private val row: PlayerMenuRowBinding) : RecyclerView.ViewHolder(row.root) {
        private lateinit var data: MenuRow

        init {
            row.root.setOnClickListener {
                when (val data = data) {
                    is MenuRow.Item -> data.onClick()
                    is MenuRow.Setting -> {
                        data.onReset?.invoke() ?: data.step(1)
                        updateRows()
                    }
                    MenuRow.Divider -> {}
                }
            }
            row.root.setOnKeyListener { _, keyCode, event -> onKey(keyCode, event) }
        }

        private fun onKey(keyCode: Int, event: KeyEvent): Boolean {
            val by = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                else -> return false
            }
            if (event.action != KeyEvent.ACTION_DOWN)
                return true
            val data = data
            if (data is MenuRow.Setting)
                step(data, if (event.repeatCount > FAST_AFTER_REPEATS) by * FAST_FACTOR else by)
            else if (by == -1 && event.repeatCount == 0 && openPages.size > 1)
                goBack()
            return true
        }

        private fun step(setting: MenuRow.Setting, by: Int) {
            setting.step(by)
            updateRows()
        }

        fun bind(newData: MenuRow) {
            data = newData
            val item = newData as? MenuRow.Item
            val setting = newData as? MenuRow.Setting
            with (row) {
                label.text = item?.label ?: setting?.label
                val iconRes = when (item?.checked) {
                    null -> item?.icon ?: 0
                    else -> R.drawable.ic_menu_check
                }
                icon.setImageResource(iconRes)
                icon.visibility = when {
                    item?.checked == false -> View.INVISIBLE // keeps the labels lined up
                    iconRes == 0 -> View.GONE
                    else -> View.VISIBLE
                }
                less.isVisible = setting != null
                more.isVisible = setting != null || item?.opensPage == true
                swatch.isVisible = setting?.swatch != null
                slider.isVisible = setting?.slider != null
                value.isVisible = setting != null || item?.value != null
                // so that the slider doesn't move with the length of the number
                value.minWidth = if (setting?.slider != null) Utils.convertDp(context, 30f) else 0

                // for touch, the keys are handled above
                val asButton = { view: View, by: Int ->
                    if (setting != null) {
                        view.setOnClickListener { step(setting, by) }
                    } else {
                        view.setOnClickListener(null)
                        view.isClickable = false
                    }
                    // clickable must not make it a target for the remote
                    view.isFocusable = false
                }
                asButton(less, -1)
                asButton(more, 1)
            }
            update()
        }

        fun update() {
            when (val data = data) {
                is MenuRow.Item -> row.value.text = data.value
                is MenuRow.Setting -> {
                    row.value.text = data.value()
                    data.swatch?.let { row.swatch.drawable.mutate().setTint(it()) }
                    data.slider?.let { row.slider.value = it() }
                }
                MenuRow.Divider -> {}
            }
        }
    }

    companion object {
        private const val TYPE_ROW = 0
        private const val TYPE_DIVIDER = 1

        private const val FAST_AFTER_REPEATS = 20
        private const val FAST_FACTOR = 5
    }
}
