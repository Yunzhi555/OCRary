package com.moe.starflow.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import com.moe.starflow.ocr.model.ModelKind
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.ocr.ui.LanguageActivity
import com.moe.starflow.ocr.ui.LogActivity
import com.moe.starflow.ocr.ui.MainActivity
import com.moe.starflow.ocr.ui.SettingsActivity
import com.moe.starflow.utils.LogCollector
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * 把三个页面真正画成 PNG（Robolectric NATIVE 图形 = 真 Skia），
 * 用于人工核对版式，不参与功能断言。
 *
 * ./gradlew :app:testDebugUnitTest --tests '*UiScreenshotTest*'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiScreenshotTest {

    private val outDir = File("build/ui-shots")

    @Test
    fun mainWithResult() {
        renderMain("1-main", com.moe.starflow.ocr.layout.LayoutMode.BUBBLE)
    }

    /** 同一个识别结果切到「逐列」：验证切换不重新识别、行数回到 9。 */
    @Test
    fun mainLinesMode() {
        renderMain("7-main-lines", com.moe.starflow.ocr.layout.LayoutMode.LINES)
    }

    private fun renderMain(name: String, mode: com.moe.starflow.ocr.layout.LayoutMode) {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        ModelStore.overrideRoot = File(System.getProperty("ocr.models"))
        com.moe.starflow.ocr.OcrPreferences.setLayoutMode(ctx, mode)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        // 塞一张漫画页 + 真实坐标的识别结果，看结果卡片在两种排版下的实际版式
        val image = BitmapFactory.decodeFile(File(System.getProperty("ocr.images"), "manga_vertical.jpg").absolutePath)
        val binding = field(activity, "binding")
        (binding.javaClass.getField("imageView").get(binding) as ImageView).setImageBitmap(image)
        (binding.javaClass.getField("emptyHint").get(binding) as View).visibility = View.GONE

        val blocks = listOf(
            OcrBlock("みんな知ってるけど", 0.98f, quad(472, 161, 492, 264)),
            OcrBlock("名前は知らない", 0.99f, quad(459, 161, 480, 243)),
            OcrBlock("ものってよくある", 0.99f, quad(446, 161, 466, 254)),
            OcrBlock("じゃない", 0.90f, quad(433, 162, 454, 212)),
            OcrBlock("あれって", 0.97f, quad(468, 458, 489, 515)),
            OcrBlock("船を港に係留する", 0.95f, quad(454, 457, 474, 562)),
            OcrBlock("柱みたいな", 0.93f, quad(438, 457, 459, 528)),
            OcrBlock("ものでしよ？", 0.94f, quad(424, 457, 445, 538)),
            OcrBlock("だから係船柱", 0.95f, quad(408, 456, 432, 539)),
        )
        val result = OcrRunResult(
            blocks = blocks,
            elapsedMs = 412,
            detLabel = "PP-OCRv6 small det",
            recLabel = "PP-OCRv6 small rec",
            backend = OcrPipeline.Backend.PPOCR,
            imageWidth = image.width,
            imageHeight = image.height,
            language = com.moe.starflow.ocr.model.OcrLanguage.JA,
        )
        val m = MainActivity::class.java.getDeclaredMethod("showResult", OcrRunResult::class.java)
        m.isAccessible = true
        m.invoke(activity, result)
        // 截图里不该出现「识别」是灰的错觉：测试是直接塞结果，没走选图流程
        (binding.javaClass.getField("btnRecognize").get(binding) as View).isEnabled = true

        // 模拟状态栏 80px / 导航栏 48px：验证内容不会再被系统栏压住
        shot(activity, name, insetTop = 80, insetBottom = 48)
    }

    private fun quad(l: Int, t: Int, r: Int, b: Int) =
        floatArrayOf(l.toFloat(), t.toFloat(), r.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), l.toFloat(), b.toFloat())

    @Test
    fun mainNoModel() {
        // 空目录：模拟「还没放模型」时的首屏，检查提示条不再压到状态栏
        val empty = File(System.getProperty("java.io.tmpdir"), "ocr-empty-models").apply { mkdirs() }
        ModelStore.overrideRoot = empty
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(activity, "0-main-no-model", insetTop = 80, insetBottom = 48)
    }

    @Test
    fun settings() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        ModelStore.overrideRoot = File(System.getProperty("ocr.models"))
        ModelStore.clearValidation()
        LogCollector.i("Settings", "示例日志：扫描到 4 个模型包")
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        shot(activity, "2-settings")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun settingsNight() {
        ModelStore.overrideRoot = File(System.getProperty("ocr.models"))
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        shot(activity, "4-settings-night")
    }

    @Test
    fun language() {
        ModelStore.overrideRoot = File(System.getProperty("ocr.models"))
        ModelStore.setLanguage(org.robolectric.RuntimeEnvironment.getApplication(), com.moe.starflow.ocr.model.OcrLanguage.AUTO)
        val activity = Robolectric.buildActivity(LanguageActivity::class.java).setup().get()
        shot(activity, "5-language", insetTop = 80, insetBottom = 0)
    }

    @Test
    fun settingsBottom() {
        ModelStore.overrideRoot = File(System.getProperty("ocr.models"))
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        shot(activity, "6-settings-bottom", scrollY = 4200)
    }

    /** NestedScrollView 继承的是 FrameLayout，不能只判 ScrollView。 */
    private fun findScroll(view: android.view.View): android.view.View? {
        if (view.javaClass.simpleName.endsWith("ScrollView")) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findScroll(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @Test
    fun log() {
        LogCollector.i("App", "启动 · 模型目录=/storage/emulated/0/Android/data/com.moe.starflow.ocr/files/models")
        LogCollector.d("PPOcrV6Engine", "加载 det：models/det/ppocrv6-small/model.onnx (9737423 bytes)")
        LogCollector.i("OcrPipeline", "PP-OCR 识别 16 行，耗时 351ms")
        LogCollector.w("MainActivity", "示例：这张图字号偏小，第 7 列置信度 0.51")
        LogCollector.e("MainActivity", "示例错误：识别失败：未找到检测模型", null)
        val activity = Robolectric.buildActivity(LogActivity::class.java).setup().get()
        shot(activity, "3-log")
    }

    private fun field(target: Any, name: String): Any {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(target)!!
    }

    private fun shot(
        activity: AppCompatActivity,
        name: String,
        insetTop: Int = 0,
        insetBottom: Int = 0,
        scrollY: Int = 0,
    ) {
        val decor = activity.window.decorView
        if (insetTop > 0 || insetBottom > 0) {
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(
                decor,
                androidx.core.view.WindowInsetsCompat.Builder()
                    .setInsets(
                        androidx.core.view.WindowInsetsCompat.Type.systemBars(),
                        androidx.core.graphics.Insets.of(0, insetTop, 0, insetBottom),
                    )
                    .build(),
            )
        }
        val w = 1080
        val h = 2340
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, w, h)
        // 滚动必须在 layout 之后：布局前内容高度还是 0，scrollTo 会被夹回顶部
        if (scrollY > 0) findScroll(decor)?.scrollTo(0, scrollY)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        outDir.mkdirs()
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("saved ${File(outDir, "$name.png").absolutePath}")
    }
}
