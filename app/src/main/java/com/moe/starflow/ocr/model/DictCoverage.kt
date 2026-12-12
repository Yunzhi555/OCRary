package com.moe.starflow.ocr.model

import java.io.File

/**
 * 一本字典能写出哪些字。
 *
 * PP-OCR 的 rec 只能输出字典里有的字符，所以「模型是不是真能认韩文」不用猜：
 * 数一下字典里有没有谚文就够了。这也让语言选择页可以提前告警，而不是等识别出一屏乱码。
 */
data class DictCoverage(
    val total: Int,
    val kana: Int,
    val hangul: Int,
    val han: Int,
    val latin: Int,
) {
    fun supports(lang: OcrLanguage): Boolean = when (lang) {
        OcrLanguage.AUTO -> true
        // 假名是日文的最小判据：只有汉字的字典认不出「は」「を」「っ」
        OcrLanguage.JA -> kana >= 40
        OcrLanguage.ZH -> han >= 800
        OcrLanguage.EN -> latin >= 26
        OcrLanguage.KO -> hangul >= 200
    }

    /** 「假名 180 · 汉字 15565 · 谚文 0 · 拉丁 52」 */
    fun summary(): String = "假名 $kana · 汉字 $han · 谚文 $hangul · 拉丁 $latin"

    /** 缺什么，给用户一句人话。 */
    fun shortfall(lang: OcrLanguage): String = when (lang) {
        OcrLanguage.JA -> if (kana == 0) "字典里没有假名" else "假名只有 $kana 个，覆盖不全"
        OcrLanguage.ZH -> if (han == 0) "字典里没有汉字" else "汉字只有 $han 个，覆盖不全"
        OcrLanguage.EN -> "字典里拉丁字母不足 26 个"
        OcrLanguage.KO -> if (hangul == 0) "字典里没有谚文" else "谚文只有 $hangul 个，覆盖不全"
        OcrLanguage.AUTO -> ""
    }

    companion object {
        val EMPTY = DictCoverage(0, 0, 0, 0, 0)
    }
}

/** 按文件路径 + 大小 + 修改时间缓存，换字典自动失效。 */
object DictInspector {

    private val cache = LinkedHashMap<String, DictCoverage>()

    fun of(file: File?): DictCoverage? {
        if (file == null || !file.isFile) return null
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        synchronized(cache) { cache[key]?.let { return it } }
        val coverage = runCatching { count(file) }.getOrNull() ?: return null
        synchronized(cache) {
            if (cache.size > 12) cache.clear()
            cache[key] = coverage
        }
        return coverage
    }

    private fun count(file: File): DictCoverage {
        var total = 0
        var kana = 0
        var hangul = 0
        var han = 0
        // 拉丁字母按「不同字母」统计，贴近「26 个字母齐不齐」的直觉
        val latinSeen = BooleanArray(26)
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { raw ->
                val line = raw.removeSuffix("\r").removePrefix("\uFEFF")
                if (line.isBlank()) return@forEach
                total++
                line.codePoints().forEach { cp ->
                    when {
                        cp in 0x3040..0x30FF -> kana++          // 平假名 + 片假名
                        cp in 0xAC00..0xD7A3 -> hangul++        // 谚文音节
                        cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF -> han++
                        cp in 0x0041..0x005A -> latinSeen[cp - 0x41] = true
                        cp in 0x0061..0x007A -> latinSeen[cp - 0x61] = true
                    }
                }
            }
        }
        return DictCoverage(total, kana, hangul, han, latinSeen.count { it })
    }
}
