# Fcitx5 手写模块 Step 0 审计报告

- **审计对象**：浩科版 fcitx5-android（`zh1414319052-lgtm/fcitx5-android-haoke`，0.1.3-haoke.9）
- **审计范围**：仅手写模块——3 个 Kotlin 文件 + 2 个 JSON 数据文件 + 相关许可文本。不审计浩科版其他改动（九键、Rime、平板布局等均不在本次审计范围内）。
- **审计日期**：2026-12-27（UTC+8）
- **审计方式**：浅克隆 + 全文通读 + grep 模式扫描 + JSON 结构解析 + 上游原始文件哈希比对
- **审计结论：有条件通过**——手写模块本身干净、离线、许可无阻断（自用阶段）；唯一条件是 Step 2 移植时必须连同许可文本与来源声明一起引入，并处理一处外部依赖（见 §2.4 与 §5）。
- **本次审计不涉及任何密码、密钥、Token。**

---

## 0. 审计基线（可复现）

| 项目 | 值 |
|---|---|
| 克隆位置 | `~/workspace/fcitx5-handwriting/audit/src/haoke`（`git clone --depth 50`） |
| HEAD 提交 | `46396238b6d5aac6b6a3c3b1d5dff13668a63cd1` |
| HEAD 说明 | `Release 0.1.3-haoke.9 source for the Android keyboard`，2026-12-18 17:57:14 +0800，作者 HK |
| 默认分支 | `haoke/stable` |
| 上游基线 | 官方 fcitx5-android 0.1.3（仓库自述；commit 历史中可见上游提交，如 `048f581 Bump 0.1.3`） |

---

## 1. 作者核查

### 1.1 元数据（GitHub API，2026-12-27 实测）

| 项目 | 值 |
|---|---|
| 仓库 | `zh1414319052-lgtm/fcitx5-android-haoke`，fork（`fork: true`） |
| 建仓时间 | **2026-11-07T02:36:39Z**（约 7 周前，很新） |
| 最后推送 | 2026-12-18T09:57:30Z；仓库 `updated_at` 2026-12-24T14:13:50Z |
| Star | **1** |
| Fork | **0** |
| Watcher | 1 |
| Open issues | 0 |
| 仓库大小 | 40,608 KB |
| GitHub 自动识别的仓库许可 | LGPL-2.1（见 1.3 说明） |
| Releases（API） | **7 个**：haoke-v0.1.3.1（2026-11-07）→ haoke-v0.1.3.7（2026-12-14）；**没有 .8 / .9 的 Release 对象**，但 tag `haoke-v0.1.3.9` 存在且 HEAD 提交即 .9 源码 |
| Tags（本地克隆） | `0.1.3`、`haoke-v0.1.3.1` … `haoke-v0.1.3.7`、`haoke-v0.1.3.9`（注意：无 `haoke-v0.1.3.8`） |
| 贡献者（API，全量） | 上游作者占绝大多数：rocka 1455、berberman 403、transifex-integration[bot] 27……**zh1414319052-lgtm 本人仅 9 次**；本地浅克隆（depth 50）中作者分布：Rocka 30、HK 9、iovxw 8、rocka 1、Steve Liu 1 |

### 1.2 Commit 活跃度（本地浅克隆，depth 50）

- 最近 15 条提交：HEAD `4639623`（.9）→ `17c7c0a`（.7 文档同步）→ `0a12a0d`（.7：离线手写等）→ `c4409cd`（.6）→ `9d4bbfd`（.5）→ `3cb7ff5`（.4）→ `ffb4e3d`（.3）→ `e8a01dd`（.2）→ `1bff48c`（.1）→ 上游提交。
- 浩科本人提交集中在 2026-11-07 至 2026-12-18，约 9 个提交，均为大杂烩式 release 提交（单提交包含多项功能）。
- **手写模块 3 个 kt 文件 + 2 个 JSON + 许可文本全部由同一提交引入：`0a12a0d`（0.1.3-haoke.7，2026-12-14）**，此前版本无手写代码。

### 1.3 一句话可信度判断

