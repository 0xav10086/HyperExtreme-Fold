package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 槽位化改造：空间壁纸绑定到折叠屏四壁纸的某个槽位（2026-12-10, 0xav10086）。
// 复用现有 SpatialRenderer / SpatialFlag 通道，额外下发「槽位场景 + 内/外屏」作用域。
// v1 只支持 LSPosed 链（系统壁纸服务模式与四壁纸互斥）。

import android.content.Context
import com.frederic22.hyperextreme.spatial.SpatialCrop
import com.frederic22.hyperextreme.spatial.SpatialDepth

/**
 * 折叠槽位空间效果的开关控制。
 *
 * - 开启前提：指定的空间缓存 key 存在且层图已生成（[SpatialDepth.SpatialCandidate.hasLayers]）。
 * - 开启：写 `fold_spatial_slot` / `fold_spatial_key`，推 `FoldFlag.PROP_SPATIAL`，
 *   并通过 [SpatialFlag] 下发 key、场景（锁屏/桌面）、显示区域与内/外屏作用域。
 * - 关闭：清槽位与 key，推 `SpatialFlag.push(false, …)` 让轮询线程停止渲染器。
 */
object FoldSpatialControl {

    /** 该 key 是否可以用于折叠槽位（存在且层图已生成）。 */
    fun isConfigured(ctx: Context, key: String): Boolean {
        if (key.isEmpty()) return false
        return SpatialDepth.listCandidates(ctx, MaskPrefs(ctx).spatialCandidateOrder)
            .any { it.key == key && it.hasLayers }
    }

    fun isSelected(ctx: Context): Boolean = MaskPrefs(ctx).foldSpatialKey.isNotEmpty()

    fun isActive(ctx: Context): Boolean = MaskPrefs(ctx).foldSpatialKey.isNotEmpty()

    /** 开启指定槽位的空间效果；失败时返回可展示的原因。 */
    fun enable(ctx: Context, slot: FoldSlot, key: String): Result<Unit> {
        if (!isConfigured(ctx, key)) {
            return Result.failure(
                IllegalStateException("空间缓存不存在或层图未生成"),
            )
        }
        val prefs = MaskPrefs(ctx)
        prefs.setFoldSpatialSlot(slot)
        prefs.setFoldSpatialKey(key)
        FoldFlag.pushSpatial(true)
        SpatialFlag.push(
            active = true,
            key = key,
            scope = if (slot.isLock) {
                MaskPrefs.SPATIAL_SCOPE_LOCK
            } else {
                MaskPrefs.SPATIAL_SCOPE_DESKTOP
            },
            lockDepth = prefs.spatialLockDepth,
            crop = SpatialCrop.encodeProp(SpatialCrop.read(ctx, key)),
            foldDisplay = if (slot.isInner) 0 else 1,
        )
        return Result.success(Unit)
    }

    /** 关闭槽位空间（静态图继续作为兜底）。 */
    fun disable(ctx: Context) {
        val prefs = MaskPrefs(ctx)
        prefs.setFoldSpatialSlot(null)
        prefs.setFoldSpatialKey(null)
        FoldFlag.pushSpatial(false)
        SpatialFlag.push(
            active = false,
            key = null,
            scope = prefs.spatialScope,
            lockDepth = prefs.spatialLockDepth,
            crop = "",
            foldDisplay = -1,
        )
    }
}
