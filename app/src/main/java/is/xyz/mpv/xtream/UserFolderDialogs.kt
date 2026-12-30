package `is`.xyz.mpv.xtream

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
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
     * @param others see [UserFolders.insert]
     * @param position where the folder is now
     */
    fun askPosition(context: Context, others: List<Any>, position: Int, onDone: (Int) -> Unit) {
        val names = listOf(context.getString(R.string.user_folder_first)) + others.map {
            context.getString(R.string.user_folder_after,
                if (it is Genre) context.getString(it.label) else (it as UserFolder).name)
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
