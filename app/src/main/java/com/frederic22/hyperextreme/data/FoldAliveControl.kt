package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 槽位化改造：Alive 壁纸绑定到折叠屏四壁纸的锁屏槽位（2026-12-10, 0xav10086）。
// v1 只支持锁屏槽位（保留 AOD + 锁屏 + 景深主体）；桌面继续由该槽位的静态图兜底。
// Alive 的 AOD/锁屏是三态链里不可拆的部分，因此不做「桌面槽 Alive」。

import android.content.Context

/**
 * 折叠槽位 Alive 效果的开关控制。
 *
 * - 开启前提：指定的 Alive 卡存在且有锁屏图（[AliveStore]），系统息屏显示已开启。
 * - 开启：写 `fold_alive_slot` / `fold_alive_id`，推 `FoldFlag.PROP_ALIVE`，
 *   并通过 [AliveFlag] 下发 key / style / ver / 景深 / 锁屏作用域 / 内或外屏。
 * - 关闭：清槽位与卡 id，推 `AliveFlag.push(false, …)` 让轮询线程停止渲染器。
 *
 * 注意：**不走** [AliveControl.disable] —— 那个会延迟重启 miwallpaper 清残留层；
 * 折叠槽位关闭只停渲染器并保留静态底图，避免把四壁纸一起重启。
 */
object FoldAliveControl {

    /** 该卡是否可以用于折叠槽位（存在且锁屏图可用）。 */
    fun isConfigured(ctx: Context, id: String): Boolean {
        if (id.isEmpty()) return false
        return AliveStore.list(ctx, MaskPrefs(ctx).aliveGroupOrder)
            .any { it.id == id && it.usable }
    }

    fun isSelected(ctx: Context): Boolean = MaskPrefs(ctx).foldAliveId.isNotEmpty()

    fun isActive(ctx: Context): Boolean = MaskPrefs(ctx).foldAliveId.isNotEmpty()

    /** 开启指定锁屏槽位的 Alive；失败时返回可展示的原因。 */
    fun enable(ctx: Context, slot: FoldSlot, id: String): Result<Unit> {
        if (!slot.isLock) {
            return Result.failure(
                IllegalStateException("Alive 目前只支持锁屏槽位（AOD/锁屏）"),
            )
        }
        val item = AliveStore.list(ctx, MaskPrefs(ctx).aliveGroupOrder)
            .firstOrNull { it.id == id && it.usable }
            ?: return Result.failure(IllegalStateException("Alive 卡不存在或没有锁屏图"))
        val prefs = MaskPrefs(ctx)
        prefs.setFoldAliveSlot(slot)
        prefs.setFoldAliveId(id)
        FoldFlag.pushAlive(true)
        val hasDepth = prefs.aliveLockDepth &&
            (item.lockSubject != null || item.lockMask != null)
        AliveFlag.push(
            active = true,
            key = id,
            scope = MaskPrefs.SPATIAL_SCOPE_LOCK,
            depth = hasDepth,
            style = item.style,
            ver = item.imageVer,
            foldDisplay = if (slot.isInner) 0 else 1,
        )
        return Result.success(Unit)
    }

    /** 关闭槽位 Alive（静态图继续作为兜底）。 */
    fun disable(ctx: Context) {
        val prefs = MaskPrefs(ctx)
        prefs.setFoldAliveSlot(null)
        prefs.setFoldAliveId(null)
        FoldFlag.pushAlive(false)
        AliveFlag.push(
            active = false,
            key = null,
            scope = MaskPrefs.SPATIAL_SCOPE_LOCK,
            foldDisplay = -1,
        )
    }
}
