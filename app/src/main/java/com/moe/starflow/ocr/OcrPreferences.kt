package com.moe.starflow.ocr

import android.content.Context
import com.moe.starflow.manga.config.PPOcrDefault
import com.moe.starflow.ocr.layout.LayoutMode

/**
 * 与模型无关的运行参数（阅读顺序、置信度门限），存 SharedPreferences。
 *
 * 模型自身的参数（det 阈值/rec 高度/字典…）不放这里，放各模型包的 model.json，
 * 这样换模型不需要改 APP 设置。
 */
object OcrPreferences {

    private const val PREFS = "ocr_settings"
    private const val KEY_VERTICAL_LR = "vertical_lr"      // true=竖排左→右，false=竖排右→左（日漫）
    private const val KEY_TEXT_SCORE = "text_score"
    private const val KEY_AUTO_ROTATE = "auto_rotate_vertical"
    private const val KEY_LAYOUT = "layout_mode"

    fun isVerticalLeftToRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VERTICAL_LR, false)

    fun setVerticalLeftToRight(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(KEY_VERTICAL_LR, value).apply()

    /** 竖排裁剪自动 −90° 转正（日漫默认开）。 */
    fun isAutoRotateVertical(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_ROTATE, true)

    fun setAutoRotateVertical(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(KEY_AUTO_ROTATE, value).apply()

    /** 结果排版：整句（气泡合并）/ 逐列。 */
    fun layoutMode(context: Context): LayoutMode =
        LayoutMode.from(prefs(context).getString(KEY_LAYOUT, null))

    fun setLayoutMode(context: Context, mode: LayoutMode) =
        prefs(context).edit().putString(KEY_LAYOUT, mode.id).apply()

    fun textScore(context: Context): Float =
        prefs(context).getFloat(KEY_TEXT_SCORE, PPOcrDefault.TEXT_SCORE_THRESH)

    fun setTextScore(context: Context, value: Float) =
        prefs(context).edit().putFloat(KEY_TEXT_SCORE, value.coerceIn(0.1f, 0.95f)).apply()

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
