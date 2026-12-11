package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 槽位化改造 v1：视差效果绑定到折叠屏四壁纸的某个槽位（2026-12-09, 0xav10086）。
// v1 原仅支持内屏桌面；2026-12-09 扩展为四个槽位（同一时刻最多一个效果槽）。
// 静态壁纸仍由 FoldControl 写入，作为视差未就绪时的回退底图。

import android.content.Context
import android.content.Intent
import com.frederic22.hyperextreme.hook.ParallaxBg

/**
 * 折叠槽位视差效果的开关控制。
 *
 * - 开启前提：该槽位已经应用过自己的静态壁纸（[FoldControl.renderedFile] 存在）；
 *   视差背景直接用这张槽位图，不再依赖全局「视差壁纸」背景。
 * - 开启：写 `fold_parallax_slot=<槽位 key>` + `parallax_bg_active=true`，再广播通知 SystemUI；
 *   ParallaxBg 按槽位只接管对应屏幕/场景（锁屏槽走 keyguard 背景层，桌面槽走桌面层）。
 * - 关闭：清空槽位 + 关闭视差；静态图仍是兜底。
 *
 * 注意：这里**不**改 `parallaxCoverDesktop`；折叠桌面层由 ParallaxBg 按槽位强制启用。
 */
object FoldParallaxControl {

    /** 与 `ParallaxBg.ACTION` 必须一致（这里直接引用，避免两处漂移）。 */
    private const val SYSTEMUI_PACKAGE = "com.android.systemui"

    /**
     * 槽位视差是否可用（2026-12-12, 0xav10086）：
     * 优先使用该槽位自己的静态图；没有静态图时回落到 功能 → 视差壁纸 配置的全局背景。
     */
    fun isConfigured(ctx: Context, slot: FoldSlot): Boolean =
        FoldControl.loadState(ctx, slot).hasImage || MaskStore.parallaxExists(ctx)

    /** 兼容旧调用：任一槽位有图或存在全局视差背景即认为可用。 */
    fun isConfigured(ctx: Context): Boolean =
        FoldSlot.entries.any { FoldControl.loadState(ctx, it).hasImage } ||
            MaskStore.parallaxExists(ctx)

    /** 用户是否选择了某个槽位使用视差（不代表当前真的在跑）。 */
    fun isSelected(ctx: Context): Boolean = MaskPrefs(ctx).foldParallaxSlot.isNotEmpty()

    /** 是否真的在跑：选择了槽位且视差总开关为开。 */
    fun isActive(ctx: Context): Boolean {
        val prefs = MaskPrefs(ctx)
        return prefs.foldParallaxSlot.isNotEmpty() && prefs.parallaxBgActive
    }

    /** 开启指定槽位的视差；失败时返回可展示的原因（调用方 toast）。 */
    fun enable(ctx: Context, slot: FoldSlot): Result<Unit> {
        if (!isConfigured(ctx, slot)) {
            return Result.failure(
                IllegalStateException("${slot.title}还没有静态壁纸，请先选择并应用"),
            )
        }
        val prefs = MaskPrefs(ctx)
        prefs.setFoldParallaxSlot(slot)
        prefs.setParallaxBgActive(true)
        // 属性通道给 miwallpaper 侧 FoldWallpaper 的互斥判定用（debug.* 不持久化）。
        FoldFlag.pushParallax(true)
        // 与普通视差开启保持一致：属性语义是 cover && active。
        ParallaxCoverFlag.push(prefs.parallaxCoverDesktop)
        val token = prefs.requestParallax()
        send(ctx, token, on = true)
        return Result.success(Unit)
    }

    /** 关闭槽位视差（静态图继续作为兜底）。 */
    fun disable(ctx: Context) {
        val prefs = MaskPrefs(ctx)
        prefs.setFoldParallaxSlot(null)
        prefs.setParallaxBgActive(false)
        FoldFlag.pushParallax(false)
        ParallaxCoverFlag.push(false)
        val token = prefs.requestParallax()
        send(ctx, token, on = false)
    }

    private fun send(ctx: Context, token: Long, on: Boolean) {
        runCatching {
            ctx.sendBroadcast(
                Intent(ParallaxBg.ACTION).apply {
                    setPackage(SYSTEMUI_PACKAGE)
                    putExtra(ParallaxBg.EXTRA_TOKEN, token)
                    putExtra(ParallaxBg.EXTRA_ON, on)
                },
            )
        }
    }
}
