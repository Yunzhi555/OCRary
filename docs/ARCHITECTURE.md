# 架构说明

> 这份文档回答两个问题：OCRary 的代码是**怎么拆的**，以及**为什么这么拆**。
> 想快速上手，看第 4 节的数据流和第 9 节的读码顺序；想改代码，看第 6 节的设计决策和第 8 节的扩展点。

---

## 1. 一句话架构

**一个把「模型」从 APK 里赶到文件系统、把「引擎」和「界面」严格隔开、把 OCR 结果按几何位置重新排版的单模块安卓应用。**

```
图片 → [检测] → [方向矫正] → [识别] → [文本收尾] → [排版合并] → 显示 / 复制 / 导出
        ↑                                  ↑
   models/det/*.onnx               models/rec/*.onnx + dict.txt
```

全流程离线，端侧 CPU 推理（ONNX Runtime），不含网络请求。

---

## 2. 边界：只做 OCR

功能边界是架构的第一约束。OCRary 只做「图 → 字」，其余一律不碰：

| 做 | 不做 |
|---|---|
| 文字检测（DB） | 翻译（不做 ja→zh） |
| 竖排/横排方向判定与 −90° 转正 | 擦除 / 修复原图文字 |
| 文字识别（CTC） | 译文回填 / 嵌字 |
| 结果排版（气泡整句） | 阅读器 / 书架 / 章节管理 |
| 复制、导出、诊断 | 账号、云同步、联网 |

这条边界决定了后面所有取舍：不需要网络层、不需要数据库、不需要后台任务队列，也不需要领域模型之外的持久化——除了两类纯配置（SharedPreferences）。

---

## 3. 分层与依赖方向

```
┌──────────────────────────────────────────────────────────────┐
│ 表现层  ocr/ui                                               │
│  MainActivity · LanguageActivity · SettingsActivity · LogActivity │
│  UiKit（系统栏内边距） · BoxOverlayView（覆盖框） · MaxHeightScrollView │
└───────────────────────────┬──────────────────────────────────┘
                            │ 只往下调，不反向
┌───────────────────────────▼──────────────────────────────────┐
│ 编排层  ocr/OcrPipeline · ocr/Diagnostics · ocr/TextNormalizer│
│  选后端、串流程、把引擎的原始输出变成 OcrBlock                  │
└──────────┬─────────────────────────────────┬─────────────────┘
           │                                 │
┌──────────▼───────────────┐   ┌─────────────▼─────────────────┐
│ 模型层  ocr/model         │   │ 排版层  ocr/layout             │
│ ModelStore · ModelPack    │   │ LayoutMerger（纯函数）          │
│ ModelValidator · RecResolver │ └─────────────────────────────┘
│ OcrLanguage · DictCoverage│
└──────────┬───────────────┘
           │
┌──────────▼───────────────────────────────────────────────────┐
│ 引擎层  manga/engine · manga/types（来自 StarFlow，改动极小）  │
│  PPOcrV6Engine（det + crop + cls + rec 批处理）                │
│  PPOcrDetGeometry（框几何 / 竖排转正 / 阅读顺序）               │
│  PpRecRecognizer · PpRecBatching · PpRecCtcDecoder            │
│  MangaOcrRecognizer（可选后端）                                │
└──────────┬───────────────────────────────────────────────────┘
           │
┌──────────▼───────────────────────────────────────────────────┐
│ 支撑  utils/LogCollector · CrashLogger · NativeOperation      │
└──────────────────────────────────────────────────────────────┘
```

**依赖规则（实际上也是唯一的架构纪律）：**

1. `ui` 可以调 `OcrPipeline` / `LayoutMerger` / `ModelStore`；反过来不行——引擎层与模型层不 import 任何 `ui` 包。
2. `LayoutMerger` 是**纯函数**：吃 `List<OcrBlock>`，吐 `List<OcrText>`，不碰 Context、不碰文件、不碰协程。所以它能在 JVM 单测里被穷举验证（`LayoutMergerTest` 8 个用例）。
3. 引擎层不感知「模型从哪里来」：它只拿到 `OrtSession` 和参数。这是能把模型外置的前提。
4. `types` 包只是数据结构，没有行为，谁都可以依赖。

