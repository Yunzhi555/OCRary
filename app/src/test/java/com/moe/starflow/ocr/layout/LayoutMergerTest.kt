package com.moe.starflow.ocr.layout

import com.moe.starflow.ocr.OcrBlock
import com.moe.starflow.ocr.model.OcrLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 合并逻辑不依赖 Android / ONNX，用真实识别出的坐标做纯 JVM 校验。
 *
 * 坐标取自 `test-results/manga_v6.txt`（manga_vertical.jpg，540×720），
 * 也就是 PP-OCRv6 small 在这张漫画页上真实吐出来的 16 个框。
 */
class LayoutMergerTest {

    private fun block(text: String, l: Int, t: Int, r: Int, b: Int, score: Float = 0.95f) =
        OcrBlock(text, score, floatArrayOf(l.toFloat(), t.toFloat(), r.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), l.toFloat(), b.toFloat()))

    /** 一列一条：数量必须等于检测框数量，且顺序按阅读顺序排好。 */
    @Test
    fun linesModeKeepsEveryColumn() {
        val blocks = mangaBlocks()
        val result = LayoutMerger.arrange(blocks, LayoutMode.LINES, OcrLanguage.JA, false)
        assertEquals("逐列模式不能丢行", blocks.size, result.size)
        assertTrue(result.all { it.lines.size == 1 })
        assertTrue("每行文本原样保留", result.any { it.text == "みんな知ってるけど" })
    }

    /** 合并模式：4 个气泡 + 2 个单列气泡 + 3 个横向标题块。 */
    @Test
    fun bubbleModeMergesColumnsOfSameBubble() {
        val result = LayoutMerger.arrange(mangaBlocks(), LayoutMode.BUBBLE, OcrLanguage.JA, false)
        val texts = result.map { it.text }
        println("=== 合并结果 ===")
        texts.forEachIndexed { i, t -> println("[${i + 1}] $t  <${result[i].lines.size} 列>") }

        val topRight = texts.firstOrNull { it.startsWith("みんな知ってるけど") }
        assertEquals(
            "右上气泡应合成一句",
            "みんな知ってるけど名前は知らないものってよくあるじゃない",
            topRight,
        )

        val bottom = texts.firstOrNull { it.startsWith("あれって") }
        assertEquals(
            "右下气泡应合成一句（右→左）",
            "あれって船を港に係留する柱みたいなものでしよ？だから係船柱",
            bottom,
        )

        assertTrue("中间气泡是独立的，不能被并到右上", texts.contains("街に生えてる彼のキノコ"))
        assertTrue(texts.contains("あれ？"))
        assertTrue(texts.contains("係船柱！"))
    }

    /** 竖排读左→右（部分横排装订/中文漫画）时，列顺序要反过来。 */
    @Test
    fun verticalLeftToRightReversesColumns() {
        val blocks = mangaBlocks()
        val ltr = LayoutMerger.arrange(blocks, LayoutMode.BUBBLE, OcrLanguage.JA, true).map { it.text }
        assertTrue("左→右时列顺序应整体反转", ltr.contains("じゃないものってよくある名前は知らないみんな知ってるけど"))
    }

    /** 横排英文：同段的行用空格接，段间距大的不接。 */
    @Test
    fun englishParagraphsJoinWithSpace() {
        val blocks = listOf(
            block("The quick brown fox", 40, 40, 400, 64),
            block("jumps over the lazy dog", 40, 70, 420, 94),
            block("A separate heading", 40, 200, 300, 226),
        )
        val result = LayoutMerger.arrange(blocks, LayoutMode.BUBBLE, OcrLanguage.EN, false)
        assertEquals(2, result.size)
        assertEquals("The quick brown fox jumps over the lazy dog", result[0].text)
        assertEquals("A separate heading", result[1].text)
    }

    /** 日文横排不要空格，且标点后不该出现多余空档。 */
    @Test
    fun japaneseParagraphsJoinWithoutSpace() {
        val blocks = listOf(
            block("私は毎朝七時に起きて、", 40, 40, 420, 70),
            block("コーヒーを飲みます。", 40, 82, 380, 112),
        )
        val result = LayoutMerger.arrange(blocks, LayoutMode.BUBBLE, OcrLanguage.JA, false)
        assertEquals(1, result.size)
        assertEquals("私は毎朝七時に起きて、コーヒーを飲みます。", result[0].text)
    }

    /** 同一行被切成左右两段时不能当换行合并（否则语序会乱）。 */
    @Test
    fun sideBySideFragmentsAreNotMerged() {
        val blocks = listOf(
            block("左半分", 40, 100, 200, 130),
            block("右半分", 210, 102, 380, 132),
        )
        val result = LayoutMerger.arrange(blocks, LayoutMode.BUBBLE, OcrLanguage.JA, false)
        assertEquals(2, result.size)
    }

    /** 没有坐标的结果（老日志/手工构造）不能因为排版而丢失。 */
    @Test
    fun blocksWithoutQuadSurvive() {
        val blocks = listOf(OcrBlock("无坐标的一行", 0.5f, null))
        val result = LayoutMerger.arrange(blocks, LayoutMode.BUBBLE, OcrLanguage.JA, false)
        assertEquals(1, result.size)
        assertEquals("无坐标的一行", result[0].text)
    }

    private fun mangaBlocks(): List<OcrBlock> = listOf(
        block("みんな知ってるけど", 472, 161, 492, 264, 0.988f),
        block("あれって", 468, 458, 489, 515, 1.000f),
        block("名前は知らない", 459, 161, 480, 243, 0.999f),
        block("船を港に係留する", 454, 457, 474, 562, 0.998f),
        block("ものってよくある", 446, 161, 466, 254, 0.996f),
        block("柱みたいな", 438, 457, 459, 528, 0.955f),
        block("じゃない", 433, 162, 454, 212, 0.897f),
        block("ものでしよ？", 424, 457, 445, 538, 0.952f),
        block("だから係船柱", 408, 456, 432, 539, 0.948f),
        block("街に生えてる", 380, 160, 400, 228, 0.894f),
        block("彼のキノコ", 365, 158, 390, 221, 0.922f),
        block("あれ？", 254, 497, 278, 546, 0.884f),
        block("係船柱！", 57, 166, 94, 248, 0.985f),
        block("いはいけ！", 133, 39, 274, 70, 0.505f),
        block("百科事典娘", 127, 57, 419, 146, 0.997f),
        block("描いた人ノカスガ", 252, 134, 409, 163, 0.899f),
    )
}