**可信度低——个人新 fork、仅 1 star / 0 fork / 建仓 7 周、作者本人仅 9 提交且手写模块系单提交一次性引入，不能凭作者声誉背书；但本次审计不依赖信任作者，而是逐字节核对了代码与上游数据（代码干净、两份 JSON 与上游 `dist/` 字节级一致、许可文本与上游原始文件一致），因此“不信任作者”不构成阻断，只要求 Step 2 严格按 §5 清单原样摘取、不多拿一行。**

补充说明两处元数据不一致（均不阻断，仅记录）：
- GitHub API 把仓库许可识别为 **LGPL-2.1**，而仓库描述写的是 “GPL-3.0-only source”——这是 GitHub 自动检测（上游 fcitx5-android 自带 LGPL 文件）与作者自述的不一致，与手写模块无关；手写文件自带 `SPDX-License-Identifier: GPL-3.0-only` 文件头，以文件头为准。
- `.9` 只有源码提交与 tag，GitHub 上无对应的 Release 对象（.8 既无 tag 也无 Release），.9 是否发布过 APK 无法从 API 验证；本次审计只认源码，不认 APK。

---

## 2. 源码安全审计（3 个文件，全文通读 + grep）

文件位置：`app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/`

| 文件 | 行数 | 大小 | SHA-256 |
|---|---|---|---|
| `HanziHandwritingEngine.kt` | 626 | 23,959 B | `aba29f93015cc7243b653d14201c3e11caa5d1af75fa261d0dd946d67fc8ead2` |
| `HandwritingCanvasView.kt` | 211 | 7,667 B | `85feda78d8193564b746cc48b642226ff7dccf40864fb34551b9fc3540dc2d2a` |
| `HandwritingWindow.kt` | 424 | 17,405 B | `b9f2a1a82a0b7edbb92d3304e3eb90a34a3f69c8db3f20e18bed22009f4b3abc` |
| 合计 | 1,261 | — | — |

### 2.1 审查方法

全文通读 3 个文件（1,261 行），并对以下模式做 grep 扫描（命令：`grep -n -E "<模式>" *.kt`，在 handwriting 目录下执行）：

`HttpURLConnection|OkHttp|Retrofit|URL\(|Socket|WebSocket|InetAddress|DexClassLoader|PathClassLoader|ClassLoader|Class\.forName|Method\.invoke|reflect|ClipboardManager|getSystemService.*CLIPBOARD|startService|Service|JobScheduler|WorkManager|AlarmManager|BroadcastReceiver|ContentResolver|SharedPreferences|getExternal|WRITE_EXTERNAL|READ_EXTERNAL|System\.load|Runtime\.exec|ProcessBuilder|TelephonyManager|LocationManager|getDeviceId|AdvertisingId|Firebase|Analytics|Log\.d|Timber\.`

另查全部 `import` 与全部文件/网络/Service 相关调用（`open\(|File\(|assets|Context\.`）。

### 2.2 逐项结论

| 检查项 | 结论 | 证据 |
|---|---|---|
| 网络请求 | **未发现** | 无任何 Http/URL/Socket/WebSocket 导入与调用；唯一 I/O 是 `HanziHandwritingEngine.kt:209` 的 `context.assets.open(assetPath)`（读本地 assets） |
| 反射调用 | **未发现** | 无 `reflect`、`Class.forName`、`Method.invoke`、`ClassLoader` |
| 文件外泄 / 写文件 | **未发现** | 无 `File(` 写操作、无 `getExternal*`、无 `ContentResolver`、无 `SharedPreferences`；唯一读操作是 assets 内两份 JSON |
| 动态加载字节码 | **未发现** | 无 `DexClassLoader` / `PathClassLoader` / `System.load` / `Runtime.exec` / `ProcessBuilder` |
| 剪贴板读取 | **未发现** | 无 `ClipboardManager`；候选字上屏走的是输入法自身的 `KeyAction.CommitAction(ch)`（`HandwritingWindow.kt` 候选点击与标点点击处），即正常 commitText 流程，不是剪贴板 |
| 后台常驻服务 | **未发现** | 无 Service / JobScheduler / WorkManager / AlarmManager / BroadcastReceiver；识别用 `service.lifecycleScope` 协程（`HandwritingWindow.kt:253-275`），`onDetached()` 中取消 `preloadJob` 与 `recognizeJob`（`HandwritingWindow.kt:414-418`），随窗口销毁而结束 |
| 多余权限 / 行为 | **未发现** | 手写模块不声明任何权限；`app/src/main/AndroidManifest.xml` 全仓仅有 `VIBRATE`、`POST_NOTIFICATIONS`、`${applicationId}.permission.PLUGIN`（签名级插件权限）三项 `uses-permission`，**无 `INTERNET`**；且这三项均为上游 fcitx5-android 本身已有，非手写新增 |
| 日志外泄 | **未发现** | 仅有的日志是 `HanziHandwritingEngine.kt:193/196/199` 的 `Timber.w/i`，内容只有“加载失败”和“mmah=…/orig=…”两个数据集条数，**不记录笔画坐标与识别内容** |
| 数据持久化 | **未发现** | 笔画只保存在 `HandwritingCanvasView` 内存 `strokes` 列表中，点候选字后 `canvasView.clear()` 清空；不写盘、不上传 |

