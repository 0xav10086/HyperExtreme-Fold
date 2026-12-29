package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 四槽位效果路由（2026-12-10, 0xav10086；2026-12-15 1.1.6.1 升级事件驱动与跨效果零空档接力）。
// 目标：四个槽位可各配一种效果，但**只有当前可见槽位**真正渲染：
//   内屏/外屏 × 锁屏/桌面 = 四个槽位；折叠、解锁时自动停旧启新。
// 1.1.6.1 优化：
//   1. 事件驱动唤醒：挂载 keyguardGoingAway / notifyKeyguardState / ScrimController / DisplayListener /
//      WallpaperLayerCleanup 提交回调，锁屏↔桌面与折展切屏 0ms 唤醒，不再盲睡 120ms；
//   2. 解锁预挂 + 跨效果「先挂新层、后撤旧层」接力：
//      - 解锁开始（keyguardGoingAway）若桌面槽位使用不同 GL 效果且存在独立桌面 leash，
//        立即在桌面 leash 预挂新层，锁屏层保持到退场动画结束再撤，实现零闪图、零黑帧；
//      - 跨效果切换时保留旧层直到新层 SurfaceFlinger 事务提交（z 序递增），再安全撤下旧层，
//        并带超时兜底与反向切回取消机制，杜绝残留图层。

import android.app.KeyguardManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import com.frederic22.hyperextreme.data.AliveFlag
import com.frederic22.hyperextreme.data.FoldFlag
import com.frederic22.hyperextreme.data.FoldSlot
import com.frederic22.hyperextreme.data.FoldSlotFlag
import com.frederic22.hyperextreme.data.HookWallpaperControl
import com.frederic22.hyperextreme.data.MaskPrefs
import com.frederic22.hyperextreme.data.RasterFlag
import com.frederic22.hyperextreme.data.SpatialFlag

internal object FoldEffectRouter {

    /** 空闲兜底巡检节拍（属性变更 / 2s 健康巡检）；真实锁屏、折叠与挂层事件由通知 0ms 唤醒。 */
    private const val IDLE_TICK_MS = 150L
    /** 接力 / 预挂进行中的短唤醒间隔，用于及时感知退场动画结束与超时兜底。 */
    private const val HANDOFF_TICK_MS = 35L
    /** 跨效果先挂新层后撤旧层的最大等待上限，防素材损坏或 leash 异常导致旧层残留。 */
    private const val HANDOFF_TIMEOUT_MS = 650L
    /** 解锁跨效果接力时，锁屏层最短保留时长（避免锁屏退场刚开始就露出底图）。 */
    private const val UNLOCK_FADE_MIN_HOLD_MS = 120L
    /** 拿不到 mMiKeyguardFadingAway 时的锁屏退场兜底等待时长。 */
    private const val UNLOCK_FADE_FALLBACK_MS = 360L
    /** 视差 View 替换 GL 效果时给 Android View 首帧的短缓冲。 */
    private const val PARALLAX_HANDOFF_MS = 60L
    /** keyguardGoingAway 预挂后若超时仍未真正解锁（异常取消），回收预挂桌面层。 */
    private const val PREMOUNT_EXPIRE_MS = 1500L
    /** notifyKeyguardState(showing) 事件优先窗口：避免 SystemUI 内事件早于 WMS Binder 同步。 */
    private const val EVENT_LOCK_GRACE_MS = 400L

    private enum class EffectKind(val layerLabel: String?) {
        NONE(null),
        PARALLAX(null),
        RASTER("RASTER"),
        SPATIAL("SPATIAL"),
        ALIVE("ALIVE"),
        DYNAMIC("DYN"),
        ORIENT("ORIENT"),
        SCROLL("SCROLL"),
    }

    private data class PendingRetire(
        val oldKind: EffectKind,
        val oldSpec: String,
        val waitForLabel: String?,
        val afterSeq: Long,
        val startedAt: Long,
        val minHoldUntil: Long,
        val fallbackUntil: Long,
        val deadlineAt: Long,
        val waitForFadeEnd: Boolean,
    )

    private val routerLock = java.lang.Object()
    @Volatile private var dirty = false
    @Volatile private var started = false

