package `is`.xyz.mpv.preferences

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.color.DynamicColors
import `is`.xyz.mpv.R
import `is`.xyz.mpv.capture.AssistantButton
import `is`.xyz.mpv.cda.CdaAccountDialog
import `is`.xyz.mpv.cda.ViderAccountDialog
import `is`.xyz.mpv.smb.SmbComputer
import `is`.xyz.mpv.smb.SmbSettingsDialog

class PreferenceActivity : AppCompatActivity(),
    PreferenceFragmentCompat.OnPreferenceStartFragmentCallback,
    SharedPreferences.OnSharedPreferenceChangeListener, FragmentManager.OnBackStackChangedListener {
    private lateinit var preferences: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        preferences = PreferenceManager.getDefaultSharedPreferences(this)
        preferences.registerOnSharedPreferenceChangeListener(this)
        supportFragmentManager.addOnBackStackChangedListener(this)
        if (preferences.getBoolean("material_you_theming", false))
            DynamicColors.applyToActivityIfAvailable(this)
        enableEdgeToEdge()

        val frameLayout = FrameLayout(this).apply {
            id = R.id.main
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        setContentView(frameLayout)
        supportActionBar?.elevation = 0F
        ViewCompat.setOnApplyWindowInsetsListener(frameLayout) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        if (savedInstanceState != null) {
            savedInstanceState.getCharSequence("title")?.let { title = it }
        } else {
            supportFragmentManager.beginTransaction()
                .replace(R.id.main, SettingsFragment())
                .commit()
        }
    }

    override fun onBackStackChanged() {
        if (supportFragmentManager.backStackEntryCount == 0) {
            setTitle(R.string.title_activity_settings)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putCharSequence("title", title)
        supportFragmentManager.removeOnBackStackChangedListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        preferences.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (key != "material_you_theming") return
        if (sharedPreferences.getBoolean(key, false))
            DynamicColors.applyToActivityIfAvailable(this)
        recreate()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat, pref: Preference
    ): Boolean {
        val fragment = supportFragmentManager.fragmentFactory.instantiate(
            classLoader, pref.fragment ?: return false
        ).apply { arguments = pref.extras }

        supportFragmentManager.beginTransaction().replace(R.id.main, fragment).addToBackStack(null)
            .commit()

        title = pref.title
        return true
    }

    /**
     * The root preference fragment that displays preferences that link to the other preference
     * fragments below.
     */
    class SettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.preferences_root, rootKey)
            findPreference<Preference>("refresh")?.setOnPreferenceClickListener {
                RefreshDialog.show(requireActivity() as AppCompatActivity)
                true
            }
            findPreference<Preference>("open_files")?.setOnPreferenceClickListener {
                // the main screen has the picker and plays what was chosen
                requireActivity().setResult(RESULT_OK, Intent().putExtra(EXTRA_OPEN_FILES, true))
                requireActivity().finish()
                true
            }
        }
    }

    class GeneralPreference : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.pref_general, rootKey)
            // hide Material You on Android 11 or lower
            preferenceManager.findPreference<Preference>("material_you_theming")?.isVisible =
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            findPreference<Preference>("smb_settings")?.setOnPreferenceClickListener {
                SmbSettingsDialog.show(requireContext(), SmbComputer.HOME)
                true
            }
            findPreference<Preference>("smb_cloud_settings")?.setOnPreferenceClickListener {
                SmbSettingsDialog.show(requireContext(), SmbComputer.CLOUD)
                true
            }
            findPreference<Preference>("vider_account")?.setOnPreferenceClickListener {
                ViderAccountDialog.show(requireActivity() as AppCompatActivity)
                true
            }
            findPreference<Preference>("cda_account")?.setOnPreferenceClickListener {
                CdaAccountDialog.show(requireContext()) {
                    context?.let { Toast.makeText(it, R.string.cda_account_saved, Toast.LENGTH_LONG).show() }
                }
                true
            }
            findPreference<SwitchPreferenceCompat>(AssistantButton.PREFERENCE)?.setOnPreferenceChangeListener { _, isOn ->
                if (isOn as Boolean) {
                    askForAssistantButton()
                    // only once it works
                    false
                } else {
                    AssistantButton.turnOff()
                    true
                }
            }
        }

        private fun askForAssistantButton() {
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.assistant_button)
                .setMessage(R.string.assistant_button_message)
                .setPositiveButton(R.string.dialog_next) { _, _ ->
                    val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
                    AssistantButton.turnOn { result ->
                        val isOn = result == AssistantButton.Result.OK
                        // this screen may be gone by now
                        if (isOn)
                            preferences.edit { putBoolean(AssistantButton.PREFERENCE, true) }
                        if (!isAdded)
                            return@turnOn
                        findPreference<SwitchPreferenceCompat>(AssistantButton.PREFERENCE)?.isChecked = isOn
                        AlertDialog.Builder(requireContext())
                            .setTitle(R.string.assistant_button)
                            .setMessage(when (result) {
                                AssistantButton.Result.OK -> R.string.assistant_button_ready
                                AssistantButton.Result.NOT_ALLOWED -> R.string.assistant_button_refused
                                AssistantButton.Result.NO_CONNECTION -> R.string.assistant_button_no_debugging
                            })
                            .setPositiveButton(R.string.dialog_ok, null)
                            .show()
                    }
                }
                .setNegativeButton(R.string.dialog_cancel, null)
                .show()
        }
    }

    class VideoPreference : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.pref_video, rootKey)
        }
    }

    class UIPreference : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.pref_ui, rootKey)
            val packageManager = requireContext().packageManager
            if (!packageManager.hasSystemFeature(PackageManager.FEATURE_SCREEN_PORTRAIT))
                findPreference<Preference>("auto_rotation")?.isEnabled = false
        }
    }

    class GesturePreference : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.pref_gestures, rootKey)
            val packageManager = requireContext().packageManager
            if (!packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) {
                for (i in 0 until preferenceScreen.preferenceCount)
                    preferenceScreen.getPreference(i).isEnabled = false
            }
        }
    }

    class DeveloperPreference : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.pref_developer, rootKey)
        }
    }

    class AdvancePreference : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.pref_advanced, rootKey)
        }
    }

    companion object {
        /** In the result: whether the user wants to open a file on the device */
        const val EXTRA_OPEN_FILES = "open_files"
    }
}
