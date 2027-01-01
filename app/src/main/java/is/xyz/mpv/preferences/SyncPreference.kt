package `is`.xyz.mpv.preferences

import android.content.Context
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogSyncLoginBinding
import `is`.xyz.mpv.sync.ProgressSync
import `is`.xyz.mpv.sync.SyncClient
import `is`.xyz.mpv.sync.SyncException
import java.io.IOException
import kotlin.concurrent.thread

/** The account for [ProgressSync]. */
class SyncPreference : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_sync, rootKey)
        onClick("sync_sign_in") { askForAccount(false) }
        onClick("sync_sign_up") { askForAccount(true) }
        onClick("sync_now") { run(R.string.sync_now, { Result.success(ProgressSync.run(it)) }, ::showStatus) }
        onClick("sync_sign_out") { run(R.string.sync_sign_out, { Result.success(ProgressSync.signOut(it)) }) {} }
        update()
    }

    private fun onClick(key: String, action: () -> Unit) {
        findPreference<Preference>(key)!!.setOnPreferenceClickListener {
            action()
            true
        }
    }

    private fun update() {
        val context = requireContext()
        val isSignedIn = ProgressSync.isSignedIn(context)
        fun show(key: String, visible: Boolean) =
            findPreference<Preference>(key)!!.apply { isVisible = visible }
        show("sync_not_available", !SyncClient.isAvailable)
        show("sync_sign_in", SyncClient.isAvailable && !isSignedIn)
        show("sync_sign_up", SyncClient.isAvailable && !isSignedIn)
        show("sync_user", isSignedIn).title = getString(R.string.sync_signed_in, ProgressSync.getLogin(context))
        val time = ProgressSync.getLastTime(context)
        show("sync_now", isSignedIn).summary = if (time == 0L) getString(R.string.sync_never) else
            getString(R.string.sync_last, DateUtils.formatDateTime(context, time,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME))
        show("sync_sign_out", isSignedIn)
    }

    private fun askForAccount(isNew: Boolean, login: String = ProgressSync.getLogin(requireContext()),
        password: String = "", error: String? = null) {
        val title = if (isNew) R.string.sync_sign_up else R.string.sync_sign_in
        val builder = AlertDialog.Builder(requireContext())
        val binding = DialogSyncLoginBinding.inflate(LayoutInflater.from(builder.context))
        binding.message.setText(if (isNew) R.string.sync_sign_up_message else R.string.sync_sign_in_message)
        binding.login.setText(login)
        binding.password.setText(password)
        binding.error.isVisible = error != null
        binding.error.text = error
        builder.setTitle(title)
            .setView(binding.root)
            .setPositiveButton(title) { _, _ ->
                signIn(isNew, binding.login.text.toString(), binding.password.text.toString())
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun signIn(isNew: Boolean, login: String, password: String) {
        fun fail(error: String) = askForAccount(isNew, login, password, error)

        val name = SyncClient.cleanLogin(login) ?: return fail(getString(R.string.sync_error_login))
        if (password.length < SyncClient.MIN_PASSWORD)
            return fail(getString(R.string.sync_error_password))
        run(if (isNew) R.string.sync_sign_up else R.string.sync_sign_in, {
            try {
                Result.success(ProgressSync.signIn(name, password, isNew))
            } catch (e: IOException) {
                Result.failure(e)
            }
        }) { result ->
            result.onFailure { fail(getErrorText(it)) }.onSuccess { session ->
                if (ProgressSync.isOtherUser(requireContext(), session))
                    askAboutOther(name, session)
                else
                    start(name, session, true)
            }
        }
    }

    private fun getErrorText(e: Throwable) = if (e is SyncException) when (e.reason) {
        "EMAIL_EXISTS" -> getString(R.string.sync_error_taken)
        "EMAIL_NOT_FOUND", "INVALID_PASSWORD", "INVALID_LOGIN_CREDENTIALS" -> getString(R.string.sync_error_wrong)
        "WEAK_PASSWORD" -> getString(R.string.sync_error_password)
        "TOO_MANY_ATTEMPTS_TRY_LATER" -> getString(R.string.sync_error_too_many)
        else -> getString(R.string.sync_error_server, "${e.status} ${e.reason}".trim())
    } else getString(R.string.sync_error_connect)

    private fun askAboutOther(login: String, session: SyncClient.Session) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.sync_other_title)
            .setMessage(getString(R.string.sync_other_message, ProgressSync.getLogin(requireContext()), login))
            .setPositiveButton(R.string.sync_other_replace) { _, _ -> start(login, session, false) }
            .setNeutralButton(R.string.sync_other_keep) { _, _ -> start(login, session, true) }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun start(login: String, session: SyncClient.Session, keep: Boolean) = run(R.string.sync_title,
        { Result.success(ProgressSync.start(it, login, session, keep)) }, ::showStatus)

    private fun showStatus(result: Result<ProgressSync.Status>) {
        result.onSuccess {
            showMessage(R.string.sync_title, getString(when (it) {
                ProgressSync.Status.OK -> R.string.sync_done
                ProgressSync.Status.OFFLINE -> R.string.sync_offline
                else -> R.string.sync_expired
            }))
        }
    }

    /** Does something in the background, meanwhile nothing else can be done. */
    private fun <T> run(@StringRes title: Int, work: (Context) -> Result<T>, onDone: (Result<T>) -> Unit) {
        val context = requireContext().applicationContext
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setMessage(R.string.sync_working)
            .setCancelable(false)
            .show()
        thread(name = "sync account") {
            val result = work(context)
            ContextCompat.getMainExecutor(context).execute {
                if (!isAdded)
                    return@execute
                dialog.dismiss()
                update()
                onDone(result)
            }
        }
    }

    private fun showMessage(@StringRes title: Int, message: String) {
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.dialog_ok, null)
            .show()
    }
}
