<div align="center">

<img src="screenshots/icon.png" width="120" alt="OCRary" />

# OCRary

**只做 OCR 的安卓应用**：选图 / 拍照 → 检测 → 方向矫正 → 识别 → 排版 → 复制

不翻译、不擦除、不联网，模型完全外置、随时可换。

![platform](https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?logo=android&logoColor=white)
![kotlin](https://img.shields.io/badge/Kotlin-1.9-7F52FF?logo=kotlin&logoColor=white)
![onnxruntime](https://img.shields.io/badge/ONNX%20Runtime-1.19-005CED)
![license](https://img.shields.io/badge/License-LGPL--3.0-blue)
![version](https://img.shields.io/badge/version-1.3.0-orange)

[下载 APK](https://github.com/Yunzhi555/OCRary/releases/latest) · [架构说明](docs/ARCHITECTURE.md) · [模型指南](docs/MODELS.md) · [排版算法](docs/LAYOUT.md) · [测试报告](docs/TESTING.md)

</div>

---

## 它解决什么问题

PP-OCR 这类引擎的检测是**文本行级**的：一个竖排漫画气泡会被切成 3～8 个框，直接列出来读起来是断的。
OCRary 在识别之后加了一层**纯几何排版**，把同一气泡的几列并回一句话，同时保留「逐列原文」随时对照。

另外两件事也是刻意做的：

- **模型不进 APK**。同一个安装包，放什么模型就用什么——换语言、换版本、换自己微调的权重，都不用重装。
- **选语言会真的换模型**。PP-OCR 能认什么字由「rec 模型 + 字典」决定，所以语言不是存个偏好，而是一次模型解析；认不了的语言会被拦下并说清原因，而不是吐一屏乱码。

| | |
|---|---|
| **安装包** | [`OCRary-1.3.0.apk`](dist/OCRary-1.3.0.apk)（30 MB，debug 证书签名） |
| **系统要求** | Android 10+（API 29），仅 arm64-v8a |
| **推理** | ONNX Runtime 1.19，端侧 CPU，全离线 |
| **包名** | `com.moe.starflow.ocr`（沿用旧包名，覆盖安装后模型目录原样可用） |

> 装好后**先别急着点识别**——APK 里没有模型，按下面第 2 步放进去。

---

## 截图

| 首屏（整句） | 逐列原文 |
|---|---|
| ![整句](screenshots/1-main.png) | ![逐列](screenshots/7-main-lines.png) |

| 语言选择 | 设置 | 日志与诊断 |
|---|---|---|
| ![语言](screenshots/5-language.png) | ![设置](screenshots/2-settings.png) | ![日志](screenshots/3-log.png) |

首屏在没有模型时不会假装能用，而是直接告诉你缺什么：

![无模型](screenshots/0-main-no-model.png)

---

## 快速开始

### 1. 安装

```bash
adb install -r OCRary-1.3.0.apk
```

或把 APK 传到手机点击安装（需允许「安装未知来源应用」）。

### 2. 放模型

从 [ModelScope · RapidAI/RapidOCR](https://modelscope.cn/models/RapidAI/RapidOCR)（Apache-2.0）下载 PP-OCR 的 ONNX，
按下面结构放到手机：

```
Android/data/com.moe.starflow.ocr/files/models/
├─ det/ppocrv6-small/{model.onnx, model.json}
├─ rec/ppocrv6-small/{model.onnx, dict.txt, model.json}
└─ dict/ppocrv5_dict.txt            （可选，公共字典）
```

三种放法任选（详见 [docs/MODELS.md](docs/MODELS.md)）：

| 方式 | 适合 |
|---|---|
| APP 内「导入文件」（齿轮 → 导入） | 不用连电脑，手机上下载完直接选 |
| `adb push ./models/. /sdcard/Android/data/com.moe.starflow.ocr/files/models/` | 批量、可脚本化 |
| 文件管理器拷贝（Material Files / MT 管理器） | 已 root 或能授权访问 `Android/data` |

> Android 11+ 的系统文件选择器和 MTP 看不到 `Android/data`，这是系统限制。

### 3. 识别

打开 APP → 选图或拍照 → 「识别」。首屏顶部那张语言卡会实时显示「现在用什么语言、实际用哪个模型、能不能用」。

---

## 识别语言

首屏顶部语言卡 → 选择页，支持 **日语 / 简体中文 / 英语 / 韩语 / 自动**。

| 语言 | 判定条件 | 会选到哪种模型 |
|---|---|---|
| 日语 | 字典含假名 ≥ 40 个 | `lang: japan` 的包，或中日英通用字典 |
| 简体中文 | 汉字 ≥ 800 | `lang: ch` 的包，或通用字典 |
| 英语 | 26 个拉丁字母齐全 | `lang: en` 的包 |
| 韩语 | 谚文 ≥ 200 | `lang: korean` 的包 |
| 自动（默认） | — | 完全跟随手动选中的模型 |

文本收尾也按语言走：日文/中文去掉字与字之间的空格（`私 は 毎 朝` → `私は毎朝`），
英文合并多余空格并清掉标点前空格，韩文保留词间空格。

认不了的语言会被明确拦下：

> `字典里没有谚文，认不了韩语。换一个模型，或把语言改回「自动」`

细节见 [docs/MODELS.md §7](docs/MODELS.md#7-语言与模型的关系)。

---

## 排版：整句 / 逐列

结果卡第二行是排版开关，**切换只重排，不重新识别**。

| 步骤 | 竖排列（漫画气泡） | 横排行（页面正文） |
|---|---|---|
| 分类 | 高 ≥ 宽 × 1.15 → 竖排 | 其余按横排 |
| 邻接 | 水平间距 ≤ 较窄列宽 × 1.15 且纵向重叠 ≥ 较矮列高 × 30% | 垂直间距 ≤ 中位行高 × 0.55 且水平重叠 ≥ 较窄行宽 × 40% |
| 排除 | 中心 x 距过大（斜邻） | 行高差 > 2 倍、行心同高、两框重叠 > 28% |
| 合并 | 并查集，单组 ≤ 9 列，跨度 ≤ 9.5 倍列宽 | 并查集，单组 ≤ 14 行 |
| 排序 | 右 → 左（可改），同列再上 → 下 | 上 → 下，再左 → 右 |

实测：`manga_vertical.jpg` 15 个检测框 → **8 段**，隔壁气泡（间距 46 px > 阈值 23 px）正确地没有被串进来。
算法、参数、调参见 [docs/LAYOUT.md](docs/LAYOUT.md)。

---

## 架构

```
图片 → [检测 det] → [方向矫正] → [识别 rec] → [文本收尾] → [排版合并] → 显示 / 复制 / 导出
         ↑                                          ↑
   models/det/*.onnx                      models/rec/*.onnx + dict.txt
```

```
ui（4 个页面 + 共用件）
 └→ OcrPipeline（选后端、串流程、语言收尾）
      ├→ ocr/model（模型扫描 / 解析 / 语言判定 / 自检）
      ├→ ocr/layout（纯几何排版，纯函数）
      └→ manga/engine（来自 StarFlow 的 PP-OCR 引擎，算法未改写）
```

| 层 | 行数 | 职责 |
|---|---:|---|
| `ocr/ui` | 1369 | 首屏、语言、设置、日志；`UiKit` 统一处理系统栏内边距 |
| `ocr/model` | 754 | 模型目录约定、`model.json` 解析、自检、语言 → 模型解析 |
| `ocr/layout` | 286 | 气泡整句合并（纯几何，可单测） |
| `ocr/` 核心 | 421 | `OcrPipeline`、`Diagnostics`、`TextNormalizer`、`OcrPreferences` |
| `manga/engine` + `types` | 5356 | 检测、DB 后处理、竖排转正、CTC 解码、manga-ocr 后端 |
| `utils` | 177 | 日志环形缓冲、崩溃兜底 |

关键设计决策（为什么模型外置、为什么语言不是开关、为什么合并用几何、为什么不上 Compose……）
都写在 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 里，每条都带代价。

---

## 目录

```
OCRary/
├─ app/src/main/java/com/moe/starflow/
│  ├─ ocr/
│  │  ├─ OcrPipeline.kt          执行入口（PP-OCR / manga-ocr 两个后端）
│  │  ├─ Diagnostics.kt          诊断报告
│  │  ├─ TextNormalizer.kt       按语言收尾文本
│  │  ├─ model/                  ModelStore · ModelPack · RecResolver · OcrLanguage · DictCoverage
│  │  ├─ layout/LayoutMerger.kt  排版合并
│  │  └─ ui/                     MainActivity · LanguageActivity · SettingsActivity · LogActivity
│  ├─ manga/engine/              复用 StarFlow 的 OCR 引擎
│  └─ utils/                     日志 / 崩溃
├─ app/src/test/java/…           43 个单测（含真实推理与界面截图）
├─ docs/                         架构 / 模型 / 排版 / 测试
├─ screenshots/                  界面截图
├─ test-images/                  测试用图（小图，可复现）
└─ dist/OCRary-1.3.0.apk         安装包
```

---

## 构建

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk   # 需 platform-35 / build-tools-35.0.0
./gradlew :app:assembleDebug               # 产物：app/build/outputs/apk/debug/app-debug.apk
```

Windows 用 `gradlew.bat`；Android Studio 直接打开根目录即可（Gradle 8.10.2 / AGP 8.6 / Kotlin 1.9.22）。

### 测试

```bash
./gradlew :app:testDebugUnitTest                       # 全部（含真实推理，约 3 分钟）
./gradlew :app:testDebugUnitTest --tests '*LayoutMergerTest*'   # 纯几何，秒级，不需要模型
```

真实识别测试需要模型：把模型放到仓库根目录的 `models/`，或 `-PocrModels=/abs/models`。
没有 KVM / 真机，所以用 Robolectric（真 Skia）+ JVM 版 ONNX Runtime 跑**同一份引擎代码**，
结果与手机一致、耗时不同。详见 [docs/TESTING.md](docs/TESTING.md)。

---

## 已知限制

- **只支持 PP-OCR 系列 ONNX**（DB det + CTC rec）。PaddleOCR 的 `.pdmodel` 需先自行导出 ONNX。
- **仅 arm64-v8a**：ONNX Runtime 预编译库按 ABI 分包；x86 模拟器装不上（改 `abiFilters` 可重编）。
- **纯 CPU**：无 GPU/NNAPI。1920×3173 约 0.5–1 s，540×720 约 0.35 s。
- **合并是纯几何的**：气泡挨得特别近（间距小于一个列宽）时可能被并成一段，切「逐列」即可核对。
- **竖排转正是几何规则**（高 ≥ 宽 × 1.5）：竖排韩文招牌这类版式可能转错，设置里可关。
- **语言判定是表级别的**：字典里有谚文就当能认韩文，具体到某个字仍可能缺字。
- **manga-ocr 只有日文权重**：语言选英/韩时会提示改用 PP-OCR，而不是硬拿日文模型去跑。

---

## 版本

| 版本 | 主要变化 |
|---|---|
| 1.3.0 | 气泡整句合并（可切逐列）；应用图标 OCRary；设置页排版开关 |
| 1.2.0 | 手动选择识别语言；语言 → 模型解析与字典覆盖判定；界面重做 |
| 1.1.0 | 修复状态栏遮挡；日志可复制 / 导出 / 分享 |
| 1.0.0 | 首个版本：纯 OCR、模型外置、日/英/韩 |

完整记录见 [CHANGELOG.md](CHANGELOG.md)。

---

## 许可与致谢

- 引擎来自 [StarFlow](https://github.com/xujunjiex/StarFlow)（LGPL-3.0），本 APP 同样以 **LGPL-3.0** 发布，见 [LICENSE](LICENSE)。
- 模型权重来自 PaddleOCR / RapidOCR（Apache-2.0），**不在 APK 内分发**，由使用者自行放置。
- 测试用漫画页：Wikipe-tan，CC BY-SA 3.0，Wikimedia Commons。
- 图标、界面、排版算法为本项目原创。