> 为什么不做多模块（`:core` / `:ui` / `:engine`）？项目总共 8.4k 行主代码、一个 APK、一个人维护。拆模块的收益（编译隔离、并行构建）在这个体量上小于成本（Gradle 配置、跨模块可见性、发布流程）。用**包**来表达边界，用单测来守住边界，足够了。

---

## 4. 一次识别的完整数据流

```
用户点「识别」
   │
   ├─ MainActivity.recognize()
   │    lifecycleScope.launch { withContext(Dispatchers.Default) { OcrPipeline.run(ctx, bitmap) } }
   │
   ▼
OcrPipeline.run()
   ├─ readiness(ctx) ── 模型齐不齐？字典认不认这种字？ 不齐直接抛带原因的异常
   ├─ backend(ctx)   ── PPOCR / MANGA 二选一
   ▼
PPOcrV6Engine.runOCR(bitmap)
   │
   ├─ ① det 预处理：等比缩放到 limit_side_len=1200（32 对齐）→ 归一化 → NCHW
   ├─ ② det 推理 → 概率图
   ├─ ③ DB 后处理：二值化 → 连通域 → 最小外接矩形 → unclip(1.6) → 候选框
   ├─ ④ filterDetRes + sortDetCandidates：小框过滤 + 阅读顺序（竖排右→左 / 横排上→下）
   ├─ ⑤ 逐框透视裁剪 getRotateCropImage()
   │      └─ 竖排列（高 ≥ 宽×1.5）自动 −90° 转正，可关
   ├─ ⑥ cls（可选）：models/cls 存在时判 0°/180°，倒置的翻转回来
   ├─ ⑦ rec 批处理：按宽度分桶、动态批（每批 ≤6）→ 3×48×W → [N,T,C]
   ├─ ⑧ CTC 贪心解码 + 置信度 → 文本
   └─ ⑨ 过滤低置信度（默认 0.45）
   ▼
OcrResult { boxes, texts, scores, elapseList }
   │
   ▼
OcrPipeline：逐条 TextNormalizer.normalize(text, lang)
   │   日文/中文：去掉字与字之间的空格（`私 は 毎 朝` → `私は毎朝`）
   │   英文：合并多空格、清标点前空格；韩文：保留词间空格
   ▼
OcrRunResult { blocks: List<OcrBlock>, elapsedMs, detLabel, recLabel, backend, language }
   │
   ▼
MainActivity.showResult() → renderList()
   │
   ├─ LayoutMerger.arrange(blocks, mode, lang, verticalLeftToRight)
   │     纯几何聚类：竖排列按水平间距并查集合并、横排行按垂直间距合并
   │     产出 List<OcrText>{ text, lines[], quad, score }
   ├─ 结果列表：每行显示「序号 / 文本 / 合并 N 条 · 置信度」
   ├─ BoxOverlayView.setBoxes()：整句模式画合并框，逐列模式画原始行框
   └─ Diagnostics.lastRun：写一份「图片 / 语言 / 排版 / 模型 / 前 5 句」摘要给诊断报告用
```

**每一步的输入输出契约**

| 阶段 | 输入 | 输出 | 失败时 |
|---|---|---|---|
| readiness | Context | `(Boolean, String)` | 返回 false + 人话原因（界面直接显示，不跑推理） |
| det | Bitmap | `List<FloatArray>`（每框 8 个坐标，原图坐标系） | 抛异常 → 红色错误条 + 日志 |
| crop | Bitmap + 框 | `List<Bitmap>`（已转正） | 单框失败只跳过该框，不中断整页 |
| cls | 裁剪图 | 同尺寸 Bitmap（可能旋转 180°） | 推理失败保留原方向 |
| rec | `List<Bitmap>` | `List<RecResult>{text, score}` | 同上，按框对齐回填 |
| normalize | 文本 + 语言 | 文本 | 空串则该条被丢弃 |
| arrange | `List<OcrBlock>` | `List<OcrText>` | 无坐标的块原样接在最后，不丢字 |

