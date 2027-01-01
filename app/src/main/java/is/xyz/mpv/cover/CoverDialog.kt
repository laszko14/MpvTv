package `is`.xyz.mpv.cover

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import `is`.xyz.mpv.FilePickerActivity
import `is`.xyz.mpv.MainActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.smb.SmbAccountStore
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbCover
import `is`.xyz.mpv.smb.SmbPath
import `is`.xyz.mpv.smb.SmbSettingsDialog
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamLoader
import java.io.File
import java.io.IOException

/** Lets the user choose a picture for [CustomCovers]. */
object CoverDialog {
    private const val TAG = "mpv"

    /** Where the last picture was, there are probably more of them */
    private var lastFile: String? = null
    private val lastSmb = mutableMapOf<SmbComputer, String>()

    /** What the cover is for */
    private class Subject(val hasCover: Boolean, val folder: SmbPath?, val set: (Any) -> Unit, val remove: () -> Unit)

    /**
     * @param context an activity
     * @param onChanged called when the cover has changed, which can take some seconds
     */
    fun show(context: Context, item: XtreamItem, onChanged: () -> Unit) {
        val app = context.applicationContext
        show(context as ComponentActivity, Subject(CustomCovers.get(app, item) != null, null,
            { CustomCovers.set(app, item, it) }, { CustomCovers.remove(app, item) }), onChanged)
    }

    fun show(context: Context, file: SmbPath, onChanged: () -> Unit) {
        val app = context.applicationContext
        show(context as ComponentActivity, Subject(CustomCovers.get(app, file) != null, if (file.isDir) file else file.parent,
            { CustomCovers.set(app, file, it) }, { CustomCovers.remove(app, file) }), onChanged)
    }

    private fun show(activity: ComponentActivity, subject: Subject, onChanged: () -> Unit) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>(
            (if (PhoneLook.isPhone(activity)) R.string.cover_from_phone else R.string.cover_from_tv) to
                { pickFile(activity, subject, onChanged) },
            R.string.cover_from_computer to { pickSmb(activity, SmbComputer.HOME, subject, onChanged) },
        )
        if (SmbAccountStore.load(activity, SmbComputer.CLOUD) != null)
            actions.add(R.string.cover_from_cloud to { pickSmb(activity, SmbComputer.CLOUD, subject, onChanged) })
        if (subject.hasCover)
            actions.add(R.string.cover_remove to {
                subject.remove()
                onChanged()
            })
        with (AlertDialog.Builder(activity)) {
            setTitle(R.string.cover_choose)
            setItems(actions.map { activity.getString(it.first) }.toTypedArray()) { _, which -> actions[which].second() }
            show()
        }
    }

    private fun pickFile(activity: ComponentActivity, subject: Subject, onChanged: () -> Unit) {
        // what the system has for this can also show pictures from the cloud, but TVs don't have it
        if (PhoneLook.isPhone(activity)) {
            try {
                launch(activity, ActivityResultContracts.GetContent(), "image/*") { uri ->
                    if (uri != null)
                        save(activity, subject, onChanged) { uri }
                }
                return
            } catch (_: ActivityNotFoundException) {
                Log.v(TAG, "no app to choose pictures with")
            }
        }
        val intent = createIntent(activity, FilePickerActivity.FILE_PICKER, lastFile)
        launch(activity, ActivityResultContracts.StartActivityForResult(), intent) { result ->
            val path = result.data?.getStringExtra("path")
            if (result.resultCode == Activity.RESULT_OK && path != null) {
                lastFile = File(path).parent
                save(activity, subject, onChanged) { File(path) }
            }
        }
    }

    private fun pickSmb(activity: ComponentActivity, computer: SmbComputer, subject: Subject, onChanged: () -> Unit) {
        if (SmbAccountStore.load(activity, computer) == null) {
            SmbSettingsDialog.show(activity, computer) { pickSmb(activity, computer, subject, onChanged) }
            return
        }
        SmbCover.register(activity)
        val start = subject.folder?.takeIf { it.computer == computer && it.path.isNotEmpty() }?.toUrl() ?: lastSmb[computer]
        val picker = if (computer == SmbComputer.HOME) FilePickerActivity.SMB_PICKER else FilePickerActivity.SMB_CLOUD_PICKER
        launch(activity, ActivityResultContracts.StartActivityForResult(), createIntent(activity, picker, start)) { result ->
            val url = result.data?.getStringExtra("path")?.takeIf { SmbPath.isSmbUrl(it) }
            if (result.resultCode == Activity.RESULT_OK && url != null) {
                val file = SmbPath.fromUrl(url, false)
                lastSmb[computer] = file.parent.toUrl()
                SmbAccountStore.apply(activity, computer)
                save(activity, subject, onChanged) { SmbCover.get(file) }
            }
        }
    }

    private fun createIntent(context: Context, picker: Int, folder: String?) =
        Intent(context, FilePickerActivity::class.java)
            .putExtra("skip", picker)
            .putExtra(FilePickerActivity.EXTRA_PICTURES, true)
            .putExtra("default_path", folder)

    /** For screens that don't know in advance that they will need a result. */
    private fun <I, O> launch(activity: ComponentActivity, contract: ActivityResultContract<I, O>, input: I,
        onResult: (O) -> Unit) {
        var launcher: ActivityResultLauncher<I>? = null
        launcher = activity.activityResultRegistry.register("cover", contract) {
            launcher?.unregister()
            onResult(it)
        }
        (activity as? MainActivity)?.onOpenScreen()
        launcher.launch(input)
    }

    /** @param open called in the background, returns the picture for Glide */
    private fun save(activity: ComponentActivity, subject: Subject, onChanged: () -> Unit, open: () -> Any) {
        XtreamLoader(activity).load({
            try {
                subject.set(open())
            } catch (e: RuntimeException) {
                // what smbj throws if the computer refuses something
                throw IOException(e.message, e)
            }
        }) { result ->
            result.onSuccess { onChanged() }.onFailure {
                Log.w(TAG, "Failed to use a picture: ${it.javaClass.simpleName}")
                Toast.makeText(activity, R.string.cover_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
}
