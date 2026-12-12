package com.moe.starflow.ocr.layout

import com.moe.starflow.ocr.OcrBlock
import com.moe.starflow.ocr.model.OcrLanguage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 结果排版方式。 */
enum class LayoutMode(val id: String) {
    /** 同一气泡的几列合成一句话（默认）。 */
    BUBBLE("bubble"),

    /** 检测到几条就列几条，保留原始分列。 */
    LINES("lines");

    companion object {
        fun from(id: String?): LayoutMode = entries.firstOrNull { it.id == id } ?: BUBBLE
    }
}

/**
 * 一段结果：可能是合并后的整句，也可能是单列。
 *
 * [lines] 保留参与合并的原始行，主界面点开能看到「这句话是哪几列拼的」。
 */
data class OcrText(
    val text: String,
    val lines: List<OcrBlock>,
    val quad: FloatArray?,
    val score: Float,
)

/**
 * 把 PP-OCR 的逐行结果重排成「气泡整句」。
 *
 * PP-OCR 的检测是**文本行级**的：竖排漫画里一列就是一个框，一个气泡会被切成 3～8 列。
 * 这个类做纯几何聚类，不改任何识别文本：
 *
 * 1. 按框的宽高比判断是竖排列还是横排行；
 * 2. 同类之间找「够近」的邻接对，按间距从小到大并查集合并；
 * 3. 每次合并都检查跨度上限，避免链式传递把整页并成一句；
 * 4. 组内按阅读顺序排序（竖排右→左，横排上→下），按语言决定连接符
 *    （日文/中文直接相接，英文/韩文补空格）。
 *
 * 所有阈值都相对于本页文字尺寸（中位列宽/行高）计算，因此大图小图同一套参数。
 */
object LayoutMerger {

    /** 竖排列的水平间距上限：相对较窄那列的宽度。 */
    private const val V_GAP_RATIO = 1.15f

    /** 竖排列的纵向重叠下限：相对较矮那列的高度。 */
    private const val V_OVERLAP_RATIO = 0.30f

    /** 横排行的垂直间距上限：相对中位行高。 */
    private const val H_GAP_RATIO = 0.55f

    /** 横排行的水平重叠下限：相对较窄那行。 */
    private const val H_OVERLAP_RATIO = 0.40f

    /** 单组最大的横向跨度（相对中位列宽），防止横向串到隔壁气泡。 */
    private const val V_SPAN_RATIO = 9.5f

    /** 两框重叠超过这个比例就认为是重复检测，不做合并。 */
    private const val OVERLAP_SKIP = 0.28f

    /** 单组最多的列数 / 行数。 */
    private const val V_MAX_LINES = 9
    private const val H_MAX_LINES = 14

    fun arrange(
        blocks: List<OcrBlock>,
        mode: LayoutMode,
        lang: OcrLanguage,
        verticalLeftToRight: Boolean,
    ): List<OcrText> {
        if (blocks.isEmpty()) return emptyList()
        val lines = blocks.map { Line(it) }
        val withQuad = lines.filter { it.valid }
        val noQuad = lines.filterNot { it.valid }

        val groups: List<Group> = if (mode == LayoutMode.LINES) {
            withQuad.map { Group(mutableListOf(it)) }
        } else {
            cluster(withQuad)
        }

        val ordered = groups.sortedWith(readingOrder(verticalLeftToRight))
        val result = ordered.map { group ->
            val sorted = group.lines.sortedWith(if (group.vertical) {
                columnOrder(verticalLeftToRight)
            } else {
                rowOrder()
            })
            OcrText(
                text = join(sorted, lang),
                lines = sorted.map { it.block },
                quad = group.quad(),
                score = sorted.map { it.block.score }.filter { it > 0f }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0f,
            )
        }.toMutableList()
        // 没有坐标的块无从判断位置，原样接在最后，不丢字
        noQuad.forEach { result.add(OcrText(it.block.text, listOf(it.block), null, it.block.score)) }
        return result
    }

