package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠屏四壁纸（新增，2026-12-08，0xav10086）。
// 思路移植自 0xav10086 本人的 HyperWallpaper4 项目（AGPL-3.0）：
//   hook miwallpaper 的桌面/锁屏静态渲染器 getBitmap()，
//   按渲染 surface 宽度区分内外屏（< 1500 视为外屏），按渲染器区分锁屏/桌面，
//   读取 /data/system/theme_magic/users/0/wallpaper/image/wallpaper4_*.jpg 并直接返回；
//   功能未开启 / 与其它壁纸链冲突 / 文件缺失 / 任何异常时一律 chain.proceed() 回退原生。

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.frederic22.hyperextreme.data.AliveFlag
import com.frederic22.hyperextreme.data.FoldFlag
import com.frederic22.hyperextreme.data.MaskPrefs
import com.frederic22.hyperextreme.data.ParallaxCoverFlag
import com.frederic22.hyperextreme.data.RasterFlag
import com.frederic22.hyperextreme.data.SpatialFlag
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 「折叠屏四壁纸」hook：
 *
 * - 挂 `DesktopAnimImageWallpaperRenderer.getBitmap()`（桌面，kind=home）与
 *   `KeyguardAnimImageWallpaperRenderer.getBitmap()`（锁屏，kind=lock）；
 * - 每次调用读模块偏好（[HookRuntime.remoteBoolean] / [HookRuntime.remoteString]）：
 *   功能开关关，或视差/空间/光栅/Alive 任一链生效中 ⇒ 放行；
 * - 内外屏判定：优先渲染器的 `mSurfaceSize.width`，拿不到再回落 `DisplayMetrics.widthPixels`，
 *   宽度 `< 1500` 视为外屏（MIX Fold 3：外屏 1080 / 内屏 1916）；
 * - 文件 `wallpaper4_{inner|outer}_{home|lock}.jpg` 解码失败 ⇒ 放行（回退原生）。
 */
internal object FoldWallpaper {

    private const val IMAGE_DIR = "/data/system/theme_magic/users/0/wallpaper/image/"

    /** 内外屏分界（surface 宽度，px）。 */
    private const val OUTER_WIDTH_LIMIT = 1500

    private const val CLS_DESKTOP =
        "com.miui.miwallpaper.container.openGL.DesktopAnimImageWallpaperRenderer"
    private const val CLS_KEYGUARD =
        "com.miui.miwallpaper.container.openGL.KeyguardAnimImageWallpaperRenderer"

    private const val METHOD = "getBitmap"

    /** 进程内只记一次的日志位（避免渲染期高频刷屏）。 */
    private val logged = ConcurrentHashMap<String, Boolean>()

