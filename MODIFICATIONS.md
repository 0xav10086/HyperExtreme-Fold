# MODIFICATIONS

本文件记录本 fork（HyperExtreme Fold）相对上游 [HyperExtreme](https://github.com/22Frederic/HyperExtreme) 的所有改动。
上游许可证：AGPL-3.0（见 [LICENSE](LICENSE)）；本 fork 的修改同样以 AGPL-3.0-only 发布。
修改人：0xav10086。

> 代码包名保留上游命名空间（`com.frederic22.hyperextreme`）以最小化 diff，应用身份由
> applicationId（`io.github.bemlyav86happy.hyperextreme.fold`）区分；fork 修改归属见本文件。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-08 | `app/build.gradle.kts` | applicationId 改为 `io.github.bemlyav86happy.hyperextreme.fold`；versionCode/versionName 重置为 `1` / `1.0.0`；文件头加 SPDX 与修改说明。 |
| 2026-12-08 | `app/src/main/AndroidManifest.xml` | 三个 provider 的 authority 改用 `${applicationId}` 占位；更新 INTERNET 权限注释；文件头加修改说明。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/MaskProvider.kt` | `AUTHORITY` 改为 `io.github.bemlyav86happy.hyperextreme.fold.provider`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/{AliveOverlay,AliveRenderer,RasterOverlay,RasterRenderer,SpatialOverlay,SpatialRenderer}.kt` | provider `AUTHORITY` 常量同步为新 authority。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/LogoHook.kt` | logo 图片 `content://` authority 改为新 authority。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/aicr/AicrProtocol.kt` | `AUTHORITY` 与 `ACTION_SEGMENT` 改为新 applicationId 前缀。 |
| 2026-12-08 | `app/src/main/java/io/github/libxposed/service/XposedProvider.kt` | `AUTHORITY` 改为 `io.github.bemlyav86happy.hyperextreme.fold.XposedService`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/ParallaxBg.kt` | 广播 `ACTION` 改为新 applicationId 前缀。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/ScreenFlash.kt` | 广播 `ACTION` 改为新 applicationId 前缀。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/HookEntry.kt` | `MODULE_PACKAGE` 改为新 applicationId；`BUILD_TAG` 更新为 fork 身份。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/VideoSegmentWorker.kt` | 交换目录改为 `Android/media/io.github.bemlyav86happy.hyperextreme.fold/vseg`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/UpdateChecker.kt` | 更新源改为本 fork 的 `releases/latest`；删除上游 Gitee 源与夸克/百度网盘入口；失败不回落上游；Tag 解析支持 `code-name` 格式。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/UpdateDialogs.kt` | 发布页入口只剩 GitHub Release（本 fork）。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/PlatformDialog.kt` | 开发者卡指向本 fork 仓库；删除上游作者的 B 站 / 酷安入口。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskTabs.kt` | 关于页：开发者卡改“HyperExtreme Fold / 0xav10086”；新增“上游：HyperExtreme（22Frederic）”credit 卡片；捐赠卡改“支持上游作者（爱发电）”；协议卡链接改指本 fork LICENSE。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskSwapScreen.kt` | 首页底部字标改为 “HyperExtreme Fold”。 |
| 2026-12-08 | `app/src/main/res/values/strings.xml` | `app_name` 改为 “HyperExtreme Fold”。 |
| 2026-12-08 | `.gitignore` | 增加 `*.apk` / `*.idsig`（APK 只走 Release 资产，不入库）。 |
| 2026-12-08 | `README.md` | 标题与徽章改指本 fork；新增「来源与 License」节与品牌素材说明；发布渠道只留本 fork GitHub Releases。 |

### 阶段 2：折叠屏四壁纸 Hook（2026-12-08）

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/FoldWallpaper.kt`（新增） | 折叠屏四壁纸 hook：挂 Desktop/Keyguard 静态渲染器 `getBitmap()`，按 surface 宽度判内外屏、按渲染器判锁屏/桌面，读 `wallpaper4_*.jpg`；未开启/冲突/文件缺失/异常一律 `chain.proceed()`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/HookEntry.kt` | `WALLPAPER_PACKAGE` 分支注册 `guard("折叠屏四壁纸") { FoldWallpaper.install(...) }`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/MaskPrefs.kt` | 新增 `KEY_FOLD_ACTIVE`（`fold_wallpaper_active`）与 `foldActive`/`setFoldActive`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/MaskProvider.kt` | `config` bundle 增补 `KEY_FOLD_ACTIVE`（bool）。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/HookRuntime.kt` | `HookConfig` 增补 `foldActive` 字段并解析。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/WallpaperConflict.kt` | `WallpaperChain` 新增 `FOLD`；`detect()`/`summary()`/`disable()` 接入折叠屏四壁纸互斥。 |

### 阶段 2 编译修复（2026-12-08，方案 A）

`WallpaperChain` 新增 `FOLD` 成员后，两处非穷尽 `when` 报错，按方案 A 修复：

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/HomeCover.kt` | `runningCover()` 的 `when` 增 `FOLD -> null`（与视差同语义，不参与"当前应用"封面聚合）；KDoc 表格补一行。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskSwapScreen.kt` | `DetailPage` 枚举新增 `FoldWallpaper`（含 `TODO(stage-3)` 说明）。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskDetailActivity.kt` | 标题 `when` 增「折叠屏四壁纸」；正文路由到占位页。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskTabs.kt` | 首页「当前运行」卡的 `page` when 增 `FOLD -> DetailPage.FoldWallpaper`；新增显式占位正文 `FoldWallpaperPlaceholderDetail`（首行文案"占位页：正式 UI 将在阶段 3 实现"，`TODO(stage-3)` 供阶段 3 检索替换）。 |

### 阶段 3：折叠屏四壁纸 UI（2026-12-08）

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/FoldControl.kt`（新增） | 四槽位状态（SharedPreferences `fold_wallpaper_slots`）、选图导入、裁剪/渲染（内 1916×2160 / 外 1080×2520）、`RootShell` 写入 `wallpaper4_*.jpg` 并重启 miwallpaper、恢复原生；开关沿用 `MaskPrefs.foldActive`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/FoldCropActivity.kt`（新增） | 独立裁剪页：缩放 / 拖动 / 90° 旋转 / 填满·适应 / 黑底·白底，预览与落盘同一套几何。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/FoldWallpaperDetail.kt`（新增） | 四槽位卡（缩略图/换图/进裁剪）、应用四张、恢复原生、与其它壁纸链的冲突弹窗。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskTabs.kt` | 移除阶段 2 占位页；一级功能页新增「折叠屏四壁纸」入口卡。 |

### 阶段 4 真机修复（2026-12-08）

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/FoldFlag.kt`（新增） | 折叠屏四壁纸开关的跨进程通道：`debug.hyperextreme.fold_active` 系统属性（`getRemotePreferences` 是陈旧快照，真机验证 prefs=true 而 hook 读到 false）。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/FoldWallpaper.kt` | 开关与互斥判定改为「系统属性优先、remote prefs 回退」；互斥读取 Spatial/Raster/Alive/Parallax 的属性。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/data/FoldControl.kt` | 应用/恢复顺序修正：先在 root 脚本内 `setprop` 开关，再 `am force-stop com.miui.miwallpaper`；prefs 先行置位/失败回滚。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/App.kt` | 进程启动时按 prefs 补推 `FoldFlag`（`debug.*` 属性不持久化）。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/hook/HookEntry.kt` | `BUILD_TAG` 更新为本轮修复构建标识。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/ui/FoldWallpaperDetail.kt` | 冲突弹窗「关闭」后的自动继续应用修复：在协程挂起前捕获 `pendingApply`（dismiss 回调会清掉它）。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskDetailActivity.kt` | 正文路由由占位改为 `FoldWallpaperDetail(state)`。 |
| 2026-12-08 | `app/src/main/java/com/frederic22/hyperextreme/ui/MaskSwapScreen.kt` | `DetailPage.FoldWallpaper` 注释更新为正式页（移除 TODO(stage-3)）。 |
| 2026-12-08 | `app/src/main/AndroidManifest.xml` | 注册 `FoldCropActivity`（`exported=false`，`Theme.MaskSwap`）。 |

### 阶段 5：槽位化效果 v1 —— 内屏桌面视差（2026-12-09）

目标：四壁纸的内屏桌面槽可以切换为「视差效果」；同一时刻最多一个效果槽（v1 仅内屏桌面），
效果未就绪时回退该槽静态图。锁屏、外屏以及其余三个槽位始终是静态图。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/data/FoldControl.kt` | `FoldSlotEffect`（`NONE`/`PARALLAX`）与 `FoldSlotState.effect`；`setEffect()` 只允许内屏桌面设视差；`apply()`/`restore()` 同步写入 `debug.hyperextreme.fold_parallax` 并调用 `FoldParallaxControl`；应用前校验视差背景存在。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/data/FoldParallaxControl.kt`（新增） | 内屏桌面视差的开关控制：写 `fold_parallax_inner_home` + `parallax_bg_active`、推 `FoldFlag`/`ParallaxCoverFlag`、广播 `ParallaxBg`。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/data/FoldFlag.kt` | 新增 `PROP_PARALLAX`（`debug.hyperextreme.fold_parallax`）与 `pushParallax()`。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/data/MaskPrefs.kt` | 新增 `KEY_FOLD_PARALLAX_INNER_HOME`（`fold_parallax_inner_home`）与读写方法。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/data/MaskProvider.kt` | `config` bundle 增补 `KEY_FOLD_PARALLAX_INNER_HOME`（bool）。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/App.kt` | 进程启动补推 `FoldFlag.pushParallax(foldParallaxInnerHome && parallaxBgActive)`；若内屏桌面仍选择视差，主动补发一次开启广播（重启后 SystemUI 视图可能先于 hook 入窗，单靠入窗自愈不会触发）。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/hook/ParallaxSubjectLayer.kt` | 两层显式 `Transaction#setLayer`（背景 z=1、主体 z=2），避免壁纸 surface 重载后盖住视差层；新增调试用 `setLayerAlpha()`。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/hook/ParallaxBg.kt` | 新增调试 extra `debug_bg_alpha` / `debug_subj_alpha`（分别隐藏背景/主体层，用于区分「画错」与「被系统壁纸盖住」）；背景解码日志补尺寸与角点像素。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/hook/ParallaxBg.kt` | `ParallaxConfig` 增 `foldInnerHome`；折叠模式下**不插锁屏背景层、不动锁屏主体**，只建桌面层；桌面层仅在展开态（display 宽度 ≥1500）存在，折叠态主动 `destroy` + `hide` + 复位 leash；显示尺寸改用 `Display#getRealMetrics`，避免 `Resources.getSystem()` 在折叠切换时滞后；背景图预载。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/hook/FoldWallpaper.kt` | 互斥判定豁免「折叠槽位视差」：`debug.hyperextreme.fold_parallax=1` 时不再把视差算作冲突链，否则四壁纸会整体回退原生。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/ui/WallpaperConflict.kt` | `detect()` 在 `foldParallaxInnerHome && foldActive` 时不再把视差列为「另一条正在运行的链」（它是四壁纸的子效果）。 |
| 2026-12-09 | `app/src/main/java/com/frederic22/hyperextreme/ui/FoldWallpaperDetail.kt` | 内屏桌面卡新增「视差效果」开关（仅该槽显示）；应用前检查视差背景；应用/恢复同步视差链；显示「视差已关闭，当前回退静态图」提示。 |

真机验证（2026-12-09，MIX Fold 3）：
- 锁屏保持静态红图，视差未侵入锁屏；
- 展开态桌面层建立（`PSL 两层已挂到壁纸 leash 下` / `PDL 已接管`）；
- 切回折叠态（外屏）后层被删除（`PSL destroy` + `Transaction.remove`）；
- 合成倾角注入 ±0.8 时背景层位移 ±20px、主体层 ∓36px，视差确实在动；
- UI 流程已走通：内屏桌面卡「视差效果」开关 → 「应用壁纸与视差效果」→ 生效；关闭开关 → 「应用四张壁纸」→ 视差层销毁、内屏桌面回到静态图；
- 应用/恢复会先写 `debug.hyperextreme.fold_parallax`，再重启 miwallpaper；`FoldWallpaper` 豁免折叠视差、继续提供静态底图。

已知问题（v1）：
- **SystemUI 被强杀会留下孤儿层**：`killall com.android.systemui` 时 JVM shutdown hook 不一定执行，`he-parallax-bg/subject` 会以 `handleNotAlive` + alpha=1 留在 SurfaceFlinger 根层，盖住壁纸；重启 miwallpaper 清不掉，需重启 SurfaceFlinger 或整机。v1 规避方式：避免在视差生效时强杀 SystemUI；后续版本改用 SystemUI 自有的 `TYPE_WALLPAPER` 窗口绘制（进程死亡时由 WindowManager 自动移除）。
- **主题 `crop_subject` 可能包含整张原壁纸**：视差主体层直接使用 `/data/system/theme_magic/users/0/wallpaper/crop_subject`；若该抠像本身包含背景（当前测试主题即是），会盖住导入的视差背景。这与普通视差壁纸的行为一致，不是折叠集成的额外问题；v2 可考虑只用背景层或按主题能力提示。
- 重启后 `debug.*` 属性不持久化：App 启动会补推并补发开启广播；若用户重启后未打开 App，四壁纸和视差都不会自动恢复（与上游其它链一致）。

### 阶段 6：四槽位效果通用化 + 光栅壁纸（2026-12-09/10）

目标：四个槽位都可选「静态 / 视差 / 光栅」，同一时刻最多一个效果槽；光栅复用现有
`RasterRenderer` / `RasterFlag` 通道，只增加「槽位场景（锁屏/桌面）+ 内/外屏」作用域。
v1 只支持图片型光栅组；视频组需要关键帧优化，留到后续版本。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-09 | `data/FoldControl.kt` | `FoldSlotEffect` 增 `RASTER`；`FoldSlotState` 增 `rasterGroupId`；`FoldSlot` 增 `isInner/isLock/isHome`；`setEffect()` 改为四槽位通用并保证单效果槽；`apply()` 校验光栅组、写 `fold_raster` 属性、重启壁纸进程后经 `WallpaperProc.applyWhenReady` 再启用光栅；`restore()` 同时撤销光栅。 |
| 2026-12-09 | `data/FoldRasterControl.kt`（新增） | 槽位光栅开关：校验图片组 → 写 `fold_raster_slot/group` → 推 `FoldFlag.PROP_RASTER` + `RasterFlag.push(active, key, scope, … foldDisplay)`。 |
| 2026-12-09 | `data/RasterFlag.kt` | 新增 `PROP_FOLD_DISPLAY`（`debug.hyperextreme.raster_fold_display`，-1 普通 / 0 内屏 / 1 外屏）；`push()` 增 `foldDisplay` 参数并原子下发。 |
| 2026-12-09 | `data/MaskPrefs.kt` | 新增 `KEY_FOLD_RASTER_SLOT` / `KEY_FOLD_RASTER_GROUP` 与读写；光栅槽位与视差槽位互斥。 |
| 2026-12-09 | `data/MaskProvider.kt` | `config` 增补折叠光栅槽位/组；换壁纸自动关闭与壁纸进程重启收尾时同时清理折叠光栅。 |
| 2026-12-09 | `data/FoldFlag.kt` | 新增 `PROP_RASTER`（`debug.hyperextreme.fold_raster`）与 `pushRaster()`。 |
| 2026-12-09 | `App.kt` | 启动补推 `FoldFlag.pushRaster`；若槽位选择光栅，经 `WallpaperProc.applyWhenReady` 重新启用；若两个效果都有脏数据，以视差为准。 |
| 2026-12-09 | `hook/HookRuntime.kt` | 新增 `displayMetrics()` / `isInnerDisplay()`（DisplayManager 实时取默认屏尺寸，折叠切换不滞后）。 |
| 2026-12-09 | `hook/HookEntry.kt` | 光栅轮询读 `PROP_FOLD_DISPLAY`；当前屏幕不匹配时停止渲染器，屏幕切换时重建；启动日志带 foldDisplay。 |
| 2026-12-09 | `hook/RasterRenderer.kt` | 启动尺寸改用 `HookRuntime.displayMetrics()`，折叠切换后按新屏幕/新 leash 重建。 |
| 2026-12-09 | `hook/FoldWallpaper.kt` | 互斥判定豁免折叠光栅：`fold_raster` 属性（或组 id）非空时不再把 `raster_active` 算作冲突链。 |
| 2026-12-09 | `ui/FoldWallpaperDetail.kt` | 每个槽位卡新增「效果」下拉（静态图片 / 视差壁纸 / 光栅壁纸）；选光栅时显示「光栅组」下拉（仅列图片组）；应用/恢复同时处理光栅；页面文案与按钮改为通用「效果」。 |

真机验证（2026-12-09/10，MIX Fold 3）：
- **外屏锁屏光栅**：折叠态、scope=0、foldDisplay=1，1080×2520 正确挂载并显示测试组渐变图；日志 `RASTER 渲染器已启动` / `RASTER 挂载：showWhenLocked=true`。
- **屏幕作用域门控**：把 foldDisplay 改成 0（内屏）后，外屏立即 `RASTER 折叠槽位不在当前屏幕 → 停止渲染器`，回到静态蓝图。
- **外屏桌面光栅**：scope=1、foldDisplay=1，渲染器挂到桌面 leash；用户晃动手机确认有光栅擦除效果。
- 光栅停止/切换走 `RasterRenderer.stopInternal` 的 `Transaction.remove`，不会像视差那样依赖壁纸 leash 的生命周期。

已知限制：
- 折叠槽位光栅 v1 **只支持图片组**；视频组在 UI 中不列出，`FoldRasterControl` 也会拒绝。
- 效果槽同一时刻只有一个；选择光栅会清掉其它槽位的视差/光栅意图。
- 光栅组下拉目前按「组 1 / 组 2…」显示，未读取用户自定义名称（光栅组本身没有名称字段）。
- 光栅渲染器在 SystemUI 被强杀时同样可能留下 `he-raster-*` 层（与视差同源问题）；正常停止/切换会主动 `Transaction.remove`，重启 SurfaceFlinger 可清孤儿层。

### 阶段 7：空间壁纸槽位化（2026-12-10）

目标：四个槽位都可选「空间壁纸」；复用现有 `SpatialRenderer` / `SpatialFlag`，增加
「槽位场景（锁屏/桌面）+ 内/外屏」作用域。v1 只支持 LSPosed 链；空间缓存需先在
「功能 → 空间壁纸」选择图片并生成深度缓存。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-10 | `data/FoldControl.kt` | `FoldSlotEffect` 增 `SPATIAL`；`FoldSlotState` 增 `spatialKey`；`setEffect()` 支持空间缓存 key；`apply()` 校验空间缓存、写 `fold_spatial` 属性、重启壁纸进程后经 `WallpaperProc.applyWhenReady` 启用空间；`restore()` 同时撤销空间。 |
| 2026-12-10 | `data/FoldSpatialControl.kt`（新增） | 槽位空间开关：校验 `SpatialDepth.listCandidates(...).hasLayers` → 写 `fold_spatial_slot/key` → 推 `FoldFlag.PROP_SPATIAL` + `SpatialFlag.push(active, key, scope, lockDepth, crop, foldDisplay)`。 |
| 2026-12-10 | `data/SpatialFlag.kt` | 新增 `PROP_FOLD_DISPLAY`（`debug.hyperextreme.spatial_fold_display`，-1 普通 / 0 内屏 / 1 外屏）；`push` / `pushRestart` 增 `foldDisplay` 参数并原子下发。 |
| 2026-12-10 | `data/FoldFlag.kt` | 新增 `PROP_SPATIAL`（`debug.hyperextreme.fold_spatial`）与 `pushSpatial()`。 |
| 2026-12-10 | `data/MaskPrefs.kt` | 新增 `KEY_FOLD_SPATIAL_SLOT` / `KEY_FOLD_SPATIAL_KEY` 与读写；与视差/光栅槽位互斥。 |
| 2026-12-10 | `data/MaskProvider.kt` | `config` 增补折叠空间槽位/key；换壁纸自动关闭与壁纸进程重启收尾时同时清理折叠空间。 |
| 2026-12-10 | `App.kt` | 启动补推 `FoldFlag.pushSpatial`；槽位选择空间时经 `WallpaperProc.applyWhenReady` 重新启用；效果优先级 视差 > 空间 > 光栅。 |
| 2026-12-10 | `hook/HookEntry.kt` | 空间轮询读 `PROP_FOLD_DISPLAY`；当前屏幕不匹配时停止渲染器，屏幕切换时重建；启动日志带 foldDisplay。 |
| 2026-12-10 | `hook/SpatialRenderer.kt` | 启动尺寸改用 `HookRuntime.displayMetrics()`，折叠切换后按新屏幕/新 leash 重建。 |
| 2026-12-10 | `hook/FoldWallpaper.kt` | 互斥判定豁免折叠空间：`fold_spatial` 属性（或空间 key）非空时不再把 `spatial_active` 算作冲突链。 |
| 2026-12-10 | `ui/FoldWallpaperDetail.kt` | 效果下拉新增「空间壁纸」；选空间时显示「空间缓存」下拉（仅列 `hasLayers` 的候选）；应用/恢复同时处理空间。 |

真机验证（2026-12-10，MIX Fold 3）：
- **外屏锁屏空间**：折叠态、scope=0、foldDisplay=1，1080×2520 正确挂载；日志 `SPATIAL meta OK layers=2` / `SPATIAL depth OK layers=2` / `SPATIAL 挂载：scope=0 showWhenLocked=true`；画面显示蓝网格背景 + 红色前景圆。
- **屏幕作用域门控**：把 foldDisplay 改成 0（内屏）后，外屏立即 `SPATIAL 折叠槽位不在当前屏幕 → 停止渲染器`。
- **深度场路径**：空间 provider 只读 `files/spatial/<key>/layers/depth.png`（不是缓存根目录），测试缓存补到该路径后 `depth OK`。

已知限制 / 待验证：
- 折叠槽位空间 v1 只支持 **LSPosed 链**；系统壁纸服务模式与四壁纸互斥。
- 空间缓存需先在「功能 → 空间壁纸」生成；折叠页只列出 `hasLayers` 的候选，不提供生成入口。
- 外屏桌面 / UI 完整应用流程（选择空间 → 应用 → 晃动确认）尚未走完；已用系统属性验证锁屏作用域与深度渲染。
- 锁屏画报模式（`MiuiKeyguardPictorialWallpaper`）不走 `FoldWallpaper` 的两个 Anim 渲染器；在画报壁纸生效时，锁屏静态底图可能显示原生图。这是四壁纸 hook 的既有覆盖范围问题，与空间槽位无关。
- 空间缓存下拉按「缓存 1 / 缓存 2…」显示，未读取原图名称。

### 阶段 8：Alive 壁纸槽位化（2026-12-10）

目标：锁屏槽位可选「Alive 壁纸」（保留 AOD + 锁屏 + 景深主体），桌面仍由该槽位静态图兜底。
Alive 是 AOD/锁屏/桌面三态链，v1 不做「桌面槽 Alive」；同一时刻仍最多一个效果槽。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-10 | `data/FoldControl.kt` | `FoldSlotEffect` 增 `ALIVE`；`FoldSlotState` 增 `aliveId`；`setEffect()` 支持 Alive 卡 id；`apply()` 校验锁屏槽位、卡片可用、AOD 已开启，写 `fold_alive` 属性、重启壁纸进程后经 `WallpaperProc.applyWhenReady` 启用 Alive；`restore()` 同时撤销 Alive。 |
| 2026-12-10 | `data/FoldAliveControl.kt`（新增） | 槽位 Alive 开关：校验 `AliveStore` 卡片 → 写 `fold_alive_slot/id` → 推 `FoldFlag.PROP_ALIVE` + `AliveFlag.push(scope=LOCK, depth, style, ver, foldDisplay)`；只用于 `slot.isLock`。 |
| 2026-12-10 | `data/AliveFlag.kt` | 新增 `PROP_FOLD_DISPLAY`（`debug.hyperextreme.alive_fold_display`，-1 普通 / 0 内屏 / 1 外屏）；`push` 增 `foldDisplay` 参数并原子下发。 |
| 2026-12-10 | `data/FoldFlag.kt` | 新增 `PROP_ALIVE`（`debug.hyperextreme.fold_alive`）与 `pushAlive()`。 |
| 2026-12-10 | `data/MaskPrefs.kt` | 新增 `KEY_FOLD_ALIVE_SLOT` / `KEY_FOLD_ALIVE_ID` 与读写；与视差/空间/光栅槽位互斥。 |
| 2026-12-10 | `data/MaskProvider.kt` | `config` 增补折叠 Alive 槽位/卡 id；换壁纸自动关闭与壁纸进程重启收尾时同时清理折叠 Alive。 |
| 2026-12-10 | `App.kt` | 启动补推 `FoldFlag.pushAlive`；槽位选择 Alive 时经 `WallpaperProc.applyWhenReady` 重新启用；效果优先级 视差 > 空间 > 光栅 > Alive。 |
| 2026-12-10 | `hook/HookEntry.kt` | Alive 轮询读 `PROP_FOLD_DISPLAY`；当前屏幕不匹配时停止渲染器，屏幕切换时重建；启动日志带 foldDisplay。 |
| 2026-12-10 | `hook/AliveRenderer.kt` | 启动尺寸改用 `HookRuntime.displayMetrics()`，折叠切换后按新屏幕/新 leash 重建。 |
| 2026-12-10 | `hook/FoldWallpaper.kt` | 互斥判定豁免折叠 Alive：`fold_alive` 属性（或 Alive 卡 id）非空时不再把 `alive_active` 算作冲突链。 |
| 2026-12-10 | `ui/FoldWallpaperDetail.kt` | 效果下拉新增「Alive壁纸」；选 Alive 时显示「Alive 卡」下拉（启航/留光）；非锁屏槽位选择 Alive 会提示只支持锁屏；应用前检查 AOD 已开启。 |

真机验证（2026-12-10，MIX Fold 3）：
- **外屏锁屏 Alive**：折叠态、scope=0、foldDisplay=1，1080×2520 正确挂载；日志 `ALIVE 照片：锁屏 1080×2520` / `ALIVE 首帧完成：1 个挂载目标（锁屏态）` / `ALIVE 挂载：showWhenLocked=true`；画面显示测试卡绿渐变 + 白/红圆。
- **屏幕作用域门控**：把 foldDisplay 改成 0（内屏）后，外屏立即 `ALIVE 折叠槽位不在当前屏幕 → 停止渲染器`。
- **AOD**：系统 `doze_always_on=1`，Alive 渲染器正常启动；AOD 实际动画待用户锁屏目视确认。

已知限制 / 待验证：
- 折叠槽位 Alive v1 **只支持锁屏槽位**（AOD/锁屏）；桌面槽 Alive 留到后续版本。
- 应用前必须开启系统「息屏显示」；未开启时 `FoldControl.apply` 与 UI 都会拒绝。
- 关闭折叠 Alive **不走** `AliveControl.disable`（那个会延迟重启 miwallpaper 清残留）；只停渲染器 + 清属性，静态图兜底。若出现残留层，可重启壁纸进程/整机。
- Alive 卡需先在「功能 → Alive壁纸」创建；折叠页只列出 `usable` 的卡，不提供创建入口。
- UI 完整应用流程（锁屏槽位 → Alive → 卡 1 → 应用）尚未走完；后端锁屏作用域已用系统属性验证。

### 阶段 9：四槽位独立效果 + 可见槽位路由（2026-12-10）

目标：四个槽位可以各配一种效果（视差/空间/光栅；Alive 仅锁屏），但**只有当前可见槽位**
真正渲染：内屏/外屏 × 锁屏/桌面。折叠、解锁时由 SystemUI 的路由线程自动停旧启新。
视差背景的每槽位独立文件留到下一阶段。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-10 | `data/FoldControl.kt` | `setEffect()` 不再清空其它槽位（四槽位独立配置）；`apply()` 逐个校验所有效果槽位，重启壁纸进程后调用 `FoldSlotFlag.pushAll`；`restore()` 调用 `FoldSlotFlag.clearAll`。 |
| 2026-12-10 | `data/FoldSlotFlag.kt`（新增） | 四槽位效果规格通道：`debug.hyperextreme.fold_spec_<slot>` = `none` / `parallax` / `raster|…` / `spatial|…` / `alive|…`；同时写 `fold_multi` 与各链「存在任一槽位使用」标记；支持 `pushAll` / `clearAll`。 |
| 2026-12-10 | `data/FoldFlag.kt` | 新增 `PROP_SPEC_PREFIX`、`PROP_MULTI`。 |
| 2026-12-10 | `hook/FoldEffectRouter.kt`（新增） | 250ms 轮询：按 `HookRuntime.isInnerDisplay()` + `KeyguardManager.isKeyguardLocked` 解析可见槽位，读该槽位规格；切换时先停旧链（光栅/空间/Alive + 视差覆盖），再启动新链。SystemUI 是 system uid，直接反射 `SystemProperties.set` 写 `debug.*`，不依赖 App root。 |
| 2026-12-10 | `hook/ParallaxBg.kt` | 新增运行时槽位覆盖：路由激活时 `active/foldSlot` 由覆盖决定；切到别的效果时 `onFoldRouterForceOff`（强制关闭，不回落普通视差），折叠效果关闭时 `onFoldRouterRelease`（释放覆盖，普通视差可恢复）。 |
| 2026-12-10 | `hook/HookEntry.kt` | `installSystemUiHooks` 启动 `FoldEffectRouter.start()`。 |
| 2026-12-10 | `App.kt` | 启动时若折叠四壁纸启用，读取槽位状态并在后台 `FoldSlotFlag.pushAll`，不再按单效果调用各 `FoldXControl.enable`。 |
| 2026-12-10 | `ui/FoldWallpaperDetail.kt` | 移除「同一时刻最多一个效果」文案与按首个效果槽校验/提示；按钮改为「应用壁纸与效果」，提示已配置效果槽位数量；每个槽位独立选择效果与配置。 |

真机验证（2026-12-10，MIX Fold 3，手动规格 + 真实 UI 状态）：
- 路由器启动后正确解析 `outer_lock`；设置 `outer_lock` 规格为空间后，`spatial_active=1` / `spatial_key` 正确；
- 同一槽位切到光栅规格后，`raster_active=1`、`spatial_active=0`；
- 切到视差规格后，三条重链 active 全部为 0（视差由 SystemUI 内覆盖启动）；
- 切到 `none` 后全部 active=0；
- **锁屏/桌面自动切换**：用户在 04:37 解锁外屏，路由器日志 `可见槽位=outer_home → 启动光栅`；04:38 锁屏，自动切回 `outer_lock → 启动空间`；
- SystemUI 直接写 `debug.*` 属性成功（`alive/spatial/raster` 的 active/key/scope/foldDisplay 均按预期变化）。

已知限制 / 待做：
- 视差仍使用全局背景（规格暂为 `parallax`）；**每槽位独立视差背景**是下一阶段（已在阶段 12 完成）。
- 路由器按 `KeyguardManager.isKeyguardLocked` 判断锁屏/桌面；AOD 视为锁屏。特殊锁屏/画报模式需再验证。
- 切换时先停旧链再启新链，理论上会有 250ms 级空窗（静态图兜底）；后续可做重叠过渡。
- 测试中的 raster/spatial 规格使用占位 key（素材已清理），只验证路由与属性；完整四效果视觉验证需重新准备素材后走 UI。
- 锁屏遮罩按内/外屏分别生效尚未实现。

### 阶段 10：锁屏遮罩按内/外屏生效 v1（2026-12-10）

目标：锁屏遮罩替换（subject / subject_mask）可以只作用于内屏或外屏；另一屏保留系统原图。
v1 不做两套独立素材；`crop_subject` 仍是系统共享文件（见已知限制）。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-10 | `data/MaskPrefs.kt` | 新增 `mask_scope`（0 内+外 / 1 仅内 / 2 仅外）与读写；新增 `MASK_SCOPE_*` 常量。 |
| 2026-12-10 | `data/MaskScopeFlag.kt`（新增） | `debug.hyperextreme.mask_scope` 系统属性；App 设置/启动时推送，AOD 进程读取。 |
| 2026-12-10 | `hook/HookRuntime.kt` | `desiredBitmap` / `desiredSubject` 开头按 `maskScopeAllows()` 判断当前屏幕；不匹配返回 null，让 hook 放行系统原图。`crop_subject` 读取仍按 isDerived 放行（共享文件限制）。 |
| 2026-12-10 | `ui/MaskUiState.kt` | 新增 `maskScope` 状态与 `applyMaskScope()`：写 prefs + 推属性 + toast。 |
| 2026-12-10 | `ui/MaskTabs.kt` | 「锁屏遮罩替换」页的「替换行为」卡新增「生效屏幕」下拉（内屏+外屏 / 仅内屏 / 仅外屏）。 |
| 2026-12-10 | `App.kt` | 启动补推 `MaskScopeFlag.push(prefs.maskScope)`。 |

已验证：
- 编译通过；`mask_scope` 属性通道已接上，页面下拉会写 prefs + 属性。
- 待真机验证：选「仅外屏」后应用遮罩，外屏锁屏主体替换、内屏保持系统原图（需要 AOD 进程加载新模块 + 实际遮罩素材）。

已知限制：
- `subject` / `subject_mask` 按屏幕生效；`crop_subject` 是系统 `theme_magic` 下的共享文件，仍会被写成同一份。若内/外屏壁纸裁切差异很大，最终渲染层可能仍对不齐；两套独立 `crop_subject` + 读取/切换是下一阶段。
- 切换「生效屏幕」后需要重新点「立即替换」，hook 才会按新 scope 重写/放行。
- 变更后 AOD/SystemUI 进程要重启一次才能加载新 `HookRuntime` 代码。

### 阶段 11：锁屏遮罩基准改为折叠锁屏槽（2026-12-10）

用户反馈：锁屏遮罩替换页的「当前壁纸」显示的是旧动漫图，而当前壁纸是纯色四壁纸；
且页面里不能更换当前壁纸。根因：预览/合成读的是系统模板 `templates/current/wallpaper` 和
`image/lock_wallpaper.jpg`，不是四壁纸的锁屏槽 `wallpaper4_*_lock.jpg`。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-10 | `hook/HookRuntime.kt` | 新增 `foldLockWallpaperFile()`：折叠四壁纸启用时按当前屏幕取 `wallpaper4_inner_lock.jpg` / `wallpaper4_outer_lock.jpg`。`readCurrentWallpaper()` 优先用它合成主体；`pushLockWallpaperThumb()` 优先把它作为遮罩页预览；`syncFiles()` 在折叠基准下跳过系统模板裁切，直接把主体写入 `crop_subject`（锁屏槽图已是显示空间）。 |
| 2026-12-10 | `ui/MaskTabs.kt` | 「当前壁纸」卡改名「当前锁屏壁纸」，并显示「来自折叠屏四壁纸的锁屏槽 · 点此更换」跳转（折叠启用时）；页面顶部增加用途说明：只替换锁屏景深前景层，不更换壁纸本身。 |
| 2026-12-10 | `hook/HookRuntime.kt` + `MaskScopeFlag` | 保留阶段 10 的「生效屏幕」作用域：subject/subject_mask 只替换选中屏幕；折叠基准同样按屏幕取锁屏槽图。 |

说明：
- 遮罩页的「当前锁屏壁纸」不是桌面壁纸。内屏桌面绿色、锁屏红色、外屏锁屏蓝色是四壁纸的四个槽位；
  遮罩替换只作用于锁屏景深前景，所以基准应是当前屏幕的**锁屏槽**。
- 页面本身不更换壁纸；需要换锁屏图请从卡片下的「点此更换」进入「折叠屏四壁纸」。
- 已知限制：`crop_subject` 是系统共享文件；折叠基准下会直接写入当前锁屏槽的主体。两套独立
  `crop_subject`（内/外屏各一份）仍待后续。

### 阶段 12：每槽位独立视差背景（2026-12-10）

目标：视差不再共用全局 `parallax_bg.png`，四个槽位各自使用自己的静态壁纸作为背景；
换槽时重新解码，某一槽未就绪时保持该槽静态图，绝不回落到别的槽位或全局背景。
折叠槽位 v1 只做背景视差，不叠 `crop_subject` 主体（共享文件，可能不属于当前槽）。

| 日期 | 文件 | 修改说明 |
| --- | --- | --- |
| 2026-12-10 | `data/MaskProvider.kt` | `parallax/<slot>` 只返回该槽位的 `FoldControl.renderedFile`；渲染图缺失时抛 `FileNotFoundException`，不再回落到全局 `parallax_bg.png`。无槽位路径仍返回全局背景（普通视差）。 |
| 2026-12-10 | `hook/ParallaxBg.kt` | 背景缓存增加槽位键：`imageSlot` / `desktopBgSlot` / `desktopBgLoadingSlot`；解码按槽位取流。新增 `backdropForSlot(slot)`，锁屏/桌面缓存不跨槽复用；槽位未就绪时返回 null，保持系统静态图。 |
| 2026-12-10 | `hook/ParallaxBg.kt` | 解码队列改为「单线程 + 最新请求优先」：切换槽位时旧解码结果作废，避免 A 槽的图晚到覆盖 B 槽。 |
| 2026-12-10 | `hook/ParallaxBg.kt` | 路由异步重读增加代次 `foldRouterGen`：`stopAll` 与 `start` 连续触发时，旧代次结果不再落地。 |
| 2026-12-10 | `hook/ParallaxBg.kt` | 路由强制关闭/释放时作废背景缓存与正在解码的请求；配合 `fold_multi` 0→1 的过渡态，让换壁纸后重新解码。 |
| 2026-12-10 | `hook/FoldEffectRouter.kt` | `foldActive=1 && multi=0`（应用壁纸的过渡态）改为强制关闭而非释放，避免普通视差回落到全局背景。 |
| 2026-12-10 | `hook/ParallaxSubjectLayer.kt` | `attach(..., withSubject)` 与 `subjectEnabled()`；折叠槽位传 `withSubject=false`，跳过 `crop_subject` 主体层；`destroy()` 清空背景/主体位图，防止换壁纸后重挂仍用旧图。 |
| 2026-12-10 | `hook/ParallaxDesktopLeash.kt` | `ensure(..., withSubject)`；主体模式变化时销毁重建层。 |
| 2026-12-10 | `hook/ParallaxBg.kt` | 折叠槽位不建 `TYPE_WALLPAPER` 主体窗口（`showWindow = !fold`），避免旧动漫主体叠到四壁纸上。 |
| 2026-12-10 | `data/FoldParallaxControl.kt` | `isConfigured(ctx, slot)` 改为检查该槽位自己的静态图；不再要求先选全局视差背景。 |
| 2026-12-10 | `data/FoldControl.kt` | 应用前校验：视差槽位必须有可用的 `renderedPath`，提示改为“还没有静态壁纸，无法作为视差背景”。 |
| 2026-12-10 | `ui/FoldWallpaperDetail.kt` | 选择视差时按槽位校验，提示视差直接使用该槽位壁纸作为背景。 |

真机验证（2026-12-10，MIX Fold 3，外屏锁屏）：
- 手动设置 `fold_spec_outer_lock=parallax` 后，路由日志 `可见槽位=outer_lock 规格=parallax`；
- 解码日志 `视差背景解码：1080x2520 slot=outer_lock p10=#ff1d89e4`，截图锁屏背景为外屏锁屏蓝图；
- 不再出现旧动漫主体（折叠槽位跳过 `crop_subject`）；
- Provider 按槽位返回不同图：`outer_lock` 中心 `srgb(29,137,228)`（蓝），`outer_home` 中心 `srgb(253,215,52)`（黄）；
- 测试后规格已恢复 `none`，锁屏密码设置已恢复。
- **用户确认（2026-12-10）**：外屏桌面黄色、内屏锁屏红色、内屏桌面绿色均正常；折叠/展开过程中路由日志依次经过
  `inner_home → inner_lock → outer_lock → outer_home`，四槽位静态壁纸切换正常。

已知限制 / 待验证：
- 外屏桌面（`outer_home`）运行时的视觉验证需要先解锁；本次设备有安全锁，未强行解锁，已用 provider 分槽取图 + 与 `outer_lock` 相同的解码路径验证。
- 折叠视差 v1 只动背景，不显示主体；要做“每槽位主体”需要每槽独立的 `crop_subject` 或主体图，后续再做。
- 内屏两槽（`inner_lock` / `inner_home`）需要在展开态用真实壁纸再走一遍。

### 阶段 13：四槽位效果完整验证（2026-12-10）

目标：用真实运行路径验证「四槽位各配一种效果，只有当前可见槽位生效」：
- 内屏锁屏 = 光栅；
- 内屏桌面 = 空间；
- 外屏锁屏 = Alive；
- 外屏桌面 = 视差。

测试素材（验证后已删除，不影响用户壁纸）：
- 光栅组 `1765300000001`：3 张 1080×2520 测试帧，文件名符合 `img_<ts>_<16hex>.jpg`；
- 空间缓存 `0123456789abcdef`：`layers/layer0.png`（蓝底）、`layers/layer1.png`（黄色前景圆）、
  `layers/depth.png`、`layers/meta.json`（version 65、layers=2、layerInfo 两项）；
- Alive 卡 `1796705000001`：锁屏图 `lock_1796705000001_0123456789abcdef.jpg`；
  **卡 id 必须是纯数字、文件名必须符合 `lock_<ts>_<16hex>.jpg`**，否则 provider 会拒绝。

验证结果（MIX Fold 3，外屏 + 展开内屏）：
- UI 完整走通：四个槽位分别选「光栅 / 空间 / Alive / 视差」→「应用壁纸与效果」，
  四条 `debug.hyperextreme.fold_spec_*` 正确写入；应用后四张 `wallpaper4_*.jpg` 仍为原四色；
  Alive 测试卡最初 id 不符合 provider 白名单，修正素材后通过同一条规格通道完成渲染验证；
- 外屏桌面：`outer_home` 视差启动，解码 `slot=outer_home p10=#fffdd734`（黄色），
  截图桌面为黄色四壁纸，无旧主体；
- 外屏锁屏：`outer_lock` Alive 启动，渲染器日志 `ALIVE 渲染器已启动：key=1796705000001`，
  截图锁屏为紫色测试卡；同一槽位再切光栅/空间也分别成功（光栅 3 张帧、空间 2 层 + depth OK）；
- 展开内屏：解锁后路由 `inner_home` 空间启动，日志 `SPATIAL depth OK layers=2`、
  `渲染器已启动：… 屏幕 1916×2160 … 挂载=桌面/背景`，截图内屏桌面为蓝底 + 黄色前景圆；
- 内屏锁屏：按电源键后路由 `inner_lock` 光栅启动，日志 `RASTER 渲染器已启动：
  key=1765300000001 scope=0 图 3 张，屏幕 1916×2160`，截图锁屏为测试光栅帧；
- 切回 `none` 后三条重链 active 全部归零，内屏锁屏恢复红色静态壁纸。

清理：
- 测试光栅组/空间缓存/Alive 卡目录已删除；
- `fold_wallpaper_slots.xml` 四个槽位 effect 已恢复 `NONE`，各效果 id 清空；
- 四条 `fold_spec_*` 已恢复 `none`；`fold_active=1`、`fold_multi=1`；
- 测试截图与 `/data/local/tmp` 临时素材已删除；锁屏密码设置已恢复。

已知限制：
- 本次使用合成测试素材验证渲染链路，真实照片的空间壁纸仍需在「空间壁纸」页生成深度缓存后走同一流程；
- 内屏/外屏作用域由 `foldDisplay=0/1` + `scope` 双门控制，日志已确认；真实壁纸下的视觉抽查已完成外屏两种、内屏两种；
- Alive 仍只支持锁屏槽位（AOD/锁屏），桌面槽选择 Alive 会被 UI 与 `FoldControl.apply` 拒绝。

### 阶段 14：1.0.0 发布准备（2026-12-10）

- 将 `cover.png` / `intro.png` / `profile_photo.jpg` 替换为本 fork 自制素材，
  不再使用上游品牌图；README 的品牌素材说明同步改为自制。
- README 移除“开发中 / 首个 Release 前复核素材”等发布前占位说明，
  说明四壁纸与四槽位效果已提供。
- 版本保持 `versionCode=1` / `versionName=1.0.0`，applicationId
  `io.github.bemlyav86happy.hyperextreme.fold`，显示名 `HyperExtreme Fold`。
- 发布签名使用仓库外 `keystore/release.jks` + `keystore.properties`（均在 `.gitignore` 内，
  不进入源码仓库）；APK 使用该密钥签名，源码与 APK 对应同一 commit。
- 首次 Release 的源码提交、Tag 与 APK 资产在发布时生成；APK 不入库，只挂 GitHub Release。

### 阶段 15：1.0.1 图标、兼容性与仓库归属修正（2026-12-12）

- 应用图标改为 README 封面同款四色方块（青 / 绿 / 蓝 / 黄），
  背景改为深蓝 `#0B1020`，并补充单色 monochrome 图层供系统主题图标使用。
- 兼容性说明改为**只适配 HyperOS 3**，移除 HyperOS 4 适配/测试表述；
  Issue 模板同步改为 HyperOS 3，并把“最新版本”基准改为 GitHub Releases。
- `versionCode` 升至 `2`，`versionName` 升至 `1.0.1`。
- 仓库 `HyperWallpaper4` 已归档，README 顶部标注迁移至 HyperExtreme Fold。
- `HyperExtreme-Fold` 仓库改为 GitHub 上游 `22Frederic/HyperExtreme` 的**真 fork**，
  仓库页显示 `forked from 22Frederic/HyperExtreme`；原有 1.0.0 Release 重新落到 fork 中，
  并发布 1.0.1。

### 阶段 16：折叠页改为「功能页配置、槽位分配」1.0.2（2026-12-12）

用户反馈：折叠页里不应再要求“换图”；Alive 选了卡却显示“无图”；只能看到“卡 1”名称。
本阶段把折叠页从“二次选图”改为“分配功能页素材”：

- 槽位卡头部显示当前效果素材的缩略图与说明：
  - Alive：卡序号、启航/留光、锁屏图、AOD 是否跟随锁屏；
  - 空间：缓存序号、含原图/仅层图；
  - 光栅：组序号、图片数量、镜像开关；
  - 视差：本槽静态图 / 功能页背景；
  - 静态图：保留本页“选图/换图”。
- 效果槽位不再显示“换图”，改为「去配置」和「打开 功能 → 对应功能页」入口。
- 效果下拉选项补充样式/数量/来源描述，不再只有“卡 1/组 1”。
- 允许**纯效果槽位、无静态图**直接应用：`FoldControl.apply` 不再要求至少一张静态图；
  没有 `wallpaper4_*.jpg` 的槽位由 FoldWallpaper 回退原生，效果层由路由启动。
- 视差槽位没有静态图时，回落到 `功能 → 视差壁纸` 的全局背景；`MaskProvider` 与
  `FoldParallaxControl` 同步支持。
- 应用按钮区分「应用壁纸与效果 / 应用效果配置 / 应用四张壁纸」。
- `versionCode` 升至 `3`，`versionName` 升至 `1.0.2`；`BUILD_TAG` 同步更新。

已验证（MIX Fold 3，外屏）：
- 用户已有 Alive 卡 1、无静态图；折叠页显示 Alive 卡缩略图与「卡 1 · 启航 · 锁屏图 · AOD 跟随锁屏」；
- 点击「应用效果配置」后，四个槽位规格正确写入；
- 锁屏后路由切到 `outer_lock`，Alive 渲染器启动，锁屏正常显示 Alive 卡。

### 阶段 17：静态壁纸独立配置页 1.0.3（2026-12-12）

用户要求：静态壁纸和 Alive 等效果同级，先在功能页配置，折叠页不再弹选图。

- 新增 `DetailPage.StaticWallpaper` 与「功能 → 静态壁纸」入口；
  该页只配置折叠屏四槽位的静态图与裁剪，不涉及效果分配。
- `StaticWallpaperDetail.kt`（新增）：四槽位缩略图 + 选图/换图 + 裁剪，
  底部提供「打开 功能 → 折叠屏四壁纸」。
- `FoldWallpaperDetail` 移除相册/裁剪逻辑与「选图/换图」：
  - 每个槽位头部只显示当前效果素材缩略图与「去配置」；
  - 静态槽位的「去配置」跳 `静态壁纸`，视差/空间/光栅/Alive 跳对应功能页；
  - 折叠页只保留效果下拉、素材选择、应用与恢复；
  - 增加 ON_RESUME 重新读取槽位状态，从功能页返回后立即刷新。
- `MaskDetailActivity` 补 `onNewIntent`：singleTop 下从「去配置 / 打开功能页」跳转时原地切换页面，
  不再出现“点了没反应”。
- `versionCode` 升至 `4`，`versionName` 升至 `1.0.3`；`BUILD_TAG` 同步更新。

### 阶段 18：Alive 支持折叠桌面槽 1.0.4（2026-12-12）

用户反馈：Alive 在 HE 里本来有锁屏 / 桌面 / AOD 三态，但折叠页 Alive 只显示锁屏，
应该直接复用 功能 → Alive壁纸 的完整配置，按槽位使用对应画面。

- 取消 Alive 对折叠槽位的「仅锁屏」限制：
  - 锁屏槽：scope=0，挂锁屏 leash（锁屏图 + AOD + 景深主体）；
  - 桌面槽：scope=1，挂桌面 leash，使用卡片的桌面图；没有桌面图时回落锁屏图；
  - 桌面槽不推景深主体开关（景深只属于锁屏槽）。
- `FoldControl.apply` / `FoldSlotFlag.buildSpec` 不再拒绝桌面槽 Alive；
  `FoldEffectRouter.startAlive` 按槽位设置 scope；`FoldAliveControl.enable` 同步支持。
- 折叠页 Alive 预览：锁屏槽显示锁屏图/AOD 描述，桌面槽显示桌面图（或“与锁屏一致”）。
- Alive 卡下拉仍只选卡，具体配置完全来自 功能 → Alive壁纸；折叠页不复制配置。
- `versionCode` 升至 `5`，`versionName` 升至 `1.0.4`；`BUILD_TAG` 同步更新。

### 阶段 19：合并上游 HyperExtreme v1.1（2026-12-13）

上游 `8d79ce1984`（`feat:v1.1`）带来 60 个文件、约 3210 行新增：
Alive 显示区域调整、Alive 桌面模糊、非全屏 AOD 连续过渡、全屏 AOD 壁纸模糊、
三条壁纸链统一启停/清理、Alive/Raster/Spatial 渲染器更新、miuix 0.9.5-rc05。

合并方式：
- 在临时分支用上游 patch 重建 `upstream-1.1`，再合并到基于 1.0.4 的 `merge-1.1`；
- 14 个冲突逐个解决：保留 fork 身份/更新源/自制素材/折叠四壁纸；
- 同时保留上游新增的状态通道、HookWallpaperControl、AOD 旗标、
  AliveCrop/AliveDesktopBlur/CoverBitmap、WallpaperLayerCleanup 与新渲染器逻辑；
- `AliveFlag` / `RasterFlag` / `SpatialFlag` 保留我们的 `PROP_FOLD_DISPLAY`，
  同时改用上游的 `HookWallpaperControl.publish` 和 stop command；
- `MaskPrefs` / `MaskProvider` / `HookRuntime` 同时保留折叠槽位键与上游
  `hookWallpaperGenerations`、AOD 开关、Alive crop/desktopBlur 字段；
- `App.kt` 同时补推 FoldFlag/FoldSlotFlag 与上游 AodEffectFlag/AliveDeskAod；
- `AliveRenderer` 采用上游 `AliveCrop.screenSize` 与 AOD 逻辑，保留 fork 的 AUTHORITY。

HyperOS 3 适配：
- 上游「非全屏AOD连续过渡」「全屏AOD壁纸模糊」「AOD壁纸交接」依赖 OS4（API 37）
  的字段/方法；本 fork 只适配 OS3，因此在 OS3 上：
  - `AliveDesktopAod` / `AodBlur` / `AliveAodWallpaperBridge` 安装时跳过；
  - SystemUI 页的「全屏AOD壁纸模糊」、Alive 页的「非全屏AOD连续过渡」隐藏；
  - 其余 Alive 显示区域、桌面模糊、统一启停/清理保留。
- 版本：`1.1.0` / versionCode `6`，Tag `6-1.1.0`。

### 阶段 20：Alive 同卡锁屏+桌面无缝交接 1.1.1（2026-12-13）

用户反馈：Alive 卡勾选「桌面与锁屏一致」，外屏锁屏+桌面都使用同一张卡时，
解锁会先闪一下另一张壁纸，再显示 Alive 桌面。

根因：
- `FoldEffectRouter` 在锁屏↔桌面切换时总是 `stopAll` 再 `start`；
- Alive 渲染器从 scope=0（锁屏）重启为 scope=1（桌面），重建 EGL/纹理/挂载期间
  露出系统壁纸或静态图。

修复：
- 同一屏幕的锁屏槽和桌面槽使用**同一张 Alive 卡**（同 id/style/ver）时，
  路由器以 `scope=2`（全局）一次挂锁屏+桌面两层；
- 解锁/锁屏时若当前已是该全局链，只更新景深属性并复用，不再停止/重启渲染器；
- 单槽 Alive 仍按锁屏/桌面 scope，不改变原有行为；
- 版本 `1.1.1` / versionCode `7`，Tag `7-1.1.1`。

### 阶段 21：Alive 锁屏+桌面成对 1.1.2（2026-12-13）

用户反馈：外屏锁屏选 Alive 卡1、外屏桌面又选 Alive 卡2 时，解锁会依次出现
卡1 → 模糊系统壁纸 → 卡2；期望锁屏选卡1后，外屏桌面被锁定为卡1。

- Alive 改为**按屏幕成对**：同屏任一槽位启用 Alive，另一槽位也强制 Alive 且同一张卡；
- 锁屏槽优先：两边都是 Alive 但卡不同时，以锁屏槽的卡为准；
- 锁屏槽从 Alive 改成其它效果时，桌面槽的 Alive 一并解除；
- 桌面槽在锁屏槽 Alive 时，效果下拉与 Alive 卡下拉锁定，显示“跟随锁屏”；
- `FoldControl.normalizeAlivePairs()` 在加载/应用/pushAll 时归一，旧的不同卡配置会被修正；
- 配合 1.1.1 的全局 scope 复用，同一对 Alive 解锁不再重启渲染器；
- 版本 `1.1.2` / versionCode `8`，Tag `8-1.1.2`。

### 阶段 22：折叠动态壁纸 1.1.3（2026-12-13）

新增本 fork 自有的「折叠动态壁纸」：导入视频 → 导入时抽帧 → 内屏按铰链角度插帧。

- `功能 → 折叠动态壁纸`：导入 mp4，抽帧数量 30/60/120，弹簧手感 120/200/320，
  视频起止区间 0%～100%；角度范围默认 60°～175°；
- 抽帧在导入阶段完成（`MediaMetadataRetriever.getScaledFrameAtTime`），
  按视频旋转信息校正方向，存 900×1600 JPEG 序列 + `meta.json`；
- 新增 `DynamicStore` / `MaskProvider` 的 `dynamic/<id>/meta|frame/<n>|preview` 通道；
- 新增 `DynamicRenderer`（SystemUI）：`Sensor.TYPE_HINGE_ANGLE`（36）+ 临界阻尼弹簧，
  角度映射到帧索引，相邻帧交叉淡化；纹理 LRU ±2 预取；挂到壁纸 leash，
  锁屏/桌面同素材时 `scope=2` 一次挂两层，解锁复用不重启；
- 折叠页新增「折叠动态壁纸」效果（仅内屏槽位）；内外屏锁屏/桌面互不影响；
- `FoldSlotState` 增加 `dynamicId`，规格格式 `fold|<素材id>|<ver>`；
- 版本 `1.1.3` / versionCode `9`，Tag `9-1.1.3`。

### 阶段 23：折叠动态预览 / 内屏分辨率 / 关于页标识 1.1.3.1（2026-12-13）

用户反馈 1.1.3 的三个问题：

1. 关于页大标题仍是上游「HyperExtreme」字标 —— 在字标下补 `FOLD` 标识；
2. 拖视频滑块看不到预览 —— 预览改用 `getScaledFrameAtTime(..., OPTION_CLOSEST)` 解**精确时间**帧，
   不再按同步帧对齐（有些视频整段只有一个关键帧，对齐后永远显示第一帧）；
3. 抽出来是 960×960 —— 新增画质档：默认**内屏分辨率 1916×2160**（统一裁成内屏比例），
   另提供 1440 / 960 短边的「高清 / 流畅」档；抽帧时按 cover 放大再中心裁切；
4. 渲染器按帧大小动态限制纹理数（大帧 4 张、小帧 6 张），避免内屏分辨率下内存暴涨；
5. 版本 `1.1.3.1` / versionCode `10`，Tag `10-1.1.3.1`。

### 阶段 24：旧折叠动态素材画质标签修正 1.1.3.2（2026-12-13）

1.1.3 / 1.1.3.1 生成的素材没有 `quality` 字段，读取时默认按「内屏分辨率」显示，
导致 960×960 的旧素材也被标成最清晰档。

- `DynamicStore.load` 在没有 `quality` 字段时按实际帧尺寸回填：
  ≥1900×2100 → 内屏分辨率，短边/长边 ≥1400 → 高清，其余 → 流畅；
- 版本 `1.1.3.2` / versionCode `11`，Tag `11-1.1.3.2`。

### 阶段 25：激活探测 + 效果封面兜底 1.1.3.3（2026-12-13/14）

用户反馈作用域已勾选、Root 也有，界面仍显示「本模块未激活」。

- Vector 日志确认 `Sent module binder to io.github.bemlyav86happy.hyperextreme.fold` 已送达；
- 原激活探测窗口只有 1 秒（20×50ms），冷启动时 binder 常在 1~3 秒才到 ⇒ 界面先定格为未激活；
- 探测窗口改为 4 秒（80×50ms），并只读同步 `frameworkConnected`；
- `XposedProvider` 收到 binder 时打一行日志；`MaskProvider` 增加只读 `activation_state` 诊断方法
  （返回 frameworkConnected / frameworkAlive，无副作用）；
- 效果槽位没有 `wallpaper4_*.jpg` 时，锁屏↔桌面 stop/start 会露出旧系统壁纸：
  新增 `FoldFallback`，应用时为纯效果槽位生成一张效果封面（Alive/动态帧/空间/光栅/视差），
  写进同一 `wallpaper4` 契约作为显示层兜底；不改写系统壁纸文件；
- 折叠页与应用卡增加「显示层接管 + 不改写系统壁纸文件」说明；
- 版本 `1.1.3.3` / versionCode `12`，Tag `12-1.1.3.3`。

### 阶段 26：修复「应用壁纸与效果后锁屏/效果不生效或回退系统壁纸」（2026-12-14）

真机日志与 SurfaceFlinger 实测定位到多处叠加竞态：
1. `FoldControl.apply()` 重启 `com.miui.miwallpaper` 后未等待桌面/锁屏两条壁纸 leash 建好即推 `fold_multi=1`；
   `miwallpaper` 重启时桌面（`ImageWallpaper`）比锁屏（`MiuiKeyguardPictorialWallpaper`）早 ~300ms 就绪，
   导致 `AliveRenderer` / `RasterRenderer` / `SpatialRenderer` / `DynamicRenderer` 在半就绪态永久丢弃锁屏或桌面挂载点
   （实测 `ALIVE mounts=0/1`，锁屏与 AOD 完全缺失 Alive 层）。
2. `App.onCreate()` 在折叠四壁纸开启时仍并行推送独立链的 `SpatialFlag/RasterFlag/AliveFlag(false)` + `*_stop`，
   导致冷启动打开 HEF App 就会误杀正在运行的折叠效果。
3. `WallpaperProcWatch` 在折叠四壁纸模式下把 `FoldControl.apply()` 的壁纸进程重启误判为独立链失效，触发 `METHOD_WALLPAPER_RESTART`。
4. `FoldControl.apply()` 中 `ParallaxCoverFlag.push(false)` 异步在 `force-stop` 之后执行，且旧静态文件会覆盖效果槽位的封面兜底。
5. `FoldEffectRouter` 缺少应用代次与 `wp_pid` 重启恢复机制，且复用全局链时未校验挂载点完整性；`DynamicRenderer` 缺少挂载重试并使用了滞后的 `ctx.resources.displayMetrics`。

修复文件：
- `hook/WallpaperLeash.kt`（新增）：统一探测双壁纸状态（`FLAG_LOCK`）与双 leash 签名（`L=...|D=...`）。
- `hook/AliveRenderer.kt`、`hook/RasterRenderer.kt`、`hook/SpatialRenderer.kt`、`hook/DynamicRenderer.kt`：锁屏/双壁纸桌面 leash 未就绪时重试不丢层；补齐 `SpatialRenderer`/`DynamicRenderer` 挂载重试；`DynamicRenderer` 改用 `HookRuntime.displayMetrics()`；`AliveRenderer`/`DynamicRenderer` 补齐挂载完整性校验与双 leash 自愈。
- `data/FoldFlag.kt`、`data/FoldSlotFlag.kt`、`data/FoldControl.kt`：新增 `debug.hyperextreme.fold_gen` 应用代次；`parallax_cover=0` 同步前置到 `force-stop` 之前；等待新 `wp_pid` 出现并沉降 1s 再推 `fold_multi=1`；效果槽位优先生成效果封面作为兜底。
- `hook/FoldEffectRouter.kt`：监听 `fold_gen` 与 `wp_pid` 变化自动重挂、周期健康巡检、复用前校验 `isHealthy()`、唤醒轮询线程。
- `hook/WallpaperProcWatch.kt`：折叠四壁纸多槽位模式下不触发独立链自动关闭。
- `App.kt`：折叠四壁纸启用时不再向独立链推送 `*_active=0` 与 `*_stop`，仅在重启丢失属性时补推折叠配置。
- `hook/FoldWallpaper.kt`：按内外屏分别记录命中日志。

### 阶段 27：消除折叠屏上划回桌面时闪现系统模糊/景深壁纸（2026-12-14）

SurfaceFlinger 与 `com.miui.miwallpaper` 反编译定位到根因：
- 上划回桌面动画期间，HyperOS 桌面 `launcher_blur_view`（`PassBlur`）只采样底层 `Wallpaper BBQ wrapper`（`layers:1`），不采样同级 GL 叠加层（`he-alive-desk` / `he-spatial-desk` / `he-raster-desk` / `he-dyn-desk`）；
- 当系统自身桌面壁纸开启模糊/景深等特效（如 `wallpaper_effect_type_1=3` 对应 `BlurGlassAnimatorProgram` 76px 高斯模糊）或深色调暗时，`miwallpaper` 会把这些系统特效套在 HEF 提供的 `wallpaper4_*_home.jpg` 之上，导致动画结束露回 HEF 清晰效果层时明显跳变；
- 此外 `FoldFallback` 生成效果兜底封面时未按 Alive 的 `desktopCrop`/`desktopBlur` 或 Spatial 的 `SpatialCrop` 1:1 对齐取景。

改动文件：
- `data/FoldFallback.kt`：Alive 槽位改用 `AliveCrop.render` / `AliveDesktopBlur.render` 对齐 `lockCrop`/`desktopCrop` 与 `desktopBlur`；Spatial 槽位按 `SpatialGlCore.geometry` + `SpatialCrop` 中心可见范围裁切，使底层兜底图与效果层构图/模糊 1:1 一致（不修改任何系统原生壁纸文件，恢复原生保持无损）。
- `hook/FoldWallpaper.kt`：新增 `DesktopAnimImageWallpaperRenderer` / `KeyguardAnimImageWallpaperRenderer` 的 `getAnimatorProgram(Context)` hook 与 `AnimImageWallpaperRenderer.updateMaskLayerStatus(boolean, boolean)` hook；仅当 HEF 折叠四壁纸开启、无链冲突且对应 `wallpaper4_*.jpg` 存在时，改用纯净 `AnimatorProgram(AnimImageGLProgram)` 并抑制系统壁纸模糊/特效与压暗，其余情况一律 `chain.proceed()` 保持原生。
- `hook/WallpaperZoomOff.kt`：`anyChainActive()` 纳入 `FoldFlag.PROP_ACTIVE`，覆盖折叠动态壁纸及折叠屏全部槽位的 zoom-out 抑制。
- `hook/HookEntry.kt`：更新 `BUILD_TAG`。

### 阶段 28：修复内屏横屏旋转时壁纸偏移/露出双层壁纸（2026-12-14）

SurfaceFlinger 与 `MiuiKeyguardPictorialWallpaper` 实机排查定位到根因：
- 折叠内屏（`1916×2160`）上，HyperOS 的锁屏/桌面壁纸窗口会随屏幕旋转在 `1916×2160`（竖屏）与 `2160×1916`（横屏）之间动态切换；
- `RasterRenderer`（以及 `SpatialRenderer` / `DynamicRenderer` / `AliveRenderer`）仅在启动时按当时的屏幕尺寸创建 `SurfaceControl` buffer 且从不随旋转更新，导致横屏↔竖屏切换后 `he-raster-lock` 的 buffer 宽高与系统壁纸 leash 相反（实测 `geomBufferSize=2160×1916` 叠在 `1916×2160` leash 上，HWC `sourceCrop` 偏移 244px 且 `displayFrame=1916×1916` 在边缘露出 244px 底层系统壁纸，表现为壁纸平移 + 屏幕出现一张多的壁纸）；
- 顺带修正外屏横屏应用时 `widthPixels=2520 >= 1500` 被误判为内屏的边界问题（改为按短边 `min(w, h)` 判内外屏）。

改动文件：
- `hook/HookRuntime.kt`：`isInnerDisplay()` 改按短边 `min(w, h) >= 1500` 判断；新增 `wallpaperScreenSize()`（内屏跟随横/竖屏实际宽高，外屏/直板机固定竖屏短×长，兼容小屏横屏不旋转壁纸窗口的规则）。
- `hook/FoldWallpaper.kt`：内外屏判定改用 `min(w, h) < 1500`，避免外屏横屏时误加载内屏图。
- `hook/RasterRenderer.kt`：启动尺寸改用 `HookRuntime.wallpaperScreenSize()`；新增 `DisplayManager.DisplayListener` 监听主屏尺寸/旋转变化，在 GL 线程原子重建新尺寸 `SurfaceControl` + 重裁纹理（先画首帧再同事务切换并回收旧层，零闪烁、保留当前 `pan` 角度，支持图片与视频光栅）。
- `hook/RasterOverlay.kt`：`SubjectView.onSizeChanged` 在宽高变化时清空旧比例主体位图缓存并按新尺寸重载。
- `hook/AliveRenderer.kt`、`hook/SpatialRenderer.kt`、`hook/DynamicRenderer.kt`、`hook/FoldEffectRouter.kt`：统一改用 `HookRuntime.wallpaperScreenSize()`；`FoldEffectRouter` 追踪画布尺寸变化，光栅通知原地重建，其余效果链按新尺寸重挂。
- `hook/HookEntry.kt`：更新 `BUILD_TAG`。
- 版本 `1.1.3.4` / versionCode `13`，Tag `13-1.1.3.4`（包含阶段 26、27、28 全部修复）。

### 阶段 29：新增「玻璃投影」（GlassProjection）与可选自定义切屏角度（2026-12-14）

在保留全部既有四壁纸与效果链的前提下，将开源项目 GlassProjection / TabFold（MIT 许可）的核心实时玻璃投影能力集成进 HEF，直接运行于 `com.android.systemui`（`Uid=1000`），无需无障碍服务、无线调试或 Shizuku，并与四壁纸 / 空间 / 光栅 / Alive / 折叠动态完全正交（独立开关，不互斥）。

改动文件：
- `data/GlassFlag.kt`（新增）：`debug.hyperextreme.glass_*` 系统属性通道（开关、模糊强度、起始角度、拉伸裁切、悬停恢复秒数、全局开关、自定义切屏开关、展开/合拢切屏角度）。
- `data/MaskPrefs.kt`、`App.kt`：持久化玻璃投影全部设置并在冷启动时补推属性。
- `hook/GlassProjectionMath.kt`（新增）：移植核心光学投影数学、自适应小角度平滑（4–9°）、180ms 中性入场、悬停恢复门控、物理磁吸合拢/内屏展平双条件锁存（适配 MIX Fold 3 `babylon` `xiaomi.sensor.fold_status` 16-float 字段与原生竖屏内屏 `turn`）、切屏渐黑与方向性切屏状态机（保留 MIT 署名）。
- `hook/GlassBlurPyramid.kt`（新增）：移植 7 级实时 GPU 高斯模糊金字塔与 `FOLD_FRAG` 透视/圆角衰减/跨轴模糊溢出着色器（保留 MIT 署名）。
- `hook/GlassProjectionHost.kt`（新增）：SystemUI 常驻轮询与实时渲染引擎，挂载非交互透明 `SurfaceView` 覆盖层 + `setSkipScreenshot(true)` 防递归镜像、`DisplayManager.createVirtualDisplay` 实时镜像、`TYPE_HINGE_ANGLE` + `fold_status` 监听、`ForegroundGate` 场景门控（默认桌面 + 亮屏锁屏，可选全局）、空闲 200ms 自动断开采样零待机功耗、可选 `DeviceStateManagerGlobal` 自定义切屏角度（默认关闭，退出/灭屏/端点自动释放覆写）。
- `hook/HookEntry.kt`：在 SystemUI 分支启动 `GlassProjectionHost.start()` 并更新 `BUILD_TAG` 至 `1.1.3.5 (14)`。
- `ui/GlassProjectionDetail.kt`（新增）、`ui/MaskSwapScreen.kt`、`ui/MaskDetailActivity.kt`、`ui/MaskTabs.kt`：新增「玻璃投影」二级设置页与功能页入口卡，并在 `OpenSourceLicenses` 增补 `GlassProjection / TabFold`（MIT）条目（原条目全部保留）。
- `MIT_License.md`、`README.md`、`app/build.gradle.kts`：增补 MIT 版权声明与功能说明，版本号升至 `1.1.3.5` / versionCode `14`。

### 阶段 30：按需合并上游 HyperExtreme 1.1.1(1119001) 更新（2026-12-14）

选择性合并上游 `8d79ce1..231a5cf`（Tag `1.1.1(1119001)`）中适用于 HyperOS 3 与本 fork 的改动，跳过仅面向 HyperOS 4 的 `hook/AodBlur.kt` 与上游版本号/品牌变更：

- **Alive 壁纸 4 套新息屏样式 + 渲染修复**：合入星月（`xingyue`）、轻启（`qingqi`）、山脉（`shanmai`）、银河（`yinhe`）序列遮罩资源与预览图、`AliveMaskMotion.kt`、灰度遮罩着色器支持（`AliveGlCore.kt`）、解锁主体同步淡出（`SpatialUnlockFade.kt` + `AliveOverlay.kt` 40ms）、`RenderNode` 模糊对齐及 AOD FBO 复用（`AliveRenderer.kt`）；同时更新 `ui/FoldWallpaperDetail.kt` 显示全部 6 种 Alive 样式标签。
- **光栅 / Alive 编辑器草稿与退出修复**：合入 `RasterDepthDraft.kt`、`GroupSheetExit.kt` 及相关卡片/弹窗修复。
- **主页保持深色模式 + 实时液态玻璃底栏 + miuix 0.9.5-rc06**：升级 `gradle/libs.versions.toml` 的 `miuix` 至 `0.9.5-rc06`，合入 `keepHomeDark` 开关、`MainActivity.kt` 状态栏适配、`RealtimeGlassNavigationBar.kt` 与 `rememberLayerBackdrop(onDrawUnderlay=...)` 迁移。
- **跳过未合并**：`hook/AodBlur.kt`（HyperOS 3 不支持窗口级 AOD 模糊，保留本 fork 的 `SDK_INT < 37` 跳过逻辑）、上游 `versionCode/versionName`（本 fork 升至 `1.1.3.6` / versionCode `15`）。

### 阶段 31：玻璃投影第 2 期切屏黑底渐亮 + `1.1.4` 方向壁纸（2026-12-14）

- **玻璃投影第 2 期（切屏渐暗 / 独立黑底 / 布局就绪门控 / 平滑渐亮）**：
  - `hook/GlassProjectionMath.kt`：为 `GlassScreenFade` 补齐 `token` / `backing` / `contentReady()` 令牌机制，新增 `GlassCoverLayoutReady`（要求目标屏 `STATE_ON` + 尺寸有效 + 至少 2 帧新鲜镜像 + 最小沉降时间：内屏 120ms / 外屏 450ms，上限 900ms 兜底）。
  - `hook/GlassProjectionHost.kt`：挂载 1×1 不透明黑底层 `he-glass-blackout`（位于 `SurfaceView` 正下方 `relativeLayer=-1`，带 `setSkipScreenshot(true)` 与 `setTrustedOverlay(true)`），切屏前后由黑底兜住面板重排瞬间，首帧就绪后 160ms 平滑渐亮；灭屏/空闲/停止自动隐藏并释放。
- **`1.1.4` 方向壁纸（仅内屏）**：
  - `data/DynamicStore.kt`：新增 `DynamicKind.ORIENTATION("orient")`、`orientMask/fadeMs/followSensor` 元数据与 `createOrientation()`（4 方向按内屏竖/横比例 cover 裁切，复用 `frames/f_000..003.jpg` 与 `MaskProvider` 通道）。
  - `hook/OrientationRenderer.kt`（新增）：4 纹理一次性上传 GPU（未配方向就近回退）、重力/加速度传感器四方向检测（平放过滤 `>= 3.5 m/s²` + ±15° 滞回 + 180ms 防抖）或系统旋转模式、平滑交叉淡化与内屏竖↔横旋转零闪烁原子重建画布。
  - `ui/OrientationWallpaperDetail.kt`（新增）、`data/FoldControl.kt`、`data/FoldSlotFlag.kt`、`data/FoldFallback.kt`、`hook/FoldEffectRouter.kt`、`ui/FoldWallpaperDetail.kt`、`ui/MaskSwapScreen.kt`、`ui/MaskDetailActivity.kt`、`ui/MaskTabs.kt`：完整接入「功能 → 方向壁纸」与「折叠屏四壁纸」内屏槽位分配、双槽全局复用及兜底封面。
  - **1.1.4 体验修复**：
    - `ui/MaskTabs.kt`、`res/drawable-nodpi/profile_photo.jpg`：关于页顶栏 `"FOLD"` 同步添加与 `"HyperExtreme"` 一致的滚动透明/缩放 `graphicsLayer` 动画；维护者头像替换为 `0xav10086` GitHub 头像；上游卡片下方新增「特别感谢：GlassProjection（spideytznn）」链接行。
    - `data/DynamicStore.kt`、`ui/OrientationWallpaperDetail.kt`：新增 `updateOrientation()`，已保存方向壁纸卡片展示 4 方向缩略图条并支持原地编辑与更新。
    - `hook/OrientationRenderer.kt`：开启自动旋转与重力跟随并切至 180° 倒置时，通过 `IWindowManager.freezeDisplayRotation(0, ROTATION_180)` 同步倒转系统桌面与状态栏（离开/灭屏/停用时 `thawDisplayRotation` 还原自由旋转）；同时补齐 `uRotA/uRotB` 相对旋转校正，确保自动旋转关闭或任意物理朝向下壁纸内容始终正立。
  - `app/build.gradle.kts`、`hook/HookEntry.kt`、`README.md`：版本升至 **`1.1.4`（versionCode `16`）**。

### 阶段 32：`1.1.5.0` 滚动壁纸（内屏 + 外屏桌面）+ 折叠动态解锁播放与黑闪修复（2026-12-15）

- **折叠动态壁纸展开态解锁黑闪修复**：
  - `hook/DynamicRenderer.kt`：修复 `startInternal()` 首帧把帧下标 `first` 误作 OpenGL 纹理句柄传入 `drawFrame()` 导致挂载瞬间渲染纯黑帧的 Bug（改为取 `textures[first]` 并同步记录 `lastDrawnIndex`）；同时内屏冷启动未记录铰链角度时默认位置对齐展开态末帧（`1.0f`）。
  - `data/FoldFallback.kt`：`foldFrameSource()` 兜底封面改取展开末帧（`frameCount - 1`），与展开态实际帧对齐，避免解锁时从中间帧跳变。
- **`1.1.5` 滚动壁纸（内屏 + 外屏桌面，零新增 LSPosed 作用域）**：
  - `hook/ScrollOffsetBridge.kt`（新增）：在 `com.miui.miwallpaper` 进程拦截折叠屏构造器里的 `setOffsetNotificationsEnabled(false)` 并对桌面引擎强制开启（含 `onCreate` 兜底），同时 hook `UniversalWallpaper$UniversalEngine#onOffsetsChanged`，将桌面滑动偏移 `xOffset` 经共享内存系统属性 `debug.hyperextreme.scroll_offset` 低延迟桥接至 SystemUI。
  - `hook/ScrollRenderer.kt`（新增）：在 SystemUI 挂载 `he-scroll-desk`，启动时自动置位 `Settings.Secure` 的 `pref_key_wallpaper_screen_scrolled_span=1` 以开启 MIUI 桌面偏移上报（退出时还原）；支持 120Hz 自适应平滑平移（紧跟手指 / 顺滑阻尼 / 柔和缓冲）、滚动幅度、反向滚动、画面缩放（窄图自动补足水平可滚余量）与内屏旋转零闪烁原子重建画布。
  - `data/DynamicStore.kt`、`data/FoldControl.kt`、`data/FoldSlotFlag.kt`、`data/FoldFallback.kt`、`hook/FoldEffectRouter.kt`、`hook/HookEntry.kt`：新增 `DynamicKind.SCROLL("scroll")`、`FoldSlotEffect.SCROLL`、`createScroll()`/`updateScroll()` 及路由接入。
  - `ui/ScrollWallpaperDetail.kt`（新增）、`ui/FoldWallpaperDetail.kt`、`ui/MaskSwapScreen.kt`、`ui/MaskDetailActivity.kt`、`ui/MaskTabs.kt`：新增「功能 → 滚动壁纸」页面（含实时拖动视野框预览与原地编辑）并在内屏/外屏桌面槽位开放「滚动壁纸」选项；修复不同动态类效果（折叠动态/方向/滚动）互切时误用旧 `dynamicId` 导致提示素材不存在的 Bug。
  - **展开解锁从头播放 & 应用即刻生效**：
    - `data/DynamicStore.kt`、`hook/DynamicRenderer.kt`、`ui/FoldDynamicDetail.kt`、`data/FoldFallback.kt`：新增折叠动态「展开解锁时从头播放」开关（支持对已有素材直接切换，无需重抽帧），解锁播放期间采用半分辨率快速解码（`inSampleSize=2`）+ 步长抽帧 + GPU 60fps 帧间插值 + 丢弃过期解码队列，1.4s 顺滑播完并停稳后自动升级回原生 `1916×2160` 全分辨率（中途合拢立即交回铰链控制）。
    - `data/FoldFlag.kt`、`data/FoldSlotFlag.kt`、`hook/FoldEffectRouter.kt`：路由检测周期缩至 120ms 并新增 `fold_applied_gen` 代次确认握手，应用按钮等到新桌面效果就绪后再提示完成，点完直接上划回桌面即可看到，无需再按两次开机键。
  - `app/build.gradle.kts`、`hook/HookEntry.kt`、`README.md`：版本升至 **`1.1.5.0`（versionCode `17`）**。

### 阶段 33：按需合并上游 HyperExtreme v1.1.2(1129000) 更新（2026-12-15）

选择性合并上游 `231a5cf..3328dd7`（Tag `1.1.2(1129000)`）的全部核心功能与性能优化，并针对本 fork 的折叠屏四壁纸与玻璃投影做兼容适配：

- **Alive「留光」息屏样式显示区域调整**：合入 `AliveCrop.kt`（相纸固定仿射映射 `paperTransform` / `legacyPaperCrop` / `aodCrop`）、`AlivePreview.kt`、`AliveStore.kt`（含旧版留光预览迁移）、`AliveGlCore.kt`（`uPaperUv`/`frameUv`）、`MaskProvider.kt`（`aod` 源图与 `aodCrop`）、`HomeBgCropActivity.kt`、`PreviewCardScaffold.kt` 与 `AliveGroupSheet.kt`（非阻塞内存预览 + 双层平滑淡入 + 删标动画修复）。
- **Alive 性能与转场大幅优化**：合入 `AliveMaskFrames.kt`（LIFO 优先队列解码，反向瞬间丢弃旧方向任务）、`AliveLiuguang.kt`（修正进/出 AOD 轨道时长与曲线）、`AliveRenderer.kt`（零分配 `MatrixScratch` 线程局部缓冲、高斯核缓存 `cappedKernel`、`transitionGeneration` 防竞态、`postUnlockFinish` 兜底、`onKeyguardGoingAway` 解锁提前预热，保留本 fork 的 `HookRuntime.wallpaperScreenSize()` 折叠屏尺寸适配）与 `SpatialUnlockFade.kt`（`keyguardGoingAway` 钩子）。
- **模块更新作用域重启 & 旧挂层归属自检恢复**：合入 `AppRestarter.kt`、`HookWallpaperControl.kt`、`MaskPrefs.kt`、`MaskDetailActivity.kt`、`MaskSwapScreen.kt`、`MaskTabs.kt`、`MaskUiState.kt`、`WallpaperRecovery.kt`、`WallpaperOwner.kt`、`WallpaperLayerCleanup.kt`、`UpdateRestart.kt` 与 `WallpaperProcWatch.kt`；**本 fork 适配**：
  - `WallpaperLayerCleanup` 按可空匹配 `Chain` 以兼容 `DYN`/`ORIENT`/`SCROLL`；
  - `WallpaperOwner` 与 `WallpaperRecovery` 在 `fold_multi=1` 折叠四壁纸模式下让路给 `FoldEffectRouter`；
  - `UpdateRestart` 在重启作用域前先优雅暂停 `fold_multi` 与 `glass_active`（等撤层后再重启并在重启后恢复），弹窗标题与提示同步 fork 品牌。
- **其余体验细节**：合入 `CropDoubleTap.kt`（取景页/视频裁剪页双击平滑缩放与复原）、`AliveWallpaperPage.kt`（快捷打开系统息屏设置页）、`RasterCardParts.kt` / `RasterGroupSheet.kt` / `SpatialCropActivity.kt` / `VideoTrimActivity.kt`。
- **跳过未合并**：上游 `applicationId` 与版本号（本 fork 升至 **`1.1.6.0` / versionCode `18`**，遵循“前两位随上游、后两位本 fork 独立迭代”）。

### 阶段 34：`1.1.6.1` 切换零空档与事件驱动解锁响应（2026-12-15）

- **事件驱动替代纯轮询**：
  - `hook/SpatialUnlockFade.kt`、`hook/AliveScrim.kt`、`hook/FoldEffectRouter.kt`：将 `KeyguardViewMediatorInjector#keyguardGoingAway`、`KeyguardStateControllerImpl#notifyKeyguardState(showing)`、`ScrimController#updateScrims` 与 `DisplayManager.DisplayListener` 全部直连 `FoldEffectRouter`，用可唤醒 `Object.wait` 取代 `Thread.sleep(120L)`，并在 400ms 窗口内优先采信进程内 `notifyKeyguardState` 真跳变，消除锁屏↔桌面与折展切屏时的轮询等待延迟。
- **解锁预挂 + 跨效果「先挂新层、后撤旧层」零空档接力**：
  - `hook/WallpaperLayerCleanup.kt`：为新挂载的 `SurfaceControl` 分配严格递增的正 z 序（`setLayer`，始终盖在系统壁纸 `z=0` 与旧效果层之上），并在 `mount(tx)` 挂上 `SurfaceControl.Transaction.addTransactionCommittedListener` 上屏提交回调通知 `FoldEffectRouter`。
  - `hook/FoldEffectRouter.kt`：解耦启新链与停旧链；`keyguardGoingAway` 触发且存在独立桌面 leash 时提前在桌面 leash 预挂桌面效果（或提前触发同链折叠动态从头播放），锁屏层随 `mMiKeyguardFadingAway` 退场动画结束后再安全撤除；一般跨效果切换先挂新层、待 SurfaceFlinger 提交上屏后再撤旧层（含 650ms 超时兜底与快速反向切回取消撤层）。
  - `hook/DynamicRenderer.kt`：解锁从头播放起点对齐到 `attachToLeashWithRetry` 完成时刻，确保 1.4s 完整播放不被挂层耗时吃掉。
  - `app/build.gradle.kts`、`hook/HookEntry.kt`、`README.md`：版本升至 **`1.1.6.1`（versionCode `19`）**。

### 阶段 35：`1.2.0.0` 按需合并上游 HyperExtreme v1.1.3–v1.2（2026-12-26）

选择性合并上游 `3328dd7..d2448c0`（`96521aa` v1.1.3、`1b61b0c` v1.1.5、`d2448c0` v1.2），并针对 HyperExtreme Fold 与 HyperOS 3 完成兼容适配：

- **直接合入的新功能与渲染管线（21 个新增文件 + 47 个无分叉修改文件）**：
  - **视频景深替换**：合入 `cpp/depth_alpha.cpp`（CMake 新增 `depth_alpha` C++ 动态库，16KB 页对齐；`proguard-rules.pro` 新增 `DepthComposer` native keep）、`data/DepthComposer.kt`、`DepthCover.kt`、`DepthMp4.java`、`VideoDepthCheck.kt`、`VideoDepthTransfer.kt`、`hook/VideoDepthRefresh.kt`、`VideoDepthWriter.kt`、`EditorReplacement.kt`、`VideoFullAod.kt`、`ui/VideoDepthPage.kt`、`App.kt` 临时缓存清理与 `MaskProvider` 传输路由。
  - **零重复渲染景深主体层管线**：合入上游重写的 `AliveOverlay`/`AliveRenderer`、`SpatialOverlay`/`SpatialRenderer`、`RasterOverlay`/`RasterRenderer` 及相关 GL/视频源组件，保留本 fork 全部 `AUTHORITY`、`HookRuntime.wallpaperScreenSize()` 折叠屏尺寸适配、`AliveRenderer.isHealthy(expectedScope)` 与 `RasterRenderer.onDisplaySizeChanged()`；`WallpaperLayerCleanup.kt` 原样保留 1.1.6.1 递增 z 序与提交回调。
  - **状态栏跟随 / 手势提示线跟随 / 动态壁纸解除限制 / 预览卡片动态化**：合入 `StatusBarFollowFlag.kt`、`DynamicLockWallpaper.kt`、`EditorWatch.kt`、`AliveAodCheck.kt`、`BarFollowMirror.kt`、`HandleFollow.kt`、`DynamicWallpaperHooks.kt`、`CardButtonMotion.kt`、`VideoCardPreview.kt`。
  - **中英文多语言支持**：合入 `res/xml/locales_config.xml`、`res/values/strings.xml`、`res/values-zh/strings.xml` 与 `AndroidManifest.xml` 的 `localeConfig` / `configChanges`，并修正两份资源中的 `app_name` / `updated` / `update_closed` 为 **HyperExtreme Fold**，补齐 `fold_wallpaper` 词条。
- **HyperOS 3（API 36）门控适配**：
  - `hook/VideoFullAod.kt` 的 `install()` 与 `installBlur()` 入口新增 `Build.VERSION.SDK_INT < 37` 跳过逻辑。
  - `ui/VideoDepthPage.kt` 的 `R.string.video_full_aod` 开关、`ui/AliveWallpaperPage.kt` 的非全屏 AOD 连续过渡、`ui/MaskTabs.kt` 的全屏 AOD 壁纸模糊均保留 `Build.VERSION.SDK_INT >= 37` 隐藏门控；`hook/AodBlur.kt` 保留 `< 37` 跳过并合入 `VideoFullAod.blur(radius)`。
- **关键 fork 逻辑保留（3-way 合并）**：
  - `HookEntry.kt` 保留 `MODULE_PACKAGE`、`FoldEffectRouter`、`GlassProjectionHost`、`ScrollOffsetBridge`、折叠作用域轮询与事件驱动解锁路由，合入上游全部新 hook，更新 `BUILD_TAG` 为 `2026-12-26 / 1.2.0.0 (20)`。
  - `App.kt` 保留 `foldActive` 分支（含 `FoldFlag`/`FoldSlotFlag`/`GlassFlag` 启动补推）并合入 `StatusBarFollowFlag.push`、`AliveAodCheck` 与临时缓存清理。
  - `MaskPrefs.kt` / `MaskProvider.kt` / `WallpaperRecovery.kt` / `UpdateRestart.kt` / `WallpaperConflict.kt` 保留折叠四壁纸与玻璃投影路由/豁免及品牌文案。
  - `MaskTabs.kt` / `MaskSwapScreen.kt` / `MaskDetailActivity.kt` / `MaskUiState.kt` 保留全部 fork `DetailPage` 成员、关于页维护者与上游/MIT 署名及底部字标。
  - `UpdateChecker.kt` / `UpdateDialogs.kt` / `PlatformDialog.kt` 保留本 fork 仅指向 `0xav10086/HyperExtreme-Fold` GitHub Releases 的更新与链接源（适配 `fallbackName` 参数与国际化资源，不含 Gitee / 网盘 / B 站 / 酷安链接）。
- **明确跳过（未从上游覆写）**：
  - `.gitignore`、`LICENSE`、`MIT_License.md`、`AGENTS.md`、`README_EN.md`、`images/cover.png`、`images/intro.png`（保留 `app/src/main/res/drawable-nodpi/cover.png` 与 `intro.png`）。
- **版本升级**：`app/build.gradle.kts` 保持 `applicationId = "io.github.bemlyav86happy.hyperextreme.fold"`，升级为 **`1.2.0.0`（versionCode `20`）**。

### 阶段 36：`1.2.0.1` 外屏 Alive AOD 修复与玻璃投影双屏同亮/交接渐变（2026-12-29）

- **P0 — 修复折叠外屏 Alive 壁纸息屏（AOD）渲染错乱与时间跳动**：
  - `hook/AliveAodClockGate.kt`、`hook/AliveSleepGuard.kt`：在 `onSleepStarted()`、`finish()` 及调用处补齐 `Build.VERSION.SDK_INT < 37` 早退，彻底消除 HyperOS 3 上压黑时钟却等 120ms 超时恢复造成的跳动闪烁。
  - `data/AliveFlag.kt`、`data/MaskPrefs.kt`：HyperOS 3（`SDK_INT < 37`）下 `aliveDeskAodOn` 与 `debug.hyperextreme.alive_desk_aod` 强制按 `false` / `"0"` 处理。
  - `hook/AliveOverlay.kt`、`hook/AliveRenderer.kt`：统一 `readDepth()` 屏幕尺寸口径为 `AliveRenderer.currentScreenSize() ?: HookRuntime.wallpaperScreenSize()`；修复 `subjectAlphaFor()` 遗漏 `mode == 2`；在 HyperOS 3 非全屏 AOD（`full_screen_aod_on == 0`）或 `PROP_DEPTH != "1"` 时强制 `subjectAlpha = 0f`、隐藏 `SubjectTexture` 并提交透明清空帧，禁止 `onSubjectFrame()` 翻回 `VISIBLE`；退 AOD 回到锁屏时按 `PROP_DEPTH` 恢复或卸载。
  - `hook/AliveAodHost.kt`：`isAlive()` 联合校验 `AliveRenderer.isRunning()` 并将缓存缩至 `100ms`，切离 Alive 槽位瞬间恢复系统 AOD 背景。
  - `hook/FoldEffectRouter.kt`：`reuseGlobal` 与 `startAlive()` 严格按当前可见槽位写 `PROP_DEPTH`（不再与 `sibling` 取 `||`），并同步调用 `AliveOverlay.onDisabled()` / `SpatialForegroundHider.refresh()`。
- **P1 — 在 `1.2.0.0` 基线上重新实现玻璃投影「双屏同亮 + 主屏交接黑屏渐变 + 免断电热切换」**：
  - `data/GlassFlag.kt`、`data/MaskPrefs.kt`：新增 `glass_dual_screen`、`glass_hot_swap`、`glass_handoff_fade`；参数范围扩展为 `holdSec: 0..10`、`openAngle: 5..175°`、`closeAngle: 2..170°`。
  - `hook/GlassProjectionMath.kt`：完成 MIX Fold 3 `176.0°` 自然展平校准（`178.0°` 基准 / `FLAT_ENTER_MARGIN = 2.5f` / `FLAT_SENSOR_DEADBAND = 3.0f`）、双屏状态机（桌面端点交接 `0→6→3` / `3→5→0`，应用内 `5°` 直切 `5` / `2°` 回 `0`）、端点 7° S 曲线渐暗 `dualHandoffDarkness()` 与 `GlassDualHandoffFade`（90ms 猛开猛合兜底、紧凑等待 `80ms/60ms/280ms`、180ms 渐亮）及 `holdSec = 0` 关闭悬停淡出。
  - `hook/GlassBlurPyramid.kt`：新增 `SECONDARY_FRAG`（居中不镜像映射 + `edgeBlur` 软模糊侧翼）、`COPY_2D_FRAG` 及快照纹理/位图/像素读写 API。
  - `hook/GlassProjectionHost.kt`、`data/MaskProvider.kt`：固定 `1260×1260` 渲染缓冲；常驻绑定 `VirtualDisplay.surface`（严禁空闲置 `null` 后重绑）；`flatGuardBlocked` 防残留倾角中缝；挂载 `he-glass-secondary`（`setSkipScreenshot` + `setTrustedOverlay`，离开 `STATE_ON` 立即销毁）；实现四槽 GPU 快照与磁盘持久化（15s 冷却、连续 3 次 `> 150ms` 熔断）及 `foldslot/<slot>` 壁纸兜底通道。
  - `META-INF/xposed/scope.list`、`hook/GlassHotSwap.kt`、`hook/HookEntry.kt`、`data/AppRestarter.kt`：新增 `android` 作用域并在 `onSystemServerStarting` 挂载热切换 Hook（`LogicalDisplayMapper` / `DisplayManagerServiceImpl`）与 SystemUI `DefaultTransitionImpl` CoverLeash 屏蔽；`AppRestarter` 重启 SystemUI 后自动联动 `am force-stop com.miui.miwallpaper` 防僵尸层。
  - `ui/GlassProjectionDetail.kt`：新增双屏同亮、交接黑屏渐变、实验性热切换开关与一键推荐配置按钮，悬停滑块支持 `0`。
  - `gradle/libs.versions.toml`、`app/build.gradle.kts`、`app/src/test/.../GlassProjectionMathTest.kt`：新增 JUnit 4 单元测试并升版至 **`1.2.0.1`（versionCode `21`）**。

### 阶段 37：`1.2.0.2` 修复玻璃投影双屏交接二次黑屏与副屏比例/尺寸滞后（2026-12-30）

- **修复开合屏幕“先黑 → 回亮 → 再黑”及 `175°` 展平解锁误切**：
  - `hook/GlassProjectionMath.kt`：将 `DUAL_FLAT_ENTER_DEGREES` 从 `177.0f` 调整为 `173.5f`，避免 MIX Fold 3 解锁/展平瞬间的 `175.0°` 传感器值误触发 `-1 → 5`；重构 `GlassDualHandoffFade` 增加 `HOLD_FOR_SWAP`（`dark = 1f`、超时兜底 `900ms`）锁存等待换屏态，在 `5 → 0 → -1` 等待物理 `swapped` 到达期间绝不提前回亮或二次变黑；严格区分真正换物理主屏的转换（`5 → 0/-1(<90°)`、`6 → -1/3/5(>=90°)`、`0/-1 → 5`），应用内展平 `5 → -1` 不换主屏不触发全屏黑幕。
  - `hook/GlassProjectionHost.kt`：主屏渐暗期间取消 `darkness > 0.001f -> opacity = 0f` 硬清零，改由统一 `FOLD_FRAG` 的 `screenDarkness` 与 `screenFadeActive = 1f` 平滑压暗叠加，`isBlackout()` 锁定态直接全屏清纯黑（不依赖 `hasTexture`），揭幕前若纹理几何尚未对齐则绘制纯黑半透明兜底遮罩。
- **修复应用内展开/合拢时副屏显示压扁与 `Display 1` 尺寸滞后**：
  - `hook/GlassBlurPyramid.kt`：废弃含 Y 轴压缩 Bug 的 `SECONDARY_FRAG`，在 `FOLD_FRAG` 统一新增 `sourceTurn` / `sourceScreen`；宽源 → 窄屏（如内屏 `1916×2160` → 外屏 `1080×2520`）保持满高不压扁并水平居中裁剪，窄源 → 宽屏（如外屏 → 内屏）等高居中不镜像 + 软模糊侧翼。
  - `hook/GlassProjectionHost.kt`：优先结合 `display.mode` 与 `display.rotation` 获取副屏物理尺寸；新增 `resolveSecondaryDisplaySize()` 双屏互补防呆校验，在 `state 5`/`state 6` 切屏瞬间拦截滞后回报的主屏尺寸并回退缓存真实尺寸，在 `surfaceCreated` / `surfaceChanged` / `refreshDisplayGeometry` 持续校正；为四槽快照补充 `srcW/srcH/srcTurn` 元数据持久化并对齐 `foldslot/<slot>` 兜底位图坐标系；副屏渲染统一复用 `FOLD_FRAG`（轻度玻璃景深 `<= 24°`、`crop = 0f`），并重置主屏 `drawGate` 防共享 uniform 相互污染。
- **版本与单测**：
  - `app/build.gradle.kts`、`hook/HookEntry.kt`：升版至 **`1.2.0.2`（versionCode `22`）**。
  - `app/src/test/.../GlassProjectionMathTest.kt`：新增延迟 `332ms` `swapped` 锁黑不回亮、`5 → -1` 展平不触发黑幕、`175.0°` 解锁不误进 `state 5`、`mapCrossAspectUv` 满高无压缩与 `resolveSecondaryDisplaySize` 滞后修正单测。

### 阶段 38：`1.2.0.3` 应用内合拢对称切 `state 6` 与赛博朋克故障原生 GL 转场（2026-12-31）

- **任务 1 — 应用内合拢对称切 `state 6`（外屏提前显示真实单栏应用）**：
  - `hook/GlassProjectionMath.kt`：`GlassEarlyDisplayModel.updateDual()` 在应用内（`inApp == true`）且 `closeAngle > 5`（推荐 `150°`）时，合拢方向降到 `<= closeAngle` 直接切入 `state 6`（外屏主屏 + 内屏副屏），到达完全闭合释放 `-1` 时零换物理主屏、零黑屏；`closeAngle <= 5` 时兼容原端点合拢 `5 → 0`。防止 `state 6` 因 `!primaryInner` 被误弹回 `state 5`。
  - `hook/GlassProjectionMath.kt`：`GlassDualHandoffFade.update()` 对 `3(-1) / 5 → 6` 对称触发单次交接转场，闭合端点 `6 → -1`（`!prevInner && effAngle < 90°`）严禁触发黑幕。
  - `hook/GlassProjectionHost.kt`：副屏实时镜像条件 `useLiveMirror` 扩展为 `(STATE_DUAL_INNER_PRIMARY || STATE_DUAL_OUTER_PRIMARY) && inApp`。
  - `ui/GlassProjectionDetail.kt`：「套用双屏推荐配置」调整为展开 `5°` / 合拢 `150°`，并同步更新提示文案。
- **任务 2 — 原生 GLES 2.0 赛博朋克故障转场（零 WebView、100% 离线）**：
  - `data/GlassFlag.kt`、`data/MaskPrefs.kt`：新增 `glass_handoff_style`（`0` 纯黑渐变 / `1` 赛博朋克故障）与 `glass_cyber_hold_ms`（`0..800ms`，默认 `350ms`），同步 `App` 冷启动补推与 `resetGlassDefaults()`。
  - `hook/GlassCyberOverlay.kt`（新增）：基于参考样式（`ltrademark/pen/xpgprZ`，MIT）以纯原生 GLES 2.0 片元着色器 + 离屏 Canvas 预绘折叠屏主题文字纹理（`SYNC` / `DISPLAY HANDOFF` / `HYPEREXTREME FOLD`），复刻 `#11111b` 深黑蓝底、灰度故障雪花与扫线撕裂、`#afd33d` 荧光绿 overlay 辉光、`22px` 点阵网格、主标题双条水平切片撕裂与抖动/倾斜/微糊、RGB 色偏及底部徽章 `attn` 闪烁。
  - `hook/GlassProjectionMath.kt`、`hook/GlassProjectionHost.kt`：`GlassDualHandoffFade` 与 `GlassScreenFade` 支持 `minHoldMs`（赛博样式下 `MIN_WAIT_MS` 取 `max(MIN_WAIT_MS, cyberHoldMs)`，保留安全上限防卡死）；主副屏均在赛博转场激活期间按连续动画节拍渲染，结束后恢复零功耗空闲停绘。
  - `ui/GlassProjectionDetail.kt`：新增「交接转场样式」下拉与「赛博转场停留时长」滑块（`0..800ms`，步进 `50ms`，`0` 显示「紧贴换屏」）。
  - `MIT_License.md`、`ui/MaskTabs.kt`、`README.md`：增补 `Cyberpunk Error page`（`Copyright © 2026 ltrademark`，MIT License）完整版权声明与致谢。
- **版本与单测**：
  - `app/build.gradle.kts`、`hook/HookEntry.kt`：升版至 **`1.2.0.3`（versionCode `23`）**。
  - `app/src/test/.../GlassProjectionMathTest.kt`：新增应用内 `closeAngle = 150` 对称切 `state 6` 与闭合零黑幕、`closeAngle = 2` 兼容、`5 → 6` 单次转场与 `cyberHoldMs` 最短停留时长单测。

### 阶段 39：`1.2.0.4` 修复 `system_server` 作用域与 `GlassHotSwap` 两处静默失效 Bug（2026-12-31）

- **静态作用域修正**：
  - `app/src/main/resources/META-INF/xposed/scope.list`：将第 7 行 `android` 修正为 `system`（libxposed API 102 / `staticScope=true` 下 `system_server` 匹配的静态作用域条目为 `system`）。
  - `ui/GlassProjectionDetail.kt`：同步将热切换副标题提示更新为「系统框架 (system)」。
  - `AGENTS.md`：第 4.1 节补充第 7 条红线（严禁在 `scope.list` 中将系统框架写成 `android`）。
- **`hook/GlassHotSwap.kt` 两处 `system_server` Hook 修复**：
  - Hook #1（`LogicalDisplayMapper#areAllTransitioningDisplaysOffLocked`）：Android 16 下 `mDeviceState` / `mPendingDeviceState` 为 `DeviceState` 对象而非 `int`，改由 `readDeviceStateId()` 反射调用 `DeviceState#getIdentifier()`（兼容 `Number` 旧版字段）。
  - Hook #3（`LogicalDisplayMapper#sendUpdatesForDisplaysLocked(int)`）：在 `EVENT_SWAPPED (8)` 且处于热切换窗口内、`updates.size() >= 2 && (updates.get(0, 0) and EVENT_SWAPPED) != 0` 时，按 `displayId` 升序直接调用 `mListener#onLogicalDisplayEventLocked(display, EVENT_SWAPPED)` 并返回 `null` 短路原逆序遍历（任一反射步骤失败则安全回退 `chain.proceed()`）。
- **版本递增**：`app/build.gradle.kts`、`hook/HookEntry.kt` 升版至 **`1.2.0.4`（versionCode `24`）**。

未改动：`LICENSE`（与 GNU 官方 AGPL-3.0 文本逐字节一致）、既有上游 `OpenSourceLicenses` 与 `MIT_License.md` 原条目、`META-INF/xposed/java_init.list`、以及阶段 36 已验证通过的外屏 Alive AOD 修复文件。