    // ---------------------------------------------------------------- 聚类

    private fun cluster(lines: List<Line>): List<Group> {
        if (lines.isEmpty()) return emptyList()
        val medianW = lines.map { it.w }.sorted().let { it[it.size / 2] }.coerceAtLeast(1f)
        val medianH = lines.map { it.h }.sorted().let { it[it.size / 2] }.coerceAtLeast(1f)
        val vGapMax = medianW * V_GAP_RATIO
        val hGapMax = medianH * H_GAP_RATIO

        // 所有可合并的邻接对，按间距升序处理：先并最紧的，远的对在后面被跨度检查挡住
        data class Link(val a: Int, val b: Int, val gap: Float)

        val links = ArrayList<Link>()
        for (i in lines.indices) {
            for (j in i + 1 until lines.size) {
                val a = lines[i]
                val b = lines[j]
                if (a.vertical != b.vertical) continue
                val gap = if (a.vertical) horizontalGap(a, b) else verticalGap(a, b)
                if (a.vertical) {
                    if (gap > vGapMax) continue
                    val overlap = axisOverlap(a.t, a.b, b.t, b.b)
                    if (overlap < min(a.h, b.h) * V_OVERLAP_RATIO) continue
                    if (abs(a.cx - b.cx) > (a.w + b.w) * 0.85f) continue
                } else {
                    if (gap > hGapMax) continue
                    val overlap = axisOverlap(a.l, a.r, b.l, b.r)
                    if (overlap < min(a.w, b.w) * H_OVERLAP_RATIO) continue
                    // 高度差太大的是「标题被套在大框里」这类重叠框，不是同一段的两行
                    // 两框大面积重叠 = 同一处文字被重复检测（标题/艺术字常见），并起来只会重复
                    if (overlapRatio(a, b) > OVERLAP_SKIP) continue
                    if (max(a.h, b.h) > min(a.h, b.h) * 2.0f) continue
                    // 行心高度差太小说明本来就是同一行被切成了两段，左右并排不该当换行
                    if (abs(a.cy - b.cy) < max(a.h, b.h) * 0.5f) continue
                }
                links.add(Link(i, j, gap))
            }
        }
        links.sortBy { it.gap }

        val parent = IntArray(lines.size) { it }
        fun find(x: Int): Int {
            var i = x
            while (parent[i] != i) {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }

        val members = HashMap<Int, MutableList<Int>>()
        lines.indices.forEach { members[it] = mutableListOf(it) }

        for (link in links) {
            val ra = find(link.a)
            val rb = find(link.b)
            if (ra == rb) continue
            val merged = (members[ra] ?: continue) + (members[rb] ?: continue)
            val vertical = lines[link.a].vertical
            if (merged.size > if (vertical) V_MAX_LINES else H_MAX_LINES) continue
            if (!fitsSpan(merged, lines, vertical, medianW, medianH)) continue
            parent[rb] = ra
            members[ra] = merged.toMutableList()
            members.remove(rb)
        }

        return members.values.map { Group(it.map { i -> lines[i] }.toMutableList()) }
    }

    /** 合并后的外框不能太扁/太长，否则多半是串到隔壁气泡了。 */
    private fun fitsSpan(
        idx: List<Int>,
        lines: List<Line>,
        vertical: Boolean,
        medianW: Float,
        medianH: Float,
    ): Boolean {
        val l = idx.minOf { lines[it].l }
        val r = idx.maxOf { lines[it].r }
        val t = idx.minOf { lines[it].t }
        val b = idx.maxOf { lines[it].b }
        return if (vertical) {
            (r - l) <= medianW * V_SPAN_RATIO
        } else {
            (b - t) <= medianH * (H_MAX_LINES + 1)
        }
    }

    // ---------------------------------------------------------------- 排序

    private fun readingOrder(verticalLtr: Boolean): Comparator<Group> =
        Comparator { a, b ->
            // 先按行分组（同一水平带内），行内按横排/竖排的阅读方向
            val ha = a.quad()?.get(1) ?: 0f
            val hb = b.quad()?.get(1) ?: 0f
            val ha2 = a.quad()?.get(5) ?: 0f
            val hb2 = b.quad()?.get(5) ?: 0f
            val tol = max(ha2 - ha, hb2 - hb) * 0.60f
            if (abs(ha - hb) > tol) return@Comparator ha.compareTo(hb)
            val xa = a.quad()?.get(0) ?: 0f
            val xb = b.quad()?.get(0) ?: 0f
            if (verticalLtr) xa.compareTo(xb) else xb.compareTo(xa)
        }

    private fun columnOrder(ltr: Boolean): Comparator<Line> =
        if (ltr) compareBy({ it.l }, { it.t })
        else compareByDescending<Line> { it.r }.thenBy { it.t }

    private fun rowOrder(): Comparator<Line> = compareBy({ it.t }, { it.l })

    // ---------------------------------------------------------------- 文本

    private fun join(lines: List<Line>, lang: OcrLanguage): String {
        if (lines.size == 1) return lines[0].block.text
        val sep = when (lang) {
            OcrLanguage.EN, OcrLanguage.KO -> " "
            else -> ""
        }
        val sb = StringBuilder()
        lines.forEach { line ->
            val text = line.block.text.trim()
            if (text.isEmpty()) return@forEach
            if (sb.isNotEmpty()) sb.append(sep)
            sb.append(text)
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- 几何

    private fun horizontalGap(a: Line, b: Line): Float =
        if (a.r < b.l) b.l - a.r else if (b.r < a.l) a.l - b.r else 0f

    private fun verticalGap(a: Line, b: Line): Float =
        if (a.b < b.t) b.t - a.b else if (b.b < a.t) a.t - b.b else 0f

    private fun axisOverlap(a1: Float, a2: Float, b1: Float, b2: Float): Float =
        max(0f, min(a2, b2) - max(a1, b1))

    /** 交集面积 / 较小的那个框，避免「大框套小框」被当成两行。 */
    private fun overlapRatio(a: Line, b: Line): Float {
        val w = axisOverlap(a.l, a.r, b.l, b.r)
        val h = axisOverlap(a.t, a.b, b.t, b.b)
        if (w <= 0f || h <= 0f) return 0f
        val minArea = min(a.w * a.h, b.w * b.h)
        return if (minArea <= 0f) 0f else (w * h) / minArea
    }

    private class Group(val lines: MutableList<Line>) {
        val vertical: Boolean get() = lines.count { it.vertical } * 2 >= lines.size

        fun quad(): FloatArray? {
            if (lines.isEmpty()) return null
            val l = lines.minOf { it.l }
            val t = lines.minOf { it.t }
            val r = lines.maxOf { it.r }
            val b = lines.maxOf { it.b }
            return floatArrayOf(l, t, r, t, r, b, l, b)
        }
    }

    private class Line(block: OcrBlock) {
        val block: OcrBlock = block
        private val p: FloatArray? = block.quad

        val valid: Boolean get() = p != null && p.size >= 8
        val l: Float = p?.let { min(min(it[0], it[2]), min(it[4], it[6])) } ?: 0f
        val r: Float = p?.let { max(max(it[0], it[2]), max(it[4], it[6])) } ?: 0f
        val t: Float = p?.let { min(min(it[1], it[3]), min(it[5], it[7])) } ?: 0f
        val b: Float = p?.let { max(max(it[1], it[3]), max(it[5], it[7])) } ?: 0f
        val w: Float get() = r - l
        val h: Float get() = b - t
        val cx: Float get() = (l + r) / 2f
        val cy: Float get() = (t + b) / 2f

        /** 高明显大于宽 → 竖排列（日漫气泡里的一列）。 */
        val vertical: Boolean get() = h >= w * 1.15f
    }
}
