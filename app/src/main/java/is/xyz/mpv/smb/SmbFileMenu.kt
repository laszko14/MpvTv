package `is`.xyz.mpv.smb

import android.content.Context
import androidx.appcompat.app.AlertDialog
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cover.CoverDialog
import `is`.xyz.mpv.xtream.UserFolderDialogs

/** What can be done with a file or folder on a computer, shown when OK is held on it. */
object SmbFileMenu {
    /** @param onChanged can be called several times */
    fun show(context: Context, file: SmbPath, onChanged: () -> Unit) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (!file.isDir) {
            actions.add(R.string.watch_mark_done to { WatchProgress.setDone(context, file.toUrl(), true) })
            actions.add(R.string.watch_mark_not_done to { WatchProgress.setDone(context, file.toUrl(), false) })
        }
        actions.add(R.string.user_folder_add to { UserFolderDialogs.chooseFolder(context, file, onChanged) })
        actions.add(R.string.cover_choose to { CoverDialog.show(context, file, onChanged) })
        with (AlertDialog.Builder(context)) {
            setTitle(file.name)
            setItems(actions.map { context.getString(it.first) }.toTypedArray()) { _, which ->
                actions[which].second()
                onChanged()
            }
            show()
        }
    }
}
