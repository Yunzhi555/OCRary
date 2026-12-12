package com.moe.starflow.ocr.model

import android.content.Context
import com.moe.starflow.utils.LogCollector
import java.io.File

/**
 * 模型仓库：只认外部目录 `Android/data/<包名>/files/models/`，APK 内不打包任何模型。
 *
 * 目录（每个子目录 = 一个模型包，也可以直接把单个 .onnx 丢在 det/ rec/ cls/ 下）：
 *
 * ```
 * models/
 * ├─ det/   ppocrv5-det/{model.onnx, model.json}
 * ├─ rec/   ppocrv5-japan/{model.onnx, dict.txt, model.json}
 * ├─ cls/   ppocr-cls/{model.onnx, model.json}        （可选，缺省即不做 180° 判别）
 * └─ dict/  ppocrv5_dict.txt                          （公共字典，可被 rec 包的 model.json 引用）
 * ```
 */
object ModelStore {

    private const val PREFS = "model_selection"
    private const val KEY_DET = "sel_det"
    private const val KEY_REC = "sel_rec"
    private const val KEY_CLS = "sel_cls"
    private const val KEY_LANG = "ocr_lang"
    const val CLS_NONE = "__none__"

    /** 自检结果缓存：key = 模型签名，模型文件改动后自动失效。 */
    private val validationCache = LinkedHashMap<String, Validation>()

    /** 测试/调试用：指向任意模型根目录（null 时用 Android/data/<包名>/files/models）。 */
    @Volatile
    var overrideRoot: File? = null

    fun modelsRoot(context: Context): File =
        overrideRoot ?: File(context.getExternalFilesDir(null), "models")

    fun kindDir(context: Context, kind: ModelKind): File = File(modelsRoot(context), kind.dirName)

    /** 首次启动创建目录结构 + 说明文件，方便用户直接照抄。 */
    fun ensureLayout(context: Context) {
        val root = modelsRoot(context)
        ModelKind.entries.forEach { File(root, it.dirName).mkdirs() }
        File(root, "dict").mkdirs()
        val readme = File(root, "README.txt")
        if (!readme.exists()) readme.writeText(README_TEXT)
        val template = File(root, "TEMPLATE-model.json")
        if (!template.exists()) template.writeText(TEMPLATE_JSON)
    }

    /** 扫描全部模型包。目录里的子目录优先，其次是把 .onnx 直接放在分类目录下。 */
    fun scan(context: Context): Map<ModelKind, List<ModelPack>> {
        ensureLayout(context)
        val root = modelsRoot(context)
        return ModelKind.entries.associateWith { kind ->
            val dir = File(root, kind.dirName)
            val packs = mutableListOf<ModelPack>()
            dir.listFiles()?.sortedBy { it.name }?.forEach { entry ->
                if (entry.isDirectory) {
                    ModelPack.load(kind, entry, null, root)?.let { packs.add(it) }
                } else if (entry.isFile && entry.extension.equals("onnx", true)) {
                    ModelPack.load(kind, dir, entry, root)?.let { packs.add(it) }
                }
            }
            packs
        }
    }

    fun selected(context: Context, kind: ModelKind, packs: List<ModelPack>? = null): ModelPack? {
        // rec 受「识别语言」支配：选了韩语就必须用能认谚文的那个模型
        if (kind == ModelKind.REC) return rec(context, packs).pack
        val all = packs ?: scan(context)[kind].orEmpty()
        val saved = savedId(context, kind)
        if (kind == ModelKind.CLS && saved == CLS_NONE) return null
        // 没选过时优先 v6 系列（同图同参数下日文明显更准），没有再退回第一个
        return all.firstOrNull { it.id == saved }
            ?: all.firstOrNull { it.id.contains("v6", true) }
            ?: all.firstOrNull()
    }

    /** 用户上一次手动点选的模型 id（rec 用它做「语言相同就不换模型」的依据）。 */
    fun savedId(context: Context, kind: ModelKind): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(keyOf(kind), null)

