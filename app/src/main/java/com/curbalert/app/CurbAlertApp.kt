package com.curbalert.app

import android.app.Application
import com.curbalert.app.work.CheckWorker
import org.osmdroid.config.Configuration

class CurbAlertApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Configuration.getInstance().userAgentValue = packageName
        com.curbalert.app.data.Http.cacheDir = cacheDir
        Notifier.createChannels(this)
        CheckWorker.schedulePeriodic(this)
    }
}
