package com.moe.starflow.ocr

import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.ocr.ui.LogActivity
import com.moe.starflow.ocr.ui.MainActivity
import com.moe.starflow.ocr.ui.SettingsActivity
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 界面冒烟测试：确保三个页面能真正 inflate（主题/布局/绑定没写错）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UiSmokeTest {

    @Test
    fun mainLaunches() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNotNull(activity)
        assertNotNull(ModelStore.modelsRoot(activity))
    }

    @Test
    fun settingsLaunches() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertNotNull(activity)
    }

    @Test
    fun logLaunches() {
        val activity = Robolectric.buildActivity(LogActivity::class.java).setup().get()
        assertNotNull(activity)
    }
}
