<p align="center">
  <img
    src="app/src/main/res/drawable-nodpi/cover.png"
    alt="COVER"
    width="95%"
    style="height: auto;"
  >
</p>

<p align="center">
  <img src="https://img.shields.io/github/v/release/0xav10086/HyperExtreme-Fold?style=flat" alt="release">
  <img src="https://img.shields.io/badge/Platform-Android-blue?style=flat&logo=android" alt="platform">
  <img src="https://img.shields.io/badge/minSdk-33-red?style=flat" alt="minSdk">
  <img src="https://img.shields.io/badge/targetSdk-37-green?style=flat" alt="targetSdk">
  <img src="https://img.shields.io/badge/License-AGPL--3.0--only-yellow?style=flat" alt="license">
</p>

## 来源与 License

本仓库是 [HyperExtreme](https://github.com/22Frederic/HyperExtreme)（作者 **22Frederic / Frederic22**）的**独立 fork**，项目名 **HyperExtreme Fold**。

- 整体以 **AGPL-3.0-only** 发布，完整协议文本见 [LICENSE](LICENSE)。
- 上游版权归 22Frederic / HyperExtreme 所有；本 fork 的修改由 **0xav10086** 完成（见 [MODIFICATIONS.md](MODIFICATIONS.md)），修改部分同样以 AGPL-3.0-only 发布。
- 本仓库的源代码与 Release APK **完全对应**：每次发布 APK 均以对应源码 commit 构建并打 tag。
- 本仓库不含任何"禁止再分发 / 禁止商用"等额外限制，一切按 AGPL-3.0 的条款执行。

> 说明：本项目基于上游公开的 AGPL-3.0 源码修改，未声称获得 22Frederic 的额外授权，也未声称其对本 fork 背书。上游仓库与作者信息见上方链接。

## 介绍

HyperExtreme Fold 是一款 LSPosed 美化模块，在保留上游 HyperExtreme 的空间壁纸、光栅壁纸、Alive 壁纸、锁屏遮罩替换等功能的基础上，为折叠屏新增**「折叠屏四壁纸」**：内屏 / 外屏 × 锁屏 / 桌面四张独立静态壁纸，并支持四个槽位各配一种效果。

在此基础上，本 fork 还在补充属于自己的动态壁纸能力：

- **折叠动态壁纸**：导入视频后先预览、再抽帧，内屏随铰链开合角度连续插帧（1.1.3.4）；
- **玻璃投影（GlassProjection）**：开合折叠屏时在 SystemUI 顶层实时镜像当前画面，提供透视裁切、7 级实时 GPU 高斯模糊金字塔、悬停自动恢复、磁吸合拢/展平防误触，以及可选自定义展开/合拢切屏角度 + 切屏渐暗/独立黑底/就绪渐亮过渡（1.1.3.5 / 1.1.4，移植自开源项目 [GlassProjection](https://github.com/spideytznn/GlassProjection) / TabFold，MIT 许可）；
- **方向壁纸**：内屏桌面 / 锁屏随手机姿态或屏幕旋转在竖 / 左横 / 倒竖 / 右横 4 个方向之间平滑淡化切换（1.1.4）；
- **滚动壁纸**：内屏 / 外屏桌面左右切屏时，宽图/长壁纸跟随页面平滑平移（1.1.5.0）。
- **同步上游 v1.1.3–v1.2（1.2.0.0）**：按需合入视频景深替换、零重复渲染景深主体层管线、状态栏与手势提示线跟随、动态壁纸柔光玻璃与循环限制解除、视频预览卡片动态化及中英文多语言支持（HyperOS 4 专属全屏/非全屏 AOD 能力在 HyperOS 3 上自动跳过/隐藏）。

**发布渠道：[GitHub Releases](https://github.com/0xav10086/HyperExtreme-Fold/releases)**

**上游作者 @Frederic22：[哔哩哔哩](https://space.bilibili.com/204757951)/[酷安](https://www.coolapk.com/u/3268364)/[GitHub](https://github.com/22Frederic)**

**本 fork 维护者 @0xav10086：[GitHub](https://github.com/0xav10086)**

**支持上游作者：[爱发电](https://afdian.com/a/Frederic22)**

模块内有检测更新功能，如果想收到更新提示，可以打开“自动检测更新”选项（更新源指向本 fork 的 GitHub Releases）。

<p align="center">
  <img
    src="app/src/main/res/drawable-nodpi/intro.png"
    alt="INTRO"
    width="90%"
    style="height: auto;"
  >
</p>

> 图中封面、介绍图与头像为本 fork 自制素材，不使用上游品牌图。

## 兼容性

本项目只适配 **HyperOS 3**，并已在 HyperOS 3.0.304.0.WMVCNXM（MIX Fold 3，Android 16）上完成折叠屏四壁纸、四槽位效果与锁屏遮罩作用域的测试。

- 空间壁纸、光栅壁纸、Alive 壁纸及其它需要 Root / LSPosed 的功能，均以 HyperOS 3 为准。
- 不承诺其它系统版本（包括后续版本）的兼容性，也不受理相关使用问题。
- 系统壁纸服务（免 Root）模式的理论支持范围仍以代码实现为准；本 fork 的维护与测试重点是 HyperOS 3 + LSPosed。
- 折叠动态壁纸、方向壁纸仅作用于内屏；外屏保持原有静态 / Alive 等效果。动态壁纸不参与 AOD。

折叠屏四壁纸在 HyperOS 3.0.304（MIX Fold 3，Android 16）上验证，四个槽位与四种效果均已测试。

> 上游 v1.1 的「非全屏AOD连续过渡」「全屏AOD壁纸模糊」「AOD壁纸交接」依赖 HyperOS 4 的类/方法；本项目只适配 HyperOS 3，这些选项在 OS3 上隐藏或跳过，其余 Alive 显示区域与桌面模糊功能保留。

## 使用说明

对于需要LSPosed的功能，请先提前勾选并重启所有推荐作用域（初次安装及模块更新时），再使用对应功能。

### 折叠屏四壁纸

1. 先到对应功能页配置素材：`功能 → 静态壁纸 / 视差壁纸 / 空间壁纸 / 光栅壁纸 / Alive壁纸 / 折叠动态壁纸`；
2. 再打开 `功能 → 折叠屏四壁纸`，把已配置好的素材分配到内屏/外屏的锁屏/桌面槽位；
3. 点击应用。静态图统一在 `功能 → 静态壁纸` 配置，本页只负责槽位分配与生效。

Alive 卡、空间缓存、光栅组、视差背景和折叠动态素材都由各自功能页维护；本页只负责槽位分配与生效屏幕。

> **关于系统壁纸**：HEF 在**显示层**接管系统壁纸，不会改写系统壁纸文件。应用后，有静态图的槽位显示静态图；纯效果槽位会自动生成一张效果封面，作为锁屏↔桌面切换时的兜底，减少特效停启瞬间露出旧壁纸。恢复原生后立即回到你原来的系统壁纸。

### 折叠动态壁纸（仅内屏）

1. 打开 `功能 → 折叠动态壁纸`，选择一段视频；
2. 在预览卡里拖动「预览位置」查看画面，用「视频起点 / 终点」截取需要的片段；
3. 选择抽帧画质（内屏分辨率 / 高清 / 流畅，默认内屏分辨率）与抽帧数量（30 / 60 / 120，默认 60）；
4. 点「开始抽帧」；
5. 到 `功能 → 折叠屏四壁纸`，把内屏锁屏 / 桌面槽位设为「折叠动态壁纸」，选择这段素材并应用。

- 角度范围默认 60°～175°；低于 60° 时内屏本身不显示；
- 模块在**导入时抽帧**，运行时只做相邻帧交叉淡化，不在开合过程中实时解码视频；
- 抽帧统一裁成内屏比例（1916:2160）；默认直接输出内屏分辨率，帧更清晰但更吃内存，快速开合较多时可改用「流畅」画质；
- 内屏锁屏和桌面选择同一段素材时，一次挂两层，解锁复用同一渲染链，不会因停启而闪系统壁纸；
- 与系统自带折叠动态壁纸的区别：系统使用固定 480 帧视频、只能整体映射；本模块允许任意视频，可调抽帧数量与截取区间。

`功能 → 折叠动态壁纸` 只负责素材与参数，槽位分配仍在 `功能 → 折叠屏四壁纸`。

### 玻璃投影（GlassProjection）

打开 `功能 → 玻璃投影`：
- **独立开关**：与折叠屏四壁纸、空间 / 光栅 / Alive / 折叠动态壁纸完全正交，可同时启用；直接运行于 `com.android.systemui`，无需无障碍服务、无线调试或 Shizuku；
- **默认范围**：仅在桌面与亮屏锁屏生效，可按需开启「全局启用」在应用内也触发；
- **视觉与防误触**：支持调节模糊强度、动画起始角度、拉伸裁切强度与悬停恢复时间；已适配 MIX Fold 3（`babylon`）合拢/展平双条件防误触，静止 200ms 自动断开镜像采样，零待机 GPU 占用；
- **自定义切屏角度（默认关闭）**：开启后可覆盖系统默认的 30° 展开 / 10° 合拢切换阈值（双屏模式下推荐展开 5° 切内屏真布局、合拢 150° 切外屏真单栏布局，或将合拢角拉到 2° 走合拢端点交接），合拢 ≤3°、展平 ≥175° 或灭屏时自动释放覆写交还系统；
- **交接转场样式**：默认纯黑渐变，可选纯原生 OpenGL ES 2.0 离线的「赛博朋克故障」转场动画（含可调最短停留时长 `0..800ms`，同时适用于双屏交接与单屏自定义切屏）。

### 动态壁纸状态

| 功能 | 屏幕 | 允许槽位 | 状态 |
| --- | --- | --- | --- |
| 折叠动态壁纸 | 内屏 | 锁屏 / 桌面 | 1.1.3.4 已发布 |
| 玻璃投影（GlassProjection） | 内屏 + 外屏 | 独立于壁纸链（默认桌面+亮屏锁屏，可选全局；含黑底渐亮切屏过渡） | 1.1.4 已完善 |
| 方向壁纸 | 内屏 | 锁屏 / 桌面 | 1.1.4 已发布 |
| 滚动壁纸 | 内屏 + 外屏 | 桌面 | 1.1.5.0 已发布 |

本模块可能对修改较多的HyperOS ROM或修改过的推荐作用域应用不生效甚至导致其他问题。

本模块可能与其他修改相同作用域的LSPosed模块产生冲突，在使用模块出现问题时，请先排查模块冲突。

**目前对HyperMusicCover已完成适配。**

## 版本说明

本 fork 与上游 [22Frederic/HyperExtreme](https://github.com/22Frederic/HyperExtreme) 的版本对应规则：**前两位跟随上游大/次版本（如 `1.1`），后两位由本 fork 独立迭代（功能号.修订号）**；上游升级到 `1.2.x` 后，本 fork 同步跟进为 `1.2.x.y`。

- 当前 **`1.1.6.1`**（`versionCode 19`）：切换零空档与响应速度升级——以 `keyguardGoingAway` / `notifyKeyguardState` / `ScrimController` / `DisplayListener` 事件驱动唤醒替代纯轮询，解锁瞬间预挂桌面效果，并在不同壁纸效果间引入递增 z 序与 SurfaceFlinger 提交回调驱动的「先挂新层、后撤旧层」零闪图接力。
- **`1.1.6.0`**（`versionCode 18`）：按需合并上游 `HyperExtreme v1.1.2(1129000)`（补全 Alive「留光」息屏样式的显示区域独立调整、大幅优化 Alive 渲染与遮罩解码性能、新增模块更新作用域重启设置/弹窗与挂层归属自检恢复、裁剪页双击缩放、Alive 页快捷跳转系统息屏设置），并针对本 fork 的折叠四壁纸与玻璃投影完成兼容适配。
- 后续计划：**`1.1.6.x`** 深化折叠动态壁纸性能与可玩性（开合自适应降采样/停稳升全清、自定义解锁播放时长与角度区间、导入取景裁剪、内屏旋转零闪烁重建等）。

## 致谢

- 感谢上游项目 [**HyperExtreme**](https://github.com/22Frederic/HyperExtreme)（作者 **22Frederic / Frederic22**，AGPL-3.0）提供的核心框架与壁纸能力。
- 特别感谢开源项目 [**GlassProjection**](https://github.com/spideytznn/GlassProjection)（作者 **spideytznn** 及贡献者，MIT 许可），以及其上游 [**TabFold**](https://github.com/6ZLeo)（**6ZLeo**）与灵感提出者 **Elijah Semyonov**。本项目的「玻璃投影」核心光学投影着色器、7 级实时 GPU 高斯模糊金字塔、悬停归位/端点锁存状态机与自定义切屏过渡模型均移植自该项目，谨此致谢。
- 感谢 [**Cyberpunk Error page**](https://codepen.io/ltrademark/pen/xpgprZ)（作者 **ltrademark**，MIT 许可）提供的视觉灵感，本项目的「赛博朋克故障」交接转场以纯原生 OpenGL ES 2.0 离线着色器复刻实现，谨此致谢。

## 开源代码许可

本项目使用AGPL-3.0许可协议，有关开源代码许可请在模块的关于>第三方许可证查看。

## 品牌素材说明

本 fork 的封面图、介绍图与关于页头像均为自制素材，随本仓库以 AGPL-3.0-only 发布：

| 素材 | 路径 | 来源 |
| --- | --- | --- |
| 封面图 | `app/src/main/res/drawable-nodpi/cover.png` | 本 fork 自制 |
| 介绍图 | `app/src/main/res/drawable-nodpi/intro.png` | 本 fork 自制 |
| 关于页头像 | `app/src/main/res/drawable-nodpi/profile_photo.jpg` | 本 fork 自制 |

上游 HyperExtreme 的名称与版权归 22Frederic / HyperExtreme 所有；本 fork 仅说明来源，不使用其品牌图作为本 fork 的发布素材。
