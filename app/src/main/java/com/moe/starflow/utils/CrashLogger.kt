package com.moe.starflow.utils

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃落盘：未捕获异常写一份到 files/crash/last_crash.txt，
 * 下次启动时读进内存日志，用户点「分享」就能带出来。
 *
 * 内存日志在进程被杀后会丢，所以崩溃必须落盘一份。
 */
object CrashLogger {

    private const val DIR = "crash"
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(appContext, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** 启动时调用：把上次崩溃写进日志缓冲，并删除文件避免重复上报。 */
    fun reportPending(context: Context) {
        val file = File(File(context.filesDir, DIR), FILE)
        if (!file.isFile || file.length() == 0L) return
        runCatching {
            LogCollector.e("Crash", "检测到上次崩溃：\n" + file.readText())
            file.delete()
        }
    }

    private fun write(context: Context, thread: Thread, throwable: Throwable) {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val text = buildString {
            appendLine("时间：$stamp")
            appendLine("线程：${thread.name}")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            appendLine("ABI：${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine()
            append(android.util.Log.getStackTraceString(throwable))
        }
        File(dir, FILE).writeText(text)
    }
}