    @Volatile private var goingAwayPending = false
    @Volatile private var goingAwayAt = 0L
    @Volatile private var eventLocked: Boolean? = null
    @Volatile private var eventLockedAt = 0L
    @Volatile private var lastScrimUnlocked: Boolean? = null
    @Volatile private var displayListenerRegistered = false

    private fun log(msg: String) = HookRuntime.log("FOLD-ROUTER $msg")

    private fun wakeRouter() {
        dirty = true
        synchronized(routerLock) { routerLock.notifyAll() }
    }

    /** `KeyguardViewMediatorInjector#keyguardGoingAway` 入口（解锁动画最起点，0ms 唤醒）。 */
    fun onKeyguardGoingAway() {
        goingAwayAt = SystemClock.elapsedRealtime()
        goingAwayPending = true
        wakeRouter()
    }

    /** `KeyguardStateControllerImpl#notifyKeyguardState(showing)` 真跳变（0ms 唤醒）。 */
    fun onKeyguardStateChanged(showing: Boolean) {
        eventLocked = showing
        eventLockedAt = SystemClock.elapsedRealtime()
        goingAwayPending = false
        wakeRouter()
    }

    /** `ScrimController#updateScrims` 状态切换（辅助唤醒，覆盖 AOD/锁屏/桌面边界）。 */
    fun onScrimChanged(state: String) {
        val unlocked = state == "UNLOCKED" || state == "UNLOCKED_SHADE"
        if (unlocked == lastScrimUnlocked) return
        lastScrimUnlocked = unlocked
        if (unlocked) goingAwayPending = false
        wakeRouter()
    }

    private fun onLayerMounted(@Suppress("UNUSED_PARAMETER") label: String, @Suppress("UNUSED_PARAMETER") seq: Long) {
        wakeRouter()
    }

