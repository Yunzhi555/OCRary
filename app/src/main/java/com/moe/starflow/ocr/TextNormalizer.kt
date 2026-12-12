package com.moe.starflow.ocr

import com.moe.starflow.ocr.model.OcrLanguage

/**
 * 按语言收尾的文本清理。
 *
 * PP-OCR 的 CTC 解码偶尔会在相邻汉字/假名之间吐出空格（训练数据里字符间本来就带空格），
 * 中文、日文里这属于噪声；英文里空格是语义的一部分，只做多余空格合并。
 */
object TextNormalizer {

    fun normalize(raw: String, lang: OcrLanguage): String {
        val text = raw.trim()
        if (text.isEmpty()) return text
        return when (lang) {
            OcrLanguage.JA, OcrLanguage.ZH -> stripCjkSpaces(text)
            OcrLanguage.EN -> tidyLatin(text)
            OcrLanguage.KO -> collapse(text)
            OcrLanguage.AUTO -> collapse(text)
        }
    }

    /** 去掉夹在日文/中文之间的空格，两侧是标点时也一并去掉。 */
    private fun stripCjkSpaces(text: String): String {
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val c = text[i]
            if (c == ' ' || c == '\u3000') {
                val prev = sb.lastOrNull()
                val next = text.getOrNull(i + 1)
                if (prev != null && next != null) {
                    val cjkPair = isCjk(prev) && isCjk(next)
                    val beforePunct = isCjk(prev) && next in CLOSING
                    val afterPunct = prev in OPENING && isCjk(next)
                    if (cjkPair || beforePunct || afterPunct) continue
                }
            }
            sb.append(c)
        }
        return collapse(sb.toString())
    }

    /** 英文：合并多余空格，清掉标点前的空格。 */
    private fun tidyLatin(text: String): String {
        var s = collapse(text)
        s = s.replace(Regex("\\s+([,.;:!?%)])"), "$1")
        return s
    }

    private fun collapse(text: String): String =
        text.replace(Regex("[ \\t]{2,}"), " ").trim()

    private fun isCjk(c: Char): Boolean = when (c.code) {
        in 0x3040..0x30FF -> true      // 假名
        in 0x3400..0x4DBF -> true      // 汉字扩展 A
        in 0x4E00..0x9FFF -> true      // 汉字
        in 0xF900..0xFAFF -> true      // 兼容汉字
        in 0xFF00..0xFF60 -> true      // 全角标点/字母
        in 0x3000..0x303F -> true      // 中文标点
        else -> false
    }

    private const val CLOSING = "、。，．！？）」』】〕｝〉》”’ー〜…"
    private const val OPENING = "（「『【〔｛〈《“‘"
}
