package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠屏四壁纸开关的跨进程传递（新增，2026-12-08，0xav10086）。
// 与上游 SpatialFlag / RasterFlag / AliveFlag 同一套路：`getRemotePreferences` 是陈旧快照
// （prefs 里 true、hook 侧读出来 false），改用 `debug.*` 系统属性；属性不持久化，
// App 每次进程启动时由 [com.frederic22.hyperextreme.App] 按 prefs 补推。

/**
 * 折叠屏四壁纸开关：
 * - `1` = 生效（hook 用 wallpaper4_*.jpg 替换静态渲染器）；
 * - `0` = 关闭（hook 放行原生）。
 */
object FoldFlag {

    /** 与 Hook 侧 [com.frederic22.hyperextreme.hook.HookRuntime.systemProperty] 读取的键一致。 */
    const val PROP_ACTIVE = "debug.hyperextreme.fold_active"

    /**
     * 内屏桌面视差效果（2026-12-09, 0xav10086）。
     *
     * `1` = 四壁纸的内屏桌面槽由视差链接管；miwallpaper 侧 `FoldWallpaper` 靠它
     * 把「视差生效」从互斥判据里豁免（否则四壁纸会整体回退原生）。
     */
    const val PROP_PARALLAX = "debug.hyperextreme.fold_parallax"

    /**
     * 折叠槽位光栅效果（2026-12-09, 0xav10086）。
     *
     * `1` = 四壁纸的某个槽位由光栅链接管；miwallpaper 侧 `FoldWallpaper` 靠它
     * 把「光栅生效」从互斥判据里豁免（否则四壁纸会整体回退原生）。
     */
    const val PROP_RASTER = "debug.hyperextreme.fold_raster"

    /**
     * 折叠槽位空间效果（2026-12-10, 0xav10086）。
     *
     * `1` = 四壁纸的某个槽位由空间链接管；miwallpaper 侧 `FoldWallpaper` 靠它
     * 把「空间生效」从互斥判据里豁免（否则四壁纸会整体回退原生）。
     */
    const val PROP_SPATIAL = "debug.hyperextreme.fold_spatial"

    /**
     * 折叠槽位 Alive 效果（2026-12-10, 0xav10086）。
     *
     * `1` = 四壁纸的某个锁屏槽位由 Alive 链接管；miwallpaper 侧 `FoldWallpaper` 靠它
     * 把「Alive 生效」从互斥判据里豁免（否则四壁纸会整体回退原生）。
     */
    const val PROP_ALIVE = "debug.hyperextreme.fold_alive"

    /**
     * 四槽位独立效果规格（2026-12-10, 0xav10086）：
     * `debug.hyperextreme.fold_spec_<slot>` = `none` / `parallax` /
     * `raster|...` / `spatial|...` / `alive|...`。
     */
    const val PROP_SPEC_PREFIX = "debug.hyperextreme.fold_spec_"

    /** 1 = 四槽位独立效果模式（由 App 应用时写入；路由线程以此为准）。 */
    const val PROP_MULTI = "debug.hyperextreme.fold_multi"

    /** 应用代次（单调递增时间戳，2026-12-14）：防止 `fold_multi` 0→1 快于路由周期而被漏检。 */
    const val PROP_GEN = "debug.hyperextreme.fold_gen"

    /** 路由确认已处理的应用代次（2026-12-15）：应用按钮等到路由启动桌面效果后再返回，上划回桌面即见。 */
    const val PROP_APPLIED_GEN = "debug.hyperextreme.fold_applied_gen"

    /** 异步写属性；root 不可用时静默失败（界面状态仍正确，只是不生效）。 */
    fun push(active: Boolean) {
        pushProp(PROP_ACTIVE, active)
    }

    /** 推送内屏桌面视差状态（同上，debug.* 不持久化，App 启动时补推）。 */
    fun pushParallax(active: Boolean) {
        pushProp(PROP_PARALLAX, active)
    }

    /** 推送折叠槽位光栅状态（同上）。 */
    fun pushRaster(active: Boolean) {
        pushProp(PROP_RASTER, active)
    }

    /** 推送折叠槽位空间状态（同上）。 */
    fun pushSpatial(active: Boolean) {
        pushProp(PROP_SPATIAL, active)
    }

    /** 推送折叠槽位 Alive 状态（同上）。 */
    fun pushAlive(active: Boolean) {
        pushProp(PROP_ALIVE, active)
    }

    private fun pushProp(prop: String, active: Boolean) {
        Thread {
            val r = runCatching {
                RootShell.run("setprop $prop ${if (active) 1 else 0}")
            }.getOrNull()
            if (r == null || !r.ok) {
                android.util.Log.w(
                    "HyperExtreme",
                    "FoldFlag: setprop $prop 失败（${r?.output?.take(160) ?: "异常"}）",
                )
            }
        }.start()
    }
}
