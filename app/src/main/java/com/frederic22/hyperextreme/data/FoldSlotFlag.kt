package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 四槽位独立效果规格（2026-12-10, 0xav10086）。
// App 把四个槽位的效果编码成 debug.hyperextreme.fold_spec_<slot> 系统属性；
// SystemUI 侧的 FoldEffectRouter 按「当前可见槽位」选择并启动对应效果。
// 规格格式（| 分隔）：
//   none
//   parallax
//   raster|<组id>|<mirror 0/1>|<panDeg>|<transition>|<settle 0/1>
//   spatial|<缓存key>|<crop>|<lockDepth 0/1>
//   alive|<卡id>|<style>|<ver>|<depth 0/1>
//   fold|<素材id>|<ver>                 （折叠动态壁纸，仅内屏）

import android.content.Context
import com.frederic22.hyperextreme.spatial.SpatialCrop
import java.io.File

internal object FoldSlotFlag {

    fun specProp(slot: FoldSlot): String = FoldFlag.PROP_SPEC_PREFIX + slot.key

    /** 把一个槽位编码成规格字符串；配置不可用返回 null。 */
    private fun buildSpec(ctx: Context, slot: FoldSlot, state: FoldSlotState): String? {
        val prefs = MaskPrefs(ctx)
        return when (state.effect) {
            FoldSlotEffect.NONE -> "none"
            FoldSlotEffect.PARALLAX -> "parallax"
            FoldSlotEffect.RASTER -> {
                val id = state.rasterGroupId.orEmpty()
                val group = RasterStore.load(File(RasterStore.root(ctx), id)) ?: return null
                "raster|$id|${if (group.mirror) 1 else 0}|${prefs.rasterMaxAngle}|" +
                    "${prefs.rasterTransition}|${if (prefs.rasterSettle) 1 else 0}"
            }
            FoldSlotEffect.SPATIAL -> {
                val key = state.spatialKey.orEmpty()
                if (key.isEmpty()) return null
                "spatial|$key|${SpatialCrop.encodeProp(SpatialCrop.read(ctx, key))}|" +
                    if (prefs.spatialLockDepth) "1" else "0"
            }
            FoldSlotEffect.ALIVE -> {
                val id = state.aliveId.orEmpty()
                val item = AliveStore.list(ctx, prefs.aliveGroupOrder)
                    .firstOrNull { it.id == id && it.usable } ?: return null
                // 景深主体只属于锁屏槽；桌面槽使用桌面图，不推景深开关。
                val depth = slot.isLock && prefs.aliveLockDepth &&
                    (item.lockSubject != null || item.lockMask != null)
                "alive|$id|${item.style}|${item.imageVer}|${if (depth) 1 else 0}"
            }
            FoldSlotEffect.FOLD_VIDEO -> {
                // 折叠动态只允许内屏；外屏选了也当配置无效，应用时直接报错。
                if (!slot.isInner) return null
                val item = DynamicStore.load(ctx, state.dynamicId.orEmpty()) ?: return null
                if (item.kind != DynamicKind.FOLD_VIDEO) return null
                "fold|${item.id}|${item.imageVer}"
            }
            FoldSlotEffect.ORIENTATION -> {
                // 方向壁纸仅支持内屏（1.1.4）。
                if (!slot.isInner) return null
                val item = DynamicStore.load(ctx, state.dynamicId.orEmpty()) ?: return null
                if (item.kind != DynamicKind.ORIENTATION) return null
                "orient|${item.id}|${item.imageVer}"
            }
            FoldSlotEffect.SCROLL -> {
                // 滚动壁纸支持内屏与外屏桌面（1.1.5）。
                if (!slot.isHome) return null
                val item = DynamicStore.load(ctx, state.dynamicId.orEmpty()) ?: return null
                if (item.kind != DynamicKind.SCROLL) return null
                "scroll|${item.id}|${item.imageVer}"
            }
        }
    }

