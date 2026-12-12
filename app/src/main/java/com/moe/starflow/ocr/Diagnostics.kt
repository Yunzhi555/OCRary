package com.moe.starflow.ocr

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import com.moe.starflow.ocr.model.ModelKind
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.utils.LogCollector
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断报告：把「设备 / 模型目录 / 当前配置 / 最近一次识别 / 完整日志」打成一个 txt。
 *
 * 目的很直接——用户出问题时点一下「分享」，开发者拿到这个文件就能复现判断，
 * 不用来回问「你放的什么模型、什么手机、报什么错」。
 */
object Diagnostics {

    /** 最近一次识别摘要，由 MainActivity 每次识别完成后写入。 */
    @Volatile
    var lastRun: String = "尚无识别记录"

    fun build(context: Context): String {
        val sb = StringBuilder()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())

        sb.appendLine("================ OCRary 诊断报告 ================")
        sb.appendLine("生成时间：$stamp")
        sb.appendLine("应用：${appInfo(context)}")
        sb.appendLine(
            "设备：${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}" +
                "（API ${Build.VERSION.SDK_INT}）"
        )
        sb.appendLine("ABI：${Build.SUPPORTED_ABIS.joinToString(", ")}")
        val ram = totalMemMb(context)
        sb.appendLine("CPU：${Runtime.getRuntime().availableProcessors()} 核 · " + if (ram > 0) "$ram MB RAM" else "内存未知")
        val free = Environment.getDataDirectory().usableSpace / 1024 / 1024
        sb.appendLine("可用存储：" + if (free > 0) "$free MB" else "未知")
        sb.appendLine()

        val root = ModelStore.modelsRoot(context)
        sb.appendLine("---- 模型目录 ----")
        sb.appendLine("根目录：${root.absolutePath}${if (root.isDirectory) "" else "（不存在）"}")
        sb.appendLine("APK 内不含任何模型权重")
        modelTree(root).forEach { sb.appendLine(it) }
        sb.appendLine()

        sb.appendLine("---- 当前配置 ----")
        sb.appendLine("识别后端：${OcrPipeline.backend(context).name}")
        val lang = ModelStore.language(context)
        val resolution = ModelStore.rec(context, lang = lang)
        sb.appendLine("识别语言：${lang.label}（${lang.id}）")
        resolution.pack?.let { pick ->
            sb.appendLine("    实际使用：${pick.name}${if (resolution.matched) "" else "（认不了${lang.label}）"}")
            sb.appendLine("    判定：${resolution.note}")
            resolution.coverage?.let { sb.appendLine("    字典覆盖：${it.summary()}") }
        }
        ModelKind.entries.forEach { kind ->
            val pack = ModelStore.selected(context, kind)
            if (pack == null) {
                sb.appendLine("${kind.dirName}：未选择")
                return@forEach
            }
            val v = ModelStore.validationOf(pack)
            val dict = pack.dictFile?.let { "${it.name}（${it.readLines().size} 行）" } ?: "无"
            sb.appendLine("${kind.dirName}：${pack.name}")
            sb.appendLine("    路径：${pack.path}")
            sb.appendLine("    语言：${pack.displayLang} · 版本：${pack.version.ifBlank { "未标注" }}")
            sb.appendLine("    备注：${pack.note.ifBlank { "—" }}")
            sb.appendLine("    字典：$dict")
            sb.appendLine(
                "    自检：" + when {
                    v == null -> "未执行"
                    v.ok -> "通过（${v.message}）"
                    else -> "失败（${v.message}）"
                }
            )
        }
        sb.appendLine(
            "选项：竖排自动转正=" + OcrPreferences.isAutoRotateVertical(context) +
                " · 竖排左→右=" + OcrPreferences.isVerticalLeftToRight(context) +
                " · 置信度门限=" + OcrPreferences.textScore(context) +
                " · 排版=" + OcrPreferences.layoutMode(context).id
        )
        sb.appendLine()

        sb.appendLine("---- 最近一次识别 ----")
        sb.appendLine(lastRun)
        sb.appendLine()

        val logs = LogCollector.getAllLogs()
        sb.appendLine("---- 运行日志（${logs.size} 条，旧 → 新）----")
        if (logs.isEmpty()) sb.appendLine("（空）") else logs.forEach { sb.appendLine(it) }
        sb.appendLine()
        sb.appendLine("================ 报告结束 ================")
        return sb.toString()
    }

    private fun appInfo(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
        "v${info.versionName}（$code）· ${context.packageName}"
    }.getOrDefault(context.packageName)

    private fun totalMemMb(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem / 1024 / 1024
    }

    /** 目录树（最深 3 层、最多 60 项），带大小，方便确认模型到底放进去没有。 */
    private fun modelTree(root: File): List<String> {
        if (!root.isDirectory) return listOf("（目录为空或不可访问）")
        val out = mutableListOf<String>()
        var count = 0

        fun walk(dir: File, depth: Int) {
            if (depth > 3 || count >= 60) return
            val children = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: return
            for (f in children) {
                if (count >= 60) {
                    out.add("…（更多文件略）")
                    return
                }
                count++
                val rel = f.absolutePath.removePrefix(root.absolutePath).trimStart('/')
                if (f.isDirectory) {
                    out.add("  ".repeat(depth) + "$rel/")
                    walk(f, depth + 1)
                } else {
                    out.add("  ".repeat(depth) + "$rel  ${fmtSize(f.length())}")
                }
            }
        }
        walk(root, 0)
        return out.ifEmpty { listOf("（目录为空）") }
    }

    private fun fmtSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }
}
