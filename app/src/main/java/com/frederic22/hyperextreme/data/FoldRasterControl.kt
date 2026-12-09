package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 槽位化改造：光栅效果绑定到折叠屏四壁纸的某个槽位（2026-12-09, 0xav10086）。
// 复用现有 RasterRenderer / RasterFlag 通道，只额外下发「槽位场景 + 内/外屏」作用域。
// v1 只支持图片型光栅组；视频组（需要关键帧优化）留到后续版本。

import android.content.Context
import java.io.File

/**
 * 折叠槽位光栅效果的开关控制。
 *
 * - 开启前提：指定的光栅组存在且为图片组（[RasterStore]）。
 * - 开启：写 `fold_raster_slot` / `fold_raster_group`，推 `FoldFlag.PROP_RASTER`，
 *   并通过 [RasterFlag] 下发组 id、场景（锁屏/桌面）与内/外屏作用域。
 * - 关闭：清槽位与组 id，推 `RasterFlag.push(false, …)` 让轮询线程停止渲染器。
 */
object FoldRasterControl {

    /** 该组是否可以用于折叠槽位（存在、非空、非视频）。 */
    fun isConfigured(ctx: Context, groupId: String): Boolean {
        if (groupId.isEmpty()) return false
        val group = RasterStore.load(File(RasterStore.root(ctx), groupId)) ?: return false
        return !group.hasVideo
    }

    fun isSelected(ctx: Context): Boolean = MaskPrefs(ctx).foldRasterGroup.isNotEmpty()

    fun isActive(ctx: Context): Boolean = MaskPrefs(ctx).foldRasterGroup.isNotEmpty()

    /** 开启指定槽位的光栅效果；失败时返回可展示的原因。 */
    fun enable(ctx: Context, slot: FoldSlot, groupId: String): Result<Unit> {
        val group = RasterStore.load(File(RasterStore.root(ctx), groupId))
            ?: return Result.failure(IllegalStateException("光栅组不存在或已被删除"))
        if (group.hasVideo) {
            return Result.failure(
                IllegalStateException("视频光栅组暂不支持折叠槽位，请使用图片组"),
            )
        }
        val prefs = MaskPrefs(ctx)
        prefs.setFoldRasterSlot(slot)
        prefs.setFoldRasterGroup(groupId)
        FoldFlag.pushRaster(true)
        RasterFlag.push(
            active = true,
            key = groupId,
            scope = if (slot.isLock) {
                MaskPrefs.SPATIAL_SCOPE_LOCK
            } else {
                MaskPrefs.SPATIAL_SCOPE_DESKTOP
            },
            lockDepth = prefs.rasterLockDepth,
            panDeg = prefs.rasterMaxAngle,
            transition = prefs.rasterTransition,
            settle = prefs.rasterSettle,
            mirror = group.mirror,
            foldDisplay = if (slot.isInner) 0 else 1,
        )
        return Result.success(Unit)
    }

    /** 关闭槽位光栅（静态图继续作为兜底）。 */
    fun disable(ctx: Context) {
        val prefs = MaskPrefs(ctx)
        prefs.setFoldRasterSlot(null)
        prefs.setFoldRasterGroup(null)
        FoldFlag.pushRaster(false)
        RasterFlag.push(false, null, prefs.rasterScope)
    }
}
