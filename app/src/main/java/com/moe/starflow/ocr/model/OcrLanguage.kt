package com.moe.starflow.ocr.model

/**
 * 识别语言。
 *
 * 语言不和「设置开关」画等号：在 PP-OCR 里语言就是 **rec 模型 + 字典**，
 * 所以选了语言就要真的换到能认这种字的那个模型（见 [RecResolver]）。
 */
enum class OcrLanguage(
    val id: String,
    val label: String,
    val native: String,
    /** 卡片上的大字，纯装饰用。 */
    val glyph: String,
    val tagline: String,
    /** model.json 里 `lang` 可能写的值。 */
    val packLangs: List<String>,
) {
    AUTO(
        "auto", "自动", "跟随模型", "自",
        "不指定语言，直接用当前选中的识别模型",
        emptyList(),
    ),
    JA(
        "ja", "日语", "日本語", "あ",
        "漫画正文与竖排日文，字典必须含假名",
        listOf("japan", "ja", "jp"),
    ),
    ZH(
        "zh", "简体中文", "简体中文", "汉",
        "中英混排的说明、菜单、拟声词",
        listOf("ch", "zh", "cn"),
    ),
    EN(
        "en", "英语", "English", "A",
        "纯拉丁字母，建议用 en 专用字典",
        listOf("en"),
    ),
    KO(
        "ko", "韩语", "한국어", "가",
        "需要含谚文（가~힣）的 korean 字典",
        listOf("korean", "ko"),
    ),
    ;

    val isAuto: Boolean get() = this == AUTO
    val isConcrete: Boolean get() = this != AUTO

    companion object {
        fun fromId(id: String?): OcrLanguage = entries.firstOrNull { it.id == id } ?: AUTO

        /** 模型包声明的语言 → 枚举；`multi` / 空值 / 未知值返回 null（交给字典覆盖来判）。 */
        fun fromPackLang(lang: String?): OcrLanguage? {
            val key = lang?.trim()?.lowercase().orEmpty()
            if (key.isEmpty()) return null
            return entries.firstOrNull { it.isConcrete && key in it.packLangs }
        }
    }
}
