package com.moe.starflow.ocr

import com.moe.starflow.ocr.model.DictInspector
import com.moe.starflow.ocr.model.ModelKind
import com.moe.starflow.ocr.model.ModelPack
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.ocr.model.OcrLanguage
import com.moe.starflow.ocr.model.RecResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * 语言 → 识别模型 的解析规则，以及按语言收尾的文本清理。
 *
 * ./gradlew :app:testDebugUnitTest --tests '*LanguageTest*'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanguageTest {

    private val packs: List<ModelPack> by lazy {
        ModelStore.overrideRoot = File(System.getProperty("ocr.models"))
        ModelStore.scan(RuntimeEnvironment.getApplication())[ModelKind.REC].orEmpty()
    }

    @Test
    fun packsLoaded() {
        assertTrue("应能读到测试模型包", packs.size >= 3)
    }

    @Test
    fun japaneseUsesV6ByDefault() {
        val r = RecResolver.resolve(packs, OcrLanguage.JA, savedId = null)
        assertTrue(r.matched)
        assertEquals("ppocrv6-small", r.pack?.id)
    }

    @Test
    fun koreanUsesKoreanPack() {
        val r = RecResolver.resolve(packs, OcrLanguage.KO, savedId = null)
        assertTrue(r.matched)
        assertEquals("ppocrv5-korean", r.pack?.id)
    }

    @Test
    fun englishUsesEnglishPack() {
        val r = RecResolver.resolve(packs, OcrLanguage.EN, savedId = null)
        assertTrue(r.matched)
        assertEquals("ppocrv5-en", r.pack?.id)
    }

    /** 没有标 ch 的模型包，但 v6 字典里有 1.5 万汉字 → 仍然可用。 */
    @Test
    fun chineseFallsBackToDictCoverage() {
        val r = RecResolver.resolve(packs, OcrLanguage.ZH, savedId = null)
        assertTrue(r.matched)
        assertTrue(r.note.contains("字典覆盖"))
        assertTrue(r.coverage!!.han > 1000)
    }

    /** 用户现场那种「单个未标注 onnx + 18708 行通用字典」：日语能用，韩语不能用。 */
    @Test
    fun unlabelledUniversalModelBlocksMissingLanguage() {
        val dir = File(System.getProperty("java.io.tmpdir"), "ocr-unlabelled-${System.nanoTime()}").apply { mkdirs() }
        File(dir, "inference.onnx").writeBytes(ByteArray(16))
        File(dir, "dict.txt").writeText(
            "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん\n" +
                "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽゃゅょっぁぃぅぇぉー\n" +
                "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン\n" +
                "日本語の漫画\nABC\n"
        )

        val pack = ModelPack.load(ModelKind.REC, dir)!!
        assertNull("未标注语言的包不应被猜成某种语言", OcrLanguage.fromPackLang(pack.lang))

        val ja = RecResolver.resolve(listOf(pack), OcrLanguage.JA, null)
        assertTrue(ja.matched)

        val ko = RecResolver.resolve(listOf(pack), OcrLanguage.KO, null)
        assertFalse("字典没有谚文，不该放行", ko.matched)
        assertTrue(ko.note, ko.note.contains("谚文"))
    }

    /** 复刻用户现场：det/rec 各一个未标注的 inference.onnx + 18708 行通用字典。 */
    @Test
    fun userDeviceLayout() {
        val ctx = RuntimeEnvironment.getApplication()
        val source = File(System.getProperty("ocr.models"))
        val root = File(System.getProperty("java.io.tmpdir"), "ocr-device-${System.nanoTime()}")
        File(root, "det").mkdirs()
        File(root, "rec").mkdirs()
        File(root, "det/inference.onnx").writeBytes(ByteArray(8))
        File(root, "rec/inference.onnx").writeBytes(ByteArray(8))
        File(source, "rec/ppocrv6-small/dict.txt").copyTo(File(root, "rec/ppocrv5_dict.txt"))

        val previous = ModelStore.overrideRoot
        try {
            ModelStore.overrideRoot = root
            OcrPipeline.setBackend(ctx, OcrPipeline.Backend.PPOCR)

            ModelStore.setLanguage(ctx, OcrLanguage.AUTO)
            assertTrue("自动模式应可用", OcrPipeline.readiness(ctx).first)

            ModelStore.setLanguage(ctx, OcrLanguage.JA)
            val ja = OcrPipeline.readiness(ctx)
            assertTrue(ja.second, ja.first)
            assertEquals("inference", ModelStore.rec(ctx, lang = OcrLanguage.JA).pack?.id)

            ModelStore.setLanguage(ctx, OcrLanguage.KO)
            assertFalse("通用字典没有谚文，韩语必须拦下", OcrPipeline.readiness(ctx).first)
        } finally {
            ModelStore.overrideRoot = previous
            ModelStore.setLanguage(ctx, OcrLanguage.AUTO)
        }
    }

    /** 语言选了字典里没有的文字时，readiness 要拦下来，而不是让识别输出乱码。 */
    @Test
    fun readinessBlocksUnsupportedLanguage() {
        val ctx = RuntimeEnvironment.getApplication()
        val root = File(System.getProperty("java.io.tmpdir"), "ocr-ready-${System.nanoTime()}")
        File(root, "det").mkdirs()
        File(root, "rec").mkdirs()
        File(root, "det/det.onnx").writeBytes(ByteArray(8))
        File(root, "rec/rec.onnx").writeBytes(ByteArray(8))
        File(root, "rec/dict.txt").writeText("あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん\n")

        val previous = ModelStore.overrideRoot
        try {
            ModelStore.overrideRoot = root
            OcrPipeline.setBackend(ctx, OcrPipeline.Backend.PPOCR)

            ModelStore.setLanguage(ctx, OcrLanguage.JA)
            assertTrue("日语应该放行", OcrPipeline.readiness(ctx).first)

            ModelStore.setLanguage(ctx, OcrLanguage.KO)
            val (ok, message) = OcrPipeline.readiness(ctx)
            assertFalse("韩语不该放行", ok)
            assertTrue(message, message.contains("认不了韩语"))
        } finally {
            ModelStore.overrideRoot = previous
            ModelStore.setLanguage(ctx, OcrLanguage.AUTO)
        }
    }

    @Test
    fun autoKeepsSavedChoice() {
        val r = RecResolver.resolve(packs, OcrLanguage.AUTO, savedId = "ppocrv5-en")
        assertEquals("ppocrv5-en", r.pack?.id)
        assertTrue(r.matched)
    }

    @Test
    fun sameLanguageKeepsUserChoice() {
        // v5-japan 与 v6 都标了 japan，用户显式选了 v5 就不该被换掉
        val r = RecResolver.resolve(packs, OcrLanguage.JA, savedId = "ppocrv5-japan")
        assertEquals("ppocrv5-japan", r.pack?.id)
    }

    @Test
    fun foreignSavedChoiceIsReplaced() {
        // 存的是英文模型，但语言选了韩语 → 必须换成韩文模型
        val r = RecResolver.resolve(packs, OcrLanguage.KO, savedId = "ppocrv5-en")
        assertEquals("ppocrv5-korean", r.pack?.id)
    }

    @Test
    fun coverageCounts() {
        val v6 = packs.first { it.id == "ppocrv6-small" }
        val cov = DictInspector.of(v6.dictFile)!!
        assertTrue("v6 字典应有假名", cov.kana > 0)
        assertTrue("v6 字典应有汉字", cov.han > 1000)
        assertTrue("v6 字典不含谚文", cov.hangul == 0)
        assertTrue(cov.supports(OcrLanguage.JA))
        assertFalse(cov.supports(OcrLanguage.KO))
    }

    /** 日志里必须能一眼看出：选了什么语言、实际用哪个模型、字典覆盖够不够。 */
    @Test
    fun diagnosticsCarryLanguage() {
        val ctx = RuntimeEnvironment.getApplication()
        ModelStore.overrideRoot = File(System.getProperty("ocr.models"))
        ModelStore.setLanguage(ctx, OcrLanguage.JA)
        val text = Diagnostics.build(ctx)
        println(text.substringAfter("---- 当前配置 ----").take(700))
        assertTrue(text.contains("识别语言：日语"))
        assertTrue(text.contains("字典覆盖"))
        ModelStore.setLanguage(ctx, OcrLanguage.AUTO)
    }

    @Test
    fun japaneseSpacesAreRemoved() {
        assertEquals("私は毎朝七時に起きます", TextNormalizer.normalize("私 は 毎 朝 七 時 に 起 き ま す", OcrLanguage.JA))
        assertEquals("「こんにちは」と言った", TextNormalizer.normalize("「 こんにちは 」 と 言 っ た", OcrLanguage.JA))
    }

    @Test
    fun englishKeepsWordSpaces() {
        assertEquals("Hello world, ok.", TextNormalizer.normalize("Hello  world ,  ok .", OcrLanguage.EN))
    }

    @Test
    fun koreanKeepsWordSpaces() {
        assertEquals("안녕하세요 세계", TextNormalizer.normalize("안녕하세요  세계", OcrLanguage.KO))
    }
}
