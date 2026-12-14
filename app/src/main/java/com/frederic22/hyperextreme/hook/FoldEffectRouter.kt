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
import android.os.SystemClock
import com.frederic22.hyperextreme.data.AliveFlag
import com.frederic22.hyperextreme.data.FoldFlag
import com.frederic22.hyperextreme.data.FoldSlot
import com.frederic22.hyperextreme.data.FoldSlotFlag
import com.frederic22.hyperextreme.data.HookWallpaperControl
import com.frederic22.hyperextreme.data.MaskPrefs
import com.frederic22.hyperextreme.data.RasterFlag
import com.frederic22.hyperextreme.data.SpatialFlag

internal object FoldEffectRouter {

    private const val TICK_MS = 120L

    private fun log(msg: String) = HookRuntime.log("FOLD-ROUTER $msg")

    fun start() {
        Thread {
            var lastSlot: String? = null
            var lastSpec: String? = null
            var lastAliveGlobal = false
            var lastDynamicGlobal = false
            var lastOrientGlobal = false
            var lastGen = ""
            var lastWpPid = 0
            var lastScreenSize = ""
            var lastHealthCheckAt = 0L
            while (true) {
                try {
                    Thread.sleep(TICK_MS)
                    val ctx = HookRuntime.appContext()
                    if (ctx == null) continue
                    val wpPid = HookRuntime.systemProperty(WallpaperProcWatch.PROP_PID)
                        .trim().toIntOrNull() ?: 0
                    val foldActive = HookRuntime.systemProperty(FoldFlag.PROP_ACTIVE).trim() == "1"
                    val multi = HookRuntime.systemProperty(FoldFlag.PROP_MULTI).trim() == "1"
                    if (!foldActive || !multi) {
                        if (wpPid != 0) lastWpPid = wpPid
                        if (lastSlot != null) {
                            // foldActive 仍开但 multi 暂时为 0：这是「应用壁纸」的过渡态，
                            // 只强制关闭当前链，不能让普通视差回落到全局背景。
                            stopAll(ctx, release = !foldActive, bumpStops = true)
                            lastSlot = null
                            lastSpec = null
                            lastScreenSize = ""
                            lastAliveGlobal = false
                            lastDynamicGlobal = false
                            lastOrientGlobal = false
                        }
                        continue
                    }
                    val slot = activeSlot(ctx) ?: continue
                    val spec = HookRuntime.systemProperty(FoldSlotFlag.specProp(slot))
                        .trim().ifEmpty { "none" }
                    val gen = HookRuntime.systemProperty(FoldFlag.PROP_GEN).trim()
                    val curScreenSize = HookRuntime.wallpaperScreenSize().let { "${it.width}x${it.height}" }
                    var forceRestart = false
                    if (gen.isNotEmpty() && gen != lastGen) {
                        if (lastGen.isNotEmpty() && lastSlot != null) {
                            log("检测到新应用代次（$lastGen → $gen）→ 强制重挂")
                            forceRestart = true
                        }
                        lastGen = gen
                    }
                    if (wpPid != 0) {
                        if (lastWpPid != 0 && wpPid != lastWpPid) {
                            log("检测到壁纸进程重启（pid $lastWpPid → $wpPid）→ 等沉降后重挂")
                            lastWpPid = wpPid
                            runCatching { Thread.sleep(900L) }
                            forceRestart = true
                        } else {
                            lastWpPid = wpPid
                        }
                    }
                    if (!forceRestart && lastSlot == slot.key && lastScreenSize.isNotEmpty() && curScreenSize != lastScreenSize) {
                        // 内屏竖/横屏切换（1916×2160 ↔ 2160×1916）：
                        // 光栅走渲染器内部无闪烁原地重建（保留当前 pan 角度），其它效果链直接按新尺寸重挂。
                        if (spec.startsWith("raster|")) {
                            log("检测到内屏旋转尺寸变化（$lastScreenSize → $curScreenSize）→ 通知光栅原地重建画布")
                            RasterRenderer.onDisplaySizeChanged()
                            lastScreenSize = curScreenSize
                        } else if (spec.startsWith("orient|")) {
                            log("检测到内屏旋转尺寸变化（$lastScreenSize → $curScreenSize）→ 通知方向壁纸原地重建画布")
                            OrientationRenderer.onDisplaySizeChanged()
                            lastScreenSize = curScreenSize
                        } else if (spec.startsWith("scroll|")) {
                            log("检测到内屏旋转尺寸变化（$lastScreenSize → $curScreenSize）→ 通知滚动壁纸原地重建画布")
                            ScrollRenderer.onDisplaySizeChanged()
                            lastScreenSize = curScreenSize
                        } else if (spec.startsWith("alive|") || spec.startsWith("spatial|") || spec.startsWith("fold|")) {
                            log("检测到内屏旋转尺寸变化（$lastScreenSize → $curScreenSize）→ 按新尺寸重挂（${slot.key}）")
                            forceRestart = true
                        } else {
                            lastScreenSize = curScreenSize
                        }
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (!forceRestart && slot.key == lastSlot && spec == lastSpec) {
                        // 周期健康巡检：兜底「缺失挂载点 / 动态渲染器停跑 / leash 换代」
                        if (now - lastHealthCheckAt >= 2000L) {
                            lastHealthCheckAt = now
                            val unhealthy = when {
                                spec.startsWith("fold|") -> {
                                    val expected = when {
                                        lastDynamicGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
                                        slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
                                        else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
                                    }
                                    !DynamicRenderer.isHealthy(expected)
                                }
                                spec.startsWith("orient|") -> {
                                    val expected = when {
                                        lastOrientGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
                                        slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
                                        else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
                                    }
                                    !OrientationRenderer.isHealthy(expected)
                                }
                                spec.startsWith("scroll|") -> !ScrollRenderer.isHealthy()
                                spec.startsWith("alive|") -> {
                                    val expected = when {
                                        lastAliveGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
                                        slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
                                        else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
                                    }
                                    AliveRenderer.isRunning() && !AliveRenderer.isHealthy(expected)
                                }
                                else -> false
                            }
                            if (unhealthy) {
                                log("当前槽位效果挂载不完整或 leash 失效（${slot.key} / $spec）→ 触发重建")
                                forceRestart = true
                            }
                        }
                        if (!forceRestart) continue
                    }
                    val sibling = sibling(slot)
                    val siblingSpec = HookRuntime.systemProperty(FoldSlotFlag.specProp(sibling))
                        .trim().ifEmpty { "none" }
                    // 同一个 Alive 卡同时用于锁屏槽和桌面槽时，用全局 scope 一次挂两层；
                    // 锁屏↔桌面切换仅在当前全局链健康（锁屏/桌面两份都已挂载）时复用。
                    val sameAlivePair = aliveIdentity(spec) != null &&
                        aliveIdentity(spec) == aliveIdentity(siblingSpec)
                    val reuseGlobal = !forceRestart && sameAlivePair && lastAliveGlobal &&
                        lastSlot == sibling.key &&
                        aliveIdentity(lastSpec.orEmpty()) == aliveIdentity(spec) &&
                        AliveRenderer.isHealthy(MaskPrefs.SPATIAL_SCOPE_GLOBAL)
                    // 折叠动态同理：内屏锁屏+桌面选同一段素材时，一次挂两层，解锁复用不重启。
                    val dynIdentity = dynamicIdentity(spec)
                    val sameDynamicPair = dynIdentity != null &&
                        dynIdentity == dynamicIdentity(siblingSpec)
                    val reuseDynamic = !forceRestart && sameDynamicPair && lastDynamicGlobal &&
                        lastSlot == sibling.key &&
                        dynamicIdentity(lastSpec.orEmpty()) == dynIdentity &&
                        DynamicRenderer.isHealthy(MaskPrefs.SPATIAL_SCOPE_GLOBAL)
                    // 方向壁纸同理：内屏锁屏+桌面选同一套时一次挂两层，解锁无缝复用。
                    val orientId = orientIdentity(spec)
                    val sameOrientPair = orientId != null &&
                        orientId == orientIdentity(siblingSpec)
                    val reuseOrient = !forceRestart && sameOrientPair && lastOrientGlobal &&
                        lastSlot == sibling.key &&
                        orientIdentity(lastSpec.orEmpty()) == orientId &&
                        OrientationRenderer.isHealthy(MaskPrefs.SPATIAL_SCOPE_GLOBAL)
                    val unlockedFromInnerLock = !forceRestart &&
                        lastSlot == FoldSlot.INNER_LOCK.key &&
                        slot == FoldSlot.INNER_HOME
                    log("可见槽位=${slot.key} 规格=$spec（旧=${lastSlot}/${lastSpec}）")
                    if (reuseGlobal) {
                        setProp(
                            AliveFlag.PROP_DEPTH,
                            if (aliveDepth(spec) || aliveDepth(siblingSpec)) "1" else "0",
                        )
                        log("复用全局 Alive 链（${slot.key} ↔ ${sibling.key}，不重启渲染器）")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastDynamicGlobal = false
                        lastOrientGlobal = false
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }
                    if (reuseDynamic) {
                        log("复用全局折叠动态链（${slot.key} ↔ ${sibling.key}，不重启渲染器）")
                        if (unlockedFromInnerLock) DynamicRenderer.onUnlockedFromLock()
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = false
                        lastOrientGlobal = false
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }
                    if (reuseOrient) {
                        log("复用全局方向壁纸链（${slot.key} ↔ ${sibling.key}，不重启渲染器）")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = false
                        lastDynamicGlobal = false
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }
                    stopAll(ctx, release = false, bumpStops = forceRestart)
                    start(
                        ctx,
                        slot,
                        spec,
                        forceGlobalAlive = sameAlivePair,
                        forceGlobalDynamic = sameDynamicPair,
                        forceGlobalOrient = sameOrientPair,
                        triggerUnlockPlay = unlockedFromInnerLock,
                    )
                    lastSlot = slot.key
                    lastSpec = spec
                    lastScreenSize = curScreenSize
                    lastAliveGlobal = sameAlivePair
                    lastDynamicGlobal = sameDynamicPair
                    lastOrientGlobal = sameOrientPair
                    lastHealthCheckAt = SystemClock.elapsedRealtime()
                    if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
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

    /** 方向壁纸规格的身份（orient|id|ver）；其它返回 null。 */
    private fun orientIdentity(spec: String): String? {
        val p = spec.split('|')
        if (p.firstOrNull() != "orient") return null
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return null
        return "orient|$id|${p.getOrNull(2).orEmpty()}"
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

    private fun stopAll(ctx: Context, release: Boolean, bumpStops: Boolean = false) {
        // 视差是 SystemUI 内进程对象：释放覆盖（普通视差可恢复）或强制关闭。
        runCatching {
            if (release) ParallaxBg.onFoldRouterRelease(ctx) else ParallaxBg.onFoldRouterForceOff(ctx)
        }
        // 三条重链：先清 active，避免旧链继续出帧；强制重挂时顺手递增 stop 属性，
        // 保证 HookEntry 轮询即使没赶上 active=0 也会清空 lastKey 并在同 tick 重建渲染器。
        setProp(RasterFlag.PROP_ACTIVE, "0")
        setProp(SpatialFlag.PROP_ACTIVE, "0")
        setProp(AliveFlag.PROP_ACTIVE, "0")
        if (bumpStops) {
            val stamp = "fold-${SystemClock.elapsedRealtimeNanos()}"
            setProp(HookWallpaperControl.Chain.RASTER.stopProperty, stamp)
            setProp(HookWallpaperControl.Chain.SPATIAL.stopProperty, stamp)
            setProp(HookWallpaperControl.Chain.ALIVE.stopProperty, stamp)
        }
        // 折叠动态、方向壁纸与滚动壁纸直接释放 GL 层与传感器/滚动上报。
        DynamicRenderer.stop()
        OrientationRenderer.stop()
        ScrollRenderer.stop()
        wakePolls()
    }

    private fun wakePolls() {
        synchronized(Coexist.tickLock) { Coexist.tickLock.notifyAll() }
    }

    private fun start(
        ctx: Context,
        slot: FoldSlot,
        spec: String,
        forceGlobalAlive: Boolean = false,
        forceGlobalDynamic: Boolean = false,
        forceGlobalOrient: Boolean = false,
        triggerUnlockPlay: Boolean = false,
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
            "fold" -> startFoldDynamic(ctx, slot, parts, forceGlobalDynamic, triggerUnlockPlay)
            "orient" -> startOrientation(ctx, slot, parts, forceGlobalOrient)
            "scroll" -> startScroll(ctx, slot, parts)
            else -> Unit
        }
    }

    private fun startOrientation(
        ctx: Context,
        slot: FoldSlot,
        p: List<String>,
        forceGlobal: Boolean,
    ) {
        if (!slot.isInner) {
            log("方向壁纸仅支持内屏，忽略槽位=${slot.key}")
            return
        }
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return
        val scope = when {
            forceGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
            slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
            else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
        }
        clearHeavy(stopOrient = false)
        OrientationRenderer.start(ctx, id, scope, displayId = 0, sourceSlot = slot.key)
        log("启动方向壁纸槽位=${slot.key} id=$id scope=$scope")
    }

    private fun startScroll(ctx: Context, slot: FoldSlot, p: List<String>) {
        if (!slot.isHome) {
            log("滚动壁纸仅支持桌面槽位，忽略槽位=${slot.key}")
            return
        }
        val id = p.getOrNull(1).orEmpty()
        if (id.isEmpty()) return
        clearHeavy(stopScroll = false)
        ScrollRenderer.start(ctx, id, sourceSlot = slot.key)
        log("启动滚动壁纸槽位=${slot.key} id=$id")
    }

    private fun startFoldDynamic(
        ctx: Context,
        slot: FoldSlot,
        p: List<String>,
        forceGlobal: Boolean,
        triggerUnlockPlay: Boolean = false,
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
        DynamicRenderer.start(
            ctx, id, scope, displayId = 0, sourceSlot = slot.key,
            triggerUnlockPlay = triggerUnlockPlay,
        )
        log("启动折叠动态槽位=${slot.key} id=$id scope=$scope unlockPlay=$triggerUnlockPlay")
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
        wakePolls()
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
        wakePolls()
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
        wakePolls()
        log(
            "启动 Alive 槽位=${slot.key} key=$id style=$style display=$display scope=$scope" +
                if (forceGlobal) "（锁屏+桌面同卡，全局链）" else "",
        )
    }

    private fun clearHeavy(
        stopDynamic: Boolean = true,
        stopOrient: Boolean = true,
        stopScroll: Boolean = true,
    ) {
        setProp(RasterFlag.PROP_ACTIVE, "0")
        setProp(SpatialFlag.PROP_ACTIVE, "0")
        setProp(AliveFlag.PROP_ACTIVE, "0")
        if (stopDynamic) DynamicRenderer.stop()
        if (stopOrient) OrientationRenderer.stop()
        if (stopScroll) ScrollRenderer.stop()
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
