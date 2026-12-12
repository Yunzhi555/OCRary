package com.moe.starflow.ocr

import android.content.Context
import android.graphics.Bitmap
import com.moe.starflow.manga.engine.MangaOcrModelFiles
import com.moe.starflow.manga.engine.MangaOcrRecognizer
import com.moe.starflow.manga.engine.PPOcrV6Engine
import com.moe.starflow.ocr.model.ModelKind
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.ocr.model.OcrLanguage
import com.moe.starflow.utils.LogCollector

/** 一条识别结果：文字 + 置信度 + 四点多边形（原图坐标）。 */
data class OcrBlock(
    val text: String,
    val score: Float,
    val quad: FloatArray?,
) {
    val boxSummary: String
        get() = quad?.let {
            "(${it[0].toInt()},${it[1].toInt()}) - (${it[4].toInt()},${it[5].toInt()})"
        } ?: "无坐标"
}

/** 一次识别的完整结果。 */
data class OcrRunResult(
    val blocks: List<OcrBlock>,
    val elapsedMs: Long,
    val detLabel: String,
    val recLabel: String,
    val backend: OcrPipeline.Backend,
    val imageWidth: Int,
    val imageHeight: Int,
    val message: String? = null,
    /** 本次识别按哪个语言做的后处理。 */
    val language: OcrLanguage = OcrLanguage.AUTO,
)

/**
 * OCR 执行入口：只做「检测 → 方向矫正 → 识别」，不翻译、不擦除、不回填。
 *
 * 两个后端：
 *  - [Backend.PPOCR]：PP-OCR det + rec（默认，模型完全来自 models/det、models/rec）
 *  - [Backend.MANGA]：PP-OCR det 检测 + manga-ocr 漫画微调权重识别（模型放 models/mangaocr/）
 */
object OcrPipeline {

    enum class Backend { PPOCR, MANGA }

    private const val PREFS = "ocr_settings"
    private const val KEY_BACKEND = "backend"

    fun backend(context: Context): Backend {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BACKEND, Backend.PPOCR.name)
        return runCatching { Backend.valueOf(raw!!) }.getOrDefault(Backend.PPOCR)
    }

    fun setBackend(context: Context, backend: Backend) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_BACKEND, backend.name).apply()
    }

    fun isMangaOcrReady(context: Context): Boolean = MangaOcrModelFiles.isModelDownloaded(context)

    /** 模型是否齐备（det 必需；PP-OCR 后端还要求 rec + 字典，且字典要认得出所选语言）。 */
    fun readiness(context: Context): Pair<Boolean, String> {
        val det = ModelStore.selected(context, ModelKind.DET)
            ?: return false to "未找到检测模型：${ModelStore.kindDir(context, ModelKind.DET).absolutePath}"
        if (backend(context) == Backend.MANGA) {
            if (!isMangaOcrReady(context)) {
                return false to "未找到 manga-ocr 模型：${MangaOcrModelFiles.getModelDir(context).absolutePath}"
            }
            val lang = ModelStore.language(context)
            if (lang.isConcrete && lang != OcrLanguage.JA) {
                return false to "manga-ocr 只有日文权重，认不了${lang.label}；请在设置里改用 PP-OCR 后端"
            }
            return true to "det=${det.name} · rec=manga-ocr"
        }
        val resolution = ModelStore.rec(context)
        val rec = resolution.pack
            ?: return false to "未找到识别模型：${ModelStore.kindDir(context, ModelKind.REC).absolutePath}"
        if (rec.dictFile == null) return false to "识别模型缺少字典：${rec.dir.absolutePath}"
        if (!resolution.matched) {
            val lang = ModelStore.language(context)
            return false to "当前模型认不了${lang.label}：${resolution.note}。换一个模型，或把语言改回「自动」"
        }
        return true to "det=${det.name} · rec=${rec.name}"
    }

    /**
     * 在后台线程执行一次识别。会按当前选中的模型自动（重）加载会话。
     */
    suspend fun run(context: Context, bitmap: Bitmap): OcrRunResult {
        val ready = readiness(context)
        if (!ready.first) throw IllegalStateException(ready.second)
        val t0 = System.currentTimeMillis()
        return when (backend(context)) {
            Backend.MANGA -> runManga(context, bitmap, t0)
            Backend.PPOCR -> runPPOcr(context, bitmap, t0)
        }
    }

    private fun runPPOcr(context: Context, bitmap: Bitmap, t0: Long): OcrRunResult {
        PPOcrV6Engine.initialize(context)
        val lang = ModelStore.language(context)
        val result = PPOcrV6Engine.runOCR(
            context = context,
            bitmap = bitmap,
            useDet = true,
            mangaSizeFilter = null, // 纯 OCR：不启用漫画整页相对尺寸过滤
        )
        val blocks = result.texts.indices.mapNotNull { i ->
            val text = TextNormalizer.normalize(result.texts[i], lang)
            if (text.isEmpty()) null
            else OcrBlock(text, result.scores.getOrElse(i) { 0f }, result.boxes.getOrNull(i))
        }
        LogCollector.i("OcrPipeline", "PP-OCR 识别 ${blocks.size} 行，耗时 ${System.currentTimeMillis() - t0}ms · 语言=${lang.label}")
        return OcrRunResult(
            blocks = blocks,
            elapsedMs = System.currentTimeMillis() - t0,
            detLabel = PPOcrV6Engine.loadedDetModel,
            recLabel = PPOcrV6Engine.loadedRecModel,
            backend = Backend.PPOCR,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            language = lang,
        )
    }

    private suspend fun runManga(context: Context, bitmap: Bitmap, t0: Long): OcrRunResult {
        PPOcrV6Engine.initialize(context)
        val (boxes, crops) = PPOcrV6Engine.detAndCrop(context, bitmap)
        val texts = try {
            MangaOcrRecognizer.initialize(context, useAssets = false)
            MangaOcrRecognizer.recognizeBatch(crops)
        } finally {
            crops.forEach { if (!it.isRecycled) it.recycle() }
        }
        // manga-ocr 是日文漫画微调权重，按日文规则收尾
        val blocks = texts.mapIndexedNotNull { i, raw ->
            val text = TextNormalizer.normalize(raw, OcrLanguage.JA)
            if (text.isEmpty()) null else OcrBlock(text, 1f, boxes.getOrNull(i))
        }
        LogCollector.i("OcrPipeline", "manga-ocr 识别 ${blocks.size} 行，耗时 ${System.currentTimeMillis() - t0}ms")
        return OcrRunResult(
            blocks = blocks,
            elapsedMs = System.currentTimeMillis() - t0,
            detLabel = PPOcrV6Engine.loadedDetModel,
            recLabel = MangaOcrModelFiles.getModelDir(context).absolutePath,
            backend = Backend.MANGA,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            language = OcrLanguage.JA,
        )
    }
}
