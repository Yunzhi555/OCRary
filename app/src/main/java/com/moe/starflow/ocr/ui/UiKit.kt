package com.moe.starflow.ocr.ui

import android.app.Activity
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding

/**
 * 系统栏内边距。
 *
 * targetSdk 35 起 Android 15 强制 edge-to-edge：内容会画到状态栏/导航栏下面，
 * 不做处理就会出现「标题被状态栏盖住、右上角按钮点不到」的问题
 * （上半截落到状态栏手势区，点击被系统吃掉）。
 *
 * 这里的做法：让 Toolbar 自己向下长出状态栏的高度并把背景铺上去，
 * 根布局只吃左右 + 底部（含输入法）内边距。
 */
object UiKit {

    /**
     * 顶部是整块彩色主视觉的页面（语言选择页）：
     * 背景要铺到状态栏下面，所以状态栏内边距加在 hero 自己身上，而不是根布局。
     */
    fun applyHeroInsets(activity: Activity, root: View, hero: View) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)

        val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(activity.window, root).apply {
            // hero 是深色渐变，状态栏图标固定用白
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = !night
        }

        val heroTop = hero.paddingTop
        val rootLeft = root.paddingLeft
        val rootRight = root.paddingRight
        val rootBottom = root.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            hero.updatePadding(top = heroTop + bars.top)
            view.updatePadding(
                left = rootLeft + bars.left,
                right = rootRight + bars.right,
                bottom = rootBottom + bars.bottom,
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    fun applyInsets(
        activity: Activity,
        root: View,
        toolbar: View? = null,
        imeAware: Boolean = false,
    ) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)

        val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(activity.window, root).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }

        val rootLeft = root.paddingLeft
        val rootTop = root.paddingTop
        val rootRight = root.paddingRight
        val rootBottom = root.paddingBottom

        val toolbarTop = toolbar?.paddingTop ?: 0
        val toolbarHeight = toolbar?.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = if (imeAware) maxOf(bars.bottom, ime.bottom) else bars.bottom

            if (toolbar != null && toolbarHeight != ViewGroup.LayoutParams.WRAP_CONTENT) {
                toolbar.updatePadding(top = toolbarTop + bars.top)
                toolbar.updateLayoutParams { height = toolbarHeight + bars.top }
            }

            view.updatePadding(
                left = rootLeft + bars.left,
                top = rootTop + if (toolbar == null) bars.top else 0,
                right = rootRight + bars.right,
                bottom = rootBottom + bottom,
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    /** 各语言的强调色，语言卡片、首屏语言条共用。 */
    fun accentOf(context: android.content.Context, lang: com.moe.starflow.ocr.model.OcrLanguage): Int =
        androidx.core.content.ContextCompat.getColor(
            context,
            when (lang) {
                com.moe.starflow.ocr.model.OcrLanguage.JA -> com.moe.starflow.R.color.lang_ja
                com.moe.starflow.ocr.model.OcrLanguage.ZH -> com.moe.starflow.R.color.lang_zh
                com.moe.starflow.ocr.model.OcrLanguage.EN -> com.moe.starflow.R.color.lang_en
                com.moe.starflow.ocr.model.OcrLanguage.KO -> com.moe.starflow.R.color.lang_ko
                com.moe.starflow.ocr.model.OcrLanguage.AUTO -> com.moe.starflow.R.color.lang_auto
            },
        )
}
