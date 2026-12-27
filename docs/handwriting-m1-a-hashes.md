# M1-A 手写移植落盘哈希记录（Step 2 M1-A）

## 来源与核对时间

- 移植来源：`C:\Users\Administrator\haoke-src`（Release 0.1.3-haoke.9）
- 核对时间：2026-12-27 10:56 +08:00
- 目标仓库：`C:\Users\Administrator\fcitx5-android`，分支 `m1-a-port`
- 基线提交：`3fdd10231353c7477a27f327a94a393dc19b7331`（brand: 墨聿 — 水墨企鹅图标 + 改名）
- 算法：SHA-256（十六进制小写）

## 逐文件哈希

### 原样复制（8 个，落盘后复算，与源一致）

| 文件 | SHA-256 |
| --- | --- |
| app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingCanvasView.kt | 85feda78d8193564b746cc48b642226ff7dccf40864fb34551b9fc3540dc2d2a |
| app/src/main/assets/bundled/handwriting/mmah.json | 287943446fe52cef43df1ba47619a3c040e5924b6031b90939e880711dbc70ae |
| app/src/main/assets/bundled/handwriting/orig.json | cfa03c1506f1d69b7e2b0dabfb7a0d3dcc02321954d4bcad3a61d6d703a3118a |
| app/src/main/assets/bundled/handwriting/LICENSE-HanziLookup-GPL3.txt | 589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2 |
| app/src/main/assets/bundled/handwriting/LICENSE-MMAH-APL.txt | 3a5e90c0957524a89e48203febcd4492ca4393678abaa7e5b4d70f3ff32b386d |
| third-party/handwriting/README-HanziLookupJS.md | 343cd69d200403ae655e837f57e66c8eaca18bb1688a90994a7b74df31a3c499 |
| app/src/main/res/drawable/ic_baseline_draw_24.xml | 92953bfdce1719147439e9b1cdf3545665985fab6319d4523d378265513f190a |

### 唯一修改（1 个）

| 文件 | 源 SHA-256 | 落盘新 SHA-256 |
| --- | --- | --- |
| app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingWindow.kt | b9f2a1a82a0b7edbb92d3304e3eb90a34a3f69c8db3f20e18bed22009f4b3abc | 01ab233c074774074fa1711684d5b5fb0a9e34973df07a8a3dd316a6ddc3ffa4 |

HandwritingWindow.kt 的修改内容：

1. 删除 `import org.fcitx.fcitx5.android.input.keyboard.T9PinyinCatalog`；
2. 在类内新增 `private val idlePunctuations = listOf(",", "。", "？", "！", "、", "：", "；", "“", "”")`；
3. `renderIdlePunctuations()` 中的 `T9PinyinCatalog.idlePunctuations.forEach` 改为 `idlePunctuations.forEach`。

## 字符串（3 个 strings.xml，各 11 条）

三个文件均在 `</resources>` 之前插入 11 条 `handwriting_*` 字符串，整行取自
`haoke-src/app/src/main/res/<qual>/ui_strings.xml`：

- app/src/main/res/values/strings.xml（源自 values/ui_strings.xml）
- app/src/main/res/values-zh-rCN/strings.xml（源自 values-zh-rCN/ui_strings.xml）
- app/src/main/res/values-zh-rTW/strings.xml（源自 values-zh-rTW/ui_strings.xml）

字符串名：handwriting_panel_title、handwriting_canvas_hint、handwriting_undo_stroke、
handwriting_back_keyboard、handwriting_clear、handwriting_backspace、handwriting_space、
handwriting_enter、handwriting_loading、handwriting_load_failed、handwriting_no_match。

每个文件中 `handwriting_` 出现次数均为 11。
