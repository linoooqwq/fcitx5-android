# Step 2 准备事项（记录，未开始）

> 来源：Step 0 审计报告 §2.4、§5 与 Gemini Step 0 审计复核意见。Step 1 完成前只记录，不动手。

## 移植清单（8 个文件，移植后逐一重算 SHA-256 核对）

| # | 浩科版内路径 | SHA-256（审计时） |
|---|---|---|
| 1 | `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HanziHandwritingEngine.kt` | `aba29f93015cc7243b653d14201c3e11caa5d1af75fa261d0dd946d67fc8ead2` |
| 2 | `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingCanvasView.kt` | `85feda78d8193564b746cc48b642226ff7dccf40864fb34551b9fc3540dc2d2a` |
| 3 | `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingWindow.kt` | `b9f2a1a82a0b7edbb92d3304e3eb90a34a3f69c8db3f20e18bed22009f4b3abc` |
| 4 | `app/src/main/assets/bundled/handwriting/mmah.json` | `287943446fe52cef43df1ba47619a3c040e5924b6031b90939e880711dbc70ae` |
| 5 | `app/src/main/assets/bundled/handwriting/orig.json` | `cfa03c1506f1d69b7e2b0dabfb7a0d3dcc02321954d4bcad3a61d6d703a3118a` |
| 6 | `app/src/main/assets/bundled/handwriting/LICENSE-HanziLookup-GPL3.txt` | `589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2` |
| 7 | `app/src/main/assets/bundled/handwriting/LICENSE-MMAH-APL.txt` | `3a5e90c0957524a89e48203febcd4492ca4393678abaa7e5b4d70f3ff32b386d` |
| 8 | `third-party/handwriting/README-HanziLookupJS.md` | `343cd69d200403ae655e837f57e66c8eaca18bb1688a90994a7b74df31a3c499` |

统计口径备注（保留不动）：`orig.json` 实测 15,652 条、去重后 10,607 字；上游 README 误写为 10,657 字，不影响识别功能。

## 移植时必须处理的三件事

1. **替换外部依赖**：`HandwritingWindow.kt:330` 引用的 `T9PinyinCatalog.idlePunctuations` 是浩科版九键模块的类，不在移植清单内。改为手写模块本地标点常量列表，不要把九键代码拖进来。
2. **补齐字符串与图标资源**：11 条 `handwriting_*` 字符串（`app/src/main/res/values/ui_strings.xml`，如 `handwriting_panel_title`、`handwriting_canvas_hint`、`handwriting_load_failed` 等）及图标 `ic_baseline_draw_24.xml`、`ic_baseline_undo_24.xml`、`ic_baseline_keyboard_24.xml`，否则编译不过。
3. **自写入口接线**（不在摘取范围）：仿浩科版三处入口（`InputView.kt:545`、`KawaiiBarComponent.kt:342-343`、`CommonKeyActionListener.kt:234`）在目标 fork 里写等价接线，另有 `TrialKeyboard.kt` 与 `QuickStartFragment.kt` 的 `"handwriting"` 注册。

## 许可边界（自用阶段）

仅自用两台设备不触发 GPLv3 的 `convey` 分发义务；若未来公开发布 Release APK，须按 GPL-3.0-only 完整提供对应源码与许可声明，并以 `LICENSE-HanziLookup-GPL3.txt` 为准（不使用浩科版改写占位符的 `COPYING.HAOKE`）。
