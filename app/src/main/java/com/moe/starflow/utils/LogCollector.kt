package com.moe.starflow.utils

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轻量日志：logcat + 内存环形缓冲（最多 [MAX_LINES] 条）。
 *
 * 原 StarFlow 的 LogCollector 还负责落盘/上传/历史查询，这里只保留 OCR 引擎用到的接口，
 * 设置页的「加载日志」直接展示模型加载失败原因。
 */
object LogCollector {

    private const val MAX_LINES = 2000
    private val buffer = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun d(tag: String, msg: String): Int = add("D", tag, msg, null)
    fun i(tag: String, msg: String): Int = add("I", tag, msg, null)
    fun w(tag: String, msg: String): Int = add("W", tag, msg, null)
    fun w(tag: String, msg: String, tr: Throwable?): Int = add("W", tag, msg, tr)
    fun e(tag: String, msg: String): Int = add("E", tag, msg, null)
    fun e(tag: String, msg: String, tr: Throwable?): Int = add("E", tag, msg, tr)
    fun v(tag: String, msg: String): Int = add("V", tag, msg, null)

    private fun add(level: String, tag: String, msg: String, tr: Throwable?): Int {
        Log.println(levelToPriority(level), tag, if (tr == null) msg else "$msg\n${Log.getStackTraceString(tr)}")
        val line = "${timeFormat.format(Date())} $level/$tag: $msg" +
            if (tr != null) " (${tr.javaClass.simpleName}: ${tr.message})" else ""
        synchronized(buffer) {
            buffer.addLast(line)
            while (buffer.size > MAX_LINES) buffer.removeFirst()
        }
        return 0
    }

    private fun levelToPriority(level: String): Int = when (level) {
        "V" -> Log.VERBOSE
        "D" -> Log.DEBUG
        "I" -> Log.INFO
        "W" -> Log.WARN
        else -> Log.ERROR
    }

    /** 调试日志开关：本 APP 固定关闭（StarFlow 里由开发者选项控制）。 */
    fun isVerboseDebugEnabled(): Boolean = false

    fun getAllLogs(): List<String> = synchronized(buffer) { buffer.toList() }

    fun getFormattedLogs(): String = getAllLogs().joinToString("\n")

    fun clear() = synchronized(buffer) { buffer.clear() }
}
