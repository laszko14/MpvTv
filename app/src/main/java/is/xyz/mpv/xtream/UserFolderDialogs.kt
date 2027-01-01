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
import `is`.xyz.mpv.smb.SmbPath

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
     * @param library where the title is from, null if that isn't loaded
     */
    fun chooseFolder(context: Context, item: XtreamItem, library: XtreamLibrary?, onChanged: () -> Unit) {
        val place = TitlePlace(item)
        val title = UserFolder.Title(item.id, item.original.key)

        fun findTitles(titles: List<UserFolder.Title>) = if (library != null)
            titles.zip(library.findTitles(titles)).filter { (_, found) -> found?.id == item.id }.map { it.first }
        else
            titles.filter { it.id == item.id && (item.source == TitleSource.CDA || it.key == title.key) }

        chooseFolder(context, place, { findTitles(it.titles[place].orEmpty()).isNotEmpty() }, { key, isIn ->
            UserFolders.updateTitles(context, key, place) { old ->
                if (isIn) old + title else old - findTitles(old).toSet()
            }
        }, onChanged)
    }

    /** Same for a file or folder on a computer */
    fun chooseFolder(context: Context, video: SmbPath, onChanged: () -> Unit) =
        chooseFolder(context, null, { video in it.videos },
            { key, isIn -> UserFolders.setVideo(context, key, video, isIn) }, onChanged)

    /**
     * @param place see [UserFolders.create]
     * @param set puts it in the folder with this key, or takes it out
     */
    private fun chooseFolder(context: Context, place: TitlePlace?, isIn: (UserFolder) -> Boolean,
        set: (String, Boolean) -> Unit, onChanged: () -> Unit) {
        fun addToNew() = askName(context, context.getString(R.string.user_folder_new), "") { name ->
            set(UserFolders.create(context, name, place), true)
            showResult(context, R.string.user_folder_added, name)
            onChanged()
        }

        val folders = UserFolders.load(context)
        if (folders.isEmpty()) {
            addToNew()
            return
        }
        val names = folders.map {
            if (isIn(it)) context.getString(R.string.user_folder_has_title, it.name) else it.name
        } + context.getString(R.string.user_folder_add_new)
        with (AlertDialog.Builder(context)) {
            setTitle(R.string.user_folder_add)
            setItems(names.toTypedArray()) { _, which ->
                val folder = folders.getOrNull(which)
                if (folder == null) {
                    addToNew()
                    return@setItems
                }
                val remove = isIn(folder)
                set(folder.key, !remove)
                showResult(context, if (remove) R.string.user_folder_removed else R.string.user_folder_added, folder.name)
                onChanged()
            }
            show()
        }
    }

    /**
     * What can be done with a folder, shown when OK is held on its name.
     * @param onChooseTitles should open [UserFolderActivity]
     * @param onChanged called with [UserFolder.key], which a new name changes, or null if it was deleted
     */
    fun showMenu(context: Context, folder: UserFolder, onChooseTitles: () -> Unit, onChanged: (String?) -> Unit) {
        val others = UserFolders.load(context).filter { it.key != folder.key }
        val actions = listOfNotNull(
            R.string.user_folder_titles to onChooseTitles,
            R.string.user_folder_rename to { rename(context, folder, onChanged) },
            (R.string.user_folder_move to { move(context, folder, onChanged) }).takeIf { others.isNotEmpty() },
            R.string.user_folder_delete to {
                confirmDelete(context, folder) {
                    UserFolders.delete(context, folder.key)
                    onChanged(null)
                }
            },
        )
        with (AlertDialog.Builder(context)) {
            setTitle(folder.name)
            setItems(actions.map { context.getString(it.first) }.toTypedArray()) { _, which -> actions[which].second() }
            show()
        }
    }

    private fun rename(context: Context, folder: UserFolder, onChanged: (String?) -> Unit) =
        askName(context, context.getString(R.string.user_folder_rename), folder.name) { name ->
            val key = UserFolder.getKey(name)
            if (key != folder.key && UserFolders.find(context, key) != null) {
                // they would become one
                showResult(context, R.string.user_folder_exists, name)
                return@askName
            }
            UserFolders.rename(context, folder.key, name)
            onChanged(key)
        }

    private fun move(context: Context, folder: UserFolder, onChanged: (String?) -> Unit) {
        val all = UserFolders.load(context)
        val others = all.filter { it.key != folder.key }
        askPosition(context, others, all.indexOfFirst { it.key == folder.key }) { position ->
            UserFolders.move(context, folder.key, others.getOrNull(position - 1)?.key)
            onChanged(folder.key)
        }
    }

    private fun showResult(context: Context, message: Int, name: String) =
        Toast.makeText(context, context.getString(message, name), Toast.LENGTH_SHORT).show()

    /**
     * @param others all folders but this one
     * @param position how many of [others] come before it now
     */
    private fun askPosition(context: Context, others: List<UserFolder>, position: Int, onDone: (Int) -> Unit) {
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

    private fun confirmDelete(context: Context, folder: UserFolder, onDone: () -> Unit) {
        with (AlertDialog.Builder(context)) {
            setTitle(context.getString(R.string.user_folder_delete_title, folder.name))
            setMessage(R.string.user_folder_delete_message)
            setPositiveButton(R.string.user_folder_delete) { _, _ -> onDone() }
            setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
            show()
        }
    }
}
