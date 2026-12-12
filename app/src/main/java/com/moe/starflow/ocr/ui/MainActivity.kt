package com.moe.starflow.ocr.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import android.content.res.ColorStateList
import com.google.android.material.color.MaterialColors
import com.moe.starflow.R
import com.moe.starflow.databinding.ActivityMainBinding
import com.moe.starflow.databinding.ItemResultBinding
import com.moe.starflow.ocr.Diagnostics
import com.moe.starflow.ocr.OcrPipeline
import com.moe.starflow.ocr.OcrPreferences
import com.moe.starflow.ocr.OcrRunResult
import com.moe.starflow.ocr.layout.LayoutMerger
import com.moe.starflow.ocr.layout.LayoutMode
import com.moe.starflow.ocr.layout.OcrText
import com.moe.starflow.ocr.model.ImageLoader
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.utils.LogCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var bitmap: Bitmap? = null
    private var imageName: String = "image"
    private var lastResult: OcrRunResult? = null
    /** 当前排版下的展示单元（合并后的句子 / 单列）。 */
    private var arranged: List<OcrText> = emptyList()
    private var cameraFile: File? = null
    private var running = false

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@registerForActivityResult
        loadFromUri(uri)
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = cameraFile
        if (ok && file != null && file.length() > 0) {
            loadFromFile(file)
        }
    }

    private val createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val result = lastResult
        if (uri != null && result != null) {
            runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(exportText(result).toByteArray())
                }
                toast("已导出 ${arranged.size} 段")
            }.onFailure { toast("导出失败：${it.message}") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        UiKit.applyInsets(this, binding.root, binding.toolbar)

        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == com.moe.starflow.R.id.action_settings) {
                openSettings()
                true
            } else false
        }
        binding.modelStatus.setOnClickListener { openSettings() }
        binding.btnConfig.setOnClickListener { openSettings() }
        binding.languageCard.setOnClickListener { openLanguage() }

        binding.btnPick.setOnClickListener { pickImage.launch("image/*") }
        binding.btnCamera.setOnClickListener { openCamera() }
        binding.btnRecognize.setOnClickListener { recognize() }
        binding.layoutToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.btnModeBubble) LayoutMode.BUBBLE else LayoutMode.LINES
            if (OcrPreferences.layoutMode(this) != mode) {
                OcrPreferences.setLayoutMode(this, mode)
                LogCollector.i("MainActivity", "切换排版：${mode.id}")
                renderList()
            }
        }
        binding.btnCopy.setOnClickListener { copyAll() }
        binding.btnExport.setOnClickListener {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            createDocument.launch("ocrary_$stamp.txt")
        }

        ModelStore.ensureLayout(this)
        handleViewIntent(intent)
        refreshModelStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshModelStatus()
        // 设置页里改了排版/阅读顺序，回到首屏立刻按新规则重排（不重新识别）
        if (lastResult != null) renderList()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        bitmap?.recycle()
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { loadFromUri(it) }
        }
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun openLanguage() {
        startActivity(Intent(this, LanguageActivity::class.java))
    }

    /** 首屏只做两件事：说清「现在用什么语言、能不能用」。 */
    private fun refreshModelStatus() {
        val (ready, message) = OcrPipeline.readiness(this)
        val lang = ModelStore.language(this)
        val resolution = ModelStore.rec(this, lang = lang)
        val isManga = OcrPipeline.backend(this) == OcrPipeline.Backend.MANGA
        val backend = if (isManga) "manga-ocr" else "PP-OCR"

        val accent = UiKit.accentOf(this, lang)
        binding.langGlyph.text = lang.glyph
        binding.langGlyph.setTextColor(accent)
        binding.langGlyph.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x24))
        binding.langName.text = if (lang.isAuto) "自动（跟随模型）" else lang.label
        binding.langModel.text = buildString {
            val pack = if (isManga) "漫画微调权重" else resolution.pack?.name
            if (pack == null) {
                append("还没有识别模型")
            } else {
                append(pack)
                if (lang.isConcrete) append(" · ").append(lang.native)
            }
        }

        val stateColor = if (ready) ContextCompat.getColor(this, R.color.status_ok)
        else MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorError, 0)
        binding.langState.text = if (ready) "已就绪" else "不可用"
        binding.langState.setTextColor(stateColor)
        binding.langState.backgroundTintList =
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(stateColor, 0x1F))

        // 正常状态下不再占用一行，只把出问题的原因摆出来
        binding.statusCard.isVisible = !ready
        binding.modelStatus.text = message
        binding.btnConfig.isVisible = !ready
        binding.btnRecognize.isEnabled = ready && bitmap != null && !running
    }

    private fun openCamera() {
        val dir = File(cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "cap_${System.currentTimeMillis()}.jpg")
        cameraFile = file
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        runCatching { takePicture.launch(uri) }
            .onFailure {
                LogCollector.w("MainActivity", "启动相机失败：${it.message}")
                toast("无法启动相机：${it.message}")
            }
    }

    private fun loadFromUri(uri: Uri) {
        runCatching {
            val target = File(File(cacheDir, "picked").apply { mkdirs() }, "picked_${System.currentTimeMillis()}.img")
            contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalStateException("无法读取图片")
            loadFromFile(target)
        }.onFailure {
            LogCollector.e("MainActivity", "打开图片失败", it)
            toast("打开图片失败：${it.message}")
        }
    }

    private fun loadFromFile(file: File) {
        runCatching {
            val decoded = ImageLoader.decode(file)
            bitmap?.recycle()
            bitmap = decoded
            imageName = file.name
            binding.imageView.setImageBitmap(decoded)
            binding.emptyHint.isVisible = false
            binding.boxOverlay.clear()
            clearResults()
            refreshModelStatus()
            LogCollector.i(
                "MainActivity",
                "载入图片 ${file.name} · ${decoded.width}×${decoded.height} · ${file.length() / 1024} KB"
            )
        }.onFailure {
            LogCollector.e("MainActivity", "图片解码失败", it)
            toast("解码失败：${it.message}")
        }
    }

    private fun recognize() {
        val source = bitmap ?: return toast("先选一张图片")
        if (running) return
        running = true
        setBusy(true)
        LogCollector.i(
            "MainActivity",
            "开始识别 · 后端=${OcrPipeline.backend(this)} · 尺寸=${source.width}×${source.height}"
        )
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.Default) { OcrPipeline.run(applicationContext, source) }
            }
            running = false
            setBusy(false)
            result.onSuccess { showResult(it) }
                .onFailure {
                    LogCollector.e("MainActivity", "识别失败", it)
                    binding.resultSummary.text = "识别失败：${it.message}"
                    binding.resultCard.isVisible = true
                    Diagnostics.lastRun = "识别失败：${it.message}"
                    toast("识别失败：${it.message}")
                }
        }
    }

    private fun setBusy(busy: Boolean) {
        binding.progress.isVisible = busy
        binding.btnRecognize.isEnabled = !busy && bitmap != null
        binding.btnPick.isEnabled = !busy
        binding.btnCamera.isEnabled = !busy
        if (busy) binding.resultSummary.text = "识别中…"
    }

    private fun showResult(result: OcrRunResult) {
        lastResult = result
        binding.resultCard.isVisible = true
        binding.layoutRow.isVisible = result.blocks.isNotEmpty()

        val backendLabel = if (result.backend == OcrPipeline.Backend.PPOCR) "PP-OCR" else "manga-ocr"
        if (result.blocks.isEmpty()) {
            arranged = emptyList()
            binding.resultList.removeAllViews()
            binding.resultSummary.text = "未识别到文字 · ${result.elapsedMs} ms · ${result.language.label}"
            binding.boxOverlay.clear()
            binding.btnCopy.isEnabled = false
            binding.btnExport.isEnabled = false
            Diagnostics.lastRun = "${imageName} · ${result.imageWidth}×${result.imageHeight} · 0 行 · ${result.elapsedMs} ms · $backendLabel · ${result.language.label}"
            LogCollector.w("MainActivity", "识别完成但 0 行（耗时 ${result.elapsedMs}ms）")
            return
        }
        binding.btnCopy.isEnabled = true
        binding.btnExport.isEnabled = true
        renderList()
        LogCollector.i(
            "MainActivity",
            "识别完成 ${result.blocks.size} 行，耗时 ${result.elapsedMs}ms"
        )
    }

    /**
     * 只重排、不重识别：同一批识别结果可以在「整句」和「逐列」之间来回切。
     */
    private fun renderList() {
        val result = lastResult ?: return
        val mode = OcrPreferences.layoutMode(this)
        if (binding.layoutToggle.checkedButtonId != mode.buttonId()) {
            binding.layoutToggle.check(mode.buttonId())
        }
        val texts = LayoutMerger.arrange(
            blocks = result.blocks,
            mode = mode,
            lang = result.language,
            verticalLeftToRight = OcrPreferences.isVerticalLeftToRight(this),
        )
        arranged = texts
        binding.resultList.removeAllViews()

        binding.resultSummary.text = if (mode == LayoutMode.BUBBLE) {
            "${texts.size} 段 · ${result.elapsedMs} ms · ${result.language.label}"
        } else {
            "${texts.size} 行 · ${result.elapsedMs} ms · ${result.language.label}"
        }

        val inflater = LayoutInflater.from(this)
        texts.forEachIndexed { index, item ->
            val row = ItemResultBinding.inflate(inflater, binding.resultList, false)
            row.index.text = "${index + 1}"
            row.text.text = item.text
            val score = if (item.score > 0f) "置信度 ${"%.2f".format(item.score)}" else null
            row.meta.text = when {
                mode == LayoutMode.BUBBLE && item.lines.size > 1 ->
                    "合并 ${item.lines.size} 条" + (score?.let { " · $it" } ?: "")
                else -> score ?: "—"
            }
            row.root.setOnClickListener {
                copyToClipboard(item.text)
                toast("已复制第 ${index + 1} ${if (mode == LayoutMode.BUBBLE) "段" else "行"}")
            }
            binding.resultList.addView(row.root)
        }

        // 覆盖框跟着当前排版走：整句模式下画的是合并后的气泡框
        binding.boxOverlay.setBoxes(
            result.imageWidth,
            result.imageHeight,
            texts.mapNotNull { it.quad },
        )

        val preview = texts.withIndex().take(5)
            .joinToString("\n") { "  [${it.index + 1}] ${it.value.text}" }
        Diagnostics.lastRun = buildString {
            appendLine("图片：$imageName · ${result.imageWidth}×${result.imageHeight} · ${result.blocks.size} 行 · ${result.elapsedMs} ms")
            appendLine("语言：${result.language.label}（${result.language.id}）")
            appendLine("排版：${mode.id}（${if (mode == LayoutMode.BUBBLE) "气泡合并" else "逐列"}）→ ${texts.size} 段")
            appendLine("det：${result.detLabel}")
            appendLine("rec：${result.recLabel}")
            appendLine("前 5 ${if (mode == LayoutMode.BUBBLE) "句" else "行"}：")
            append(preview)
        }
    }

    private fun clearResults() {
        lastResult = null
        arranged = emptyList()
        binding.resultList.removeAllViews()
        binding.layoutRow.isVisible = false
        binding.resultSummary.text = "尚未识别"
        binding.btnCopy.isEnabled = false
        binding.btnExport.isEnabled = false
        binding.resultCard.isVisible = false
    }

    private fun copyAll() {
        if (arranged.isEmpty()) return
        copyToClipboard(arranged.joinToString("\n") { it.text })
        toast("已复制 ${arranged.size} ${if (OcrPreferences.layoutMode(this) == LayoutMode.BUBBLE) "段" else "行"}")
    }

    private fun LayoutMode.buttonId(): Int =
        if (this == LayoutMode.BUBBLE) R.id.btnModeBubble else R.id.btnModeLines

    private fun copyToClipboard(text: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("ocr", text))
    }

    /** 导出跟随当前排版；整句模式额外附一份逐列原文，方便对照。 */
    private fun exportText(result: OcrRunResult): String = buildString {
        val mode = OcrPreferences.layoutMode(this@MainActivity)
        appendLine("# OCRary 识别结果")
        appendLine("# 图片：$imageName（${result.imageWidth}×${result.imageHeight}）")
        appendLine("# 模型：${result.detLabel}")
        appendLine("# 识别：${result.recLabel}")
        appendLine("# 语言：${result.language.label}")
        appendLine("# 排版：${if (mode == LayoutMode.BUBBLE) "整句（气泡合并）" else "逐列"}")
        appendLine("# 耗时：${result.elapsedMs} ms，${result.blocks.size} 行 → ${arranged.size} 段")
        appendLine()
        arranged.forEachIndexed { index, item ->
            val score = if (item.score > 0f) " (${"%.3f".format(item.score)})" else ""
            appendLine("[${index + 1}] ${item.text}$score")
        }
        if (mode == LayoutMode.BUBBLE && arranged.size != result.blocks.size) {
            appendLine()
            appendLine("# ---- 逐列原文 ----")
            result.blocks.forEachIndexed { index, block ->
                appendLine("(${index + 1}) ${block.text}")
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