---

## 5. 模块职责

### 5.1 引擎层 `manga/engine`（4526 行，来自 StarFlow）

这一层**算法没改写**，只去掉了无关 import 和重依赖。核心是 `PPOcrV6Engine`（1455 行），它把 det/crop/cls/rec 串成一个 `runOCR()`：

| 文件 | 职责 |
|---|---|
| `PPOcrV6Engine.kt` | 模型会话管理（加载/指纹/热重载）、det 预处理与 DB 后处理、批处理调度、结果过滤 |
| `PPOcrDetGeometry.kt` | 框几何：最小外接矩形、unclip、透视裁剪、**竖排 −90° 转正**、阅读顺序排序 |
| `PpRecRecognizer.kt` / `PpRecBatching.kt` / `PpRecCtcDecoder.kt` | rec 预处理、按宽度分桶的动态批、CTC 解码 |
| `GeometryUtils.kt` / `LongStripSlicer.kt` / `LongStripBoxMerger.kt` | 框评分、长条图切片与回收（超长截图场景，本 APP 保留未删） |
| `PpClsClassifier.kt` | 方向分类（0°/180°），可选 |
| `PpRegionSizeFilter.kt` | 漫画页相对尺寸过滤（本 APP 传 `null`，即关闭——纯 OCR 不该按版式猜字） |
| `MangaOcrRecognizer.kt` + `MangaOcrTokenizer.kt` | 可选后端：manga-ocr（ViT+BART）识别 |
| `MangaOcrModelFiles.kt` | manga-ocr 三件套的路径检查 |
| `OcrExecution.kt` / `OnnxUtils.kt` | 线程池与 ORT 会话工具 |

### 5.2 模型层 `ocr/model`（754 行）

这一层回答三个问题：**有哪些模型、用哪个、能不能用。**

| 文件 | 职责 |
|---|---|
| `ModelStore.kt` | 扫描 `models/{det,rec,cls}`，维护选择（SharedPreferences），导入文件，自检缓存 |
| `ModelPack.kt` | 一个「模型包」的解析：`model.json` → 名称/语言/版本/参数；`ModelValidator` 创建真实 ORT 会话做自检；`ImageLoader` 按长边降采样解码 |
| `OcrLanguage.kt` | 语言枚举 JA/ZH/EN/KO/AUTO，含 id、显示名、字形符号、`fromPackLang()` |
| `DictCoverage.kt` | 数一个字典里有多少假名 / 汉字 / 谚文 / 拉丁字母 |
| `RecResolver.kt` | 「语言 + 模型库 + 上次手动选择」→ 这次到底用哪个 rec，以及能不能认 |

**两种放法都支持**（这是可用性的关键）：

```
models/rec/ppocrv6-small/{model.onnx, dict.txt, model.json}   ← 目录 = 一个包（推荐）
models/rec/rec_japan.onnx + rec_japan.txt                      ← 单文件直放，语言从文件名猜
```

扫描逻辑只有一句核心：目录项是目录就整体当一个包，是 `.onnx` 文件就单独成包。

### 5.3 编排层 `ocr/`

`OcrPipeline`（157 行）是唯一的执行入口，职责非常窄：

- 决定用哪个后端（`Backend.PPOCR` / `Backend.MANGA`）；
- `readiness()` 在跑之前把「跑不了」的原因说清楚；
- 把引擎的原始输出转成 `OcrBlock`（文本 + 置信度 + 四点坐标），顺手做语言收尾；
- 记录耗时与模型标签，供界面和诊断报告使用。

`Diagnostics` 把设备信息、模型目录树、当前配置、上次识别摘要、完整日志拼成一份可直接发出来的 txt。

### 5.4 排版层 `ocr/layout`（286 行）

`LayoutMerger` 是一个 object + 一个纯函数 `arrange()`，详见 [`docs/LAYOUT.md`](LAYOUT.md)。它不做识别、不改文本内容（除了按语言的连接符），只决定「哪些行属于同一句、按什么顺序拼」。

