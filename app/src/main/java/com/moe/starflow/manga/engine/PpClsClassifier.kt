package com.moe.starflow.manga.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import com.moe.starflow.ocr.model.ClsConfig
import java.nio.FloatBuffer

/**
 * PP-OCR 方向分类器（cls，二分类：0° / 180°）。
 *
 * 这是原 StarFlow 删掉（"cls removed"）的那一步，按 PP-OCR 官方预处理补回来：
 * 等比缩放到 3×48×192、右侧补 0、0.5/0.5 归一化，softmax 后取 label=1 的概率。
 * 只处理 180° 翻转；竖排 90° 转正仍由 [PPOcrDetGeometry.getRotateCropImage] 负责。
 */
object PpClsClassifier {

    fun isUpsideDown(
        env: OrtEnvironment,
        session: OrtSession,
        bitmap: Bitmap,
        cfg: ClsConfig,
    ): Boolean {
        if (bitmap.isRecycled) return false
        // 优先用模型自身的固定输入尺寸（PP-OCRv5 的 cls 是 80×160，v2.0 cls 是 48×192）
        val info = session.inputInfo[session.inputNames.firstOrNull()]
        val shape = (info?.info as? ai.onnxruntime.TensorInfo)?.shape
        val h = shape?.getOrNull(2)?.takeIf { it > 0 }?.toInt() ?: cfg.height
        val w = shape?.getOrNull(3)?.takeIf { it > 0 }?.toInt() ?: cfg.width
        val resizedW = (h.toDouble() * bitmap.width / bitmap.height).toInt().coerceIn(1, w)
        val resized = Bitmap.createScaledBitmap(bitmap, resizedW, h, true)
        val pixels = IntArray(resizedW * h)
        val buffer = FloatBuffer.allocate(3 * h * w)
        try {
            resized.getPixels(pixels, 0, resizedW, 0, 0, resizedW, h)
            for (channel in 0 until 3) {
                val shift = 16 - channel * 8
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val value = if (x < resizedW) {
                            (((pixels[y * resizedW + x] shr shift) and 255) / 255f - 0.5f) / 0.5f
                        } else 0f
                        buffer.put(value)
                    }
                }
            }
        } finally {
            if (resized !== bitmap) resized.recycle()
        }
        buffer.rewind()
        val inputName = session.inputNames.firstOrNull() ?: "x"
        OnnxTensor.createTensor(env, buffer, longArrayOf(1, 3, h.toLong(), w.toLong())).use { input ->
            OcrExecution.run(session, mapOf(inputName to input)).use { result ->
                val output = result.get(0) as OnnxTensor
                val probs = FloatArray(2)
                val fb = output.floatBuffer
                fb.get(probs)
                // PP-OCR cls：label 0 = 0°，label 1 = 180°
                return probs[1] > cfg.thresh && probs[1] > probs[0]
            }
        }
    }

    fun rotate180(src: Bitmap): Bitmap {
        val matrix = Matrix().apply { postRotate(180f) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }
}
