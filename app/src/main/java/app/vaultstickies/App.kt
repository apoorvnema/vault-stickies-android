package app.vaultstickies

import android.app.Application
import app.vaultstickies.sync.CloudSync

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CloudSync.init(this)
    }
}
