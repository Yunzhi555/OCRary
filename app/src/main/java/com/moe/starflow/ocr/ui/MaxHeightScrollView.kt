package com.moe.starflow.ocr.ui

import android.content.Context
import android.util.AttributeSet
import androidx.core.widget.NestedScrollView

/**
 * 高度随内容伸缩、最多 [maxHeightPx] 的滚动容器。
 *
 * 结果条数少时卡片自然收缩，多了就在这里内部滚动——
 * 比在代码里 post 一次量高度稳（那次测量很可能拿到 0）。
 */
class MaxHeightScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : NestedScrollView(context, attrs) {

    var maxHeightPx: Int = (236 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val capped = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
        super.onMeasure(widthMeasureSpec, capped)
    }
}
