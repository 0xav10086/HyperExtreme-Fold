# HyperExtreme Fold — Agent 协作与工程规范

本文件为 **HyperExtreme Fold (HEF)** 在 A/B 双端（云端规划端与远程构建端）共享的长期工程规范。所有参与本仓库分析、编码或构建的 Agent 开始工作前须先通读本文件。

---

## 1. 项目身份与目标设备约束

- **上游与许可**：基于 `22Frederic/HyperExtreme`（`AGPL-3.0-only`）的折叠屏 fork，整体继续以 `AGPL-3.0-only` 发布，严禁改动根目录 `LICENSE` 原文。
  - 「玻璃投影」（GlassProjection）核心光学投影、7 级模糊金字塔、防误触门控与自定义切屏模型移植自 `spideytznn/GlassProjection` / `6ZLeo/TabFold`（MIT），必须完整保留 `MIT_License.md`、`README.md`、`MODIFICATIONS.md` 及应用关于页中的版权署名。
- **包身份区分（严禁混淆）**：
  - `applicationId`：`io.github.bemlyav86happy.hyperextreme.fold`（LSPosed 模块识别、分发身份，以及 `MaskProvider` / `AicrProtocol` / `XposedProvider` / 广播 Action 的实际前缀）。
  - `namespace`：保持上游 `com.frederic22.hyperextreme`（Kotlin 包名、R 类与 Manifest 相对组件名不改，避免全仓机械性大 diff）。
- **版本与发版规则**：
  - 版本号前两位跟随上游，后两位本 fork 独立递增（例：已发布基线 `1.1.6.1 (19)`，开发中 `1.1.6.2 (20)`）。
  - **未经用户明确授权，严禁打 Git Tag 或发布 GitHub Release**。
- **目标设备与运行环境**：
  - 机型：Xiaomi MIX Fold 3（代号 `babylon` / `2308CPXD0C`）。
  - 系统：HyperOS 3（基线 `OS3.0.304.0.WMVCNXM`，Android 16 / SDK 36）；**仅适配 HyperOS 3**，上游依赖 HyperOS 4 的 AOD 能力保持跳过/隐藏。
  - 屏幕：外屏 `1080×2520`（`port=132`）；内屏原生竖屏 `1916×2160`（`port=131`，`installOrientation=ROTATION_270`）。
  - Root / Xposed：KernelSU + Vector 2.2（**libxposed API 102**，统一使用 `XposedInterface.Hooker` 拦截器链，不引入旧 `de.robv.android.xposed` API）。

---

## 2. 硬性构建环境要求

任何执行编译或单测的环境必须完整满足以下工具链约束（与 `app/build.gradle.kts`、`gradle/libs.versions.toml`、`gradle/wrapper/gradle-wrapper.properties` 对齐）：

| 项 | 要求值 | 说明 |
| --- | --- | --- |
| JDK / 字节码目标 | **JDK 17**（`Java 17` / `JVM_17`） | `compileOptions` 与 `kotlin.compilerOptions.jvmTarget` 固定 `17`（Gradle 9.6.1 亦兼容 JDK 21 运行） |
| Gradle Wrapper | **`9.6.1`** | AGP `9.4.1`、Kotlin `2.4.20` |
| Android Compile SDK | **`compileSdk = 37`** + **`compileSdkMinor = 2`**（`37.2`） | `miuix 0.9.5-rc06` AAR 元数据强制要求 `minCompileSdk=37 / minCompileMinorSdk=2`，不可降级 |
| Build Tools | **`37.0.0`** | `minSdk = 33`、`targetSdk = 37` |
| NDK | **`28.2.13676358`** | Native 仅保留空间壁纸 PatchMatch C 源码 |
| CMake | **`3.22.1`** | ABI 仅构建 **`arm64-v8a`** |

- **日常验证命令**：`./gradlew testDebugUnitTest` 与 `./gradlew assembleDebug`（或带 `:app:` 前缀）。
- **无密钥可构建**：缺少 `keystore.properties` 时 `assembleRelease` 自动退回 debug 签名，公开仓库不得硬编码或强依赖签名私钥。

---

## 3. A / B 端协作边界