### 2.3 三个文件的行为摘要（通读确认）

- **`HanziHandwritingEngine.kt`**（`object` 单例）：纯离线几何匹配算法。`ensureLoaded()` 懒加载两份 assets JSON（`loadAssetDataset`，第 209 行）；`parseDatasetJson()` 解析 `{"chars": [[字, 笔画数, 子笔画数, 偏移], …], "substrokes": "<Base64>"}`；`decodeBase64Compact()` 为手写 Base64 解码器——**解码的是数据字节（子笔画描述符），不是可执行代码**，解码结果只进 `ByteArray` 参与打分；`recognize()`/`matchDataset()` 为方向/长度/位置三维动态规划打分（CubicCurve2D 贝塞尔查表），双数据集融合（MMAH 分数 ×1.08、双库命中 +0.18）。无任何 I/O、无状态外泄。
- **`HandwritingCanvasView.kt`**：纯画布 View。触摸画贝塞尔笔画（支持手写笔压感系数 0.75–1.35）、米字格虚线、撤销/清空；笔画变化时通过 `onStrokesChanged` 回调把笔画快照（内存 `PointF` 列表）交给 Window 识别。无网络、无存储。
- **`HandwritingWindow.kt`**：输入法内嵌窗口（`InputWindow.ExtendedInputWindow`）。画布 + 横向候选条 + 清除/退格/空格/回车侧栏；空闲时显示常用标点（`T9PinyinCatalog.idlePunctuations`）；识别在 `Dispatchers.Default` 后台协程跑，有代际号（`recognizeGen`）防旧结果覆盖。窗口依附输入法服务生命周期，无独立进程/服务。

### 2.4 发现的问题（非安全问题，是移植注意事项）

1. **外部依赖（必须处理）**：`HandwritingWindow.kt:330` 引用 `T9PinyinCatalog.idlePunctuations`——这是浩科版九键模块的类，**不在本次 3 文件清单内**。Step 2 移植时要么一并确认该符号在目标 fork 是否存在，要么把空闲标点改成手写模块自带的常量列表（推荐后者，避免拖入九键代码）。其余引用（`FcitxInputMethodService`、`InputWindowManager`、`CommonKeyActionListener`、`Theme`/`ThemeManager`、`AppPrefs`、`AutoScaleTextView`、`ScriptTypeface`、`ToolButton`）均为上游 fcitx5-android 0.1.3 已有 API，移植时逐一核对目标 fork 是否同名存在即可。
2. **接线不在清单内（预期内）**：手写入口分布在 3 处——`InputView.kt:545`、`KawaiiBarComponent.kt:342-343`、`CommonKeyActionListener.kt:234`（均为 `windowManager.attachWindow(HandwritingWindow())`），另有 `TrialKeyboard.kt` 与 `QuickStartFragment.kt` 的 `"handwriting"` 注册。Step 2 需在目标 fork 里自写等价接线，不属于本次摘取范围。
3. **字符串与图标资源不在清单内（预期内）**：11 条 `handwriting_*` 字符串（`app/src/main/res/values/ui_strings.xml:170-180`，如 `handwriting_panel_title`、`handwriting_canvas_hint`、`handwriting_load_failed` 等）与图标 `ic_baseline_draw_24.xml`、`ic_baseline_undo_24.xml`、`ic_baseline_keyboard_24.xml` 需随移植补齐，否则编译不过。
4. **README 的一处数字与实测不符（上游原文如此，非浩科篡改）**：见 §3.3。

