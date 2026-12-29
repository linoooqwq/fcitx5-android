# AGENTS.md

本文件是 Codex 在本仓库工作时的操作手册。开始改动前先读完对应章节；遇到与代码冲突的描述，以代码和 Gradle 脚本为准，并顺手更新本文件。

## 项目是什么

fcitx5-android 把 Linux 输入法框架 Fcitx5 移植到 Android。仓库包含：

- 主应用 `:app`：Android 输入法服务（IME）、候选栏、虚拟键盘、主题、剪贴板、拼音/双拼/五笔等设置界面，以及把 Fcitx5 跑在 App 进程里的 JNI 胶水层。
- 一组 C/C++ 原生库和预编译依赖，打包进主应用。
- 一个插件体系：每种额外输入法（Rime、Anthy、Hangul、Chewing 等）是独立 APK，安装后由主应用通过签名权限和 IPC 加载。

Kotlin 负责 Android 侧全部业务逻辑；C++ 只出现在 native 库、插件和 JNI 边界。

## 目录速查

```
app/                     主应用（applicationId org.fcitx.fcitx5.android，debug 加 .debug 后缀）
  src/main/java/org/fcitx/fcitx5/android/
    core/                Fcitx.kt（JNI 声明与 Fcitx 实现）、FcitxAPI.kt、FcitxDispatcher.kt、
                         FcitxLifecycle.kt、FcitxEvent.kt、数据类型
    daemon/              FcitxDaemon.kt（单例连接管理）、FcitxConnection.kt、Functions.kt
    input/               FcitxInputMethodService、InputView、候选栏、键盘、弹出预览、选择器等
    data/                prefs（AppPrefs 与 ManagedPreference 封装）、theme、clipboard（Room）、
                         pinyin、table、punctuation、quickphrase
    ui/                  setup、main、settings 等 Activity/Fragment
    utils/               通用扩展函数、配置解析（utils/config）、自定义 View 工具
    provider/            ContentProvider
  src/main/cpp/          native-lib.cpp、androidfrontend/androidkeyboard/androidnotification 三个 fcitx addon
  src/test/              本地 JUnit4 单测（目前只有 StringEscapeTest、ThemeSerializationTest）
  src/androidTest/       仪器测试 FcitxTest（需要真机/模拟器和已构建的 native 库）
  schemas/               Room 数据库 schema JSON，必须随实体变更一起提交
  licenses/              AboutLibraries 用的许可证文件
build-logic/convention/  自定义 Gradle 约定插件（见下文）
codegen/                 KSP 符号处理器（GenKeyMapping、GenScancodeMapping），由 :app 以 ksp(project(":codegen")) 引入
lib/common/              AIDL 与插件/主应用共享的 IPC 接口（:lib:common，可发布）
lib/plugin-base/         插件 APK 共用的基座（:lib:plugin-base，可发布）
lib/fcitx5/              Fcitx5 核心 native 库（prefab 发布，含 headers）
lib/fcitx5-lua/ lib/libime/ lib/fcitx5-chinese-addons/   其他 native 库
plugin/                  各输入法插件模块，外加 pluginSchema.xsd
gradle/libs.versions.toml  所有依赖和插件版本，禁止在模块里写死版本号
```

## 构建环境与命令

版本以 `build-logic/convention/src/main/kotlin/Versions.kt` 和 `gradle/libs.versions.toml` 为准（当前：Kotlin 2.4.21、AGP 9.5.3、Gradle 9.9.3、KSP2、compileSdk/targetSdk 36、minSdk 23、NDK 28.0.13004108、CMake 3.31.6、Build-Tools 36.1.0）。源码和字节码目标为 Java 11；CI 用 Temurin 17 跑 Gradle。

首次克隆必须拉全子模块，否则 native 构建会失败：

```bash
git submodule update --init --recursive
```

系统依赖（与 `.github/workflows/pull_request.yml` 一致）：

- Ubuntu/Debian：`sudo apt install extra-cmake-modules gettext`
- macOS：`brew install extra-cmake-modules`（gettext 通常已有）
- Windows：MSYS2 UCRT64 里装 `mingw-w64-ucrt-x86_64-extra-cmake-modules` 和 `mingw-w64-ucrt-x86_64-gettext`，把 `C:\msys64\ucrt64\bin` 加进 PATH；开启开发者模式并 `git config --global core.symlinks true`
- Android SDK 里需要 Platform 36、Build-Tools 36.1.0、NDK 28.0.13004108、CMake 3.31.6（`sdkmanager --install "cmake;3.31.6"`）