| 角色 | 运行形态 | 职责范围 | 禁止事项 |
| --- | --- | --- | --- |
| **A 端（云端规划）** | 云端 Remote Project | **默认严格只读**：源码审阅、架构与方案拆解、风险排查、提示词优化、生成可直接执行的 B 端指令 | 不修改业务源码、不运行 Gradle 编译、不打 Tag / 不发 Release（除非用户明确授予一次性例外） |
| **B 端（远程构建）** | 日本 VPS，通过**桌面端 Antigravity Remote SSH** 运行（**非 `agy` CLI**） | 落地改代码、补齐/维护编译环境、运行 `./gradlew testDebugUnitTest` 与 `./gradlew assembleDebug` 并汇报结果与产物路径 | **不直连本地 USB 手机、不执行 `adb` / `adb install`、默认不自动 `git push`**、不擅自打 Tag 或发 Release |

- 并行开发多任务时使用 `git worktree` 隔离目录，避免跨会话互相污染工作区。

---

## 4. 长期防踩坑红线

### 4.1 已证伪的 7 条错误技术路线（严禁重试）
1. **原生 `small_home` / `small_lock` 四壁纸**：HyperOS 3 的 Launcher / Keyguard 渲染通路不读取小屏槽位，无法靠原生槽位显示四张独立壁纸。
2. **在 `onPackageReady` 安装 `system_server` Hook**：libxposed API 102 在系统框架进程只回调 `onSystemServerStarting`。
3. **空闲时将 `VirtualDisplay.surface` 置 `null` 后重绑**：Android 16 上重绑同一 `Surface` 后镜像端不再产帧，重新激活后投影全透明。
4. **提前 20° 启用 `coverArmedActive` / `drawPrimaryCover` 传 `targetInner=true`**：分别导致旧主屏提前闪目标图，以及内屏右半边被 `FOLD_FRAG` 截断透闪旧帧。
5. **延后销毁 `he-glass-secondary` 填补 `5→0` 黑屏空窗**：`Display 1` 在 `5→0` 进入 `OFF` 态且被收进 `SyncGroup`，不及时销毁会卡死 `SyncGroup` 至 2s 超时。
6. **仅靠 JVM `ShutdownHook` 在 `killall SystemUI` 时摘壁纸层**：Android ART 收到 `SIGTERM` 直接退出不保证执行 `ShutdownHook`，必须后置 `am force-stop com.miui.miwallpaper`。
7. **在 `META-INF/xposed/scope.list` 中把系统框架写成 `android`**：libxposed API 102（`staticScope=true`）下 `system_server` 匹配的静态作用域条目是 `system`（而非 `android`），写成 `android` 会被按普通包存库，导致开机注入 `system_server` 时永远无法加载模块。

### 4.2 进程重启顺序红线
- 改动 `system_server` Hook（如 `GlassHotSwap.kt`）或 `META-INF/xposed/scope.list` 后，必须**整机重启**才会生效。
- 调试重启 SystemUI 必须严格遵守顺序：**先 `killall com.android.systemui`，再 `am force-stop com.miui.miwallpaper`**；否则旧进程残留的 `!handle` 僵尸壁纸层会挂在 `ImageWallpaper` 下，以更高 `z` 序盖住新进程壁纸。

### 4.3 `mask_swap.xml` 属性覆写陷阱
- 跨进程 `debug.hyperextreme.*` 系统属性重启后不持久化，App 冷启动时会按 `mask_swap.xml` 重新推送覆盖。
- 调试时若只执行 `setprop debug.hyperextreme.glass_*`（或其它 `debug.hyperextreme.*`）而未同步 App 内开关，App 下次冷启动会把属性覆写回旧值，造成实机状态与调试值脱节。

### 4.4 禁止提交的文件与敏感信息红线
- **严禁提交**以下本地/产物/交接文件：`keystore.properties`、`keystore/`、`*.apk`、`*.idsig`、`local.properties`、`HANDOFF.md`（以及 `agent.md`、`LOCAL_BUILD_ENV.md`、`mc_sync*.db` 等本机文档与调试库）。
- 严禁在仓库代码、注释、文档或提交信息中写入任何签名私钥、口令、Token、设备序列号、个人宿主机绝对路径或服务器账号/IP 等敏感信息。