---

## 3. 数据资产审计

文件位置：`app/src/main/assets/bundled/handwriting/`

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `mmah.json` | 827,350 B | `287943446fe52cef43df1ba47619a3c040e5924b6031b90939e880711dbc70ae` |
| `orig.json` | 1,298,453 B | `cfa03c1506f1d69b7e2b0dabfb7a0d3dcc02321954d4bcad3a61d6d703a3118a` |

### 3.1 结构（Python `json.load` 全量解析）

两文件均为同一结构，顶层仅两个键：

```json
{ "chars": [[ "<汉字>", <笔画数 int>, <子笔画数 int>, <子笔画偏移 int> ], …],
  "substrokes": "<Base64 字符串>" }
```

| 文件 | `chars` 条目数 | 去重后汉字数 | `substrokes` Base64 长度 | 子笔画总数（各条目第 3 项之和） | 笔画数范围 | 畸形条目 |
|---|---|---|---|---|---|---|
| `mmah.json` | **9,507** | 9,507 | 625,972 字符，全 Base64 字符集 | 156,493 | 1–33 | 0 |
| `orig.json` | **15,652** | 10,607 | 964,608 字符，全 Base64 字符集 | 241,152 | 1–36 | 0 |

- 文件头示例（`mmah.json` 前 200 字节）：`{ "chars": [\n["丿",1,2,0],\n["丶",1,1,6],\n["乙",1,4,9], …`；`orig.json` 同理以 `["一",1,1,0]` 开头。
- 全部条目均为 `[1 个汉字字符串, int, int, int]` 四元组，无其他字段，无嵌套对象。
- 可疑载荷扫描（对文件全文不区分大小写检索 `http://`、`https://`、`<script`、`eval(`、`exec(`、`javascript:`、`__proto__`、`onload`、`base64,`、`data:`）：**零命中**。Base64 串经正则校验仅含标准 Base64 字符，解码后为 3 字节/子笔画的方向-长度-中心点数值，无代码特征。

### 3.2 与上游一致性（字节级验证）

上游 `gugray/HanziLookupJS` 的 `dist/` 目录含同名两文件（GitHub Contents API，2026-12-27 实测）：

| 文件 | 上游 `dist/` 大小 | 上游 SHA-256（现拉取 `raw.githubusercontent.com` 实测） | 与浩科版比较 |
|---|---|---|---|
| `mmah.json` | 827,350 B | `287943446fe52cef43df1ba47619a3c040e5924b6031b90939e880711dbc70ae` | **字节完全一致** |
| `orig.json` | 1,298,453 B | `cfa03c1506f1d69b7e2b0dabfb7a0d3dcc02321954d4bcad3a61d6d703a3118a` | **字节完全一致** |

结论：**两份数据文件未经浩科修改，是上游 HanziLookupJS `dist/` 原样分发的数据**，与 Make Me a Hanzi / HanziLookup 数据特征一致（mmah 9,507 字带空间中心点、orig 多笔顺样本；结构与上游 README “The two data files” 一节描述完全吻合）。

### 3.3 一处数字出入（记录，不阻断）

- 浩科版 `HanziHandwritingEngine.kt` 文件头注释与 README 均称 orig 为 “15,652 条 / 10,657 字”。
- 实测：`orig.json` 条目数 15,652（吻合），但去重后汉字数为 **10,607**，不是 10,657，相差 50 字。
- 溯源：上游 `HanziLookupJS` README 原文即写 “10,657 characters … resulting in a total of 15,652 entries”，且上游 `dist/orig.json` 实测去重后同样是 10,607 字——**这是上游 README 自身的数字错误（或计数口径差异），浩科只是照抄了上游说法，数据本身与上游字节一致**。不影响识别功能，不构成篡改证据。

