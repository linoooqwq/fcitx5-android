# 墨聿 Step 2 M1 送审包 v2 复审意见（Approved）

> **复审结论：准予通过，放行进入 D 路正式集成（附 2 条 P2 细节收尾项）**  
> v2 已将上一轮的 P0 阻断项与 P1 门禁问题全部闭环，`m1-dryrun`（`47ab497d`）CI 已绿灯并产出 `0.1.3-hw.2`。

---

## 一、 逐项复核结论

* **P0-1 包内符号与编译闭环（已解决）**：`HanziHandwritingEngine` 补齐了 companion 门面（`ensureLoaded` / `recognize` / `isReady`）与双重检查锁 `sharedInstance`，并在 `release()` 时 `detachShared`；`HandwritingWindow.kt` 的 15 处编译报错也随 `ScriptTypeface` 移除、`listener.onKeyAction` 适配及 `candidates.fontSize` 替换一并清零。
* **P0-2 生命周期与分配抖动（已解决）**：新增幂等 `release()` 清理三类 `Job` 并在 `ownsScope == true` 时取消 `scope`；`analyzeStrokes` 改为交错 `DoubleArray`（`ScaledStroke`），`MatchScratch` 单次调用内顺序复用并全量清零，算术主路径未动。
* **P0-3 线程与 `Handler` 契约（已解决）**：B 路收敛为自持 `Handler(Looper.getMainLooper())` 并在 `onDetachedFromWindow()` 回收位图与取消回调；C 路改为 `Dispatchers.Main.immediate` 投递并在 `stateLock` 下二次校验 `released` / `gen` / `lastFinalGen`。
* **P1-1 多指隔离与位图竞态（已解决）**：补齐 `activePointerId` 跟踪与 `ACTION_POINTER_DOWN`/`ACTION_POINTER_UP` 分支，位图重建增加同尺寸跳过、先换新引用再回收旧图及一致性校验。
* **P1-2 & P1-3 编译门禁与台账口径（已解决）**：`m1-dryrun`（`47ab497d`）CI 通过并产出 `0.1.3-hw.2`；A 路哈希台账已统一提交口径并披露 CRLF/LF 差异。

---

## 二、 放行后收尾项（P2，不阻塞合入）

* **清理 `HandwritingOverlayView` 的 `ACTION_CANCEL` 冗余分支**：`!painter.isDrawing` 分支下调用 `addMotionPoint` 会因守卫提前返回，属于死逻辑/噪音，D 路顺手删掉即可。
* **统一 D 路验收基线**：将“从未 attach 时调用 `fadeOut()`”、标点 9 项 vs 13 项取舍，以及真机单字上屏与 RIME + 雾凇回归，纳入 D 路合并 PR 的最终 Check-list。

---

## 三、 放行建议

* 可直接合入 D 路做正式集成构建与真机验证。
* 建议将本复审结论附在 `m1-dryrun` 合并记录后归档留存。