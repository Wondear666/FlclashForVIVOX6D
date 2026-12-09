package com.follow.clash.x6d

import android.app.Application
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.data.AppPrefs
import com.follow.clash.x6d.data.ProfileRepository

class FlClashApp : Application() {
    lateinit var prefs: AppPrefs
        private set
    lateinit var profileRepository: ProfileRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        profileRepository = ProfileRepository(this)
        ClashCoreManager.attachContext(this)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ClashCoreManager.forceGC()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            ClashCoreManager.forceGC()
        }
    }

    companion object {
        lateinit var instance: FlClashApp
            private set
    }
}
