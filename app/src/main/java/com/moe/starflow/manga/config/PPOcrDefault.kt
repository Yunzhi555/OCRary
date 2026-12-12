package com.moe.starflow.manga.config

/**
 * PP-OCR 检测/识别的默认参数（与 RapidOCR 官方参数表一致）。
 *
 * 原项目这些默认值放在 PPOcrParams.kt 里配 SharedPreferences 滑块；本 APP 改为
 * 「模型包自带的 model.json 覆盖」→ 这里的值只是没有配置时的兜底。
 */
object PPOcrDefault {
    const val DET_BOX_THRESH_V5 = 0.3f
    const val DET_UNCLIP_RATIO = 1.6f
    const val TEXT_SCORE_THRESH = 0.45f
    const val LIMIT_SIDE_LEN = 1200
    const val LIMIT_TYPE = "max"
    const val LARGE_BOX_ENABLED = false
    const val LARGE_BOX_RATIO = 0.6f

    const val V6_DET_THRESH = 0.3f
    const val DET_BOX_THRESH_V6 = 0.45f
    const val V6_REC_BATCH_NUM = 6
    const val V6_USE_DILATION = true
    const val V6_SCORE_MODE = "fast"
    const val V6_MAX_CANDIDATES = 500
    const val V6_MIN_HEIGHT = 30
    const val V6_WIDTH_HEIGHT_RATIO = -1f

    const val LIMIT_SIDE_MIN = 64
    const val LIMIT_SIDE_MAX = 2048
    const val LIMIT_SIDE_SNAP = 20
}