---

## 4. 许可核对（最重要）

### 4.1 亲自核实：`gugray/HanziLookupJS` 原始 LICENSE 文件到底写了什么

**核实方法**：直接拉取 `https://raw.githubusercontent.com/gugray/HanziLookupJS/master/LICENSE` 全文（1,227 行，2026-12-27 实测），并比对哈希。

**核实结果**：
- 该文件全文即 **GNU General Public License Version 3, 29 June 2007**（第 0 行标题 `GNU GENERAL PUBLIC LICENSE`，第 2 行 `Version 3, 29 June 2007`，第 5 行 `Copyright (C) 2007 Free Software Foundation, Inc.`），自第 127 行起为完整 GPLv3 条款（0. Definitions … 6. Conveying Non-Source Forms 等）。
- 其 SHA-256 为 `589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2`，与浩科版捆绑的 `LICENSE-HanziLookup-GPL3.txt` **字节完全一致**（见 4.2）。
- 上游 README “License” 一节（亲自拉取原文）明确写道：*“This Javascript library is derived from Jordan Kiang's original HanziLookup. In compliance with the original, it is licensed under GNU GPL. This license covers both the code and the original data in `orig.json`.”* 并说明 `mmah.json` 适用 Arphic Public License（见 `LICENSE-APL`）。
- **关于 “NOASSERTION” 的澄清**：GitHub 仓库页对 HanziLookupJS 的许可标注为 NOASSERTION，意思是 GitHub 的自动许可检测**没有识别出** SPDX 标识（该仓库 README 与代码均未写 SPDX 标识符，LICENSE 文件名本身无版本后缀），**不是作者声明“无许可”**。仓库实际同时带有 `LICENSE`（GPLv3 全文）与 `LICENSE-APL` 两个许可文件，且 README 明确声明 GPL。**因此“NOASSERTION 与 GPL v3 存在矛盾”的说法不成立——矛盾只存在于 GitHub 的自动检测元数据与仓库实际文件之间，原始 LICENSE 文件本身就是 GPLv3，浩科版主张的 GPL v3 是正确的。**（另：GitHub API 对该仓库 `license` 字段返回 null，亦为同一检测机制的结果，不是作者声明。）

### 4.2 浩科版许可文件核对

| 文件 | SHA-256 | 核对结果 |
|---|---|---|
| `app/src/main/assets/bundled/handwriting/LICENSE-HanziLookup-GPL3.txt`（674 行，35,141 B） | `589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2` | **与上游 `LICENSE` 字节完全一致**（GPLv3 全文） |
| `third-party/handwriting/LICENSE-HanziLookup-GPL3.txt` | `589ed823…bad2`（同上） | 与 assets 内副本一致（同一文件两份存放） |
| `app/src/main/assets/bundled/handwriting/LICENSE-MMAH-APL.txt`（58 行，6,901 B） | `3a5e90c0957524a89e48203febcd4492ca4393678abaa7e5b4d70f3ff32b386d` | **与上游 `LICENSE-APL` 字节完全一致**（Arphic Public License 全文，版权方 Arphic Technology Co., Ltd. 1999） |
| `third-party/handwriting/LICENSE-MMAH-APL.txt` | `3a5e90c0…386d`（同上） | 与 assets 内副本一致 |
| `third-party/handwriting/README-HanziLookupJS.md` | `343cd69d200403ae655e837f57e66c8eaca18bb1688a90994a7b74df31a3c499` | 内容为上游 README 全文转载（含 “The two data files” 与 “License” 两节，见 §3.2/§4.1 引文），来源标注完整 |
| 根目录 `COPYING.HAOKE`（35,147 B） | `8ceb4b9ee5adedde47b31e975c1d90c73ad27b6b165a1dcd80c7c545eb65b903` | 实质为 GPLv3 全文，仅 “How to Apply These Terms” 模板占位符写法不同：上游用 `<one line…>` / `<year>` / `<program>`，浩科版改写为 `{one line…}` / `{year}` / `{project}`（`diff` 仅 634–635、655 行 3 处，占位符替换，不涉及任何许可条款）；**但注意：该文件与上游 LICENSE 不再字节一致，Step 2 移植时应以字节一致的 `LICENSE-HanziLookup-GPL3.txt` 为准，不要用 `COPYING.HAOKE` 充当 GPL 文本** |