### 5.5 表现层 `ocr/ui`（1369 行）

四个 Activity，各自只做一件事：

| 页面 | 职责 | 关键点 |
|---|---|---|
| `MainActivity` | 选图 / 拍照 / 识别 / 结果 / 排版开关 / 复制导出 | `renderList()` 只重排不重识别 |
| `LanguageActivity` | 5 张语言卡（自动 + 日/中/英/韩） | 每张卡实时算「选它会用哪个模型、能不能用」 |
| `SettingsActivity` | 模型目录、候选列表、自检状态、识别选项、后端 | 进入页面自动给已选模型做一次真自检 |
| `LogActivity` | 诊断报告 | 复制 / 导出 / 分享 |

三个共用件：

- `UiKit`：处理 edge-to-edge 的系统栏内边距（`targetSdk 35` 强制边到边），以及语言强调色；
- `BoxOverlayView`：把四点坐标画到预览图上，跟随当前排版；
- `MaxHeightScrollView`：结果列表超过 5 条时内部滚动，不撑破页面。

### 5.6 支撑 `utils`（177 行）

`LogCollector`（logcat + 2000 条内存环形缓冲）、`CrashLogger`（未捕获异常落盘，下次启动并入日志）、`NativeOperation`（原生调用监控，上游遗留）。

---

## 6. 关键设计决策

### D1 — 模型完全外置，APK 里一个权重都没有

**问题**：PP-OCR 的权重加起来 30–100 MB，塞进 APK 会让包体翻倍；而且换一个语言就得重新打包。

**做法**：APK 只带代码，模型放 `Android/data/<包名>/files/models/`，APP 启动时扫描。每个模型包用 `model.json` 描述自己（语言、版本、推理参数）。

**代价**：首次使用必须自己放模型（这是最大的使用门槛，所以做了三条导入路径：APP 内文件选择器、adb push、文件管理器）。

**收益**：同一个 APK 能在 v5 / v6、日 / 英 / 韩之间任意切换，换模型不用重装；用户自己微调的权重也能直接放进去试。

### D2 — 沿用旧包名 `com.moe.starflow.ocr`

包名决定了 `Android/data/` 下的目录路径。改包名 = 老用户已经放好的模型全部「消失」（其实还在旧目录里，但新 APP 看不到）。升级体验优先于命名洁癖，所以包名保留，只在 `app_name` / 图标 / 界面上叫 OCRary。

### D3 — 「识别语言」不是偏好开关，是一次模型解析

**问题**：如果语言只是一个 Preference，用户选了韩语但装的是日文模型，结果就是一屏乱码——比报错更糟，因为用户不知道哪里错了。

**做法**：`RecResolver` 用三级判定把语言落到具体模型上：

```
① model.json 的 lang 命中            → 最可信，直接用
② 字典里数得出这种文字（假名/谚文/汉字/拉丁） → 通用大字典也能认日文
③ 都不满足                            → 不换模型，但标记 matched=false
                                      界面：红字「字典里没有谚文，认不了韩语」+ 识别按钮置灰
```

**为什么按字典数**：PP-OCR 能输出什么字，完全由字典决定。字典里没有谚文，模型再强也吐不出韩文。所以「字典覆盖」是唯一诚实的判据。

**代价**：判定是「表」级别的——字典里有谚文就当能认韩文，具体到某个字仍可能缺字。这个限制写进了 README 的已知问题，没有假装解决。

### D4 — 气泡合并用纯几何，不用语义模型

**问题**：PP-OCR 的检测是**文本行级**的，一个竖排气泡会被切成 3～8 列，直接列出来读起来是断的。

**备选**：
1. 引入 StarFlow 的完整合并模块（1800 行，含语义与版式规则）——太重，且和「模型可替换」的定位耦合；
2. 训练一个气泡检测模型——为了排版再引入一个模型，与「APK 不带权重」冲突；
3. **纯几何聚类**——只用框的位置和大小。

