package teachers.lessonplan

import android.app.Application

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Keep process startup free of network/disk work. Ads are initialised
        // after the first frame of MainActivity.
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
