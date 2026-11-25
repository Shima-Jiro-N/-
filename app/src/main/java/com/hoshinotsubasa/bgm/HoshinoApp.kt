package com.hoshinotsubasa.bgm

import android.app.Application
import com.hoshinotsubasa.bgm.diagnostics.DiagLogger

class HoshinoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagLogger.logEvent(this, "APP", "起動 ${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            DiagLogger.saveException(applicationContext, "UNCAUGHT(${thread.name})", throwable)
            DiagLogger.logEvent(applicationContext, "CRASH", "${throwable.javaClass.simpleName}: ${throwable.message}")
            prev?.uncaughtException(thread, throwable)
        }
    }
}