    /** 装 hook；返回是否至少挂上一条。失败不抛 —— 由调用方的 guard 兜底。 */
    fun install(module: XposedModule, loader: ClassLoader): Boolean {
        var ok = 0
        for ((cls, kind) in listOf(CLS_DESKTOP to "home", CLS_KEYGUARD to "lock")) {
            val clazz = runCatching { Class.forName(cls, false, loader) }.getOrNull()
            if (clazz == null) {
                HookRuntime.log("FOLD 未找到 $cls（miwallpaper 版本变了？）")
                continue
            }
            val method = runCatching { clazz.getDeclaredMethod(METHOD) }.getOrNull()
            if (method == null) {
                HookRuntime.log("FOLD 无方法 $cls.$METHOD()")
                continue
            }
            runCatching {
                module.hook(method).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? =
                        replaceOrProceed(chain, kind)
                })
                ok++
            }.onFailure { HookRuntime.log("FOLD 挂 $cls.$METHOD 失败：$it") }
        }
        if (ok > 0) {
            HookRuntime.log("FOLD 折叠屏四壁纸 hook 已装（$ok 条）")
        }
        return ok > 0
    }

    private fun replaceOrProceed(chain: XposedInterface.Chain, kind: String): Any? {
        try {
            if (!enabled()) {
                logOnce("off", "FOLD 功能未开启，放行（$kind）")
                return chain.proceed()
            }
            if (conflictActive()) {
                logOnce("conflict", "FOLD 与其它壁纸链冲突，放行（$kind）")
                return chain.proceed()
            }
            val target = chain.getThisObject()
            val width = surfaceWidth(target)
            if (width <= 0) {
                logOnce("no-width", "FOLD 拿不到 surface 宽度，放行（$kind）")
                return chain.proceed()
            }
            val outer = width < OUTER_WIDTH_LIMIT
            val file = File(IMAGE_DIR, "wallpaper4_${if (outer) "outer_" else "inner_"}$kind.jpg")
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap == null) {
                logOnce("missing:$file", "FOLD 文件不存在或解码失败，回退原生（$kind）：$file")
                return chain.proceed()
            }
            logOnce(
                "ok:$kind",
                "FOLD 使用 ${file.name} ${bitmap.width}x${bitmap.height}（width=$width outer=$outer）",
            )
            return bitmap
        } catch (t: Throwable) {
            HookRuntime.log("FOLD hook 异常，回退原生（$kind）：$t")
            return chain.proceed()
        }
    }

    private fun enabled(): Boolean {
        // 主通道 = 系统属性：miwallpaper 进程里的 getRemotePreferences 是陈旧快照
        //（上游实测：prefs 里 true，读出来 false），不能用它做实时开关。
        val prop = HookRuntime.systemProperty(FoldFlag.PROP_ACTIVE).trim()
        if (prop.isNotEmpty()) return prop == "1"
        // 属性缺失（极早期/旧版本）才回退 remote prefs。
        return HookRuntime.remoteBoolean(MaskPrefs.KEY_FOLD_ACTIVE) == true
    }

    /** 任一其它壁纸链生效中 ⇒ 四壁纸让位（互斥体系，与 ui/WallpaperConflict 同一组判据）。 */
    private fun conflictActive(): Boolean {
        // 槽位化 v1（2026-12-09, 0xav10086）：折叠视差是四壁纸的**子效果**，不是竞争链。
        // 它生效时视差总开关必然为开；这里必须豁免，否则四壁纸会整体回退原生。
        val foldParallax = foldParallaxActive()
        val foldRaster = foldRasterActive()
        val foldSpatial = foldSpatialActive()
        val foldAlive = foldAliveActive()
        if (!foldParallax &&
            propOrRemote(ParallaxCoverFlag.PROP, MaskPrefs.KEY_PARALLAX_ACTIVE)
        ) {
            return true
        }
        if (!foldSpatial &&
            propOrRemote(SpatialFlag.PROP_ACTIVE, MaskPrefs.KEY_SPATIAL_ACTIVE)
        ) {
            return true
        }
        if (!foldRaster &&
            propOrRemote(RasterFlag.PROP_ACTIVE, MaskPrefs.KEY_RASTER_ACTIVE)
        ) {
            return true
        }
        if (!foldAlive &&
            propOrRemote(AliveFlag.PROP_ACTIVE, MaskPrefs.KEY_ALIVE_ACTIVE)
        ) {
            return true
        }
        // 光栅 / Alive 的 remote prefs 里存的是 id 字符串；属性缺失时再看 id 是否非空。
        if (!foldRaster &&
            HookRuntime.systemProperty(RasterFlag.PROP_ACTIVE).isEmpty() &&
            !HookRuntime.remoteString(MaskPrefs.KEY_RASTER_ACTIVE).isNullOrEmpty()
        ) {
            return true
        }
        if (!foldAlive &&
            HookRuntime.systemProperty(AliveFlag.PROP_ACTIVE).isEmpty() &&
            !HookRuntime.remoteString(MaskPrefs.KEY_ALIVE_ACTIVE).isNullOrEmpty()
        ) {
            return true
        }
        return false
    }

    /** 折叠槽位视差是否生效：属性优先；属性缺失时看槽位 key / 旧布尔。 */
    private fun foldParallaxActive(): Boolean {
        val prop = HookRuntime.systemProperty(FoldFlag.PROP_PARALLAX).trim()
        if (prop.isNotEmpty()) return prop == "1"
        val slot = HookRuntime.remoteString(MaskPrefs.KEY_FOLD_PARALLAX_SLOT)
        if (!slot.isNullOrEmpty()) return true
        return HookRuntime.remoteBoolean(MaskPrefs.KEY_FOLD_PARALLAX_INNER_HOME) == true
    }

    /** 折叠槽位光栅是否生效：属性优先；属性缺失时看光栅组 id 是否非空。 */
    private fun foldRasterActive(): Boolean {
        val prop = HookRuntime.systemProperty(FoldFlag.PROP_RASTER).trim()
        if (prop.isNotEmpty()) return prop == "1"
        return !HookRuntime.remoteString(MaskPrefs.KEY_FOLD_RASTER_GROUP).isNullOrEmpty()
    }

    /** 折叠槽位空间是否生效：属性优先；属性缺失时看空间缓存 key 是否非空。 */
    private fun foldSpatialActive(): Boolean {
        val prop = HookRuntime.systemProperty(FoldFlag.PROP_SPATIAL).trim()
        if (prop.isNotEmpty()) return prop == "1"
        return !HookRuntime.remoteString(MaskPrefs.KEY_FOLD_SPATIAL_KEY).isNullOrEmpty()
    }

    /** 折叠槽位 Alive 是否生效：属性优先；属性缺失时看 Alive 卡 id 是否非空。 */
    private fun foldAliveActive(): Boolean {
        val prop = HookRuntime.systemProperty(FoldFlag.PROP_ALIVE).trim()
        if (prop.isNotEmpty()) return prop == "1"
        return !HookRuntime.remoteString(MaskPrefs.KEY_FOLD_ALIVE_ID).isNullOrEmpty()
    }

    /** 优先读 `debug.*` 属性（1/0），属性为空才回退 remote prefs 的布尔键。 */
    private fun propOrRemote(prop: String, fallbackKey: String): Boolean {
        val value = HookRuntime.systemProperty(prop).trim()
        if (value.isNotEmpty()) return value == "1"
        return HookRuntime.remoteBoolean(fallbackKey) == true
    }

    private fun logOnce(key: String, message: String) {
        if (logged.putIfAbsent(key, true) == null) HookRuntime.log(message)
    }

    /** 渲染 surface 宽度：优先 mSurfaceSize，拿不到再回落 mContext 的 DisplayMetrics。 */
    private fun surfaceWidth(target: Any?): Int {
        findSurfaceSize(target)?.width()?.takeIf { it > 0 }?.let { return it }
        val metrics = findContext(target)?.resources?.displayMetrics ?: return 0
        return metrics.widthPixels
    }

    /** 沿父类链找 `mContext`（与上游 WallpaperProbe 同思路，不猜混淆名之外的结构）。 */
    private fun findContext(target: Any?): Context? {
        var clazz: Class<*>? = target?.javaClass ?: return null
        while (clazz != null) {
            runCatching {
                val field = clazz.getDeclaredField("mContext")
                field.isAccessible = true
                (field.get(target) as? Context)?.let { return it }
            }
            clazz = clazz.superclass
        }
        return null
    }

    /** 沿父类链找 `mSurfaceSize`（Rect）。 */
    private fun findSurfaceSize(target: Any?): Rect? {
        var clazz: Class<*>? = target?.javaClass ?: return null
        while (clazz != null) {
            runCatching {
                val field = clazz.getDeclaredField("mSurfaceSize")
                field.isAccessible = true
                (field.get(target) as? Rect)?.let { return Rect(it) }
            }
            clazz = clazz.superclass
        }
        return null
    }
}
