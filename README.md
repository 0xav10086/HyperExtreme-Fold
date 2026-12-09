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

**发布渠道：[GitHub Releases](https://github.com/0xav10086/HyperExtreme-Fold/releases)**

**上游作者 @Frederic22：[哔哩哔哩](https://space.bilibili.com/204757951)/[酷安](https://www.coolapk.com/u/3268364)/[GitHub](https://github.com/22Frederic)**

**本 fork 维护者 @0xav10086：[GitHub](https://github.com/0xav10086)**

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

对于空间壁纸、光栅壁纸：LSPosed模式只在HyperOS4上测试，也只会对HyperOS4适配，**不受理任何HyperOS4以外系统的使用问题**；系统壁纸服务（免Root）模式理论支持到安卓13，但对安卓17之外的安卓版本未测试。

对于Alive壁纸与其它功能：都需要Root与LSPosed，只会对HyperOS4适配，**不受理任何HyperOS4以外系统的使用问题**。

**部分用户反馈HyperOS3可以使用部分功能，请自行测试。但模块不为HyperOS3的使用做任何保证，也不受理任何HyperOS3的使用问题。**

折叠屏四壁纸功能在 HyperOS 3.0.304（MIX Fold 3，Android 16）上验证；HyperOS 4 上的类名与行为需另行适配验证。

## 使用说明

对于需要LSPosed的功能，请先提前勾选并重启所有推荐作用域（初次安装及模块更新时），再使用对应功能。

本模块可能对修改较多的HyperOS ROM或修改过的推荐作用域应用不生效甚至导致其他问题。

本模块可能与其他修改相同作用域的LSPosed模块产生冲突，在使用模块出现问题时，请先排查模块冲突。

**目前对HyperMusicCover已完成适配。**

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
