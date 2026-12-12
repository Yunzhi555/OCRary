package com.moe.starflow.ocr.model

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.moe.starflow.utils.LogCollector
import org.json.JSONObject
import java.io.File

/** 模型用途：检测 / 识别 / 方向分类（可选）。 */
enum class ModelKind(val dirName: String, val label: String) {
    DET("det", "检测模型 det"),
    REC("rec", "识别模型 rec"),
    CLS("cls", "方向分类 cls（可选）");

    companion object {
        fun ofDir(name: String): ModelKind? = entries.firstOrNull { it.dirName == name }
    }
}

/** 检测后处理参数（DB / unclip），与 PP-OCR 的 Det 配置一一对应。 */
data class DetConfig(
    val limitSideLen: Int = 1200,
    val limitType: String = "max",
    val thresh: Float = 0.3f,
    val boxThresh: Float = 0.6f,
    val unclipRatio: Float = 1.6f,
    val maxCandidates: Int = 500,
    val useDilation: Boolean = true,
    val scoreMode: String = "fast",
    val minHeight: Int = 30,
    val widthHeightRatio: Float = -1f,
)

/** 识别预处理参数：PP-OCR rec 固定 48 高、0.5/0.5 归一化，个别模型可覆盖。 */
data class RecConfig(
    val height: Int = 48,
    val mean: FloatArray = floatArrayOf(0.5f, 0.5f, 0.5f),
    val std: FloatArray = floatArrayOf(0.5f, 0.5f, 0.5f),
    val inputName: String = "x",
)

/** 方向分类参数（PP-OCR cls：3x48x192，二分类）。 */
data class ClsConfig(
    val height: Int = 48,
    val width: Int = 192,
    val thresh: Float = 0.9f,
)

/** 一次「模型自检」的结果。 */
data class Validation(
    val ok: Boolean,
    val message: String,
    val inputName: String? = null,
    val inputShape: String? = null,
    val outputShape: String? = null,
    val dictSize: Int = 0,
    val classCount: Int = 0,
    val checkedAt: Long = System.currentTimeMillis(),
)

/**
 * 一个模型包 = `models/<kind>/<包名>/` 目录，或 `models/<kind>/<文件名>.onnx` 单个文件。
 *
 * 目录内约定：
 *  - 一个 `.onnx`（多个时用 model.json 的 `model` 字段指定）
 *  - 识别模型需要 `.txt` 字典（可放在本包，也可放 `models/dict/`，由 model.json 的 `rec.dict` 指定）
 *  - 可选 `model.json`，覆盖名称/语言/版本/备注与推理参数
 */
