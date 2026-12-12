package com.moe.starflow.ocr

import android.graphics.BitmapFactory
import com.moe.starflow.ocr.model.ModelKind
import com.moe.starflow.ocr.model.ModelStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 真机外的端到端验证：用**同一份引擎代码 + 同一批 ONNX 模型**在 JVM 上跑识别。
 *
 * 不是另写一套 Python 复现：这里直接调用 PPOcrV6Engine / OcrPipeline。
 * 模型目录通过 ModelStore.overrideRoot 指向本机目录（只有测试会用）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RealOcrTest {

    // Gradle 会传绝对路径；直接用 IDE 跑时退回仓库根目录下的 models/ 与 test-images/
    private val modelsRoot = File(System.getProperty("ocr.models") ?: "../models")
    private val imagesRoot = File(System.getProperty("ocr.images") ?: "../test-images")

    @Test
    fun mangaPageVerticalJapanese() {
        run("manga_vertical.jpg", "ppocrv5-det", "ppocrv5-japan", "manga_vertical")
    }

    @Test
    fun mangaPageVerticalJapanese2x() {
        run("manga_vertical_2x.png", "ppocrv5-det", "ppocrv5-japan", "manga_vertical_2x")
    }

    @Test
    fun horizontalJapaneseSign() {
        run("jp_horizontal_crop.jpg", "ppocrv5-det", "ppocrv5-japan", "jp_horizontal")
    }

    @Test
    fun compareV6Small() {
        run("manga_vertical.jpg", "ppocrv6-small", "ppocrv6-small", "manga_v6")
        run("jp_horizontal_crop.jpg", "ppocrv6-small", "ppocrv6-small", "jp_horizontal_v6")
    }

    @Test
    fun koreanPack() {
        run("korean_text.png", "ppocrv5-det", "ppocrv5-korean", "korean_v5")
    }

    @Test
    fun clsFixesUpsideDown() {
        // 同一张倒置图：不开 cls → 认不出；开 cls → 识别正确
        ModelStore.select(org.robolectric.RuntimeEnvironment.getApplication(), ModelKind.CLS, null)
        run("korean_text_180.png", "ppocrv5-det", "ppocrv5-korean", "upside_down_no_cls")
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val cls = ModelStore.scan(ctx)[ModelKind.CLS].orEmpty().firstOrNull() ?: error("no cls pack")
        ModelStore.select(ctx, ModelKind.CLS, cls)
        run("korean_text_180.png", "ppocrv5-det", "ppocrv5-korean", "upside_down_with_cls")
        ModelStore.select(ctx, ModelKind.CLS, null)
    }

    @Test
    fun englishPack() {
        run("jp_horizontal_crop.jpg", "ppocrv5-det", "ppocrv5-en", "jp_horizontal_en")
    }

    /**
     * 真实识别 + 真实合并：确认「整句」不是只在手写坐标上成立。
     */
    @Test
    fun mergedParagraphsFromRealPage() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        ModelStore.overrideRoot = modelsRoot
        val packs = ModelStore.scan(context)
        val det = packs[ModelKind.DET].orEmpty().first { it.id == "ppocrv6-small" }
        val rec = packs[ModelKind.REC].orEmpty().first { it.id == "ppocrv6-small" }
        ModelStore.select(context, ModelKind.DET, det)
        ModelStore.select(context, ModelKind.REC, rec)
        ModelStore.setLanguage(context, com.moe.starflow.ocr.model.OcrLanguage.JA)

        val bitmap = BitmapFactory.decodeFile(File(imagesRoot, "manga_vertical.jpg").absolutePath)
        val result = runBlocking { OcrPipeline.run(context, bitmap) }
        val merged = com.moe.starflow.ocr.layout.LayoutMerger.arrange(
            result.blocks,
            com.moe.starflow.ocr.layout.LayoutMode.BUBBLE,
            com.moe.starflow.ocr.model.OcrLanguage.JA,
            false,
        )
        println("=== 原 ${result.blocks.size} 条 → 合并 ${merged.size} 段 ===")
        result.blocks.forEach { b ->
            val q = b.quad ?: return@forEach
            println("  RAW ${b.text}  [${q[0].toInt()},${q[1].toInt()}-${q[4].toInt()},${q[5].toInt()}]")
        }
        merged.forEachIndexed { i, t -> println("[${i + 1}] ${t.text}  <${t.lines.size}>") }

        assertTrue("合并后段数应明显少于行数", merged.size < result.blocks.size)
        assertTrue("整个页面至少要并出一段多列气泡", merged.any { it.lines.size >= 3 })
        assertTrue(merged.all { it.text.isNotBlank() })
    }

    /** 横排页：合并应当按段落走，而不是并成一大坨。 */
    @Test
    fun mergedParagraphsFromHorizontalPage() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        ModelStore.overrideRoot = modelsRoot
        val packs = ModelStore.scan(context)
        ModelStore.select(context, ModelKind.DET, packs[ModelKind.DET].orEmpty().first { it.id == "ppocrv6-small" })
        ModelStore.select(context, ModelKind.REC, packs[ModelKind.REC].orEmpty().first { it.id == "ppocrv6-small" })
        ModelStore.setLanguage(context, com.moe.starflow.ocr.model.OcrLanguage.JA)

        val bitmap = BitmapFactory.decodeFile(File(imagesRoot, "jp_horizontal.jpg").absolutePath)
        val result = runBlocking { OcrPipeline.run(context, bitmap) }
        val merged = com.moe.starflow.ocr.layout.LayoutMerger.arrange(
            result.blocks,
            com.moe.starflow.ocr.layout.LayoutMode.BUBBLE,
            com.moe.starflow.ocr.model.OcrLanguage.JA,
            false,
        )
        println("=== 横排 ${result.blocks.size} 条 → ${merged.size} 段 ===")
        result.blocks.forEach { b ->
            val q = b.quad ?: return@forEach
            println("  RAW ${b.text}  [${q[0].toInt()},${q[1].toInt()}-${q[4].toInt()},${q[5].toInt()}]")
        }
        merged.forEachIndexed { i, t -> println("[${i + 1}] ${t.text}  <${t.lines.size}>") }
        assertTrue(merged.isNotEmpty())
    }

    private fun run(imageName: String, detId: String, recId: String, tag: String) {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        ModelStore.overrideRoot = modelsRoot
        val packs = ModelStore.scan(context)
        println("=== 模型清单 ===")
        packs.forEach { (kind, list) -> println("$kind: " + list.joinToString { "${it.id}(${it.displayLang})" }) }

        val det = packs[ModelKind.DET].orEmpty().firstOrNull { it.id == detId } ?: error("no det $detId")
        val rec = packs[ModelKind.REC].orEmpty().firstOrNull { it.id == recId } ?: error("no rec $recId")
        ModelStore.select(context, ModelKind.DET, det)
        ModelStore.select(context, ModelKind.REC, rec)

        val image = File(imagesRoot, imageName)
        val bitmap = BitmapFactory.decodeFile(image.absolutePath) ?: error("decode failed: $image")
        println("=== 识别 $imageName (${bitmap.width}x${bitmap.height}) det=$detId rec=$recId ===")

        val detCheck = ModelStore.validate(det)
        val recCheck = ModelStore.validate(rec)
        println("det 自检: ${detCheck.ok} ${detCheck.message}")
        println("rec 自检: ${recCheck.ok} ${recCheck.message}")

        OcrPreferences.setTextScore(context, System.getProperty("ocr.score", "0.45").toFloat())
        val result = runBlocking { OcrPipeline.run(context, bitmap) }
        println("--- 结果 ${result.blocks.size} 行，${result.elapsedMs} ms ---")
        result.blocks.forEachIndexed { i, b ->
            println("[${i + 1}] ${b.text}  (${"%.3f".format(b.score)})")
        }
        assertTrue("应识别出至少一行文字", result.blocks.isNotEmpty())

        val out = File(System.getProperty("ocr.out", "build/ocr-results"))
        out.mkdirs()
        File(out, "$tag.txt").writeText(
            buildString {
                appendLine("image=$imageName ${bitmap.width}x${bitmap.height}")
                appendLine("det=${det.path}")
                appendLine("rec=${rec.path} dict=${rec.dictFile?.name}")
                appendLine("elapsed=${result.elapsedMs}ms blocks=${result.blocks.size}")
                result.blocks.forEachIndexed { i, b ->
                    appendLine("[${i + 1}] ${b.text} (${"%.3f".format(b.score)}) quad=${b.quad?.joinToString(",") { it.toInt().toString() }}")
                }
            }
        )
    }
}