**选择 3**。理由：文本框本身就携带了足够的信息（间距、重叠、宽高比），而阈值只要相对于本页文字尺寸归一化，就能跨图复用。实测 15 个检测框 → 8 段，隔壁气泡（33 px 间距 vs 24 px 阈值）正确地没有被并进来。

**代价**：气泡挨得特别近时可能误并。所以保留「逐列」模式——一键切回原文，代价只是一个开关。

### D5 — 切换排版只重排，不重新识别

识别一次 0.3–1 s，排版是纯内存计算（微秒级）。所以 `MainActivity` 缓存 `lastResult.blocks`，切模式只调 `renderList()`。这让「整句 / 逐列对照」变成一个可以随手点的开关，而不是一次重新跑模型。

顺带的好处：设置页改「阅读顺序」回到首屏时也能立刻重排（`onResume` 里重排），不需要重新识别。

### D6 — View 体系 + ViewBinding，不上 Compose

**理由**：项目要复用的引擎是纯 Kotlin/Java，与 UI 框架无关；界面只有 4 个页面、结构简单；View 体系在这个体量下包体更小、Robolectric 截图测试更稳定（`@GraphicsMode(NATIVE)` 下真 Skia 渲染）。Compose 的收益（声明式、状态管理）在这里体现不出来，成本（BOM 版本、编译时间、截图测试链路）却是实打实的。

### D7 — 系统栏内边距手写，不靠主题

`targetSdk 35` 起 Android 15 强制 edge-to-edge。默认主题不会帮你躲状态栏，表现就是「标题被状态栏盖住、右上角按钮点不到」（上半截落在状态栏手势区，点击被系统吃掉）。

`UiKit.applyInsets()` 的做法：让 Toolbar 自己向下长出状态栏高度、背景铺满该区域，根布局只吃左右 + 底部内边距。语言页是整块渐变主视觉，所以用 `applyHeroInsets()` 把内边距加在 hero 自己身上。

### D8 — 测试用「同一份引擎 + JVM 版 ONNX Runtime」

没有真机、没有 KVM 跑模拟器，但不能拿「看着差不多」充数。做法：

- `Robolectric` 提供真实的 Android `Bitmap`/`Canvas`（`GraphicsMode.NATIVE`，真 Skia，不是 mock）；
- `onnxruntime` 的 JVM 版加载**同一批 ONNX 文件**，API 与 Android 版一致；
- 调用链就是 `OcrPipeline.run()`，没有另写 Python 复现。

所以测试里的文本、坐标、耗时都来自真实推理。详见 [`docs/TESTING.md`](TESTING.md)。

---

## 7. 工程约束怎么落到代码

### 7.1 线程模型

| 位置 | 线程 |
|---|---|
| 推理 | `Dispatchers.Default`（`OcrPipeline.run` 是 suspend，内部同步执行） |
| ORT 会话 | 引擎内部 `synchronized(lock)`，避免 det/rec 并发抢会话 |
| 会话加载 | 首帧识别前完成，模型指纹变化时按需重建 |
| UI | 只在主线程更新 View；`running` 标志防重入 |

### 7.2 内存

- 图片按长边 3200 降采样解码（`ImageLoader`），避免 4000 万像素原图直接 OOM；
- 裁剪图用完立即 `recycle()`（`try/finally`）；
- 上一张图切走时 `recycle()` 旧 Bitmap；
- `largeHeap=true` + `PpRecRecognizer.withMemoryGuard` 兜底；
- 批大小固定 6（上游是 16），峰值内存换稳定性。

### 7.3 失败要能解释

这个项目里「报错」的地方都要求带人话原因，而不是抛 NPE：

| 场景 | 用户看到 |
|---|---|
| 没有 det 模型 | `未找到检测模型：/…/models/det` |
| rec 缺字典 | `识别模型缺少字典：/…/models/rec/xxx` |
| 字典认不了所选语言 | `字典里没有谚文，认不了韩语。换一个模型，或把语言改回「自动」` |
| 后端与语言不匹配 | `manga-ocr 只有日文权重，认不了英语；请在设置里改用 PP-OCR 后端` |
| ONNX 加载失败 | 设置页显示 ORT 原始报错 |