    /**
     * 推送四个槽位的效果规格（IO 线程调用，root）。
     *
     * 同时更新：
     * - `parallax_bg_active`（任一槽位用视差 ⇒ true）；
     * - `FoldFlag` 各链的「存在任一槽位使用」标记（给 miwallpaper 侧豁免互斥）。
     */
    fun pushAll(ctx: Context, states: Map<FoldSlot, FoldSlotState>): Result<Unit> {
        val normalized = FoldControl.normalizeAlivePairs(ctx, states)
        val specs = LinkedHashMap<FoldSlot, String>(FoldSlot.entries.size)
        for (slot in FoldSlot.entries) {
            val state = normalized[slot] ?: FoldSlotState()
            val spec = buildSpec(ctx, slot, state)
                ?: return Result.failure(
                    IllegalStateException("${slot.title}的效果配置不可用"),
                )
            specs[slot] = spec
        }
        val anyParallax = normalized.values.any { it.effect == FoldSlotEffect.PARALLAX }
        val anyRaster = normalized.values.any { it.effect == FoldSlotEffect.RASTER }
        val anySpatial = normalized.values.any { it.effect == FoldSlotEffect.SPATIAL }
        val anyAlive = normalized.values.any { it.effect == FoldSlotEffect.ALIVE }

        MaskPrefs(ctx).setParallaxBgActive(anyParallax)

        val gen = android.os.SystemClock.elapsedRealtimeNanos().toString()
        val script = buildString {
            appendLine("set -e")
            specs.forEach { (slot, spec) ->
                appendLine("setprop ${specProp(slot)} ${quote(spec)}")
            }
            appendLine("setprop ${FoldFlag.PROP_PARALLAX} ${if (anyParallax) 1 else 0}")
            appendLine("setprop ${FoldFlag.PROP_RASTER} ${if (anyRaster) 1 else 0}")
            appendLine("setprop ${FoldFlag.PROP_SPATIAL} ${if (anySpatial) 1 else 0}")
            appendLine("setprop ${FoldFlag.PROP_ALIVE} ${if (anyAlive) 1 else 0}")
            appendLine("setprop ${FoldFlag.PROP_GEN} ${quote(gen)}")
            appendLine("setprop ${FoldFlag.PROP_MULTI} 1")
            // 等待 FoldEffectRouter 确认接管本代次并给 GL 线程短暂挂载缓冲，
            // 让用户点完应用后直接上划返回桌面就能看到最新壁纸/效果，无需熄屏再解锁。
            appendLine("i=0")
            appendLine("while [ \"\$i\" -lt 25 ]; do")
            appendLine("  APPLIED=\$(getprop ${FoldFlag.PROP_APPLIED_GEN} 2>/dev/null || true)")
            appendLine("  if [ \"\$APPLIED\" = ${quote(gen)} ]; then break; fi")
            appendLine("  sleep 0.1")
            appendLine("  i=\$((i + 1))")
            appendLine("done")
            appendLine("sleep 0.3")
            appendLine("echo FOLD_SPEC_OK")
        }
        val result = RootShell.run(script, timeoutSeconds = 60)
        if (!result.ok || !result.output.contains("FOLD_SPEC_OK")) {
            return Result.failure(
                IllegalStateException("写入槽位效果失败（${result.exitCode}）：${result.output}"),
            )
        }
        return Result.success(Unit)
    }

    /** 清空四个槽位的效果规格（恢复原生/关闭效果时调用）。 */
    fun clearAll(ctx: Context): Result<Unit> {
        MaskPrefs(ctx).setParallaxBgActive(false)
        val script = buildString {
            appendLine("set -e")
            for (slot in FoldSlot.entries) {
                appendLine("setprop ${specProp(slot)} none")
            }
            appendLine("setprop ${FoldFlag.PROP_MULTI} 0")
            appendLine("setprop ${FoldFlag.PROP_PARALLAX} 0")
            appendLine("setprop ${FoldFlag.PROP_RASTER} 0")
            appendLine("setprop ${FoldFlag.PROP_SPATIAL} 0")
            appendLine("setprop ${FoldFlag.PROP_ALIVE} 0")
            appendLine("echo FOLD_SPEC_CLEAR")
        }
        val result = RootShell.run(script, timeoutSeconds = 60)
        if (!result.ok || !result.output.contains("FOLD_SPEC_CLEAR")) {
            return Result.failure(
                IllegalStateException("清空槽位效果失败（${result.exitCode}）：${result.output}"),
            )
        }
        return Result.success(Unit)
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