data class ModelPack(
    val kind: ModelKind,
    val id: String,
    val dir: File,
    val modelFile: File,
    val dictFile: File?,
    val name: String,
    val lang: String,
    val version: String,
    val note: String,
    val det: DetConfig,
    val rec: RecConfig,
    val cls: ClsConfig,
    val configFile: File?,
    val configError: String? = null,
) {
    val path: String get() = modelFile.absolutePath
    val sizeBytes: Long get() = modelFile.length()
    val displayLang: String get() = LANGUAGES[lang] ?: lang.ifBlank { "未标注" }

    /** 引擎指纹：路径 + 大小 + 修改时间，用来判断是否需要重载会话。 */
    fun signature(): String =
        "${kind.dirName}|$id|${modelFile.absolutePath}:${modelFile.length()}:${modelFile.lastModified()}" +
            "|dict=${dictFile?.absolutePath}:${dictFile?.length()}:${dictFile?.lastModified()}"

    companion object {
        val LANGUAGES = linkedMapOf(
            "japan" to "日文",
            "en" to "英文",
            "korean" to "韩文",
            "ch" to "中英日",
            "zh" to "中文",
            "ru" to "俄文/西里尔",
            "multi" to "多语种",
        )

        /**
         * 读取一个模型包。任何字段缺失都退回默认值，绝不因为 model.json 写得不对而丢弃模型。
         */
        fun load(kind: ModelKind, dir: File, singleFile: File? = null, modelsRoot: File? = null): ModelPack? {
            if (singleFile != null) {
                val id = singleFile.nameWithoutExtension
                val dict = findDict(dir, null, modelsRoot, id)
                return ModelPack(
                    kind = kind, id = id, dir = dir, modelFile = singleFile, dictFile = dict,
                    name = id, lang = "", version = "", note = "单文件模型（未附带 model.json）",
                    det = DetConfig(), rec = RecConfig(), cls = ClsConfig(),
                    configFile = null,
                )
            }
            val onnxFiles = dir.listFiles { f -> f.isFile && f.extension.equals("onnx", true) }.orEmpty()
            if (onnxFiles.isEmpty()) return null

            val configFile = File(dir, "model.json").takeIf { it.isFile }
            var error: String? = null
            var json = JSONObject()
            if (configFile != null) {
                try {
                    json = JSONObject(configFile.readText())
                } catch (e: Exception) {
                    error = "model.json 解析失败：${e.message}"
                }
            }

            val modelName = json.optString("model").takeIf { it.isNotBlank() }
            val modelFile = when {
                modelName != null -> File(dir, modelName).takeIf { it.isFile } ?: onnxFiles.first()
                onnxFiles.size == 1 -> onnxFiles.first()
                else -> onnxFiles.sortedBy { it.name }.first()
            }

            val recJson = json.optJSONObject("rec")
            val detJson = json.optJSONObject("det")
            val clsJson = json.optJSONObject("cls")

            fun floats(obj: JSONObject?, key: String, fallback: FloatArray): FloatArray {
                val arr = obj?.optJSONArray(key) ?: return fallback
                if (arr.length() < 3) return fallback
                return floatArrayOf(arr.getDouble(0).toFloat(), arr.getDouble(1).toFloat(), arr.getDouble(2).toFloat())
            }

            val rec = RecConfig(
                height = recJson?.optInt("height", 48) ?: 48,
                mean = floats(recJson, "mean", floatArrayOf(0.5f, 0.5f, 0.5f)),
                std = floats(recJson, "std", floatArrayOf(0.5f, 0.5f, 0.5f)),
                inputName = recJson?.optString("input_name", "x")?.ifBlank { "x" } ?: "x",
            )
            val det = DetConfig(
                limitSideLen = detJson?.optInt("limit_side_len", 1200) ?: 1200,
                limitType = detJson?.optString("limit_type", "max")?.ifBlank { "max" } ?: "max",
                thresh = detJson?.optDouble("thresh", 0.3)?.toFloat() ?: 0.3f,
                boxThresh = detJson?.optDouble("box_thresh", 0.6)?.toFloat() ?: 0.6f,
                unclipRatio = detJson?.optDouble("unclip_ratio", 1.6)?.toFloat() ?: 1.6f,
                maxCandidates = detJson?.optInt("max_candidates", 500) ?: 500,
                useDilation = detJson?.optBoolean("use_dilation", true) ?: true,
                scoreMode = detJson?.optString("score_mode", "fast")?.ifBlank { "fast" } ?: "fast",
                minHeight = detJson?.optInt("min_height", 30) ?: 30,
                widthHeightRatio = detJson?.optDouble("width_height_ratio", -1.0)?.toFloat() ?: -1f,
            )
            val cls = ClsConfig(
                height = clsJson?.optInt("height", 48) ?: 48,
                width = clsJson?.optInt("width", 192) ?: 192,
                thresh = clsJson?.optDouble("thresh", 0.9)?.toFloat() ?: 0.9f,
            )

            val dictPath = recJson?.optString("dict").orEmpty()
            val dict = if (kind == ModelKind.REC) findDict(dir, dictPath.ifBlank { null }, modelsRoot, null) else null

            return ModelPack(
                kind = kind,
                id = dir.name,
                dir = dir,
                modelFile = modelFile,
                dictFile = dict,
                name = json.optString("name").ifBlank { dir.name },
                lang = json.optString("lang").ifBlank { guessLang(dir.name) },
                version = json.optString("version"),
                note = json.optString("note"),
                det = det,
                rec = rec,
                cls = cls,
                configFile = configFile,
                configError = error,
            )
        }

        private fun guessLang(name: String): String = when {
            name.contains("japan", true) || name.contains("jp", true) -> "japan"
            name.contains("korean", true) || name.contains("ko", true) -> "korean"
            name.contains("en", true) -> "en"
            else -> ""
        }

        /** 字典定位：model.json 指定 → 包内唯一 txt → models/dict/ 唯一 txt → 与模型同名的 txt。 */
        private fun findDict(packDir: File, configured: String?, modelsRoot: File?, modelId: String?): File? {
            if (!configured.isNullOrBlank()) {
                val candidates = listOf(File(packDir, configured), modelsRoot?.let { File(it, configured) })
                candidates.filterNotNull().firstOrNull { it.isFile }?.let { return it }
            }
            packDir.listFiles { f -> f.isFile && f.extension.equals("txt", true) && f.name != "dict.txt" }
                ?.sortedBy { it.name }?.firstOrNull()?.let { return it }
            File(packDir, "dict.txt").takeIf { it.isFile }?.let { return it }
            if (modelId != null) {
                File(packDir, "$modelId.txt").takeIf { it.isFile }?.let { return it }
            }
            val globalDicts = modelsRoot?.let { File(it, "dict") }
                ?.listFiles { f -> f.isFile && f.extension.equals("txt", true) }?.sortedBy { it.name }.orEmpty()
            return globalDicts.singleOrNull()
        }
    }
}

