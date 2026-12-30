package `is`.xyz.mpv

import android.app.Application
import `is`.xyz.mpv.capture.AssistantButton

class MpvTvApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AssistantButton.init(this)
    }
}
