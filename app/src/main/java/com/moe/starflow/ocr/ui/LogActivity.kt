package com.moe.starflow.ocr.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.moe.starflow.databinding.ActivityLogBinding
import com.moe.starflow.ocr.Diagnostics
import com.moe.starflow.utils.LogCollector
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 运行日志 / 诊断报告：
 *  - 顶部「刷新」「清空」
 *  - 内容 = 设备信息 + 模型目录 + 当前配置 + 最近一次识别 + 完整日志
 *  - 底部「复制」「导出」「分享」，用户点一下就能把整份报告发出来
 */
class LogActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLogBinding
    private var report: String = ""
    private var generatedAt: String = ""

    private val createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(report.toByteArray()) }
            toast("已导出到所选位置")
        }.onFailure { toast("导出失败：${it.message}") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogBinding.inflate(layoutInflater)
        setContentView(binding.root)

        UiKit.applyInsets(this, binding.root, binding.toolbar)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                com.moe.starflow.R.id.action_refresh -> {
                    render()
                    toast("已刷新")
                    true
                }
                com.moe.starflow.R.id.action_clear -> {
                    confirmClear()
                    true
                }
                else -> false
            }
        }

        binding.btnCopyLog.setOnClickListener { copyReport() }
        binding.btnExportLog.setOnClickListener {
            createDocument.launch("ocr_log_${System.currentTimeMillis()}.txt")
        }
        binding.btnShareLog.setOnClickListener { shareReport() }

        render()
    }

    private fun render() {
        report = Diagnostics.build(this)
        generatedAt = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        binding.logText.text = report
        // textIsSelectable 会让 TextView 抢焦点并把滚动位置带偏，这里强制回到顶部
        binding.logScroll.post { binding.logScroll.scrollTo(0, 0) }
        binding.logMeta.text =
            "生成于 $generatedAt · ${LogCollector.getAllLogs().size} 条日志 · 含设备、模型目录与当前配置\n" +
                "可直接「复制」或「导出 / 分享」txt 给开发者定位问题"
    }

    private fun copyReport() {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("ocr-log", report))
        toast("已复制诊断报告（${report.length} 字）")
    }

    private fun shareReport() {
        runCatching {
            val dir = File(cacheDir, "logs").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "ocr_log_$stamp.txt")
            file.writeText(report)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "OCRary 诊断报告 $stamp")
                putExtra(Intent.EXTRA_TEXT, "OCRary 运行日志，详见附件。")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "分享诊断报告"))
        }.onFailure { toast("分享失败：${it.message}") }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("清空日志？")
            .setMessage("会删除当前内存中的运行记录（设备与模型信息在重新生成时仍会包含）。")
            .setPositiveButton("清空") { _, _ ->
                LogCollector.clear()
                render()
                toast("已清空")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
