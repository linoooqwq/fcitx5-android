# 手写模块引入说明：许可与审计结论

> 本文档随手写模块一起放入 fork 仓库 `docs/` 目录。审计全文见 `audit-report.md`（审计日期 2026-12-27，审计对象：浩科版 `zh1414319052-lgtm/fcitx5-android-haoke` 0.1.3-haoke.9，提交 `46396238b6d5aac6b6a3c3b1d5dff13668a63cd1`）。

## 1. 引入了什么

手写模块为纯离线单字手写识别，移植自开源项目 HanziLookupJS 的几何子笔画匹配算法（Kotlin 重写），融合两份开源字典数据。**本 fork 仅自用：只安装在作者自己的两台设备上，不公开发布 Release APK，不发公开链接，不向他人提供 APK。**

### 1.1 引入文件清单及哈希（Step 2 移植后请逐文件重算核对）

| 文件（在本 fork 中的路径） | 来源 | SHA-256 |
|---|---|---|
| `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HanziHandwritingEngine.kt` | 浩科版同路径文件 | `aba29f93015cc7243b653d14201c3e11caa5d1af75fa261d0dd946d67fc8ead2` |
| `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingCanvasView.kt` | 浩科版同路径文件 | `85feda78d8193564b746cc48b642226ff7dccf40864fb34551b9fc3540dc2d2a` |
| `app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingWindow.kt` | 浩科版同路径文件 | `b9f2a1a82a0b7edbb92d3304e3eb90a34a3f69c8db3f20e18bed22009f4b3abc` |
| `app/src/main/assets/bundled/handwriting/mmah.json` | 上游 HanziLookupJS `dist/mmah.json` 原样数据 | `287943446fe52cef43df1ba47619a3c040e5924b6031b90939e880711dbc70ae` |
| `app/src/main/assets/bundled/handwriting/orig.json` | 上游 HanziLookupJS `dist/orig.json` 原样数据 | `cfa03c1506f1d69b7e2b0dabfb7a0d3dcc02321954d4bcad3a61d6d703a3118a` |
| `app/src/main/assets/bundled/handwriting/LICENSE-HanziLookup-GPL3.txt` | 上游 HanziLookupJS `LICENSE`（GPLv3 全文） | `589ed823e9a84c56feb95ac58e7cf384626b9cbf4fda2a907bc36e103de1bad2` |
| `app/src/main/assets/bundled/handwriting/LICENSE-MMAH-APL.txt` | 上游 HanziLookupJS `LICENSE-APL`（Arphic Public License 全文） | `3a5e90c0957524a89e48203febcd4492ca4393678abaa7e5b4d70f3ff32b386d` |
| `third-party/handwriting/README-HanziLookupJS.md` | 上游 HanziLookupJS README 转载 | `343cd69d200403ae655e837f57e66c8eaca18bb1688a90994a7b74df31a3c499` |

除上表外，**未引入浩科版任何其他改动**（九键、双拼、Rime、平板布局、主题等一律不在内）。入口接线、11 条 `handwriting_*` 字符串资源、图标与空闲标点列表为本 fork 自写/补齐。

## 2. 上游许可核查结论

- **HanziLookupJS 算法与 `orig.json`**：**GNU GPL v3**。已亲自核实上游原始仓库 `gugray/HanziLookupJS` 的 `LICENSE` 文件全文（1,227 行）：文件开头即 `GNU GENERAL PUBLIC LICENSE / Version 3, 29 June 2007`，全文为 GPLv3 条款；上游 README “License” 一节亦明确声明本库（含 `orig.json`）按 GNU GPL 许可。GitHub 仓库页显示的 **NOASSERTION 只是自动检测未识别出 SPDX 标识，不是作者声明“无许可”**，与 GPLv3 并不矛盾。
- **`mmah.json`**：**Arphic Public License**（版权方 Arphic Technology Co., Ltd.，1999）。数据由 Make Me a Hanzi 的 `graphics.txt`（源自 Arphic PL KaitiM GB / Arphic PL UKai 字体）转换而来，允许复制、分发与修改，条件是保留许可文件并按同等条件再分发。
- **浩科版许可文件真实性**：其 `LICENSE-HanziLookup-GPL3.txt` 与上游 `LICENSE` **字节完全一致**；`LICENSE-MMAH-APL.txt` 与上游 `LICENSE-APL` **字节完全一致**；两份 JSON 与上游 `dist/` 的同名文件 **SHA-256 完全一致**，未经修改。3 个 Kotlin 文件头均标 `SPDX-License-Identifier: GPL-3.0-only`。
- **数据说明**：`mmah.json` 9,507 字（带子笔画空间中心点）；`orig.json` 15,652 条多笔顺样本。注：上游 README 称 orig 为 10,657 字，实测去重后为 10,607 字——该数字出入源自上游 README 自身，数据本身与上游字节一致，不影响使用。

## 3. 自用阶段结论：无阻断

当前使用方式（仅作者本人在自己设备上安装使用，不向任何他人提供副本、不公开发布）**不触发 GPLv3 或 APL 的任何分发义务**：

- GPLv3 第 2 条：制作、运行、传播“不 convey（不向他人提供副本）”的受保护作品不受任何条件限制。
- APL 不限制私人使用。
- 代码审计结论：手写模块无网络请求、无反射、无动态加载、无剪贴板读取、无后台服务、无文件外泄；识别完全离线（数据文件仅从本地 assets 读取），不新增任何权限（本 fork Manifest 无 `INTERNET` 权限）。

## 4. 未来公开发布的条件

以下任一行为即属 GPLv3 所称的“convey”（向他人提供副本）：发布 Release APK、公开 fork 仓库、发公开下载链接、把 APK 发给他人。**公开发布前必须全部满足**：

1. 整个 fork 作品按 **GPL-3.0-only** 发布（上游 fcitx5-android 本身即 GPL-3.0-only）；
2. 随发布提供**完整对应源码**（Corresponding Source，GPLv3 §6），包括手写模块源码与两份 JSON 数据文件，不得只发 APK；
3. 保留全部版权与许可声明：3 个 Kotlin 文件头的 SPDX 标识、两份许可文本（GPLv3 与 APL）随代码/数据一并提供，并显著标注修改内容与日期（GPLv3 §5a）；
4. `mmah.json` 继续满足 APL 条件（保留 `LICENSE-MMAH-APL.txt`，按 APL 条款再分发）；
5. 不得附加超出 GPLv3 §7 允许范围的额外限制，不得以闭源方式分发；
6. 公开发布前核对 fork 根目录的 LICENSE/COPYING 文件与 GPLv3 文本一致（注意：浩科版 `COPYING.HAOKE` 的 “How to Apply” 模板占位符被改写过，不要直接用它充当 GPL 文本，应以 `LICENSE-HanziLookup-GPL3.txt` 为准）。

> 本文档为基于公开许可文本的核查记录，不是法律意见。公开发布前如有疑虑请咨询专业人士。
