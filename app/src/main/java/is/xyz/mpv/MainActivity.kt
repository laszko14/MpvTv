package `is`.xyz.mpv

import android.os.Bundle
import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity
import `is`.xyz.mpv.sync.NewTitles
import `is`.xyz.mpv.sync.ProgressSync

class MainActivity : AppCompatActivity(R.layout.activity_main) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The original plan was to have the file/doc picker live as fragments
        // under here but that requires refactoring I'm really not willing to figure out now.
        // ~sfan5, 2022-06-30

        if (savedInstanceState == null) {
            with (supportFragmentManager.beginTransaction()) {
                setReorderingAllowed(true)
                add(R.id.fragment_container_view, MainScreenFragment())
                commit()
            }
        }
    }

    /** For what was added on other devices, also if its section is never opened here */
    private val onSynced = { NewTitles.start(this) }

    override fun onResume() {
        super.onResume()
        ProgressSync.addListener(onSynced)
        ProgressSync.setOpen(this, true)
        NewTitles.start(this)
    }

    /** To be called before another screen of the app is opened from a dialog. */
    fun onOpenScreen() {
        val screen = supportFragmentManager.findFragmentById(R.id.fragment_container_view)
        (screen as? MainScreenFragment)?.onOpenScreen()
    }

    override fun onPause() {
        ProgressSync.setOpen(this, false)
        ProgressSync.removeListener(onSynced)
        super.onPause()
    }

    // Only works because back gestures are turned off for this activity in the manifest,
    // the key isn't reported otherwise since Android 16
    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            val screen = supportFragmentManager.findFragmentById(R.id.fragment_container_view)
            // releasing the key then doesn't go back anymore
            if ((screen as? MainScreenFragment)?.onBackLongPress() == true)
                return true
        }
        return super.onKeyLongPress(keyCode, event)
    }
}