常用命令：

```bash
# 只构建主应用 debug（默认四 ABI 全编，很慢；开发时先限定 ABI）
./gradlew :app:assembleDebug -PbuildABI=arm64-v8a

# 本地单元测试（不需要设备）
./gradlew :app:testDebugUnitTest

# 仪器测试（需要连接设备/模拟器，且 native 库已构建）
./gradlew :app:connectedDebugAndroidTest

# 单个插件
./gradlew :plugin:rime:assembleDebug -PbuildABI=arm64-v8a

# 全部插件 release（CI 的命令）
./gradlew :assembleReleasePlugins

# 主应用 release（开启 minify 和资源压缩）
./gradlew :app:assembleRelease
```

ABI 相关：支持的 ABI 为 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`，默认按 ABI 拆 APK，`buildABI` 可用逗号指定子集；打 bundle 时自动关闭拆分。每个 ABI 的 versionCode 由 `Versions.calculateVersionCode` 计算，改版本号只动 `baseVersionCode` / `baseVersionName`。

其他构建属性（环境变量或 `-P` 均可，见 `build-logic/convention/src/main/kotlin/ProjectExtensions.kt`）：`BUILD_VERSION_NAME`（默认 `git describe --tags --long --always`）、`BUILD_COMMIT_HASH`、`BUILD_TIMESTAMP`、`CMAKE_VERSION`、`NDK_VERSION`、`BUILD_TOOLS_VERSION`、`SIGN_KEY_FILE` / `SIGN_KEY_BASE64` / `SIGN_KEY_PWD` / `SIGN_KEY_ALIAS`（release 签名，未提供时 release 不签名）。

## 构建系统要点

- 几乎所有模块都通过 `build-logic/convention` 里的约定插件配置，模块自己的 `build.gradle.kts` 只写差异部分：
  - `org.fcitx.fcitx5.android.app-convention`：Android Application 公共配置（release minify/shrink、debug 包名加 `.debug`、core library desugaring、AboutLibraries、关闭 baseline profile 等）。
  - `org.fcitx.fcitx5.android.lib-convention`：Android Library 公共配置。
  - `org.fcitx.fcitx5.android.plugin-app-convention`：给插件模块设置 `MAIN_APPLICATION_ID` 和 `mainApplicationId` manifest 占位符（debug 指向 `.debug` 包名），并在根项目注册 `assemble<Variants>Plugins`。
  - `org.fcitx.fcitx5.android.native-app-convention` / `native-lib-convention`：NDK、CMake 参数（`-DANDROID_STL=c++_shared`、`-DVERSION_NAME`、`-DPREBUILT_DIR`）、按 ABI 拆包、prefab 发布、`cleanCxxIntermediates`（删除 `.cxx`）。
  - `org.fcitx.fcitx5.android.fcitx-component`：在构建时用 CMake 把 fcitx addon、翻译、desktop 文件和预置资源安装到模块的 `src/main/assets/usr/`，并注册 `installFcitxComponent`、`deleteFcitxComponentExcludeFiles`、`cleanFcitxComponents`。`fcitxComponent { includeLibs / excludeFiles / modifyFiles / installPrebuiltAssets }` 在 `app/build.gradle.kts` 和各插件里配置。
  - `org.fcitx.fcitx5.android.data-descriptor`：生成 `src/main/assets/descriptor.json`（资源 sha256 清单）。
  - `org.fcitx.fcitx5.android.build-metadata`：生成 `BuildConfig.BUILD_GIT_HASH`、`BUILD_TIME`，并把 `build-metadata*.json` 放进 APK 输出目录。
  - `org.fcitx.fcitx5.android.fcitx-headers`：为 `:lib:fcitx5` 安装 devel headers 供 prefab 使用。
- 改 `build-logic` 会影响所有模块；改动后至少验证 `:app:assembleDebug` 和一个插件的构建。不要为了让构建通过而删除或绕过这些约定插件里的任务依赖。
- `gradle.properties` 里的 `ksp.useKSP2=true`、`android.nonTransitiveRClass=true` 等是项目既定设置，不要改。
- `src/main/assets/usr/` 和 `src/main/assets/descriptor.json` 是生成物，已在 `.gitignore` 中，禁止手改或提交。
- 插件模块清单：`anthy`、`chewing`、`hangul`、`jyutping`、`rime`、`sayura`、`thai`、`unikey` 都是 native 插件（含 C++）；`clipboard-filter` 是纯 Kotlin 插件，只做剪贴板 URL 清理，构建时把 `ClearURLsRules/data.min.json` 压缩后塞进 assets。
- 子模块 `lib/fcitx5/src/main/cpp/prebuilt` 提供 libuv、boost 等预编译包；`lib/fcitx5/src/main/cpp/fcitx5`、`lib/libime/...`、各插件 `src/main/cpp/*` 都是上游子模块。除非任务就是升级依赖，否则不要改动子模块指针或子模块内文件。

## 架构约束（改代码前必须知道）

- 单例与连接模型：`Fcitx` 实例只能由 `FcitxDaemon` 持有。业务代码不要直接构造或长期持有 `Fcitx`/`FcitxAPI`，而是 `FcitxDaemon.connect(name)` 拿到 `FcitxConnection`，在客户端销毁时 `disconnect(name)`。跨组件访问用 `runOnReady { ... }`（等 Fcitx 就绪后在 Fcitx 协程上下文执行）、`runImmediately { ... }`（阻塞，仅限广播接收器等同步场景）或 `runIfReady { ... }`（不阻塞，未就绪直接跳过）。
- 生命周期：`FcitxLifecycle` 是 STARTING → READY → STOPPING → STOPPED 状态机，相关扩展在 `core/FcitxLifecycle.kt`。没有客户端连接时 Fcitx 会停止，所以新增长期监听必须挂到某个连接上，并确保有对应的 disconnect。
- 线程模型：`FcitxDispatcher` 在单线程事件循环里跑 native 的 `nativeLoopOnce()`，Fcitx 内部状态只能在该线程（即 Fcitx 协程上下文）里访问；UI 回调、输入法服务回调和 native 线程之间不要共享可变状态，需要时用协程/事件流（`FcitxEvent`、`eventFlow`）切换。
- JNI 边界：`core/Fcitx.kt` 底部的 `external fun` 对应 `app/src/main/cpp/native-lib.cpp` 中的 JNI 函数；增删接口要两边同步，并保持 `@Keep` 与签名一致。C++ 侧改动同时检查 `app/src/main/cpp/CMakeLists.txt` 的 target 列表。
- 输入法主链路：`input/FcitxInputMethodService.kt` → `InputView` → 候选栏/键盘组件 → 通过 `FcitxConnection` 调 Fcitx API。改输入或按键逻辑时注意 `core/Key.kt`、`KeyState.kt`、`KeySym.kt` 以及 `codegen` 生成的映射，不要手写与生成代码重复的键码表。
- 插件体系：插件 APK 通过 `lib/plugin-base` 接入，使用主应用的签名级权限 `${applicationId}.permission.PLUGIN` 和 `org.fcitx.fcitx5.android.plugin.MANIFEST` action；主应用与插件间的 IPC 接口在 `lib/common` 的 AIDL 中。修改 AIDL 或插件基座属于跨 APK 契约变更，要同时检查主应用和所有插件是否能编译，并说明兼容性影响。新增插件模块需在 `settings.gradle.kts` 中 include，并参考现有 native 插件的 `build.gradle.kts`（namespace/applicationId 为 `org.fcitx.fcitx5.android.plugin.<name>`、打包时排除 `libc++_shared.so` 和 `libFcitx5*`、`fcitxComponent { installPrebuiltAssets = true }`）。
- 数据层：偏好设置统一走 `data/prefs/AppPrefs.kt` 的 `ManagedPreference` 封装，新增偏好要同时补字符串资源和默认值，不要直接读写 `SharedPreferences`。剪贴板数据库是 Room，改实体后要更新 `app/schemas/` 下的 schema 并写迁移。主题序列化有版本迁移逻辑（`ThemeSerializationTest` 覆盖），改字段必须保持旧版本 JSON 可解析。
- UI：`input/` 下的输入视图大量使用 Splitties Views DSL 和自定义 View；设置页面使用 Fragment + Preference。新增用户可见文案写到 `app/src/main/res/values/strings.xml`（英文为源语言），不要硬编码中文或其他语言；已有翻译在 `values-de`、`values-es`、`values-ja`、`values-ko`、`values-ru`、`values-zh-rCN`、`values-zh-rTW`，翻译由 Transifex 同步，通常只需更新英文源串。
- 依赖与工具偏好：日志用 Timber（`Timber.d/i/w/e`），不要用 `android.util.Log`；异步用 kotlinx.coroutines；JSON 用 kotlinx.serialization；配置解析里已有 Arrow 的 `Either`，沿用现有风格；新增依赖先查 `gradle/libs.versions.toml` 是否已有，再加到该文件的 `[versions]`/`[libraries]`。

## 代码风格

- 仅 Kotlin（`:app` 和插件），`codegen` 是 Kotlin JVM 模块。遵循 Kotlin 官方风格（`kotlin.code.style=official`），4 空格缩进。
- import 全部显式列出，按字母序排列，不用通配符 import，组与组之间不空行（参考 `FcitxApplication.kt`）。
- 每个新建的 Kotlin/C++/CMake 源文件都加 SPDX 头，格式与现有文件一致：

```kotlin
/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
```

- 项目整体是 LGPL-2.1-or-later，不要引入不兼容的许可证代码。
- 命名沿用现有习惯：常量与 `Versions.kt` 中的 `const val`；Kotlin 扩展函数放在 `utils/` 对应文件里；Android 资源用 snake_case，Kotlin 中通过 `R.string.xxx` 引用。
- 注释保持简短、解释原因；不要添加无意义的逐行注释，也不要大规模重排无关代码。

## 测试与验证

- 本地单测用 JUnit4（`app/src/test`），目前只有纯逻辑测试，没有引入 Mockito/Robolectric。新增逻辑优先放在不依赖 Android 框架的类里以便测试，测试写在对应包下。
- 仪器测试在 `app/src/androidTest`，依赖 native 库和真实输入法环境，本地没有设备时不要强跑，说明未运行即可。
- 改动的验证顺序建议：先跑与改动最相关的 Gradle 任务（如 `:app:testDebugUnitTest`、`:app:assembleDebug -PbuildABI=arm64-v8a` 或对应插件模块），再视范围扩大。改 C++/CMake/子模块时必须至少完成一次包含 native 的 assemble；只跑 Kotlin 编译无法发现 JNI 和链接问题。
- 汇报时写清楚实际跑过的命令和结果；没跑的测试直接说没跑，不要假设通过。
- 已知环境坑：`_JAVA_OPTIONS` / `JAVA_TOOL_OPTIONS` 会让某些 Gradle/CMake 检查把 stderr 当错误而失败，排查 "No variants found for ':app'" 或 `[CXX1210] No compatible library found` 时先看这两个变量；Android Studio 索引 `lib/fcitx5/src/main/cpp/prebuilt` 很慢，应在 IDE 里把它标记为 Excluded。

## 提交规范

- 提交信息用英文祈使句，首字母大写、句末不加句号，风格参考现有历史，例如 `Update fcitx5 submodules and prebuilt`、`Fix candidate bar crash on Android 15`。
- 一个提交只做一件事；不要把格式化、重构和功能改动混在一起。
- 不提交生成物、`.cxx/`、`build/`、`local.properties`、签名文件或任何密钥。
- 本仓库是 fork，`master` 上带 `moyu-*` 标签；除非用户明确要求，不要动子模块指针、不要改发布工作流。

## 在 Codex + ECC 下工作

本仓库已安装 ECC 插件，规则通过本文件生效。按任务挑选技能，不要为了“用上插件”而调用无关技能：

- 刚接触某块代码：先读本文件对应章节和实际源码，必要时用 `$codebase-onboarding` 梳理模块关系。
- 改 Kotlin 业务代码：参考 `$kotlin-patterns`、`$kotlin-coroutines-flows`，保持与现有代码一致的协程和状态管理写法。
- 修 bug：先用 `$tdd-workflow` 或 `$kotlin-testing` 写一个能复现问题的失败测试（纯逻辑放 `app/src/test`），再改实现。
- 涉及权限、剪贴板、插件加载、IPC、输入内容处理：完成后用 `$security-review` 自查。
- 改 `lib/`、`plugin/`、`app/src/main/cpp/` 下的 C++/CMake：ECC 没有专门的 Android NDK 技能，按现有 CMakeLists 和约定插件来，重点是保证四个 ABI 的编译配置不被破坏、JNI 签名两边同步。
- 收尾前按“测试与验证”一节实际执行能跑的检查，并如实报告。