出问题时用户点「日志 → 分享」，拿到的是一份含设备、模型目录树、配置、上次识别、完整日志的 txt，不用来回问。

---

## 8. 扩展点

| 想做的事 | 改哪里 | 大致工作量 |
|---|---|---|
| 加一种语言（如俄文） | `OcrLanguage` 加枚举 + 字形 + 颜色；`DictCoverage` 加字符区间；`RecResolver.rank` 加覆盖度权重 | 半天，不用动引擎 |
| 换检测/识别模型 | 只放文件，不改代码（`model.json` 描述参数） | 0 |
| 加第三个后端 | 实现 `Backend` 分支 + 一个 `runXxx()`；界面加一个单选 | 1 天（参考 `runManga`） |
| 调排版策略 | `LayoutMerger` 的 6 个常量 + 单测 | 1 小时，单测会告诉你并过头了没 |
| 换整体 UI | `ocr/ui` + `res/layout`，不碰引擎 | 按页面算 |
| 接入批量识别（多图） | `OcrPipeline.run` 已是 suspend 纯函数，外面套循环 + 进度回调 | 半天 |

---

## 9. 读代码顺序

想读懂这个项目，按这个顺序看最快（约 1 小时）：

1. `ocr/OcrPipeline.kt`（157 行）—— 先看入口，知道一次识别经过谁；
2. `ocr/model/ModelStore.kt` + `ModelPack.kt` —— 模型从哪来、怎么被认出来；
3. `ocr/model/RecResolver.kt` —— 语言怎么落到具体模型（20 行核心逻辑）；
4. `manga/engine/PPOcrV6Engine.kt` 的 `runOCR()`（660–818 行）—— 引擎主流程，其它 1200 行是细节；
5. `ocr/layout/LayoutMerger.kt` —— 排版，纯函数，好读；
6. `ocr/ui/MainActivity.kt` —— 界面怎么把这些串起来；
7. 测试：`LayoutMergerTest` → `LanguageTest` → `RealOcrTest` —— 用断言反推设计意图。

---

## 10. 取舍与已知限制

| 限制 | 原因 | 影响 |
|---|---|---|
| 只支持 PP-OCR 系列 ONNX | 引擎按 DB det + CTC rec 编写 | PaddleOCR 的 `.pdmodel` 需先导出 ONNX |
| 仅 arm64-v8a | ONNX Runtime 预编译库按 ABI 分包，64 位手机占绝大多数 | x86 模拟器装不上，需改 `abiFilters` 重编 |
| 纯 CPU | 没做 NNAPI/GPU EP，端侧兼容性优先 | 1920×3173 约 0.5–1 s，540×720 约 0.35 s |
| 合并是几何的 | 见 D4 | 极近的气泡可能误并，切「逐列」可核对 |
| 竖排转正是几何规则 | 高 ≥ 宽×1.5 触发 | 竖排韩文招牌这类版式可能转错，设置里可关 |
| 语言判定是表级别 | 见 D3 | 大字典里个别字缺失仍会错 |
| 测试不在真机 | 沙箱无 KVM | 用 Robolectric + JVM ORT 替代，结论一致但耗时不同 |

---

## 11. 与上游 StarFlow 的差异

复用的是**算法**，改的是**模型的来源**这一层：

| 项 | StarFlow | OCRary |
|---|---|---|
| 模型位置 | `assets/ppocrv6/*` 打包进 APK | `Android/data/.../files/models/`，运行时扫描 |
| 参数来源 | SharedPreferences 滑块 | 模型包 `model.json` |
| rec 预处理 | 常量 48 / 0.5 / `x` | 可配置，默认同上 |
| cls 步骤 | 已删除 | 补回（可选） |
| 裁剪转正 | 固定开启 | 可关 |
| 检测入口 | 仅 `runOCR` | 新增 `detAndCrop()`，供 manga-ocr 复用 |
| 业务功能 | 翻译、擦除、阅读器 | 全部移除 |

引擎代码以 LGPL-3.0 继承，详见 `LICENSE`。
