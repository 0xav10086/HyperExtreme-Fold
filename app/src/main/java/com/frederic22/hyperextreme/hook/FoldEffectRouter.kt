package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 四槽位效果路由（2026-12-10, 0xav10086）。
// 目标：四个槽位可各配一种效果，但**只有当前可见槽位**真正渲染：
//   内屏/外屏 × 锁屏/桌面 = 四个槽位；折叠、解锁时自动停旧启新。
// App 把槽位规格写入 debug.hyperextreme.fold_spec_<slot>，本线程按可见槽位选择。

import android.app.KeyguardManager
import android.content.Context
import com.frederic22.hyperextreme.data.AliveFlag
import com.frederic22.hyperextreme.data.FoldFlag
import com.frederic22.hyperextreme.data.FoldSlot
import com.frederic22.hyperextreme.data.FoldSlotFlag
import com.frederic22.hyperextreme.data.MaskPrefs
import com.frederic22.hyperextreme.data.RasterFlag
import com.frederic22.hyperextreme.data.SpatialFlag

internal object FoldEffectRouter {

    private const val TICK_MS = 250L

    private fun log(msg: String) = HookRuntime.log("FOLD-ROUTER $msg")

    fun start() {
        Thread {
            var lastSlot: String? = null
            var lastSpec: String? = null
            var lastAliveGlobal = false
            var lastDynamicGlobal = false
            while (true) {
                try {
                    Thread.sleep(TICK_MS)
                    val ctx = HookRuntime.appContext()
                    if (ctx == null) continue
                    val foldActive = HookRuntime.systemProperty(FoldFlag.PROP_ACTIVE).trim() == "1"
                    val multi = HookRuntime.systemProperty(FoldFlag.PROP_MULTI).trim() == "1"
                    if (!foldActive || !multi) {
                        if (lastSlot != null) {
                            // foldActive 仍开但 multi 暂时为 0：这是「应用壁纸」的过渡态，
                            // 只强制关闭当前链，不能让普通视差回落到全局背景。
                            stopAll(ctx, release = !foldActive)
                            lastSlot = null
                            lastSpec = null
                            lastAliveGlobal = false
                            lastDynamicGlobal = false
                        }
                        continue
                    }
                    val slot = activeSlot(ctx) ?: continue
                    val spec = HookRuntime.systemProperty(FoldSlotFlag.specProp(slot))
                        .trim().ifEmpty { "none" }
                    if (slot.key == lastSlot && spec == lastSpec) continue
                    val sibling = sibling(slot)
                    val siblingSpec = HookRuntime.systemProperty(FoldSlotFlag.specProp(sibling))
                        .trim().ifEmpty { "none" }
                    // 同一个 Alive 卡同时用于锁屏槽和桌面槽时，用全局 scope 一次挂两层；
                    // 锁屏↔桌面切换只复用已运行的全链，避免 stop/start 造成解锁闪一下。
                    val sameAlivePair = aliveIdentity(spec) != null &&
                        aliveIdentity(spec) == aliveIdentity(siblingSpec)
                    val reuseGlobal = sameAlivePair && lastAliveGlobal &&
                        lastSlot == sibling.key && aliveIdentity(lastSpec.orEmpty()) == aliveIdentity(spec)
                    // 折叠动态同理：内屏锁屏+桌面选同一段素材时，一次挂两层，解锁复用不重启。
                    val dynIdentity = dynamicIdentity(spec)
                    val sameDynamicPair = dynIdentity != null &&
                        dynIdentity == dynamicIdentity(siblingSpec)
                    val reuseDynamic = sameDynamicPair && lastDynamicGlobal &&
                        lastSlot == sibling.key &&
                        dynamicIdentity(lastSpec.orEmpty()) == dynIdentity
                    log("可见槽位=${slot.key} 规格=$spec（旧=${lastSlot}/${lastSpec}）")
                    if (reuseGlobal) {
                        setProp(
                            AliveFlag.PROP_DEPTH,
                            if (aliveDepth(spec) || aliveDepth(siblingSpec)) "1" else "0",
                        )
                        log("复用全局 Alive 链（${slot.key} ↔ ${sibling.key}，不重启渲染器）")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastDynamicGlobal = false
                        continue
                    }
                    if (reuseDynamic) {
                        log("复用全局折叠动态链（${slot.key} ↔ ${sibling.key}，不重启渲染器）")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastAliveGlobal = false
                        continue
                    }
                    stopAll(ctx, release = false)
                    start(
                        ctx,
                        slot,
                        spec,
                        forceGlobalAlive = sameAlivePair,
                        forceGlobalDynamic = sameDynamicPair,
                    )
                    lastSlot = slot.key
                    lastSpec = spec
                    lastAliveGlobal = sameAlivePair
                    lastDynamicGlobal = sameDynamicPair
                } catch (t: Throwable) {
                    log("异常：${t.javaClass.simpleName}: ${t.message}")
                    runCatching { Thread.sleep(500L) }
                }
            }
        }.apply { isDaemon = true }.start()
        log("已启动（按当前可见槽位选择效果）")
    }

