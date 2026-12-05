package com.guitarlab.app

import android.app.Application
import android.util.Log
import java.io.File

/**
 * 全局崩溃捕获:任何未捕获异常都会写入 files/crash/ 目录,
 * 用户可在「我的 → 导出崩溃日志」把文件发出来定位问题。
 */
class SpinRecApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val dir = File(filesDir, "crash").apply { mkdirs() }
                File(dir, "crash_${System.currentTimeMillis()}.txt").writeText(
                    buildString {
                        appendLine("thread=${t.name}")
                        appendLine(Log.getStackTraceString(e))
                    }
                )
            } catch (_: Throwable) {
            }
            default?.uncaughtException(t, e)
        }
    }
}
