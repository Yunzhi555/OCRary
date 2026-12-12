# 模型：目录、格式、替换

OCRary 的 APK 里**没有任何权重文件**。所有模型都在外部目录，由使用者自己放进来。
这份文档说明放哪里、怎么写描述文件、怎么确认放对了。

---

## 1. 模型目录

```
Android/data/com.moe.starflow.ocr/files/models/
├─ det/                      检测模型（必需）
│  └─ ppocrv6-small/
│     ├─ model.onnx
│     └─ model.json
├─ rec/                      识别模型（必需，可并存多个语言/版本）
│  ├─ ppocrv6-small/
│  │  ├─ model.onnx
│  │  ├─ dict.txt
│  │  └─ model.json
│  ├─ ppocrv5-en/
│  └─ ppocrv5-korean/
├─ cls/                      方向分类（可选，不放就不做 180° 判别）
│  └─ ppocr-cls/
│     ├─ model.onnx
│     └─ model.json
└─ dict/                     公共字典，可被 rec 包引用
   └─ ppocrv5_dict.txt
```

首次启动会自动建好这四级目录，并写入 `README.txt` 与 `TEMPLATE-model.json` 作为模板。

---

## 2. 两种放法

| 放法 | 例子 | 识别规则 |
|---|---|---|
| **子目录 = 一个模型包**（推荐） | `rec/ppocrv6-small/{model.onnx, dict.txt, model.json}` | 名称/语言/参数读 `model.json` |
| **单文件直接放** | `rec/rec_japan.onnx` + `rec/rec_japan.txt` | 名称 = 文件名；语言从文件名猜（`japan`/`en`/`korean`）；参数用默认值 |

同一个分类目录下可以混用，也可以同时放很多个包（比如四个语言的 rec 各一个）——APP 会把它们都列出来，点哪个用哪个。

---

## 3. 文件格式要求

| 类型 | 格式 | 输入 | 说明 |
|---|---|---|---|
| det | PP-OCR 检测 ONNX（DB 后处理） | NCHW，动态尺寸 | 输出概率图即可 |
| rec | PP-OCR 识别 ONNX（CTC） | `3×48×W`（W 动态） | 输出 `[N,T,C]`，`C = 字典行数 + 2` |
| cls | PP-OCR 方向分类 ONNX | 常见 `3×48×192` 或 `3×80×160` | 自动读模型固定输入尺寸；二分类 0°/180° |

### 字典（rec 必需）

- 纯文本 `.txt`，**每行一个字符**，UTF-8 无 BOM；
- **不要**包含「空格行」——空格由 APP 固定补在末尾（PP-OCR 的 `use_space_char` 约定）；
- 行数必须满足 `输出类别数 = 行数 + 2`（blank + 字符 + space）。APP 自检会核对，不一致会红字提示「字典与模型不匹配」；
- 中日文模型用 `ppocrv5_dict.txt`（18385 类）或 `ppocrv6_dict.txt`（18710 类），**不要混用**；
- 专用小字典（en / korean）识别率明显高于通用大字典，能用就用专用的。

---

## 4. `model.json`（全部可选，缺省用默认值）

```json
{
  "name": "PP-OCRv6 small rec",
  "lang": "japan",
  "version": "PP-OCRv6_small",
  "note": "自己微调的版本，2026-12",
  "model": "model.onnx",
  "rec": {
    "height": 48,
    "input_name": "x",
    "mean": [0.5, 0.5, 0.5],
    "std": [0.5, 0.5, 0.5],
    "dict": "dict.txt"
  },
  "det": {
    "limit_side_len": 1200,
    "limit_type": "max",
    "thresh": 0.3,
    "box_thresh": 0.6,
    "unclip_ratio": 1.6,
    "max_candidates": 500,
    "use_dilation": true,
    "score_mode": "fast",
    "min_height": 30,
    "width_height_ratio": -1
  },
  "cls": { "height": 48, "width": 192, "thresh": 0.9 }
}
```

| 字段 | 作用 |
|---|---|
| `name` / `lang` / `version` / `note` | 设置页展示；`lang` 可选 `japan`/`en`/`korean`/`ch`/`zh`/`ru`/`multi` |
| `model` | 包内有多个 `.onnx` 时指定用哪个 |
| `rec.dict` | 字典路径，相对模型包目录；`../dict/xxx.txt` 指向公共字典 |
| `rec.height` | 识别输入高度，PP-OCR 移动端模型都是 48 |
| `rec.mean` / `rec.std` | 归一化参数，PP-OCR 全家 0.5 / 0.5 |
| `det.*` | DB 后处理参数，与 RapidOCR 的参数表一一对应 |
| `cls.*` | 只有模型输入尺寸不固定时才需要（固定尺寸会自动读） |

写错不会导致模型被丢弃：解析失败只在设置页显示「model.json 解析失败」，参数退回默认值。

---

## 5. 三种导入方式

### A. APP 内导入（不用连电脑）

