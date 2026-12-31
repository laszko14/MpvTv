package `is`.xyz.mpv

import android.app.Application
import `is`.xyz.mpv.capture.AssistantButton
import `is`.xyz.mpv.look.AppLook

class MpvTvApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLook.init(this)
        AssistantButton.init(this)
    }
}
