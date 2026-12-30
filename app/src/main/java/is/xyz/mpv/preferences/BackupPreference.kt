package `is`.xyz.mpv.preferences

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import `is`.xyz.mpv.MainActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.backup.BackupData
import `is`.xyz.mpv.backup.BackupFile
import `is`.xyz.mpv.databinding.DialogBackupPasswordBinding
import kotlin.concurrent.thread

/** Saves everything to a file and gets it back from there. */
class BackupPreference : PreferenceFragmentCompat() {
    private val exportPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted)
                askForNewPassword()
            else
                showMessage(R.string.backup_export, getString(R.string.backup_no_permission))
        }
    // even without it there can be backups to choose from, those made since the app was installed
    private val importPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { chooseFile() }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_backup, rootKey)
        findPreference<Preference>("backup_export")!!.setOnPreferenceClickListener {
            // newer versions let every app add files to this folder
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
                hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE))
                askForNewPassword()
            else
                exportPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            true
        }
        findPreference<Preference>("backup_import")!!.setOnPreferenceClickListener {
            if (hasPermission(readPermission)) chooseFile() else importPermission.launch(readPermission)
            true
        }
    }

    private val readPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        Manifest.permission.READ_MEDIA_IMAGES
    else
        Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasPermission(permission: String) = ContextCompat.checkSelfPermission(
        requireContext(), permission) == PackageManager.PERMISSION_GRANTED

    // Export

    private fun askForNewPassword() =
        askForPassword(R.string.backup_export, R.string.backup_new_password_message, false) { password ->
            run(R.string.backup_export, { context ->
                BackupFile.write(context, BackupData.export(context), password)
            }) { file ->
                showMessage(R.string.backup_exported, getString(R.string.backup_exported_message, file.name))
            }
        }

    // Import

    private fun chooseFile() = run(R.string.backup_import, { BackupFile.find(it) }) { found ->
        if (found.isEmpty()) {
            showMessage(R.string.backup_import, getString(
                if (hasPermission(readPermission)) R.string.backup_none else R.string.backup_no_permission))
            return@run
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.backup_choose)
            .setItems(found.map { "${it.file.nameWithoutExtension}\n${it.location}" }.toTypedArray()) { _, i ->
                read(found[i])
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun read(found: BackupFile.Found) =
        run(R.string.backup_import, { BackupFile.read(found.file) }) { data ->
            if (BackupFile.isEncrypted(data))
                askForOldPassword(data, false)
            else
                unpack(data, "")
        }

    private fun askForOldPassword(data: ByteArray, wasWrong: Boolean) {
        askForPassword(R.string.backup_import, R.string.backup_password_message, wasWrong) { unpack(data, it) }
    }

    private fun unpack(data: ByteArray, password: String) = run(R.string.backup_import, {
        try {
            BackupFile.unpack(data, password)
        } catch (_: BackupFile.WrongPasswordException) {
            null
        }
    }) { text ->
        if (text == null)
            askForOldPassword(data, true)
        else
            confirm(text)
    }

    private fun confirm(text: String) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.backup_import)
            .setMessage(R.string.backup_confirm)
            .setPositiveButton(R.string.backup_import_button) { _, _ ->
                run(R.string.backup_import, { context ->
                    BackupData.restore(context, text)
                    // All screens still have the old settings. This one may be gone already, because
                    // it's recreated if the theme changes.
                    context.startActivity(Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                }) {}
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    // Dialogs

    /** Does something in the background, meanwhile nothing else can be done. */
    private fun <T> run(@StringRes title: Int, work: (Context) -> T, onDone: (T) -> Unit) {
        val context = requireContext().applicationContext
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setMessage(R.string.backup_working)
            .setCancelable(false)
            .show()
        thread(name = "backup") {
            val result = runCatching { work(context) }
            ContextCompat.getMainExecutor(context).execute {
                if (!isAdded)
                    return@execute
                dialog.dismiss()
                result.onSuccess(onDone).onFailure {
                    // messages of exceptions could contain parts of the settings
                    Log.w(TAG, "Backup failed: ${it.javaClass.simpleName}")
                    showMessage(title, getString(R.string.backup_error))
                }
            }
        }
    }

    private fun askForPassword(@StringRes title: Int, @StringRes message: Int, wasWrong: Boolean,
        onEntered: (String) -> Unit) {
        val builder = AlertDialog.Builder(requireContext())
        val binding = DialogBackupPasswordBinding.inflate(LayoutInflater.from(builder.context))
        binding.message.setText(message)
        binding.error.isVisible = wasWrong
        builder.setTitle(title)
            .setView(binding.root)
            .setPositiveButton(R.string.dialog_next) { _, _ -> onEntered(binding.password.text.toString()) }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun showMessage(@StringRes title: Int, message: String) {
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.dialog_ok, null)
            .show()
    }

    companion object {
        private const val TAG = "mpv"
    }
}