    /** 同一屏幕的另一个槽位（锁屏 ↔ 桌面）。 */
    private fun sibling(slot: FoldSlot): FoldSlot = FoldSlot.fromKey(
        "${if (slot.isInner) "inner" else "outer"}_${if (slot.isLock) "home" else "lock"}",
    ) ?: slot

    /** Alive 规格的身份（id|style|ver）；非 Alive 返回 null。 */
    private fun aliveIdentity(spec: String): String? {
        val p = spec.split('|')
        if (p.firstOrNull() != "alive") return null
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return null
        return "$id|${p.getOrNull(2).orEmpty()}|${p.getOrNull(3).orEmpty()}"
    }

    /** 折叠动态规格的身份（fold|id|ver）；其它返回 null。 */
    private fun dynamicIdentity(spec: String): String? {
        val p = spec.split('|')
        if (p.firstOrNull() != "fold") return null
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return null
        return "fold|$id|${p.getOrNull(2).orEmpty()}"
    }

    /** Alive 规格是否带锁屏景深。 */
    private fun aliveDepth(spec: String): Boolean {
        val p = spec.split('|')
        return p.firstOrNull() == "alive" && p.getOrNull(4) == "1"
    }

    /** 当前可见槽位：display 0 宽度判内外屏，KeyguardManager 判断锁屏/桌面。 */
    private fun activeSlot(ctx: Context): FoldSlot? {
        val inner = HookRuntime.isInnerDisplay()
        val km = ctx.getSystemService(KeyguardManager::class.java)
        val locked = km?.isKeyguardLocked == true
        return FoldSlot.fromKey("${if (inner) "inner" else "outer"}_${if (locked) "lock" else "home"}")
    }

    private fun stopAll(ctx: Context, release: Boolean) {
        // 视差是 SystemUI 内进程对象：释放覆盖（普通视差可恢复）或强制关闭。
        runCatching {
            if (release) ParallaxBg.onFoldRouterRelease(ctx) else ParallaxBg.onFoldRouterForceOff(ctx)
        }
        // 三条重链：先清 active，避免旧链继续出帧。
        setProp(RasterFlag.PROP_ACTIVE, "0")
        setProp(SpatialFlag.PROP_ACTIVE, "0")
        setProp(AliveFlag.PROP_ACTIVE, "0")
        // 折叠动态不是属性驱动的常驻链：直接释放 GL 层与传感器。
        DynamicRenderer.stop()
    }

    private fun start(
        ctx: Context,
        slot: FoldSlot,
        spec: String,
        forceGlobalAlive: Boolean = false,
        forceGlobalDynamic: Boolean = false,
    ) {
        val parts = spec.split('|')
        when (parts.firstOrNull()) {
            "parallax" -> {
                // onFoldSlotChanged 内部会置 foldRouterActive=true；只调一次，
                // 避免先以“空槽位”应用一帧普通视差。
                ParallaxBg.onFoldSlotChanged(ctx, slot.key)
            }
            "raster" -> startRaster(slot, parts)
            "spatial" -> startSpatial(slot, parts)
            "alive" -> startAlive(slot, parts, forceGlobalAlive)
            "fold" -> startFoldDynamic(ctx, slot, parts, forceGlobalDynamic)
            else -> Unit
        }
    }

    private fun startFoldDynamic(
        ctx: Context,
        slot: FoldSlot,
        p: List<String>,
        forceGlobal: Boolean,
    ) {
        if (!slot.isInner) {
            log("折叠动态仅支持内屏，忽略槽位=${slot.key}")
            return
        }
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return
        val scope = when {
            forceGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
            slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
            else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
        }
        clearHeavy(stopDynamic = false)
        DynamicRenderer.start(ctx, id, scope, displayId = 0, sourceSlot = slot.key)
        log("启动折叠动态槽位=${slot.key} id=$id scope=$scope")
    }

