package `is`.xyz.mpv.preferences

import android.content.DialogInterface
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.sync.NewTitles
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.sync.SyncClient
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.XtreamLoader

/** Gets what was added on other devices and shows how that is going. It continues without this, too. */
class RefreshDialog private constructor(private val activity: AppCompatActivity) {
    private val handler = Handler(Looper.getMainLooper())
    private val dialog = AlertDialog.Builder(activity)
        .setTitle(R.string.refresh)
        .setMessage(R.string.refresh_lists)
        .setPositiveButton(R.string.refresh_hide, null)
        .setOnDismissListener { handler.removeCallbacksAndMessages(null) }
        .show()

    private fun start() {
        val context = activity.applicationContext
        XtreamLoader(activity).load({ NewTitles.refresh(context) }) { result ->
            result.onSuccess {
                if (dialog.isShowing)
                    update(it)
            }.onFailure { dialog.dismiss() }
        }
    }

    private fun update(result: NewTitles.Result) {
        val pending = TitleIndexer.countPending(result.missing)
        if (pending == 0) {
            dialog.setMessage(describe(result))
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setText(R.string.dialog_ok)
            return
        }
        val total = result.missing.size
        dialog.setMessage(activity.getString(R.string.refresh_details, total - pending, total))
        handler.postDelayed({ update(result) }, UPDATE_INTERVAL)
    }

    private fun describe(result: NewTitles.Result): String {
        val store = TitleStore.get(activity)
        val infos = result.missing.map { store[it] }
        return listOfNotNull(
            if (result.added > 0) activity.getString(R.string.refresh_added, result.added)
                // otherwise it isn't known
                else if (result.status == ProgressSync.Status.OK) activity.getString(R.string.refresh_nothing) else null,
            if (infos.isEmpty()) null else
                activity.getString(R.string.refresh_found, infos.count { it != null && it.tmdbId != 0L }, infos.size),
            if (null in infos) activity.getString(R.string.refresh_failed) else null,
            when (result.status) {
                ProgressSync.Status.OK -> null
                ProgressSync.Status.OFFLINE -> activity.getString(R.string.refresh_offline)
                ProgressSync.Status.EXPIRED -> activity.getString(R.string.refresh_expired)
                ProgressSync.Status.SIGNED_OUT ->
                    activity.getString(if (SyncClient.isAvailable) R.string.refresh_signed_out else R.string.sync_not_available)
            },
        ).joinToString("\n\n")
    }

    companion object {
        private const val UPDATE_INTERVAL = 500L

        fun show(activity: AppCompatActivity) = RefreshDialog(activity).start()
    }
}
