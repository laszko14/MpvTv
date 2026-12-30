package `is`.xyz.mpv.xtream

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogXtreamSortBinding

/**
 * Panel with the order and filters. Changes take effect right away.
 * @param folders those that can be chosen from
 * @param title what this is about
 * @param availableOrders those that make sense for the list
 * @param hasFilters false to only show the order
 */
class XtreamSortDialog(
    context: Context,
    private val folders: List<XtreamCategory>,
    private val title: String,
    private val availableOrders: List<TitleOrder>,
    private val hasFilters: Boolean,
    private var order: TitleOrder,
    private var filter: TitleFilter,
    private val onChange: (TitleOrder, TitleFilter) -> Unit,
) : AppCompatDialog(context, R.style.SidePanel) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = DialogXtreamSortBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window?.setLayout(context.resources.getDimensionPixelSize(R.dimen.side_panel_width),
            ViewGroup.LayoutParams.MATCH_PARENT)
        window?.setGravity(Gravity.END)

        with (binding) {
            title.text = this@XtreamSortDialog.title
            addChoices(orders, availableOrders.map { it to context.getString(it.label) }, order) { order = it }
            root.doOnLayout { orders.getChildAt(availableOrders.indexOf(order)).requestFocus() }
            for (view in arrayOf(ratingsLabel, ratings, yearsLabel, years, foldersLabel, folders))
                view.isVisible = hasFilters
            if (!hasFilters)
                return
            addChoices(ratings, RATINGS.map {
                it to if (it == 0) context.getString(R.string.filter_rating_any)
                    else context.getString(R.string.filter_rating_min, it)
            }, filter.minRating) { filter = filter.copy(minRating = it) }
            addChoices(years, YearRange.entries.map { it to context.getString(it.label) }, filter.years) {
                filter = filter.copy(years = it)
            }
            foldersLabel.isVisible = this@XtreamSortDialog.folders.size > 1
            folders.isVisible = foldersLabel.isVisible
            addChoices(folders, listOf(null to context.getString(R.string.filter_folder_any)) +
                    this@XtreamSortDialog.folders.map { it.id to TitleName.removePrefix(it.name) },
                filter.folder) { filter = filter.copy(folder = it) }
        }
    }

    private fun <T> addChoices(group: ViewGroup, choices: List<Pair<T, String>>, current: T,
        onChoice: (T) -> Unit) {
        for ((value, label) in choices) {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.xtream_chip_item, group, false) as TextView
            view.text = label
            view.isSelected = value == current
            view.setOnClickListener {
                for (i in 0 until group.childCount)
                    group.getChildAt(i).isSelected = false
                view.isSelected = true
                onChoice(value)
                onChange(order, filter)
            }
            group.addView(view)
        }
    }

    companion object {
        private val RATINGS = listOf(0, 6, 7, 8)
    }
}
