package com.moe.starflow

import android.app.Application
import com.moe.starflow.ocr.OcrPipeline
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.utils.CrashLogger
import com.moe.starflow.utils.LogCollector

/** 应用入口：装崩溃捕获、把上次崩溃并入日志、记一条启动信息。 */
class OcrApp : Application() {

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        CrashLogger.reportPending(this)
        LogCollector.i(
            "App",
            "启动 · 模型目录=${ModelStore.modelsRoot(this).absolutePath} · 后端=${OcrPipeline.backend(this).name}"
        )
    }
}