另：浩科 README 第 61 行声明“整合发行采用 GPL-3.0-only，见 COPYING.HAOKE……手写识别模块开源许可归档于 third-party/handwriting（HanziLookupJS GNU GPL v3 与 Make Me a Hanzi Arphic Public License）”，与实测文件一致；第 35 行对手写模块的描述（“纯 Kotlin 移植开源 HanziLookupJS（GNU GPL v3）……mmah.json（Arphic Public License，9,507 字）与 orig.json（15,652 条）”）与实测一致（除 10,657 字一数沿用上游 README 的误差外，见 §3.3）。

### 4.3 许可结论

**明确结论如下（本节为本次审计最重要的结论）：**

1. **上游许可事实**：HanziLookupJS 的算法与 `orig.json` 数据为 **GNU GPL v3**（LICENSE 文件全文即 GPLv3，README 亦明确声明）；`mmah.json` 数据为 **Arphic Public License**（上游 LICENSE-APL 文件，允许复制、分发与修改，条件是保留许可文件、按同等条件再分发）。GitHub 的 NOASSERTION 只是自动检测未识别，不改变上述事实。
2. **浩科版许可文件真实**：其 GPLv3 文本与 APL 文本均与上游原始文件字节一致，未被篡改；3 个 kt 文件头均标 `SPDX-License-Identifier: GPL-3.0-only`。
3. **自用阶段（只装自己两台设备、不公开发布、不对外分发 APK、不发公开链接）：无阻断。** GPLv3 第 2 条明确：制作、运行、传播“不 convey（不向他人提供副本）”的受保护作品**不受任何条件限制**；APL 亦不限制私人使用。仅在自己设备上安装使用，不触发任何许可义务。
4. **未来公开发布（发布 Release APK、公开 fork 仓库、发公开链接、向他人提供 APK 均属“convey”）时必须满足的条件**：
   - 整个 fork 作品按 **GPL-3.0-only** 发布（上游 fcitx5-android 本身即 GPL-3.0-only，浩科版亦如此声明；手写模块的 GPLv3 要求衍生作品整体以 GPLv3 许可）；
   - 随发布提供**完整对应源码**（Corresponding Source，GPLv3 §6：含手写模块源码与两份 JSON 数据文件，不得只发 APK）；
   - 保留全部版权与许可声明：3 个 kt 文件头的 SPDX 标识、两份许可文本（GPLv3 与 APL）随代码/数据一并提供，并在显著位置标注修改内容与日期（GPLv3 §5a）；
   - `mmah.json` 须继续满足 APL 条件（保留 `LICENSE-MMAH-APL.txt`，按 APL 条款再分发）；
   - 不得附加超出 GPLv3 §7 允许范围的额外限制；不得以闭源方式分发。
   - 建议：公开发布前把 `docs-LICENSES.md`（本次交付物之二）放入 fork 的 `docs/` 目录，并核对 fork 根目录 LICENSE/COPYING 文件与 GPLv3 文本一致（不要直接复用浩科 `COPYING.HAOKE` 的占位符改写版）。

---

## 5. 最小化引入清单（Step 2 允许摘取的精确文件）

仅以下文件允许从浩科版摘取；**不含浩科版其他任何改动**（九键、双拼、Rime、平板布局、主题、设置项等一律不取）。