    private fun ensureDisplayListener(ctx: Context) {
        if (displayListenerRegistered) return
        displayListenerRegistered = true
        runCatching {
            val dm = ctx.getSystemService(DisplayManager::class.java) ?: return
            dm.registerDisplayListener(
                object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) = Unit
                    override fun onDisplayRemoved(displayId: Int) = Unit
                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) wakeRouter()
                    }
                },
                Handler(Looper.getMainLooper()),
            )
            log("已注册 DisplayListener（折展/旋转 0ms 唤醒）")
        }.onFailure {
            displayListenerRegistered = false
            log("注册 DisplayListener 失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    fun start() {
        if (started) return
        started = true
        WallpaperLayerCleanup.setOnMountedListener { label, seq -> onLayerMounted(label, seq) }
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
            var prePlayedUnlockAt = 0L

            var preMountedSlot: String? = null
            var preMountedSpec: String? = null
            var preMountedKind: EffectKind = EffectKind.NONE
            var preMountBaseSeq = 0L
            var preMountedAt = 0L
            var pendingRetire: PendingRetire? = null

            fun clearPreMount(ctx: Context, stopLayer: Boolean) {
                val k = preMountedKind
                preMountedSlot = null
                preMountedSpec = null
                preMountedKind = EffectKind.NONE
                preMountBaseSeq = 0L
                preMountedAt = 0L
                if (stopLayer && k != EffectKind.NONE) {
                    stopKind(ctx, k, bumpStop = false)
                }
            }

            fun flushPendingRetire(ctx: Context, reason: String) {
                val pr = pendingRetire ?: return
                pendingRetire = null
                stopKind(ctx, pr.oldKind, bumpStop = false)
                log("$reason → 立即撤下旧层 ${pr.oldKind.name}")
            }

            fun pollPendingRetire(ctx: Context, now: Long) {
                val pr = pendingRetire ?: return
                val mounted = pr.waitForLabel == null ||
                    WallpaperLayerCleanup.mountSeqOf(pr.waitForLabel) > pr.afterSeq
                val fadeDone = if (!pr.waitForFadeEnd) {
                    now >= pr.minHoldUntil
                } else {
                    when (SpatialUnlockFade.isFadingAway()) {
                        false -> now >= pr.minHoldUntil
                        true -> false
                        null -> now >= pr.fallbackUntil
                    }
                }
                val timedOut = now >= pr.deadlineAt
                if ((mounted && fadeDone) || timedOut) {
                    pendingRetire = null
                    stopKind(ctx, pr.oldKind, bumpStop = false)
                    val cost = (now - pr.startedAt).coerceAtLeast(0L)
                    if (timedOut && (!mounted || !fadeDone)) {
                        log("接力超时兜底（${cost}ms，mounted=$mounted fadeDone=$fadeDone）→ 撤下旧层 ${pr.oldKind.name}")
                    } else {
                        val tag = pr.waitForLabel ?: "PARALLAX"
                        log("接力完成：新层 $tag 已上屏提交 → 撤下旧层 ${pr.oldKind.name}（耗时 ${cost}ms）")
                    }
                }
            }

            while (true) {
                try {
                    val waitMs = if (pendingRetire != null || preMountedSlot != null) {
                        HANDOFF_TICK_MS
                    } else {
                        IDLE_TICK_MS
                    }
                    synchronized(routerLock) {
                        if (!dirty) runCatching { routerLock.wait(waitMs) }
                        dirty = false
                    }
                    val ctx = HookRuntime.appContext() ?: continue
                    ensureDisplayListener(ctx)
                    val now = SystemClock.elapsedRealtime()
                    pollPendingRetire(ctx, now)

                    val wpPid = HookRuntime.systemProperty(WallpaperProcWatch.PROP_PID)
                        .trim().toIntOrNull() ?: 0
                    val foldActive = HookRuntime.systemProperty(FoldFlag.PROP_ACTIVE).trim() == "1"
                    val multi = HookRuntime.systemProperty(FoldFlag.PROP_MULTI).trim() == "1"
                    if (!foldActive || !multi) {
                        if (wpPid != 0) lastWpPid = wpPid
                        if (lastSlot != null || pendingRetire != null || preMountedSlot != null) {
                            // foldActive 仍开但 multi 暂时为 0：这是「应用壁纸」的过渡态，
                            // 只强制关闭当前链，不能让普通视差回落到全局背景。
                            pendingRetire = null
                            clearPreMount(ctx, stopLayer = false)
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
                    var wpRestarted = false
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
                            wpRestarted = true
                        } else {
                            lastWpPid = wpPid
                        }
                    }

                    if (!forceRestart && lastSlot == slot.key && lastScreenSize.isNotEmpty() && curScreenSize != lastScreenSize) {
                        // 内屏竖/横屏切换（1916×2160 ↔ 2160×1916）：
                        // 光栅/方向/滚动走渲染器内部无闪烁原地重建，其它效果链按新尺寸重挂。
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

                    // 解锁前预挂：keyguardGoingAway 触发时仍在锁屏槽位，提前在独立桌面 leash 挂起桌面效果
                    // （或提前触发同链折叠动态的从头播放），彻底消除解锁瞬间露底图。
                    if (!forceRestart && slot.key == lastSlot && spec == lastSpec) {
                        if (preMountedSlot != null && slot.isLock && (now - preMountedAt) >= PREMOUNT_EXPIRE_MS) {
                            log("预挂桌面效果超时未解锁（${now - preMountedAt}ms）→ 回收 ${preMountedKind.name}")
                            clearPreMount(ctx, stopLayer = true)
                        }
                        if (goingAwayPending && slot.isLock) {
                            goingAwayPending = false
                            if (now - goingAwayAt <= 600L) {
                                val homeSlot = sibling(slot)
                                val homeSpec = HookRuntime.systemProperty(FoldSlotFlag.specProp(homeSlot))
                                    .trim().ifEmpty { "none" }
                                val curKind = effectKind(spec)
                                val homeKind = effectKind(homeSpec)
                                val sameDyn = slot == FoldSlot.INNER_LOCK &&
                                    lastDynamicGlobal &&
                                    dynamicIdentity(spec) != null &&
                                    dynamicIdentity(spec) == dynamicIdentity(homeSpec) &&
                                    DynamicRenderer.isHealthy(MaskPrefs.SPATIAL_SCOPE_GLOBAL)
                                if (sameDyn) {
                                    prePlayedUnlockAt = now
                                    DynamicRenderer.onUnlockedFromLock()
                                    log("keyguardGoingAway → 全局折叠动态链提前触发从头播放")
                                } else if (
                                    homeKind != EffectKind.NONE &&
                                    homeKind != EffectKind.PARALLAX &&
                                    homeKind != curKind &&
                                    preMountedSlot != homeSlot.key &&
                                    WallpaperLeash.getLeash(false) != null
                                ) {
                                    if (pendingRetire != null &&
                                        pendingRetire!!.oldKind != curKind &&
                                        pendingRetire!!.oldKind != homeKind
                                    ) {
                                        flushPendingRetire(ctx, "预挂前清理旧接力")
                                    }
                                    clearPreMount(ctx, stopLayer = true)
                                    val baseSeq = homeKind.layerLabel?.let { WallpaperLayerCleanup.mountSeqOf(it) } ?: 0L
                                    val trigUnlock = slot == FoldSlot.INNER_LOCK && homeKind == EffectKind.DYNAMIC
                                    startKind(
                                        ctx = ctx,
                                        slot = homeSlot,
                                        spec = homeSpec,
                                        forceGlobalAlive = false,
                                        forceGlobalDynamic = false,
                                        forceGlobalOrient = false,
                                        triggerUnlockPlay = trigUnlock,
                                    )
                                    preMountedSlot = homeSlot.key
                                    preMountedSpec = homeSpec
                                    preMountedKind = homeKind
                                    preMountBaseSeq = baseSeq
                                    preMountedAt = now
                                    log(
                                        "keyguardGoingAway → 预挂桌面效果 ${homeSlot.key} (${homeKind.name})，" +
                                            "锁屏层 ${curKind.name} 保持待命",
                                    )
                                }
                            }
                        }

                        // 周期健康巡检：兜底「缺失挂载点 / 动态渲染器停跑 / leash 换代」
                        if (now - lastHealthCheckAt >= 2000L) {
                            lastHealthCheckAt = now
                            val unhealthy = !isSlotHealthy(
                                slot = slot,
                                spec = spec,
                                lastAliveGlobal = lastAliveGlobal,
                                lastDynamicGlobal = lastDynamicGlobal,
                                lastOrientGlobal = lastOrientGlobal,
                            )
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
                        clearPreMount(ctx, stopLayer = true)
                        val wantDepth = aliveDepth(spec)
                        setProp(AliveFlag.PROP_DEPTH, if (wantDepth) "1" else "0")
                        if (!wantDepth) runCatching { AliveOverlay.onDisabled() }
                        runCatching { SpatialForegroundHider.refresh() }
                        log("复用全局 Alive 链（${slot.key} ↔ ${sibling.key}，depth=${if (wantDepth) 1 else 0}，不重启渲染器）")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastDynamicGlobal = false
                        lastOrientGlobal = false
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }
                    if (reuseDynamic) {
                        clearPreMount(ctx, stopLayer = true)
                        log("复用全局折叠动态链（${slot.key} ↔ ${sibling.key}，不重启渲染器）")
                        if (unlockedFromInnerLock && (now - prePlayedUnlockAt) > 800L) {
                            DynamicRenderer.onUnlockedFromLock()
                        }
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = false
                        lastOrientGlobal = false
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }
                    if (reuseOrient) {
                        clearPreMount(ctx, stopLayer = true)
                        log("复用全局方向壁纸链（${slot.key} ↔ ${sibling.key}，不重启渲染器）")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = false
                        lastDynamicGlobal = false
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }

                    val oldKind = effectKind(lastSpec)
                    val newKind = effectKind(spec)

                    // 路径 A：命中 keyguardGoingAway 预挂好的桌面效果 —— 直接接管，零重建！
                    if (!forceRestart &&
                        preMountedSlot == slot.key &&
                        preMountedSpec == spec &&
                        preMountedKind == newKind &&
                        newKind != EffectKind.NONE
                    ) {
                        val adoptedBaseSeq = preMountBaseSeq
                        clearPreMount(ctx, stopLayer = false)
                        if (pendingRetire != null &&
                            pendingRetire!!.oldKind != oldKind &&
                            pendingRetire!!.oldKind != newKind
                        ) {
                            flushPendingRetire(ctx, "命中预挂前清理旧接力")
                        }
                        if (oldKind != EffectKind.NONE && oldKind != newKind) {
                            pendingRetire = PendingRetire(
                                oldKind = oldKind,
                                oldSpec = lastSpec.orEmpty(),
                                waitForLabel = newKind.layerLabel,
                                afterSeq = adoptedBaseSeq,
                                startedAt = now,
                                minHoldUntil = now + UNLOCK_FADE_MIN_HOLD_MS,
                                fallbackUntil = now + UNLOCK_FADE_FALLBACK_MS,
                                deadlineAt = now + HANDOFF_TIMEOUT_MS,
                                waitForFadeEnd = true,
                            )
                        }
                        log("解锁命中预挂桌面效果 ${slot.key} (${newKind.name})，旧锁屏层 ${oldKind.name} 待退场后撤除")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = false
                        lastDynamicGlobal = false
                        lastOrientGlobal = false
                        lastHealthCheckAt = now
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }

                    // 走到这里若还有未命中的预挂层，先回收避免泄漏。
                    if (preMountedSlot != null) {
                        clearPreMount(ctx, stopLayer = preMountedKind != oldKind)
                    }

                    // 路径 B：快速反向切回尚未撤下的旧层（例如解锁后 100ms 内立刻再锁屏），直接取消撤层！
                    val pr = pendingRetire
                    if (!forceRestart &&
                        pr != null &&
                        pr.oldKind == newKind &&
                        pr.oldSpec == spec &&
                        newKind != EffectKind.NONE &&
                        isSlotHealthy(
                            slot = slot,
                            spec = spec,
                            lastAliveGlobal = sameAlivePair,
                            lastDynamicGlobal = sameDynamicPair,
                            lastOrientGlobal = sameOrientPair,
                        )
                    ) {
                        pendingRetire = null
                        if (oldKind != EffectKind.NONE && oldKind != newKind) {
                            stopKind(ctx, oldKind, bumpStop = false)
                        }
                        log("快速切回未撤旧层 ${newKind.name}（取消撤层，零重建），已撤下 ${oldKind.name}")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = sameAlivePair
                        lastDynamicGlobal = sameDynamicPair
                        lastOrientGlobal = sameOrientPair
                        lastHealthCheckAt = now
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }

                    // 路径 C：跨效果「先挂新层、后撤旧层」零空档接力（两条链对象独立，递增 z 序覆盖）
                    val allowHandoff = !wpRestarted &&
                        oldKind != EffectKind.NONE &&
                        newKind != EffectKind.NONE &&
                        oldKind != newKind
                    if (allowHandoff) {
                        if (pendingRetire != null &&
                            pendingRetire!!.oldKind != oldKind &&
                            pendingRetire!!.oldKind != newKind
                        ) {
                            flushPendingRetire(ctx, "连续切链先清理上轮旧层")
                        }
                        pendingRetire = null
                        val baseSeq = newKind.layerLabel?.let { WallpaperLayerCleanup.mountSeqOf(it) } ?: 0L
                        startKind(
                            ctx = ctx,
                            slot = slot,
                            spec = spec,
                            forceGlobalAlive = sameAlivePair,
                            forceGlobalDynamic = sameDynamicPair,
                            forceGlobalOrient = sameOrientPair,
                            triggerUnlockPlay = unlockedFromInnerLock,
                        )
                        val isUnlockSeparateLeash = !forceRestart &&
                            lastSlot?.endsWith("_lock") == true &&
                            slot.isHome &&
                            WallpaperLeash.getLeash(false) != null
                        pendingRetire = if (newKind.layerLabel != null) {
                            PendingRetire(
                                oldKind = oldKind,
                                oldSpec = lastSpec.orEmpty(),
                                waitForLabel = newKind.layerLabel,
                                afterSeq = baseSeq,
                                startedAt = now,
                                minHoldUntil = if (isUnlockSeparateLeash) now + UNLOCK_FADE_MIN_HOLD_MS else now,
                                fallbackUntil = if (isUnlockSeparateLeash) now + UNLOCK_FADE_FALLBACK_MS else now,
                                deadlineAt = now + HANDOFF_TIMEOUT_MS,
                                waitForFadeEnd = isUnlockSeparateLeash,
                            )
                        } else {
                            // 切到视差 View：给 View 首帧渲染留短缓冲后再撤 GL 旧层
                            PendingRetire(
                                oldKind = oldKind,
                                oldSpec = lastSpec.orEmpty(),
                                waitForLabel = null,
                                afterSeq = 0L,
                                startedAt = now,
                                minHoldUntil = now + PARALLAX_HANDOFF_MS,
                                fallbackUntil = now + PARALLAX_HANDOFF_MS,
                                deadlineAt = now + PARALLAX_HANDOFF_MS,
                                waitForFadeEnd = false,
                            )
                        }
                        log(
                            "跨效果接力：先挂 ${newKind.name}（baseSeq=$baseSeq），待上屏提交后再撤 ${oldKind.name}" +
                                if (isUnlockSeparateLeash) "（锁屏退场同步）" else "",
                        )
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = sameAlivePair
                        lastDynamicGlobal = sameDynamicPair
                        lastOrientGlobal = sameOrientPair
                        lastHealthCheckAt = now
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }

                    // 路径 D0：锁屏特效解锁到静态桌面（独立桌面 leash）—— 锁屏层延后到退场动画结束再撤，避免解锁中途闪出锁屏底图
                    val unlockToStaticSeparate = !forceRestart &&
                        oldKind != EffectKind.NONE &&
                        newKind == EffectKind.NONE &&
                        lastSlot?.endsWith("_lock") == true &&
                        slot.isHome &&
                        WallpaperLeash.getLeash(false) != null
                    if (unlockToStaticSeparate) {
                        if (pendingRetire != null && pendingRetire!!.oldKind != oldKind) {
                            flushPendingRetire(ctx, "解锁至静态桌面清理旧接力")
                        }
                        pendingRetire = PendingRetire(
                            oldKind = oldKind,
                            oldSpec = lastSpec.orEmpty(),
                            waitForLabel = null,
                            afterSeq = 0L,
                            startedAt = now,
                            minHoldUntil = now + UNLOCK_FADE_MIN_HOLD_MS,
                            fallbackUntil = now + UNLOCK_FADE_FALLBACK_MS,
                            deadlineAt = now + HANDOFF_TIMEOUT_MS,
                            waitForFadeEnd = true,
                        )
                        log("解锁至静态桌面 ${slot.key}：保留锁屏层 ${oldKind.name} 至退场动画结束再撤")
                        lastSlot = slot.key
                        lastSpec = spec
                        lastScreenSize = curScreenSize
                        lastAliveGlobal = false
                        lastDynamicGlobal = false
                        lastOrientGlobal = false
                        lastHealthCheckAt = now
                        if (gen.isNotEmpty()) setProp(FoldFlag.PROP_APPLIED_GEN, gen)
                        continue
                    }

                    // 路径 D：同效果换预设 / 切至静态无效果 / 壁纸进程重启
                    flushPendingRetire(ctx, "常规切换清理")
                    val inPlaceHeavySwap = !forceRestart &&
                        newKind == oldKind &&
                        (newKind == EffectKind.RASTER || newKind == EffectKind.SPATIAL || newKind == EffectKind.ALIVE)
                    if (!inPlaceHeavySwap) {
                        stopAll(ctx, release = false, bumpStops = forceRestart)
                    }
                    startKind(
                        ctx = ctx,
                        slot = slot,
                        spec = spec,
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
        log("已启动（事件驱动唤醒 + 跨效果先挂后撤接力）")
    }

    private fun effectKind(spec: String?): EffectKind {
        val s = spec?.trim().orEmpty()
        return when (s.substringBefore('|')) {
            "parallax" -> EffectKind.PARALLAX
            "raster" -> EffectKind.RASTER
            "spatial" -> EffectKind.SPATIAL
            "alive" -> EffectKind.ALIVE
            "fold" -> EffectKind.DYNAMIC
            "orient" -> EffectKind.ORIENT
            "scroll" -> EffectKind.SCROLL
            else -> EffectKind.NONE
        }
    }

    private fun isSlotHealthy(
        slot: FoldSlot,
        spec: String,
        lastAliveGlobal: Boolean,
        lastDynamicGlobal: Boolean,
        lastOrientGlobal: Boolean,
    ): Boolean = when {
        spec.startsWith("fold|") -> {
            val expected = when {
                lastDynamicGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
                slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
                else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
            }
            DynamicRenderer.isHealthy(expected)
        }
        spec.startsWith("orient|") -> {
            val expected = when {
                lastOrientGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
                slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
                else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
            }
            OrientationRenderer.isHealthy(expected)
        }
        spec.startsWith("scroll|") -> ScrollRenderer.isHealthy()
        spec.startsWith("alive|") -> {
            val expected = when {
                lastAliveGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
                slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
                else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
            }
            !AliveRenderer.isRunning() || AliveRenderer.isHealthy(expected)
        }
        else -> true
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

    /** 当前可见槽位：display 0 宽度判内外屏；优先采用 400ms 内的 notifyKeyguardState 真跳变。 */
    private fun activeSlot(ctx: Context): FoldSlot? {
        val inner = HookRuntime.isInnerDisplay()
        val km = ctx.getSystemService(KeyguardManager::class.java)
        val kmLocked = km?.isKeyguardLocked == true
        val now = SystemClock.elapsedRealtime()
        val ev = eventLocked
        val locked = if (ev != null && (now - eventLockedAt) < EVENT_LOCK_GRACE_MS) {
            if (kmLocked == ev) eventLocked = null
            ev
        } else {
            kmLocked
        }
        return FoldSlot.fromKey("${if (inner) "inner" else "outer"}_${if (locked) "lock" else "home"}")
    }

    private fun stopKind(ctx: Context, kind: EffectKind, bumpStop: Boolean) {
        when (kind) {
            EffectKind.NONE -> Unit
            EffectKind.PARALLAX -> runCatching { ParallaxBg.onFoldRouterForceOff(ctx) }
            EffectKind.RASTER -> {
                setProp(RasterFlag.PROP_ACTIVE, "0")
                if (bumpStop) {
                    setProp(HookWallpaperControl.Chain.RASTER.stopProperty, "fold-${SystemClock.elapsedRealtimeNanos()}")
                }
                wakePolls()
            }
            EffectKind.SPATIAL -> {
                setProp(SpatialFlag.PROP_ACTIVE, "0")
                if (bumpStop) {
                    setProp(HookWallpaperControl.Chain.SPATIAL.stopProperty, "fold-${SystemClock.elapsedRealtimeNanos()}")
                }
                wakePolls()
            }
            EffectKind.ALIVE -> {
                setProp(AliveFlag.PROP_ACTIVE, "0")
                runCatching { AliveOverlay.onDisabled() }
                runCatching { SpatialForegroundHider.onWallpaperStopped() }
                if (bumpStop) {
                    setProp(HookWallpaperControl.Chain.ALIVE.stopProperty, "fold-${SystemClock.elapsedRealtimeNanos()}")
                }
                wakePolls()
            }
            EffectKind.DYNAMIC -> DynamicRenderer.stop()
            EffectKind.ORIENT -> OrientationRenderer.stop()
            EffectKind.SCROLL -> ScrollRenderer.stop()
        }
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

    private fun startKind(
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
        // 严格按当前可见槽位的景深开关写入 PROP_DEPTH，避免外屏桌面(depth=0)继承锁屏(depth=1)。
        val depth = p.getOrNull(4) == "1"
        val display = if (slot.isInner) 0 else 1
        // 同一张卡同时用于锁屏+桌面时挂全局两层；否则按槽位挂锁屏或桌面。
        val scope = when {
            forceGlobal -> MaskPrefs.SPATIAL_SCOPE_GLOBAL
            slot.isLock -> MaskPrefs.SPATIAL_SCOPE_LOCK
            else -> MaskPrefs.SPATIAL_SCOPE_DESKTOP
        }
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
