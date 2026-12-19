package com.misterdownloadmanager.android

import android.app.Application
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.NativeStreamEngine
import com.misterdownloadmanager.android.engine.VdmLogger
import com.misterdownloadmanager.android.engine.VdmMemoryBudget
import kotlinx.coroutines.flow.MutableStateFlow

object VdmEventBus {
    val pendingCapture = MutableStateFlow<ParsedCaptureRequest?>(null)
    val pendingAnalysis = MutableStateFlow<ParsedCaptureRequest?>(null)
    val requestedTab = MutableStateFlow<String?>(null)
    val pendingNotice = MutableStateFlow<String?>(null)
}

class VdmApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()
        Platform.init(this)
        Browser.init(this)
        NativeStreamEngine.configureRingBuffer(VdmMemoryBudget.ringBufferBytes(this))
        DownloadManagerCore.getInstance(this)
    }

    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                VdmLogger.recordLastCrash(applicationContext, thread.name, throwable)
                VdmLogger.error(
                    applicationContext,
                    "CRASH",
                    "Uncaught exception on thread ${thread.name}: ${throwable.message ?: throwable.javaClass.simpleName}",
                    throwable,
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}
