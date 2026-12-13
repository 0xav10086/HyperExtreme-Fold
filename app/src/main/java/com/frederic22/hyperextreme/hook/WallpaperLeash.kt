package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 壁纸 leash 探测与双壁纸判据（新增，2026-12-14, 0xav10086）。
// 解决 `am force-stop com.miui.miwallpaper` 重启壁纸进程期间，
// 桌面 leash（ImageWallpaper）与锁屏 leash（MiuiKeyguardPictorialWallpaper）
// 错峰就绪（实测相差 ~300ms）导致渲染器在「半就绪」时永久丢弃锁屏或桌面挂载点的问题。

import android.app.WallpaperManager
import android.content.Context

internal object WallpaperLeash {

    /**
     * 系统是否配置了「独立的锁屏壁纸」：
     * - `true`：锁屏与桌面是两套壁纸 ⇒ 系统必然会建立两条独立 leash（不可过早按共用 leash 降级）；
     * - `false`：锁屏与桌面共用同一套壁纸 ⇒ 桌面 leash 为 null 是常态，应走共用 leash；
     * - `null`：查询失败（退回按重试次数兜底）。
     */
    fun hasSeparateLockWallpaper(ctx: Context?): Boolean? {
        if (ctx == null) return null
        return runCatching {
            WallpaperManager.getInstance(ctx).getWallpaperId(WallpaperManager.FLAG_LOCK) > 0
        }.getOrNull()
    }

    /** 取指定壁纸 token 的 leash；拿不到返回 null。 */
    fun getLeash(locked: Boolean, classLoader: ClassLoader? = WallpaperLeash::class.java.classLoader): Any? =
        runCatching {
            val wmg = Class.forName("android.view.WindowManagerGlobal", false, classLoader)
            val inst = wmg.getMethod("getInstance").invoke(null)
            val gw = wmg.getMethod(
                "getWallpaperByShowWhenLocked",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
            val token = gw.invoke(inst, 0, locked) ?: return null
            token.javaClass.getMethod("getLeash").invoke(token)
        }.getOrNull()

    /**
     * 同时采集锁屏与桌面两条 leash 的签名（去掉每次反射不同的 `/@0x…` 后缀）。
     *
     * 两条都为空返回 null；只要任一条出现、消失或重建（层号变化），签名就会变化，
     * 避免单条回退 `leashes[true] ?: leashes[false]` 漏检另一条的变化。
     */
    fun signature(classLoader: ClassLoader? = WallpaperLeash::class.java.classLoader): String? {
        val lock = getLeash(true, classLoader)
        val desk = getLeash(false, classLoader)
        if (lock == null && desk == null) return null
        val lSig = lock?.toString()?.substringBefore("/@") ?: "null"
        val dSig = desk?.toString()?.substringBefore("/@") ?: "null"
        return "L=$lSig|D=$dSig"
    }
}
