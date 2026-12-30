package com.hazukieq.hkrime

import android.app.Application
import android.os.Build
import android.util.Log
import com.hazukieq.hkrime.data.AppPrefs
import java.io.File
import timber.log.Timber

/**
 * Custom Application class.
 * Application class will only be created once when the app run,
 * so you can init a "global" class here, whose methods serve other
 * classes everywhere.
 */
class HkrimeApplication : Application() {
    companion object {
        private var instance: HkrimeApplication? = null
        fun getInstance() =
            instance ?: throw IllegalStateException("HkrimeService application is not created!")

        private fun resolveCurrentProcessName(): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return Application.getProcessName().orEmpty()
            }
            return runCatching {
                File("/proc/self/cmdline").readBytes()
                    .takeWhile { it != 0.toByte() }
                    .toByteArray()
                    .toString(Charsets.UTF_8)
                    .trim()
            }.getOrDefault("")
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val procName = resolveCurrentProcessName()
        if (procName.endsWith(":dict_builder")) {
            if (BuildConfig.DEBUG) {
                Timber.plant(Timber.DebugTree())
            }
            Log.i("HkrimeApplication", "dict_builder process initialized (skipping IME prefs/logs)")
            return
        }
        try {
            if (BuildConfig.DEBUG) {
                // 每次進程啟動清空診斷檔。
                runCatching { com.hazukieq.hkrime.util.DiagLog.reset() }
                // 12 鍵每鍵幾十條 DEBUG/VERBOSE 日誌；DebugTree 每條都走 logcat IPC，
                // 在按鍵熱路徑上是實打實的卡頓源。DEBUG 級別只進 LogFileTree（文件），
                // logcat 保留 INFO 以上，排查照樣看 /sdcard/hkrime/logs。
                Timber.plant(object : Timber.DebugTree() {
                    override fun isLoggable(tag: String?, priority: Int): Boolean =
                        priority > Log.DEBUG && super.isLoggable(tag, priority)
                })
            }
            val prefs = AppPrefs.initDefault(this@HkrimeApplication)
            prefs.initDefaultPreferences()
            // Release 包默认关闭磁盘日志与 logcat 采集（零隐私/存储开销），仅 Debug 包落盘排查。
            if (BuildConfig.DEBUG) {
                val logTree = com.hazukieq.hkrime.util.LogFileTree(this@HkrimeApplication)
                Timber.plant(logTree)
                // 進程標記供性能門禁隔離當前進程的按鍵延遲樣本。
                Timber.i("perfgate: process-start t=%d", System.currentTimeMillis())
                runCatching { com.hazukieq.hkrime.util.LogFileTree.flushNow() }
                Thread {
                    runCatching { logTree.dumpCurrentLogcat() }
                }.apply { name = "hkrime-log-head"; isDaemon = true }.start()
            }
        } catch (e: Exception) {
            e.fillInStackTrace()
            return
        }
    }
}
