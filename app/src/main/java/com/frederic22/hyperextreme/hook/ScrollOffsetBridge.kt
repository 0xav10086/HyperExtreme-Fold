package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 滚动壁纸桌面偏移桥（1.1.5，新增，2026-12-15，0xav10086）。
// 运行在 com.miui.miwallpaper 进程：
//   1. 折叠屏上 UniversalWallpaper$UniversalEngine 构造器会主动调 setOffsetNotificationsEnabled(false)，
//      导致 WMS 不再向桌面引擎派发 onOffsetsChanged；这里 hook setOffsetNotificationsEnabled 与
//      onCreate，对桌面引擎（非 Keyguard）保持 offset 通知开启；
//   2. hook UniversalWallpaper$UniversalEngine#onOffsetsChanged(float, float, float, float, int, int)，
//      在滚动壁纸开启（debug.hyperextreme.scroll_active == "1"）时，将桌面左右滑动偏移 xOffset（0..1）
//      量化为 0..10000 经共享内存系统属性 debug.hyperextreme.scroll_offset 桥给 SystemUI 的 ScrollRenderer。
//
// 与 SpatialWallpaperAlpha 复用完全同一套跨进程属性通道，零新增 LSPosed 作用域，空闲期零写入。

import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.roundToInt

internal object ScrollOffsetBridge {

    private const val TAG = "SCROLL-BRIDGE"
    private const val CLS_ENGINE =
        "com.miui.miwallpaper.wallpaperservice.UniversalWallpaper\$UniversalEngine"

    const val PROP_ACTIVE = "debug.hyperextreme.scroll_active"
    const val PROP_OFFSET = "debug.hyperextreme.scroll_offset"

    @Volatile private var setPropMethod: Method? = null
    @Volatile private var lastPublishedQ = -1
    @Volatile private var lastPublishedStepQ = -1
    @Volatile private var loggedFirst = false

    private fun log(msg: String) = HookRuntime.log("$TAG $msg")

    private fun isDesktopUniversalEngine(obj: Any?): Boolean {
        if (obj == null) return false
        val name = obj.javaClass.name
        if (name.contains("Keyguard", ignoreCase = true)) return false
        return name.contains("ImageWallpaper") || name.contains("UniversalWallpaper")
    }

    fun install(module: XposedModule, loader: ClassLoader): Boolean {
        val engineCls = runCatching { Class.forName(CLS_ENGINE, false, loader) }.getOrNull()
        if (engineCls == null) {
            log("未找到 $CLS_ENGINE（miwallpaper 版本变了？）")
            return false
        }
        var ok = 0

        // 1. 拦截折叠屏构造器里的 setOffsetNotificationsEnabled(false)，对桌面引擎改为 true
        runCatching {
            val m = WallpaperService.Engine::class.java.getDeclaredMethod(
                "setOffsetNotificationsEnabled",
                Boolean::class.javaPrimitiveType,
            )
            module.hook(m).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val self = chain.getThisObject()
                    val arg = chain.getArg(0) as? Boolean
                    if (arg == false && isDesktopUniversalEngine(self)) {
                        return chain.proceed(arrayOf<Any?>(true))
                    }
                    return chain.proceed()
                }
            })
            ok++
        }.onFailure {
            log("挂 setOffsetNotificationsEnabled 失败：${it.javaClass.simpleName}: ${it.message}")
        }

        // 2. 兜底：桌面引擎 onCreate 时显式开启 offset 通知（兼容未调用过 setOffsetNotificationsEnabled 的路径）
        runCatching {
            val m = engineCls.getDeclaredMethod("onCreate", SurfaceHolder::class.java)
            module.hook(m).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val res = chain.proceed()
                    val self = chain.getThisObject()
                    if (self is WallpaperService.Engine && isDesktopUniversalEngine(self)) {
                        runCatching { self.setOffsetNotificationsEnabled(true) }
                    }
                    return res
                }
            })
            ok++
        }.onFailure {
            log("挂 onCreate 兜底开启偏移通知失败：${it.javaClass.simpleName}: ${it.message}")
        }

        // 3. 捕获桌面引擎的 onOffsetsChanged
        val method = runCatching {
            engineCls.getDeclaredMethod(
                "onOffsetsChanged",
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
        if (method == null) {
            log("未找到 $CLS_ENGINE#onOffsetsChanged")
            return false
        }
        val hookedOffsets = runCatching {
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val self = chain.getThisObject()
                    if (isDesktopUniversalEngine(self)) {
                        val x = chain.getArg(0) as? Float
                        val step = chain.getArg(2) as? Float
                        if (x != null && !x.isNaN() && !x.isInfinite()) {
                            maybePublish(x.coerceIn(0f, 1f), (step ?: 0f).coerceIn(0f, 1f))
                        }
                    }
                    return chain.proceed()
                }
            })
            ok++
            true
        }.onFailure {
            log("挂 onOffsetsChanged 失败：${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)

        if (hookedOffsets) {
            log("已挂桌面偏移桥（hooks=$ok：强制启用桌面 offset 通知 + 监听 onOffsetsChanged）")
        }
        return hookedOffsets
    }

    private fun maybePublish(xOffset: Float, xStep: Float) {
        if (HookRuntime.systemProperty(PROP_ACTIVE).trim() != "1") {
            lastPublishedQ = -1
            return
        }
        val q = (xOffset * 10000f).roundToInt().coerceIn(0, 10000)
        val stepQ = (xStep * 10000f).roundToInt().coerceIn(0, 10000)
        val isBoundary = q == 0 || q == 10000
        if (lastPublishedQ >= 0 &&
            abs(q - lastPublishedQ) < 8 &&
            stepQ == lastPublishedStepQ &&
            !(isBoundary && q != lastPublishedQ)
        ) {
            return
        }
        lastPublishedQ = q
        lastPublishedStepQ = stepQ
        writeProperty(PROP_OFFSET, "$q,$stepQ")
        if (!loggedFirst) {
            loggedFirst = true
            log("首次上报桌面滑动偏移 x=$xOffset step=$xStep")
        }
    }

    private fun writeProperty(key: String, value: String) {
        runCatching {
            val m = setPropMethod ?: Class.forName("android.os.SystemProperties")
                .getMethod("set", String::class.java, String::class.java)
                .also { setPropMethod = it }
            m.invoke(null, key, value)
        }
    }
}
