package `is`.xyz.mpv.xtream

import android.content.Context
import android.view.LayoutInflater
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleOwner
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogTitleNameBinding

/** Lets the user correct the name of a title, so that it is recognized. */
object TitleNameDialog {
    private val YEARS = 1870..2100

    fun getLabel(kind: XtreamKind) =
        if (kind == XtreamKind.MOVIES) R.string.cda_rename else R.string.cda_rename_series

    /**
     * @param context an activity
     * @param item as it is shown now
     * @param onChanged called when the name was saved, and again when the search for it has ended
     */
    fun show(context: Context, item: XtreamItem, onChanged: () -> Unit) {
        val original = item.original
        val builder = AlertDialog.Builder(context)
        val binding = DialogTitleNameBinding.inflate(LayoutInflater.from(builder.context))
        binding.search.setText(item.searchName.ifEmpty { item.name })
        binding.search.setSelection(binding.search.length())
        if (item.searchName.isNotEmpty())
            binding.name.setText(item.name)
        if (item.year != 0)
            binding.year.setText(item.year.toString())

        /** null if it isn't valid */
        fun readYear(): Int? {
            val text = binding.year.text.toString()
            return if (text.isEmpty()) 0 else text.toIntOrNull()?.takeIf { it in YEARS }
        }

        builder.setTitle(getLabel(item.kind))
        builder.setView(binding.root)
        builder.setPositiveButton(R.string.dialog_save) { _, _ ->
            val search = binding.search.text.toString().trim()
            val name = binding.name.text.toString().trim().ifEmpty { search }
            save(context, TitleNames.rename(original, search, name, readYear() ?: 0), onChanged)
        }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        if (item != original)
            builder.setNeutralButton(when (item.source) {
                TitleSource.CDA -> R.string.cda_rename_reset
                TitleSource.VIDER -> R.string.vider_rename_reset
                TitleSource.ACCOUNT -> R.string.xtream_rename_reset
            }) { _, _ ->
                TitleNames.save(context, original)
                onChanged()
            }
        val dialog = builder.create()

        fun validate() {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled =
                binding.search.text.isNotBlank() && readYear() != null
        }
        for (field in arrayOf(binding.search, binding.year))
            field.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }

    private fun save(context: Context, new: XtreamItem, onChanged: () -> Unit) {
        val appContext = context.applicationContext
        TitleNames.save(context, new)
        onChanged()
        XtreamLoader(context as LifecycleOwner).load({ TitleIndexer.lookUpNow(appContext, new) }) { result ->
            val found = result.getOrNull()
            val message = when {
                found == null -> context.getString(R.string.cda_rename_later)
                found.first.tmdbId == 0L -> context.getString(R.string.cda_rename_unknown)
                else -> {
                    val title = found.second?.originalName.orEmpty().ifEmpty { new.name }
                    val year = found.first.year
                    context.getString(R.string.cda_rename_found, if (year == 0) title else "$title ($year)")
                }
            }
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
            onChanged()
        }
    }
}
