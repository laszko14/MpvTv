package `is`.xyz.mpv.look

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.widget.TextViewCompat
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils

/** Dialogs with a list where each row has an icon */
object DialogMenu {
    enum class Style(@DrawableRes val background: Int, @ColorRes val text: Int, @ColorRes val icon: Int) {
        NORMAL(R.drawable.bg_dialog_row, R.color.dialog_row_text, R.color.dialog_icon),
        /** Adds something */
        PRIMARY(R.drawable.bg_dialog_row_primary, R.color.dialog_row_primary_text, R.color.dialog_row_primary_text),
        /** What the user is looking for */
        MARKED(R.drawable.bg_dialog_row_marked, R.color.dialog_row_marked_text, R.color.dialog_row_marked_text),
        REMOVE(R.drawable.bg_dialog_row, R.color.dialog_row_text, R.color.dialog_icon_remove),
    }

    /** @param text what comes after the first line is less prominent, see [DialogRow] */
    class Item(val text: String, @DrawableRes val icon: Int, val style: Style = Style.NORMAL, val onClick: () -> Unit)

    private class Adapter(context: Context, items: List<Item>) : ArrayAdapter<Item>(context, 0, items) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView as DialogRow?
                ?: LayoutInflater.from(context).inflate(R.layout.dialog_row, parent, false) as DialogRow
            val item = getItem(position)!!
            view.text = item.text
            view.setBackgroundResource(item.style.background)
            view.setTextColor(getColors(item.style.text))
            val size = Utils.convertDp(context, 22f)
            val icon = AppCompatResources.getDrawable(context, item.icon)?.apply { setBounds(0, 0, size, size) }
            view.setCompoundDrawablesRelative(icon, null, null, null)
            view.compoundDrawablePadding = Utils.convertDp(context, 14f)
            TextViewCompat.setCompoundDrawableTintList(view, getColors(item.style.icon))
            return view
        }

        private fun getColors(@ColorRes id: Int): ColorStateList = AppCompatResources.getColorStateList(context, id)
    }

    /** The first [Style.MARKED] item is selected. */
    fun show(context: Context, title: String?, @DrawableRes icon: Int, items: List<Item>) {
        val builder = AlertDialog.Builder(context)
        builder.setTitle(title)
        builder.setIcon(icon)
        // the context of the builder has the colors of dialogs
        builder.setAdapter(Adapter(builder.context, items)) { _, which -> items[which].onClick() }
        val dialog = builder.create()
        val selected = items.indexOfFirst { it.style == Style.MARKED }
        if (selected != -1)
            dialog.listView.setSelection(selected)
        dialog.show()
    }

    /** @param actions names and what happens, the icons are known here */
    fun showActions(context: Context, title: String?, @DrawableRes icon: Int, actions: List<Pair<Int, () -> Unit>>) =
        show(context, title, icon, actions.map { (name, onClick) ->
            Item(context.getString(name), getIcon(name),
                if (name == R.string.cda_share_remove) Style.REMOVE else Style.NORMAL, onClick)
        })

    @DrawableRes
    private fun getIcon(@StringRes name: Int) = when (name) {
        R.string.cda_sync, R.string.vider_sync, R.string.cda_refresh, R.string.xtream_refresh -> R.drawable.ic_dialog_refresh
        R.string.video_sync_cancel -> R.drawable.ic_dialog_stop
        R.string.vider_code_enter, R.string.cda_share_password, R.string.cda_unlock -> R.drawable.ic_dialog_key
        R.string.cda_shared, R.string.vider_shared -> R.drawable.ic_dialog_links
        R.string.cda_account, R.string.cda_login, R.string.vider_account, R.string.xtream_change_account ->
            R.drawable.ic_dialog_account
        R.string.user_folder_new -> R.drawable.ic_dialog_folder_add
        R.string.cda_choose_titles -> R.drawable.ic_dialog_show
        R.string.cda_folders, R.string.vider_folders, R.string.xtream_choose_folders -> R.drawable.ic_dialog_folder
        R.string.cda_share_start -> R.drawable.ic_dialog_download
        R.string.cda_share_choose -> R.drawable.ic_dialog_choose
        R.string.cda_share_series_on, R.string.cda_merge, R.string.cda_fix -> R.drawable.ic_main_series
        R.string.cda_choice_files, R.string.cda_merge_split -> R.drawable.ic_dialog_folder
        R.string.cda_share_series_off -> R.drawable.ic_main_movies
        R.string.cda_share_remove -> R.drawable.ic_dialog_remove
        R.string.action_settings -> R.drawable.ic_main_settings
        else -> R.drawable.ic_dots
    }
}