    private fun startRaster(slot: FoldSlot, p: List<String>) {
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return
        val mirror = p.getOrNull(2) == "1"
        val panDeg = p.getOrNull(3)?.toIntOrNull() ?: 25
        val transition = p.getOrNull(4)?.toIntOrNull() ?: 0
        val settle = p.getOrNull(5) != "0"
        val scope = if (slot.isLock) MaskPrefs.SPATIAL_SCOPE_LOCK else MaskPrefs.SPATIAL_SCOPE_DESKTOP
        val display = if (slot.isInner) 0 else 1
        clearHeavy()
        setProp(RasterFlag.PROP_KEY, id)
        setProp(RasterFlag.PROP_SCOPE, scope.toString())
        setProp(RasterFlag.PROP_LOCKDEPTH, "0")
        setProp(RasterFlag.PROP_PAN_DEG, panDeg.toString())
        setProp(RasterFlag.PROP_TRANSITION, transition.toString())
        setProp(RasterFlag.PROP_SETTLE, if (settle) "1" else "0")
        setProp(RasterFlag.PROP_MIRROR, if (mirror) "1" else "0")
        setProp(RasterFlag.PROP_FOLD_DISPLAY, display.toString())
        setProp(RasterFlag.PROP_ACTIVE, "1")
        log("启动光栅槽位=${slot.key} key=$id scope=$scope display=$display")
    }

    private fun startSpatial(slot: FoldSlot, p: List<String>) {
        val key = p.getOrNull(1).orEmpty()
        if (key.isEmpty()) return
        val crop = p.getOrNull(2).orEmpty()
        val lockDepth = p.getOrNull(3) == "1"
        val scope = if (slot.isLock) MaskPrefs.SPATIAL_SCOPE_LOCK else MaskPrefs.SPATIAL_SCOPE_DESKTOP
        val display = if (slot.isInner) 0 else 1
        clearHeavy()
        setProp(SpatialFlag.PROP_KEY, key)
        setProp(SpatialFlag.PROP_SCOPE, scope.toString())
        setProp(SpatialFlag.PROP_LOCKDEPTH, if (lockDepth) "1" else "0")
        setProp(SpatialFlag.PROP_CROP, crop.replace(" ", ""))
        setProp(SpatialFlag.PROP_FOLD_DISPLAY, display.toString())
        setProp(SpatialFlag.PROP_ACTIVE, "1")
        log("启动空间槽位=${slot.key} key=$key scope=$scope display=$display")
    }

    private fun startAlive(slot: FoldSlot, p: List<String>, forceGlobal: Boolean) {
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return
        val style = p.getOrNull(2)?.toIntOrNull() ?: 0
        val ver = p.getOrNull(3).orEmpty()
        val siblingSpec = HookRuntime.systemProperty(FoldSlotFlag.specProp(sibling(slot)))
            .trim().ifEmpty { "none" }
        val depth = p.getOrNull(4) == "1" || aliveDepth(siblingSpec)
        val display = if (slot.isInner) 0 else 1
        // 同一张卡同时用于锁屏+桌面时挂全局两层；否则按槽位挂锁屏或桌面。
        val scope = when {
            forceGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
            slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
            else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
        }
        clearHeavy()
        setProp(AliveFlag.PROP_KEY, id)
        setProp(AliveFlag.PROP_SCOPE, scope.toString())
        setProp(AliveFlag.PROP_STYLE, style.toString())
        setProp(AliveFlag.PROP_VER, ver)
        setProp(AliveFlag.PROP_DEPTH, if (depth) "1" else "0")
        setProp(AliveFlag.PROP_FOLD_DISPLAY, display.toString())
        setProp(AliveFlag.PROP_ACTIVE, "1")
        log(
            "启动 Alive 槽位=${slot.key} key=$id style=$style display=$display scope=$scope" +
                if (forceGlobal) "（锁屏+桌面同卡，全局链）" else "",
        )
    }

    private fun clearHeavy(stopDynamic: Boolean = true) {
        setProp(RasterFlag.PROP_ACTIVE, "0")
        setProp(SpatialFlag.PROP_ACTIVE, "0")
        setProp(AliveFlag.PROP_ACTIVE, "0")
        if (stopDynamic) DynamicRenderer.stop()
    }

    /**
     * 直接写 `debug.*` 系统属性（SystemUI 是 system uid，不需要 root）。
     * 失败只打日志；属性通道失败时效果不会启动，静态图仍兜底。
     */
    private fun setProp(key: String, value: String) {
        runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            cls.getMethod("set", String::class.java, String::class.java)
                .invoke(null, key, value)
        }.onFailure { log("setprop $key 失败：${it.javaClass.simpleName}: ${it.message}") }
    }
}
