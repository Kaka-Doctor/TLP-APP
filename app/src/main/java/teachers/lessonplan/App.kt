package teachers.lessonplan

import android.app.Application
import com.google.firebase.analytics.FirebaseAnalytics

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Make sure Firebase Analytics starts collecting (first_open,
        // session_start, screen_view, ...) as soon as the process starts.
        // FirebaseInitProvider also auto-initialises it; this explicit call
        // guarantees the singleton is created even if auto-init is delayed.
        FirebaseAnalytics.getInstance(this)
        // Keep process startup free of network/disk work. Ads are initialised
        // after the first frame of MainActivity.
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