1. 把模型文件解压到手机任意位置（下载目录即可）；
2. 打开 APP → 齿轮 →「导入文件」；
3. 选中同一个包里的 `.onnx` + `.txt` + `.json`（可多选）→ 选「检测模型 det」或「识别模型 rec」；
4. 导入后自动成为 `models/<kind>/<文件名>/` 下的一个新包。

重名不会覆盖，会自动加 `-2` 序号。

### B. adb 推送（批量、可脚本化）

```bash
adb push ./models/. /sdcard/Android/data/com.moe.starflow.ocr/files/models/
adb shell am force-stop com.moe.starflow.ocr
```

回到 APP →「重新扫描」。

### C. 文件管理器

部分文件管理器能访问 `Android/data/`（Material Files、MT 管理器等，需授权）。把 `models/` 整个拷到 `Android/data/com.moe.starflow.ocr/files/` 即可。

> Android 11+ 的系统文件选择器和 MTP 看不到 `Android/data`，这是系统限制，不是 APP 的问题。

---

## 6. 自检：怎么确认放对了

设置页「当前使用」进入时会自动对已选模型做一次**真实自检**（不是看文件在不在）：

1. 用 ONNX Runtime 创建一次会话——能创建说明文件没坏、算子支持；
2. 读输入输出张量形状；
3. rec 额外核对字典行数与输出类别数；
4. 全流程跑通才显示 `✓ 已加载`。

```
名称：PP-OCRv6 small rec
路径：/storage/emulated/0/Android/data/com.moe.starflow.ocr/files/models/rec/ppocrv6-small/model.onnx
语言：日文　版本：PP-OCRv6_small
备注：官方 v6 small 权重
加载：成功（输入 x=[-1x3x48x-1] · 输出=[-1x-1x18710] · 字典 18708 字 · 20 MB）
```

失败时显示 ORT 的原始报错，不吞异常。自检结果按「模型路径 + 大小 + 修改时间」缓存，换了文件会自动失效。

---

## 7. 语言与模型的关系

选语言不是存一个偏好，而是**换到能认这种字的模型上**（逻辑在 `RecResolver`，说明见 [ARCHITECTURE.md](ARCHITECTURE.md#d3--识别语言不是偏好开关是一次模型解析)）：

| 语言 | 判定条件 | 会选到哪种模型 |
|---|---|---|
| 日语 | 字典含假名 ≥ 40 个 | `lang: japan` 的包，或中日英通用字典 |
| 简体中文 | 汉字 ≥ 800 | `lang: ch` 的包，或通用字典 |
| 英语 | 26 个拉丁字母齐全 | `lang: en` 的包 |
| 韩语 | 谚文 ≥ 200 | `lang: korean` 的包 |
| 自动（默认） | — | 完全跟随你在设置里手动选中的模型 |

放一个模型包、在设置里点选中，语言会自动对齐到那个模型，避免两处设置打架。

---

## 8. 模型从哪来

- **PP-OCR 官方 ONNX 导出**：[ModelScope · RapidAI/RapidOCR](https://modelscope.cn/models/RapidAI/RapidOCR)（Apache-2.0）。
  det / rec / cls 与字典都在里面，按上文目录结构放即可。
- **自己微调**：用 PaddleOCR 训练后导出 ONNX（`paddle2onnx`），保持 DB det / CTC rec 的输入输出形状，就能直接被识别成一个模型包。
- **manga-ocr**（可选后端）：需要 `encoder_model.onnx` / `decoder_model.onnx` / `vocab.txt` 三件套，放 `models/mangaocr/`，路径固定。

> manga-ocr 是 ViT encoder + BART decoder 的 seq2seq 模型，**没有 CTC、没有 dict、没有 DB 检测**，
> 与 PP-OCR 的 det/rec/cls 不是同一套接口，不能互相塞。APP 里两套后端并存，互不干扰。

---

## 9. 常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 设置页列表是空的 | 目录不对 / 文件后缀不是 `.onnx` | 确认路径是 `Android/data/com.moe.starflow.ocr/files/models/rec/`，点「重新扫描」 |
| 「识别模型缺少字典」 | 包里没有 `.txt`，`model.json` 也没指 | 放 `dict.txt` 或加 `"dict": "../dict/xxx.txt"` |
| 「字典与模型不匹配」 | 行数 + 2 ≠ 输出类别数 | 换配套字典（v5 配 v5、v6 配 v6） |
| 识别出 0 行 | 模型与图片语言不符（拿英文模型认日文） | 看诊断报告里「实际使用 / 判定依据 / 字典覆盖」 |
| 满屏乱码 | 字典不对（用错语言的字典） | 同上，换包 |
| 「字典里没有谚文，认不了韩语」 | 语言选了韩语，但只有中日英模型 | 放 korean rec 包，或把语言改回「自动」 |
| 装了新版 APP，模型没了 | 包名变了 | 本 APP 沿用旧包名，正常覆盖安装不会丢；如自行改包名需重新放 |

出问题时：设置页 →「运行日志与诊断」→ 分享，把 txt 发出来即可定位。
