package `is`.xyz.mpv.cda

import android.content.Context
import android.util.Log
import android.view.LayoutInflater
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.SecretStore
import `is`.xyz.mpv.databinding.DialogCdaAccountBinding
import `is`.xyz.mpv.xtream.XtreamLoader
import java.io.IOException

/**
 * The account on vider.info. Everything works without one, but the site seems to ask for the code from
 * a picture less often if somebody is logged in.
 */
object ViderAccountStore {
    private const val TAG = "mpv"
    /** The site could forget the session again and again. */
    private const val MAX_LOGINS = 3

    private var logins = 0

    /** @return null if there is none */
    fun load(context: Context): CdaAccount? {
        val password = prefs(context).getString("password", null)?.let { secrets.decrypt(it) } ?: return null
        return CdaAccount(loadUser(context), password)
    }

    fun loadUser(context: Context) = prefs(context).getString("user", "")!!

    /** Much faster than [load] */
    fun exists(context: Context) = prefs(context).contains("password")

    fun save(context: Context, account: CdaAccount) = prefs(context).edit {
        putString("user", account.user)
        putString("password", secrets.encrypt(account.password))
    }

    /** What was added with links stays. */
    fun remove(context: Context) {
        prefs(context).edit {
            remove("user")
            remove("password")
        }
        ViderClient.endSession()
    }

    /** To be called when the user starts something new, then logging in is tried again. */
    @Synchronized
    fun resetLogins() {
        logins = 0
        ViderClient.resetProblem()
    }

    /**
     * Logs in if there is an account and that wasn't done yet. To be called before a page is asked for. Blocks.
     * Only fails if the site asks for a code first. All else isn't worth stopping for.
     */
    @Synchronized
    fun logIn(context: Context) {
        if (ViderClient.isLoggedIn || ViderClient.problem != null || logins >= MAX_LOGINS || !exists(context))
            return
        val account = load(context) ?: return
        try {
            ViderClient.logIn(account)
            logins++
        } catch (e: ViderClient.LimitException) {
            throw e
        } catch (e: ViderClient.LoginException) {
            // it's not going to be right the next time
            logins = MAX_LOGINS
            Log.w(TAG, "Vider didn't accept the account")
        } catch (e: IOException) {
            logins++
            Log.w(TAG, "Failed to log in to Vider: ${e.javaClass.simpleName}")
        }
    }

    /** Blocks. Logs in before if necessary, also if the site has ended the session. See [ViderClient.getPage]. */
    internal fun getPage(context: Context, folder: String): ViderPage {
        while (true) {
            logIn(context)
            try {
                return ViderClient.getPage(folder)
            } catch (_: ViderClient.SessionException) {
                // now it isn't logged in anymore, so this comes to an end when there were too many tries
            }
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("vider", Context.MODE_PRIVATE)

    private val secrets = SecretStore("vider")
}

/** Asks for the account on vider.info and tries it before it's saved. */
object ViderAccountDialog {
    fun show(activity: AppCompatActivity) =
        show(activity, ViderAccountStore.load(activity) ?: CdaAccount(ViderAccountStore.loadUser(activity), ""), null)

    /** @param error what was wrong the last time */
    private fun show(activity: AppCompatActivity, old: CdaAccount, error: String?) {
        val builder = AlertDialog.Builder(activity)
        val binding = DialogCdaAccountBinding.inflate(LayoutInflater.from(builder.context))
        binding.user.setHint(R.string.vider_account_user_hint)
        binding.user.setText(old.user)
        binding.password.setText(old.password)

        fun account() = CdaAccount(binding.user.text.toString().trim(), binding.password.text.toString())

        builder.setTitle(R.string.vider_account)
        builder.setMessage(error ?: ViderClient.problem?.let { activity.getString(R.string.vider_account_unused, it) }
            ?: activity.getString(R.string.vider_account_message))
        builder.setView(binding.root)
        builder.setPositiveButton(R.string.vider_account_log_in) { _, _ ->
            Toast.makeText(activity, R.string.vider_account_logging_in, Toast.LENGTH_SHORT).show()
            logIn(activity, account(), false)
        }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        if (ViderAccountStore.exists(activity))
            builder.setNeutralButton(R.string.cda_account_remove) { _, _ ->
                val context = activity.applicationContext
                XtreamLoader(activity).load({ ViderAccountStore.remove(context) }) {}
            }
        val dialog = builder.create()

        fun validate() {
            val a = account()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = a.user.isNotEmpty() && a.password.isNotEmpty()
        }
        for (field in arrayOf(binding.user, binding.password))
            field.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }

    /** @param isAnswered whether the user has just entered a code */
    private fun logIn(activity: AppCompatActivity, account: CdaAccount, isAnswered: Boolean) {
        XtreamLoader(activity).load({ ViderClient.logIn(account) }) { result ->
            result.onSuccess {
                ViderAccountStore.save(activity, account)
                ViderAccountStore.resetLogins()
                Toast.makeText(activity, R.string.vider_account_done, Toast.LENGTH_LONG).show()
            }.onFailure { error ->
                when (error) {
                    is ViderClient.LimitException -> ViderCodeDialog(activity, error, isAnswered) {
                        if (it)
                            logIn(activity, account, true)
                        else
                            show(activity, account, activity.getString(R.string.vider_account_code))
                    }
                    is ViderClient.LoginException -> show(activity, account,
                        error.text.ifEmpty { activity.getString(R.string.vider_account_wrong) })
                    // what it was can't be found out without the account
                    is ViderClient.AnswerException -> show(activity, account,
                        activity.getString(R.string.vider_account_failed) + "\n(" + error.details + ")")
                    else -> show(activity, account, activity.getString(R.string.vider_account_failed) +
                        "\n(" + error.javaClass.simpleName + ")")
                }
            }
        }
    }
}
