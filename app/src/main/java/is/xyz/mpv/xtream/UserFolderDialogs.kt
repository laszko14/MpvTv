package `is`.xyz.mpv.xtream

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.setPadding
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils

/** Questions about a [UserFolder] */
object UserFolderDialogs {
    private const val MAX_NAME = 60

    fun askName(context: Context, title: String, name: String, onDone: (String) -> Unit) {
        val builder = AlertDialog.Builder(context)
        val field = EditText(builder.context).apply {
            setText(name)
            setSelection(length())
            setHint(R.string.user_folder_name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(android.text.InputFilter.LengthFilter(MAX_NAME))
        }
        val frame = FrameLayout(builder.context).apply {
            setPadding(Utils.convertDp(context, 24f))
            addView(field)
        }
        val dialog = with (builder) {
            setTitle(title)
            setView(frame)
            setPositiveButton(R.string.dialog_save) { _, _ -> onDone(field.text.toString().trim()) }
            setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
            create()
        }
        fun validate() {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = field.text.isNotBlank()
        }
        field.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }

    /**
     * Puts a title in a folder, which can also be a new one. Choosing a folder that already has it takes it out.
     * @param library where the title is from
     */
    fun chooseFolder(context: Context, item: XtreamItem, library: XtreamLibrary, onChanged: () -> Unit) {
        val folders = UserFolders.load(context, item.source, item.kind)
        if (folders.isEmpty()) {
            addToNewFolder(context, item, library, onChanged)
            return
        }
        val names = folders.map {
            if (library.isInFolder(item, it)) context.getString(R.string.user_folder_has_title, it.name) else it.name
        } + context.getString(R.string.user_folder_add_new)
        with (AlertDialog.Builder(context)) {
            setTitle(R.string.user_folder_add)
            setItems(names.toTypedArray()) { _, which ->
                val folder = folders.getOrNull(which)
                if (folder == null) {
                    addToNewFolder(context, item, library, onChanged)
                    return@setItems
                }
                val remove = library.isInFolder(item, folder)
                UserFolders.update(context, item.source, item.kind, folder.id) {
                    it.copy(titles = if (remove)
                        it.titles.zip(library.findTitles(it.titles))
                            .filter { (_, found) -> found?.id != item.id }.map { (title, _) -> title }
                    else
                        it.titles + createTitle(item, library))
                }
                showResult(context, if (remove) R.string.user_folder_removed else R.string.user_folder_added, folder.name)
                onChanged()
            }
            show()
        }
    }

    private fun addToNewFolder(context: Context, item: XtreamItem, library: XtreamLibrary, onChanged: () -> Unit) =
        askName(context, context.getString(R.string.user_folder_new), "") { name ->
            val folder = UserFolder(UserFolders.createId(), name, listOf(createTitle(item, library)))
            UserFolders.save(context, item.source, item.kind,
                UserFolders.load(context, item.source, item.kind) + folder)
            showResult(context, R.string.user_folder_added, name)
            onChanged()
        }

    private fun createTitle(item: XtreamItem, library: XtreamLibrary) =
        UserFolder.Title(item.id, library.getStableKey(item))

    private fun showResult(context: Context, message: Int, name: String) =
        Toast.makeText(context, context.getString(message, name), Toast.LENGTH_SHORT).show()

    /**
     * @param others all folders but this one
     * @param position how many of [others] come before it now
     */
    fun askPosition(context: Context, others: List<UserFolder>, position: Int, onDone: (Int) -> Unit) {
        val names = listOf(context.getString(R.string.user_folder_first)) + others.map {
            context.getString(R.string.user_folder_after, it.name)
        }
        with (AlertDialog.Builder(context)) {
            setTitle(R.string.user_folder_position)
            setSingleChoiceItems(names.toTypedArray(), position) { dialog, which ->
                dialog.dismiss()
                onDone(which)
            }
            show()
        }
    }

    fun confirmDelete(context: Context, folder: UserFolder, onDone: () -> Unit) {
        with (AlertDialog.Builder(context)) {
            setTitle(context.getString(R.string.user_folder_delete_title, folder.name))
            setMessage(R.string.user_folder_delete_message)
            setPositiveButton(R.string.user_folder_delete) { _, _ -> onDone() }
            setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
            show()
        }
    }
}
