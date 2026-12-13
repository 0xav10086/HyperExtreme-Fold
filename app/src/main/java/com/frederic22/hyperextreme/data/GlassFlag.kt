package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「玻璃投影」（GlassProjection）跨进程参数传递（新增，2026-12-14，0xav10086）。
// 沿用 HEF 统一的 `debug.hyperextreme.*` 属性通道：App 改参数或冷启动时经 RootShell
// 写入系统属性，SystemUI 侧 [com.frederic22.hyperextreme.hook.GlassProjectionHost] 实时读取。
// 玻璃投影与四壁纸/空间/光栅/Alive/折叠动态完全正交（独立开关，不参与 WallpaperConflict 互斥）。

object GlassFlag {

    /** 1 = 开启玻璃投影，0 = 关闭。 */
    const val PROP_ACTIVE = "debug.hyperextreme.glass_active"

    /** 模糊强度百分比：0..200，默认 100（对应 blurStrength = 1.0）。 */
    const val PROP_BLUR = "debug.hyperextreme.glass_blur"

    /** 动画起始角度（度）：1..30，默认 1。 */
    const val PROP_START_ANGLE = "debug.hyperextreme.glass_start_angle"

    /** 拉伸与裁切强度百分比：0..125，默认 100。 */
    const val PROP_STRETCH = "debug.hyperextreme.glass_stretch"

    /** 悬停恢复时间（秒）：1..10，默认 3。 */
    const val PROP_HOLD_SEC = "debug.hyperextreme.glass_hold_sec"

    /** 1 = 全局启用（含应用内）；0 = 仅桌面与亮屏锁屏（默认）。 */
    const val PROP_GLOBAL = "debug.hyperextreme.glass_global"

    /** 1 = 启用自定义展开/合拢切屏角度；0 = 保持系统默认（默认关闭）。 */
    const val PROP_CUSTOM_SWITCH = "debug.hyperextreme.glass_custom_switch"

    /** 展开切内屏角度（度）：10..170，默认 60。 */
    const val PROP_OPEN_ANGLE = "debug.hyperextreme.glass_open_angle"

    /** 合拢切外屏角度（度）：10..170，默认 120。 */
    const val PROP_CLOSE_ANGLE = "debug.hyperextreme.glass_close_angle"

    const val DEFAULT_BLUR = 100
    const val DEFAULT_START_ANGLE = 1
    const val DEFAULT_STRETCH = 100
    const val DEFAULT_HOLD_SEC = 3
    const val DEFAULT_OPEN_ANGLE = 60
    const val DEFAULT_CLOSE_ANGLE = 120

    data class Config(
        val active: Boolean = false,
        val blurPercent: Int = DEFAULT_BLUR,
        val startAngle: Int = DEFAULT_START_ANGLE,
        val stretchPercent: Int = DEFAULT_STRETCH,
        val holdSeconds: Int = DEFAULT_HOLD_SEC,
        val globalMode: Boolean = false,
        val customSwitch: Boolean = false,
        val openAngle: Int = DEFAULT_OPEN_ANGLE,
        val closeAngle: Int = DEFAULT_CLOSE_ANGLE,
    )

    fun fromPrefs(prefs: MaskPrefs): Config = Config(
        active = prefs.glassActive,
        blurPercent = prefs.glassBlur,
        startAngle = prefs.glassStartAngle,
        stretchPercent = prefs.glassStretch,
        holdSeconds = prefs.glassHoldSec,
        globalMode = prefs.glassGlobal,
        customSwitch = prefs.glassCustomSwitch,
        openAngle = prefs.glassOpenAngle,
        closeAngle = prefs.glassCloseAngle,
    )

    /** 一次性推送全部玻璃投影属性（单次 root shell 调用，避免并发乱序）。 */
    fun push(config: Config) {
        val cmd = buildString {
            append("setprop ").append(PROP_BLUR).append(' ').append(config.blurPercent.coerceIn(0, 200)).append("; ")
            append("setprop ").append(PROP_START_ANGLE).append(' ').append(config.startAngle.coerceIn(1, 30)).append("; ")
            append("setprop ").append(PROP_STRETCH).append(' ').append(config.stretchPercent.coerceIn(0, 125)).append("; ")
            append("setprop ").append(PROP_HOLD_SEC).append(' ').append(config.holdSeconds.coerceIn(1, 10)).append("; ")
            append("setprop ").append(PROP_GLOBAL).append(' ').append(if (config.globalMode) 1 else 0).append("; ")
            append("setprop ").append(PROP_OPEN_ANGLE).append(' ').append(config.openAngle.coerceIn(10, 170)).append("; ")
            append("setprop ").append(PROP_CLOSE_ANGLE).append(' ').append(config.closeAngle.coerceIn(10, 170)).append("; ")
            append("setprop ").append(PROP_CUSTOM_SWITCH).append(' ').append(if (config.customSwitch) 1 else 0).append("; ")
            append("setprop ").append(PROP_ACTIVE).append(' ').append(if (config.active) 1 else 0)
        }
        Thread {
            val r = runCatching { RootShell.run(cmd) }.getOrNull()
            if (r == null || !r.ok) {
                android.util.Log.w(
                    "HyperExtreme",
                    "GlassFlag: setprop 失败（${r?.output?.take(160) ?: "异常"}）",
                )
            }
        }.apply { isDaemon = true }.start()
    }

    fun pushFromPrefs(prefs: MaskPrefs) = push(fromPrefs(prefs))
}
