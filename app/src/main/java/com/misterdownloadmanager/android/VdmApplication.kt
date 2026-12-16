package com.misterdownloadmanager.android

import android.app.Application
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import kotlinx.coroutines.flow.MutableStateFlow

object VdmEventBus {
    val pendingCapture = MutableStateFlow<ParsedCaptureRequest?>(null)
    val requestedTab = MutableStateFlow<String?>(null)
    val pendingNotice = MutableStateFlow<String?>(null)
}

class VdmApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Platform.init(this)
        Browser.init(this)
        DownloadManagerCore.getInstance(this)
    }
}
