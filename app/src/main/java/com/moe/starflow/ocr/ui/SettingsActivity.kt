package com.moe.starflow.ocr.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.moe.starflow.R
import com.moe.starflow.databinding.ActivitySettingsBinding
import com.moe.starflow.databinding.ItemCurrentBinding
import com.moe.starflow.databinding.ItemModelPackBinding
import com.moe.starflow.ocr.OcrPipeline
import com.moe.starflow.ocr.OcrPreferences
import com.moe.starflow.ocr.model.ModelKind
import com.moe.starflow.ocr.model.ModelPack
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.ocr.layout.LayoutMode
import com.moe.starflow.ocr.model.OcrLanguage
import com.moe.starflow.ocr.model.Validation
import com.moe.starflow.utils.LogCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 模型与设置：
 *  - 模型目录（APK 内不带模型）
 *  - 每类模型（det/rec/cls）的全部候选，点选即生效
 *  - 当前模型：名称 / 路径 / 语言 / 加载状态 / 版本或备注
 *  - 识别选项：阅读顺序、置信度门限、后端
 *  - 运行日志入口（可复制 / 导出 / 分享）
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val inflater by lazy { LayoutInflater.from(this) }
    private var packs: Map<ModelKind, List<ModelPack>> = emptyMap()

    /** 正在自检的模型（signature），用于在界面上显示「自检中…」。 */
    private val validating = mutableSetOf<String>()

    private val pickModelFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        askKindThenImport(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        UiKit.applyInsets(this, binding.root, binding.toolbar)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.modelRootPath.text = ModelStore.modelsRoot(this).absolutePath
        binding.modelRootPath.setOnClickListener {
            copy(ModelStore.modelsRoot(this).absolutePath, "已复制模型目录路径")
        }

        binding.btnRescan.setOnClickListener {
            ModelStore.clearValidation()
            reload()
            val total = packs.values.sumOf { it.size }
            LogCollector.i("Settings", "重新扫描：$total 个模型包")
            toast("已重新扫描，共 $total 个模型包")
        }
        binding.btnImport.setOnClickListener { pickModelFiles.launch(arrayOf("*/*")) }
        binding.btnLog.setOnClickListener { startActivity(Intent(this, LogActivity::class.java)) }
        binding.rowLanguage.setOnClickListener {
            startActivity(Intent(this, LanguageActivity::class.java))
        }

        binding.switchAutoRotate.isChecked = OcrPreferences.isAutoRotateVertical(this)
        binding.switchAutoRotate.setOnCheckedChangeListener { _, checked ->
            OcrPreferences.setAutoRotateVertical(this, checked)
        }

        binding.switchVerticalLr.isChecked = OcrPreferences.isVerticalLeftToRight(this)
        binding.switchVerticalLr.setOnCheckedChangeListener { _, checked ->
            OcrPreferences.setVerticalLeftToRight(this, checked)
        }

        binding.layoutGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.btnLayoutBubble) LayoutMode.BUBBLE else LayoutMode.LINES
            if (OcrPreferences.layoutMode(this) != mode) {
                OcrPreferences.setLayoutMode(this, mode)
                LogCollector.i("Settings", "结果排版：${mode.id}")
            }
            updateLayoutHint()
        }

        binding.sliderScore.value = OcrPreferences.textScore(this)
        binding.sliderScore.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                OcrPreferences.setTextScore(this, value)
                updateScoreLabel()
            }
        }
        updateScoreLabel()

        val backend = OcrPipeline.backend(this)
        binding.backendPpocr.isChecked = backend == OcrPipeline.Backend.PPOCR
        binding.backendManga.isChecked = backend == OcrPipeline.Backend.MANGA
        binding.backendGroup.setOnCheckedChangeListener { _, id ->
            OcrPipeline.setBackend(
                this,
                if (id == binding.backendManga.id) OcrPipeline.Backend.MANGA else OcrPipeline.Backend.PPOCR
            )
            LogCollector.i("Settings", "切换识别后端：${OcrPipeline.backend(this)}")
            updateBackendHint()
            renderCurrent()
        }
        updateBackendHint()
    }

    /** 每次回到本页都重扫目录：用户在外面用 adb 推了新模型，回来就能看见。 */
    override fun onResume() {
        super.onResume()
        reload()
        updateBackendHint()
        renderLayoutMode()
    }

    private fun updateScoreLabel() {
        binding.textScoreLabel.text = "置信度门限：${"%.2f".format(OcrPreferences.textScore(this))}（低于此值的结果被丢弃）"
    }

    private fun updateBackendHint() {
        binding.backendHint.text = if (OcrPipeline.isMangaOcrReady(this)) {
            "漫画微调权重已就位：${com.moe.starflow.manga.engine.MangaOcrModelFiles.getModelDir(this).absolutePath}"
        } else {
            "manga-ocr 需要 encoder_model.onnx / decoder_model.onnx / vocab.txt，放在 " +
                com.moe.starflow.manga.engine.MangaOcrModelFiles.getModelDir(this).absolutePath
        }
    }

    private fun reload() {
        packs = ModelStore.scan(this)
        buildSections()
        renderCurrent()
        renderLanguage()
        autoValidateSelected()
    }

    /** 识别语言：一行说清「选了什么语言、实际会用哪个模型」。 */
    private fun renderLayoutMode() {
        val mode = OcrPreferences.layoutMode(this)
        val id = if (mode == LayoutMode.BUBBLE) R.id.btnLayoutBubble else R.id.btnLayoutLines
        if (binding.layoutGroup.checkedButtonId != id) binding.layoutGroup.check(id)
        updateLayoutHint()
    }

    private fun updateLayoutHint() {
        binding.layoutHint.text = if (OcrPreferences.layoutMode(this) == LayoutMode.BUBBLE) {
            getString(R.string.layout_bubble_desc)
        } else {
            getString(R.string.layout_lines_desc)
        }
    }

    private fun renderLanguage() {
        val lang = ModelStore.language(this)
        val resolution = ModelStore.rec(this, lang = lang)
        binding.langValue.text = if (lang.isAuto) "自动" else lang.label
        binding.langHint.text = buildString {
            val pack = resolution.pack
            if (pack == null) {
                append("还没有识别模型")
            } else if (resolution.matched) {
                append("实际使用 ${pack.name} · ${resolution.note}")
            } else {
                append("⚠ ${resolution.note}")
            }
        }
        binding.langHint.setTextColor(
            if (resolution.matched) {
                MaterialColors.getColor(binding.langHint, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
            } else {
                MaterialColors.getColor(binding.langHint, com.google.android.material.R.attr.colorError, 0)
            }
        )
    }

    /** 选中但还没自检过的模型，进入页面就自动验一次（会真实建 ONNX 会话）。 */
    private fun autoValidateSelected() {
        ModelKind.entries.forEach { kind ->
            val pack = ModelStore.selected(this, kind) ?: return@forEach
            if (ModelStore.validationOf(pack) != null) return@forEach
            validating.add(pack.signature())
            renderCurrent()
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { ModelStore.validate(pack) }
                validating.remove(pack.signature())
                buildSections()
                renderCurrent()
            }
        }
    }

    private fun buildSections() {
        binding.modelSections.removeAllViews()
        ModelKind.entries.forEach { kind ->
            val list = packs[kind].orEmpty()
            val label = android.widget.TextView(this).apply {
                text = "${kind.label}　·　${list.size} 个"
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0))
                setPadding(dp(2), dp(12), 0, dp(2))
            }
            binding.modelSections.addView(label)

            if (list.isEmpty()) {
                binding.modelSections.addView(
                    hintText("还没有模型。把 .onnx（识别模型再加 .txt 字典）放进：\n" +
                        ModelStore.kindDir(this, kind).absolutePath)
                )
            } else {
                val selected = ModelStore.selected(this, kind, list)
                list.forEach { pack -> binding.modelSections.addView(buildRow(kind, pack, selected)) }
            }
            if (kind == ModelKind.CLS) {
                binding.modelSections.addView(noneRow())
            }
        }
    }

    private fun buildRow(kind: ModelKind, pack: ModelPack, selected: ModelPack?): LinearLayout {
        val row = ItemModelPackBinding.inflate(inflater, binding.modelSections, false)
        val isSelected = kind != ModelKind.CLS && selected?.id == pack.id
        row.radio.isChecked = isSelected
        row.radio.text = pack.name
        row.meta.text = buildString {
            append(pack.displayLang)
            append(" · ")
            append(pack.version.ifBlank { "未标注版本" })
            append(" · ${sizeText(pack.sizeBytes)}")
            if (pack.kind == ModelKind.REC) {
                append(if (pack.dictFile != null) " · 字典 ${pack.dictFile.name}" else " · ⚠ 缺字典")
            }
        }
        row.note.text = pack.note
        row.note.visibility = if (pack.note.isBlank()) View.GONE else View.VISIBLE
        row.path.text = pack.path
        row.path.visibility = if (isSelected) View.VISIBLE else View.GONE

        val cached = ModelStore.validationOf(pack)
        if (pack.signature() in validating) {
            row.status.text = "自检中…"
            row.status.setTextColor(
                MaterialColors.getColor(row.status, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
            )
        } else {
            applyStatus(row, cached)
        }

        row.root.setOnClickListener {
            ModelStore.select(this, kind, pack)
            // 手动选了某种语言的模型，就把「识别语言」跟着对齐，避免两处设置打架
            if (kind == ModelKind.REC) {
                OcrLanguage.fromPackLang(pack.lang)?.let { modelLang ->
                    if (modelLang != ModelStore.language(this)) {
                        ModelStore.setLanguage(this, modelLang)
                        toast("识别语言同步为${modelLang.label}")
                    }
                }
            }
            LogCollector.i("Settings", "选择 ${kind.dirName}：${pack.name} · ${pack.path}")
            buildSections()
            renderCurrent()
            renderLanguage()
            validate(pack, row)
        }
        row.radio.setOnClickListener { row.root.performClick() }
        return row.root
    }

    private fun noneRow(): LinearLayout {
        val row = ItemModelPackBinding.inflate(inflater, binding.modelSections, false)
        row.radio.isChecked = ModelStore.selected(this, ModelKind.CLS) == null
        row.radio.text = "不使用方向分类（默认）"
        row.meta.text = "det + rec 本身已含竖排 −90° 转正；cls 只负责判断文字行是否 180° 颠倒"
        row.note.visibility = View.GONE
        row.path.visibility = View.GONE
        row.status.visibility = View.GONE
        row.root.setOnClickListener {
            ModelStore.select(this, ModelKind.CLS, null)
            buildSections()
            renderCurrent()
        }
        return row.root
    }

    private fun validate(pack: ModelPack, row: ItemModelPackBinding) {
        row.status.text = "自检中…"
        row.status.setTextColor(MaterialColors.getColor(row.status, com.google.android.material.R.attr.colorOnSurfaceVariant, 0))
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { ModelStore.validate(pack) }
            applyStatus(row, result)
            renderCurrent()
        }
    }

    /** 加载状态：成功绿/主色，失败红，未自检灰。 */
    private fun applyStatus(row: ItemModelPackBinding, result: Validation?) {
        row.status.text = when {
            result == null -> "未自检"
            result.ok -> "✓ 加载成功" + if (result.message.isNotBlank()) " · ${result.message}" else ""
            else -> "✗ ${result.message}"
        }
        row.status.setTextColor(statusColor(result?.ok))
    }

    /** 当前使用：后端 + det/rec/cls 三行，选中项显示路径与加载状态。 */
    private fun renderCurrent() {
        binding.currentRows.removeAllViews()

        val backend = OcrPipeline.backend(this)
        val backendRow = ItemCurrentBinding.inflate(inflater, binding.currentRows, false)
        backendRow.badge.text = "后端"
        backendRow.title.text = if (backend == OcrPipeline.Backend.PPOCR) "PP-OCR（det + rec）" else "manga-ocr（漫画微调权重）"
        backendRow.status.text = ""
        backendRow.meta.text = "模型全部来自外部目录，换文件不需要重装 APP"
        backendRow.path.visibility = View.GONE
        binding.currentRows.addView(backendRow.root)

        ModelKind.entries.forEach { kind ->
            val pack = ModelStore.selected(this, kind)
            val row = ItemCurrentBinding.inflate(inflater, binding.currentRows, false)
            row.badge.text = kind.dirName

            if (pack == null) {
                row.title.text = if (kind == ModelKind.CLS) "不使用（可选）" else "未选择"
                row.status.text = if (kind == ModelKind.CLS) "" else "缺失"
                row.status.setTextColor(MaterialColors.getColor(row.status, com.google.android.material.R.attr.colorError, 0))
                row.meta.text = if (kind == ModelKind.CLS) {
                    "方向分类不是必需项，不影响识别"
                } else {
                    "把模型放进 ${ModelStore.kindDir(this, kind).absolutePath}"
                }
                row.path.visibility = View.GONE
            } else {
                row.title.text = pack.name
                val v = ModelStore.validationOf(pack)
                val pending = pack.signature() in validating
                row.status.text = when {
                    pending -> "自检中…"
                    v == null -> "未自检"
                    v.ok -> "✓ 已加载"
                    else -> "✗ 加载失败"
                }
                row.status.setTextColor(statusColor(if (pending) null else v?.ok))
                row.meta.text = buildString {
                    append("语言 ${pack.displayLang} · 版本 ${pack.version.ifBlank { "未标注" }} · ${sizeText(pack.sizeBytes)}")
                    if (pack.note.isNotBlank()) append(" · ${pack.note}")
                    if (v != null && !v.ok) append("\n${v.message}")
                }
                row.path.text = pack.path
                row.path.visibility = View.VISIBLE
                row.path.setOnClickListener { copy(pack.path, "已复制模型路径") }
            }
            binding.currentRows.addView(row.root)
        }
    }

    private fun askKindThenImport(uris: List<Uri>) {
        val labels = arrayOf("检测模型 det", "识别模型 rec（需要同时选字典 .txt）", "方向分类 cls")
        AlertDialog.Builder(this)
            .setTitle("导入为哪类模型？")
            .setItems(labels) { _, which ->
                val kind = ModelKind.entries[which]
                lifecycleScope.launch {
                    val dir = withContext(Dispatchers.IO) { copyIn(uris, kind) }
                    reload()
                    if (dir != null) {
                        val pack = ModelStore.scan(this@SettingsActivity)[kind].orEmpty().firstOrNull { it.dir == dir }
                        if (pack != null) {
                            ModelStore.select(this@SettingsActivity, kind, pack)
                            LogCollector.i("Settings", "导入并选中 ${kind.dirName}：${pack.path}")
                            reload()
                        }
                        toast("已导入到 ${dir.absolutePath}")
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun copyIn(uris: List<Uri>, kind: ModelKind): File? {
        val files = mutableListOf<File>()

        val tmp = File(cacheDir, "import").apply { mkdirs() }
        uris.forEach { uri ->
            val name = queryName(uri) ?: "model_${System.currentTimeMillis()}"
            val target = File(tmp, name)
            runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }.onSuccess { if (target.length() > 0) files.add(target) }
        }
        if (files.isEmpty()) {
            toast("没有可导入的文件")
            return null
        }
        return ModelStore.importPack(this, kind, files, files.first().nameWithoutExtension)
    }

    private fun queryName(uri: Uri): String? {
        return contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        } ?: uri.lastPathSegment
    }

    private fun hintText(text: String) = android.widget.TextView(this).apply {
        this.text = text
        textSize = 11f
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0))
        setPadding(dp(2), dp(2), dp(2), dp(6))
    }

    /** 加载状态配色：成功绿 / 失败红 / 未知灰。 */
    private fun statusColor(ok: Boolean?): Int = when (ok) {
        true -> androidx.core.content.ContextCompat.getColor(this, com.moe.starflow.R.color.status_ok)
        false -> MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorError, 0)
        null -> MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
    }

    private fun sizeText(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun copy(text: String, message: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("models", text))
        toast(message)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