/**
 * 模型自检：真的创建一次 ONNX 会话，读输入名/形状/输出类别，并核对字典条数。
 * 只在设置页点「自检」时执行，结果缓存到 [ModelStore.validationCache]。
 */
object ModelValidator {

    fun validate(pack: ModelPack): Validation {
        if (!pack.modelFile.isFile || pack.modelFile.length() == 0L) {
            return Validation(false, "模型文件不存在或为空${pack.configError?.let { "；$it" } ?: ""}")
        }
        return try {
            val env = OrtEnvironment.getEnvironment()
            OrtSession.SessionOptions().use { opts ->
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                opts.setIntraOpNumThreads(2)
                env.createSession(pack.modelFile.absolutePath, opts).use { session ->
                    val inputName = session.inputNames.firstOrNull() ?: "?"
                    val inputInfo = session.inputInfo[inputName]
                    val shape = (inputInfo?.info as? ai.onnxruntime.TensorInfo)?.shape?.joinToString("x") { it.toString() }
                    val outputName = session.outputNames.firstOrNull()
                    val outShape = (session.outputInfo[outputName]?.info as? ai.onnxruntime.TensorInfo)?.shape
                        ?.joinToString("x") { it.toString() }

                    var dictSize = 0
                    var classCount = 0
                    if (pack.kind == ModelKind.REC) {
                        val dict = pack.dictFile
                        if (dict == null || !dict.isFile) {
                            return Validation(false, "缺少字典 .txt（放到模型包内或 models/dict/）", inputName, shape, outShape)
                        }
                        dictSize = dict.readLines().count { it.isNotEmpty() && it != " " }
                        // PP-OCR CTC：输出类别数 = blank + 字典 + space
                        classCount = ((session.outputInfo[outputName]?.info as? ai.onnxruntime.TensorInfo)?.shape?.lastOrNull() ?: -1L).toInt()
                        if (dictSize > 0 && classCount > 0 && classCount != dictSize + 2) {
                            return Validation(
                                false,
                                "字典与模型不匹配：字典 $dictSize 行，模型输出 $classCount 类（应为 字典+2）",
                                inputName, shape, outShape, dictSize, classCount,
                            )
                        }
                    }
                    val detail = buildString {
                        append("输入 $inputName=[${shape ?: "动态"}]")
                        append(" · 输出=[${outShape ?: "动态"}]")
                        if (dictSize > 0) append(" · 字典 $dictSize 字")
                        if (pack.sizeBytes > 0) append(" · ${pack.sizeBytes / 1024 / 1024} MB")
                    }
                    Validation(true, detail, inputName, shape, outShape, dictSize, classCount)
                }
            }
        } catch (e: Throwable) {
            LogCollector.e("ModelValidator", "自检失败 ${pack.path}", e)
            Validation(false, "加载失败：${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

/** 解码图片，长边限制在 [maxSide] 内，避免超大扫描件 OOM。 */
object ImageLoader {
    fun decode(file: File, maxSide: Int = 3200): Bitmap {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (maxOf(w, h) / sample > maxSide) {
            sample *= 2
            w = bounds.outWidth / sample
            h = bounds.outHeight / sample
        }
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
        return bitmap ?: throw IllegalStateException("图片解码失败：${file.name}")
    }

    fun describe(context: Context): String = ModelStore.modelsRoot(context).absolutePath
}
