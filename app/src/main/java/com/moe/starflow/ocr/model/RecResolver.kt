package com.moe.starflow.ocr.model

/** 语言 + 模型库 → 这次到底用哪个 rec 模型。 */
data class RecResolution(
    val pack: ModelPack?,
    /** 当前模型是否真的能认所选语言；false 时 [note] 说明缺什么。 */
    val matched: Boolean,
    val note: String,
    val coverage: DictCoverage? = null,
) {
    val missing: Boolean get() = pack == null
}

/**
 * 识别模型解析：**语言优先，其次才是手动选中的模型**。
 *
 * 判定优先级：
 *  1. `model.json` 的 `lang` 命中（例如日语 → 标了 japan 的包）——最可信
 *  2. 字典里有这种文字（假名 / 谚文 / 汉字 / 拉丁）——通用大字典也能认日文
 *  3. 都不满足：退回原模型，但标记 [RecResolution.matched] = false，界面据此拦下识别
 *
 * 语言为「自动」时不做任何干预，保持原来的「用户选哪个用哪个」。
 */
object RecResolver {

    fun resolve(packs: List<ModelPack>, lang: OcrLanguage, savedId: String?): RecResolution {
        if (packs.isEmpty()) return RecResolution(null, false, "还没有识别模型")
        val saved = packs.firstOrNull { it.id == savedId }
        if (lang.isAuto) {
            val pick = saved ?: defaultOf(packs)
            return RecResolution(pick, true, "跟随手动选择的模型", DictInspector.of(pick?.dictFile))
        }

        val declared = packs.filter { OcrLanguage.fromPackLang(it.lang) == lang }
        val byDict = packs.filter {
            OcrLanguage.fromPackLang(it.lang) != lang &&
                DictInspector.of(it.dictFile)?.supports(lang) == true
        }

        val pick = when {
            saved != null && declared.any { it.id == saved.id } -> saved
            declared.isNotEmpty() -> declared.maxByOrNull { rank(it, lang) }
            saved != null && byDict.any { it.id == saved.id } -> saved
            byDict.isNotEmpty() -> byDict.maxByOrNull { rank(it, lang) }
            else -> null
        }

        if (pick != null) {
            val exact = declared.any { it.id == pick.id }
            return RecResolution(
                pack = pick,
                matched = true,
                note = if (exact) "模型已标注为${lang.label}" else "字典覆盖${lang.label}（模型未标注语言）",
                coverage = DictInspector.of(pick.dictFile),
            )
        }

        val fallback = saved ?: defaultOf(packs)
        val coverage = DictInspector.of(fallback?.dictFile)
        val why = coverage?.shortfall(lang) ?: "字典不可读"
        return RecResolution(
            pack = fallback,
            matched = false,
            note = "$why，认不了${lang.label}",
            coverage = coverage,
        )
    }

    /** 同语言多个候选时的排序：v6 优先，其次字典越全越好。 */
    private fun rank(pack: ModelPack, lang: OcrLanguage): Int {
        val family = when {
            pack.id.contains("v6", true) -> 30
            pack.id.contains("v5", true) -> 20
            else -> 10
        }
        val cov = DictInspector.of(pack.dictFile)
        val coverageScore = if (cov == null) 0 else when (lang) {
            OcrLanguage.JA -> cov.kana.coerceAtMost(500) / 5
            OcrLanguage.ZH -> cov.han.coerceAtMost(8000) / 80
            OcrLanguage.EN -> cov.latin
            OcrLanguage.KO -> cov.hangul.coerceAtMost(8000) / 80
            OcrLanguage.AUTO -> 0
        }
        return family + coverageScore
    }

    private fun defaultOf(packs: List<ModelPack>): ModelPack? =
        packs.firstOrNull { it.id.contains("v6", true) } ?: packs.firstOrNull()
}