    /** 当前识别语言（默认「自动」，即完全跟随手动选择的模型）。 */
    fun language(context: Context): OcrLanguage =
        OcrLanguage.fromId(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LANG, null))

    fun setLanguage(context: Context, lang: OcrLanguage) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LANG, lang.id).apply()
        LogCollector.i("ModelStore", "识别语言设为 ${lang.label}（${lang.id}）")
    }

    /** 语言 + 模型库 → 这次实际生效的 rec 模型（含「认不了这种字」的判定）。 */
    fun rec(
        context: Context,
        packs: List<ModelPack>? = null,
        lang: OcrLanguage = language(context),
    ): RecResolution {
        val all = packs ?: scan(context)[ModelKind.REC].orEmpty()
        return RecResolver.resolve(all, lang, savedId(context, ModelKind.REC))
    }

    fun select(context: Context, kind: ModelKind, pack: ModelPack?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(keyOf(kind), pack?.id ?: if (kind == ModelKind.CLS) CLS_NONE else null)
            .apply()
    }

    private fun keyOf(kind: ModelKind) = when (kind) {
        ModelKind.DET -> KEY_DET
        ModelKind.REC -> KEY_REC
        ModelKind.CLS -> KEY_CLS
    }

    fun validationOf(pack: ModelPack): Validation? = synchronized(validationCache) {
        validationCache[pack.signature()]
    }

    fun validate(pack: ModelPack): Validation {
        val result = ModelValidator.validate(pack)
        synchronized(validationCache) { validationCache[pack.signature()] = result }
        LogCollector.i("ModelStore", "自检 ${pack.kind.dirName}/${pack.id}: ${result.ok} ${result.message}")
        return result
    }

    fun clearValidation() = synchronized(validationCache) { validationCache.clear() }

    /**
     * 把用户选中的若干文件复制进模型目录，形成一个新模型包。
     * 不覆盖已有同名包，重名时加序号。
     */
    fun importPack(context: Context, kind: ModelKind, files: List<File>, preferredName: String?): File {
        val root = modelsRoot(context)
        ensureLayout(context)
        val base = (preferredName?.takeIf { it.isNotBlank() } ?: "imported")
            .replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        var target = File(root, "${kind.dirName}/$base")
        var seq = 2
        while (target.exists()) {
            target = File(root, "${kind.dirName}/$base-$seq")
            seq++
        }
        target.mkdirs()
        files.forEach { src ->
            if (src.isFile) src.copyTo(File(target, src.name), overwrite = true)
        }
        LogCollector.i("ModelStore", "导入模型包 ${target.absolutePath}（${files.size} 个文件）")
        return target
    }

    private val README_TEXT = """
        漫画 OCR · 模型目录说明
        ========================

        这个目录是 APP 唯一的模型来源，APK 里不打包任何模型。
        放入模型后回到 APP → 设置 → 重新扫描，即可在列表中选中使用。

        1. 目录结构
           models/
           ├─ det/   文字检测模型（PP-OCR det，DB 后处理）
           ├─ rec/   文字识别模型（PP-OCR rec，CTC 解码，需要字典）
           ├─ cls/   方向分类模型（可选；放了就用于 180° 翻转判别）
           └─ dict/  公共字典，可被 rec 包的 model.json 引用

        2. 两种放法都支持
           a) 每个模型一个子目录（推荐，可并存多语言）：
              rec/ppocrv5-japan/model.onnx + dict.txt + model.json
           b) 直接把单个 onnx 丢进 rec/：
              rec/rec_japan.onnx + rec_japan.txt（字典同名）
              这种放法名称=文件名，语言从文件名猜（japan/en/korean），参数取默认值。

        3. 文件要求
           - 必须是 PP-OCR 系列导出的 ONNX：det 输入 NCHW 动态尺寸；rec 输入 3×48×W；
             cls 输入 3×48×192。
           - rec 必须有 .txt 字典：每行一个字符，不要以空格行结尾（空格由 APP 补），
             行数 + 2 应等于模型输出类别数（blank + 字符 + space）。
           - 模型文件不要重命名成中文，避免部分文件管理器编码问题。

        4. 语言
           语言由「识别模型」决定：日文用 PP-OCRv5 ch（中英日混合）或日文专用 rec，
           英文用 en rec，韩文用 korean rec。在设置页切换识别模型即可换语言。

        5. 备注/版本
           model.json 里的 version / note 会显示在设置页，方便记录「这份权重是哪来的」。
    """.trimIndent()

    private val TEMPLATE_JSON = """
        {
          "name": "PP-OCRv5 日文（中英日混合）",
          "lang": "japan",
          "version": "v5-mobile-2025",
          "note": "自备权重，示例配置",
          "model": "model.onnx",
          "rec": {
            "height": 48,
            "input_name": "x",
            "mean": [0.5, 0.5, 0.5],
            "std": [0.5, 0.5, 0.5],
            "dict": "../dict/ppocrv5_dict.txt"
          },
          "det": {
            "limit_side_len": 1200,
            "limit_type": "max",
            "thresh": 0.3,
            "box_thresh": 0.6,
            "unclip_ratio": 1.6,
            "max_candidates": 500,
            "use_dilation": true,
            "score_mode": "fast"
          },
          "cls": {
            "height": 48,
            "width": 192,
            "thresh": 0.9
          }
        }
    """.trimIndent()
}