| # | 浩科版内路径 | 用途 | 大小 | SHA-256 |
|---|---|---|---|---|
| 1 | `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HanziHandwritingEngine.kt` | 识别引擎 | 23,959 B | `aba29f93015cc7243b653d14201c3e11caa5d1af75fa261d0dd946d67fc8ead2` |
| 2 | `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingCanvasView.kt` | 手写画布 | 7,667 B | `85feda78d8193564b746cc48b642226ff7dccf40864fb34551b9fc3540dc2d2a` |
| 3 | `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingWindow.kt` | 手写面板窗口 | 17,405 B | `b9f2a1a82a0b7edbb92d3304e3eb90a34a3f69c8db3f20e18bed22009f4b3abc` |
| 4 | `app/src/main/assets/bundled/handwriting/mmah.json` | MMAH 字典数据 | 827,350 B | `287943446fe52cef43df1ba47619a3c040e5924b6031b90939e880711dbc70ae` |
| 5 | `app/src/main/assets/bundled/handwriting/orig.json` | HanziLookup 原始字典数据 | 1,298,453 B | `cfa03c1506f1d69b7e2b0dabfb7a0d3dcc02321954d4bcad3a61d6d703a3118a` |
| 6 | `app/src/main/assets/bundled/handwriting/LICENSE-HanziLookup-GPL3.txt` | GPLv3 全文（与上游 LICENSE 字节一致） | 35,141 B | `589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2` |
| 7 | `app/src/main/assets/bundled/handwriting/LICENSE-MMAH-APL.txt` | Arphic Public License 全文（与上游 LICENSE-APL 字节一致） | 6,901 B | `3a5e90c0957524a89e48203febcd4492ca4393678abaa7e5b4d70f3ff32b386d` |
| 8 | `third-party/handwriting/README-HanziLookupJS.md` | 上游 README 转载（来源与许可说明） | — | `343cd69d200403ae655e837f57e66c8eaca18bb1688a90994a7b74df31a3c499` |

Step 2 另需**自写/补齐、不属于摘取范围**（见 §2.4）：入口接线（仿 `InputView.kt:545` 等三处）、11 条 `handwriting_*` 字符串、`ic_baseline_draw_24` 等图标、以及把 `T9PinyinCatalog.idlePunctuations` 替换为自带标点列表。移植完成后须逐文件重算 SHA-256 与上表核对一致。

---

## 6. 审计局限声明

- 本次审计只覆盖手写模块的 3 个 kt 文件、2 个 JSON 与许可文本；**未审计浩科版其余全部代码**，不对其整体安全性、可信度作结论。
- 审计基于源码静态审查与公开上游文件比对，未做动态运行、未安装 APK、未做网络抓包；“离线”结论来自代码层面无网络调用 + Manifest 无 INTERNET 权限。
- 许可结论为基于公开许可文本的核查意见，不是法律意见；公开发布前如有疑虑请咨询专业人士。
- 审计期间未修改浩科仓库任何内容（只读克隆于 `~/workspace/fcitx5-handwriting/audit/src/haoke`，未提交、未推送）。

---

## 附录：关键证据命令

```bash
# 克隆与 HEAD
git clone --depth 50 https://github.com/zh1414319052-lgtm/fcitx5-android-haoke.git haoke
git log -1 --format='%H %ad %an %s' --date=iso   # 46396238b6d5aac6b6a3c3b1d5dff13668a63cd1 2026-12-18 17:57:14 +0800 HK Release 0.1.3-haoke.9 source for the Android keyboard
# 行数与哈希
wc -l app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/*.kt   # 626 / 211 / 424
sha256sum app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/*.kt app/src/main/assets/bundled/handwriting/*
# 上游数据字节比对
curl -sO https://raw.githubusercontent.com/gugray/HanziLookupJS/master/dist/mmah.json
curl -sO https://raw.githubusercontent.com/gugray/HanziLookupJS/master/dist/orig.json
sha256sum mmah.json orig.json   # 与浩科版两份 JSON 的哈希完全相同
# 上游许可比对
curl -s https://raw.githubusercontent.com/gugray/HanziLookupJS/master/LICENSE | sha256sum
# 589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2（= 浩科版 LICENSE-HanziLookup-GPL3.txt）
curl -s https://raw.githubusercontent.com/gugray/HanziLookupJS/master/LICENSE-APL | sha256sum
# 3a5e90c0957524a89e48203febcd4492ca4393678abaa7e5b4d70f3ff32b386d（= 浩科版 LICENSE-MMAH-APL.txt）
```
