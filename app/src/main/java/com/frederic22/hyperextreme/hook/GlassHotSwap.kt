package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// Experimental power-on hot-swap hooks for dual-screen fold transitions (states 5/6)
// adapted for HyperOS 3 / Xiaomi MIX Fold 3 (babylon) on libxposed API 102.
//
// IMPORTANT:
// - `installSystemServer` MUST only be called from `HookEntry.onSystemServerStarting`
//   (libxposed API 102 does NOT fire `onPackageReady` for `system_server`).
// - `installSystemUi` suppresses native pure-black CoverLeash while hot-swap is active.

import android.os.SystemClock
import android.util.SparseArray
import android.util.SparseIntArray
import com.frederic22.hyperextreme.data.GlassFlag
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

internal object GlassHotSwap {

    private const val HOT_SWAP_WINDOW_MS = 1200L
    private const val EVENT_SWAPPED = 8

    private val systemServerInstalled = AtomicBoolean(false)
    private val systemUiInstalled = AtomicBoolean(false)

    @Volatile
    private var hotSwapUntilMs = 0L

    private fun isHotSwapActive(): Boolean {
        return HookRuntime.systemProperty(GlassFlag.PROP_ACTIVE) == "1" &&
            HookRuntime.systemProperty(GlassFlag.PROP_DUAL_SCREEN) == "1" &&
            HookRuntime.systemProperty(GlassFlag.PROP_HOT_SWAP) == "1"
    }

    private fun isDualTransition(fromState: Int, toState: Int): Boolean {
        val valid = (fromState in setOf(0, 2, 3, 5, 6)) && (toState in setOf(0, 2, 3, 5, 6))
        if (!valid) return false
        return fromState == 5 || fromState == 6 || toState == 5 || toState == 6
    }

    /**
     * Installs display-transition hot-swap hooks inside `system_server`.
     * Must be invoked exclusively from `HookEntry.onSystemServerStarting`.
     */
    fun installSystemServer(module: XposedModule, loader: ClassLoader) {
        if (!systemServerInstalled.compareAndSet(false, true)) return
        var installed = 0

        // 1. LogicalDisplayMapper#areAllTransitioningDisplaysOffLocked()
        runCatching {
            val mapperCls = Class.forName("com.android.server.display.LogicalDisplayMapper", false, loader)
            val method = mapperCls.declaredMethods.firstOrNull {
                it.name == "areAllTransitioningDisplaysOffLocked" && it.parameterCount == 0
            } ?: throw NoSuchMethodException("areAllTransitioningDisplaysOffLocked")
            method.isAccessible = true
            val stateField = mapperCls.declaredFields.firstOrNull { it.name == "mDeviceState" }
                ?.apply { isAccessible = true }
            val pendingField = mapperCls.declaredFields.firstOrNull { it.name == "mPendingDeviceState" }
                ?.apply { isAccessible = true }
            val interactiveField = mapperCls.declaredFields.firstOrNull { it.name == "mInteractive" }
                ?.apply { isAccessible = true }

            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (!isHotSwapActive()) return chain.proceed()
                    val self = chain.getThisObject() ?: return chain.proceed()
                    val interactive = runCatching { interactiveField?.getBoolean(self) != false }.getOrDefault(true)
                    if (!interactive) return chain.proceed()
                    val cur = runCatching { stateField?.getInt(self) ?: -1 }.getOrDefault(-1)
                    val pending = runCatching { pendingField?.getInt(self) ?: -1 }.getOrDefault(-1)
                    if (isDualTransition(cur, pending)) {
                        hotSwapUntilMs = SystemClock.uptimeMillis() + HOT_SWAP_WINDOW_MS
                        HookRuntime.log("GLASS_HOTSWAP skip STATE_OFF wait ($cur -> $pending)")
                        return true
                    }
                    return chain.proceed()
                }
            })
            installed++
        }.onFailure {
            HookRuntime.log("GLASS_HOTSWAP 挂 areAllTransitioningDisplaysOffLocked 失败：${it.javaClass.simpleName}: ${it.message}")
        }

        // 2. DisplayManagerServiceImpl#isNeedDelaySetDisplayLayerStack(boolean)
        runCatching {
            val implCls = Class.forName("com.android.server.display.DisplayManagerServiceImpl", false, loader)
            val method = implCls.declaredMethods.firstOrNull {
                it.name == "isNeedDelaySetDisplayLayerStack" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            } ?: throw NoSuchMethodException("isNeedDelaySetDisplayLayerStack(boolean)")
            method.isAccessible = true

            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (isHotSwapActive() && SystemClock.uptimeMillis() <= hotSwapUntilMs) {
                        val isBlank = chain.getArg(0) as? Boolean ?: false
                        if (!isBlank) {
                            return true
                        }
                    }
                    return chain.proceed()
                }
            })
            installed++
        }.onFailure {
            HookRuntime.log("GLASS_HOTSWAP 挂 isNeedDelaySetDisplayLayerStack 失败：${it.javaClass.simpleName}: ${it.message}")
        }

        // 3. LogicalDisplayMapper#sendUpdatesForDisplaysLocked(int) — EVENT_SWAPPED (8)
        runCatching {
            val mapperCls = Class.forName("com.android.server.display.LogicalDisplayMapper", false, loader)
            val method = mapperCls.declaredMethods.firstOrNull {
                it.name == "sendUpdatesForDisplaysLocked" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: throw NoSuchMethodException("sendUpdatesForDisplaysLocked(int)")
            method.isAccessible = true
            val repoField = mapperCls.declaredFields.firstOrNull { it.name == "mDisplayDeviceRepo" }
                ?.apply { isAccessible = true }
            val sendUpdateMethod = mapperCls.declaredFields.firstOrNull { it.name == "mLogicalDisplaysToUpdate" }
                ?.apply { isAccessible = true }

            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val msg = chain.getArg(0) as? Int ?: return chain.proceed()
                    if (msg != EVENT_SWAPPED || !isHotSwapActive()) return chain.proceed()
                    val self = chain.getThisObject() ?: return chain.proceed()
                    val handled = runCatching {
                        val updates = sendUpdateMethod?.get(self) ?: return@runCatching false
                        val repo = repoField?.get(self)
                        if (updates is SparseIntArray && updates.size() > 1) {
                            // Ensure displayId 0 is dispatched first (ascending order)
                            val ids = IntArray(updates.size()) { updates.keyAt(it) }
                            val vals = IntArray(updates.size()) { updates.valueAt(it) }
                            val order = ids.indices.sortedBy { ids[it] }
                            if (order != ids.indices.toList()) {
                                val temp = updates.clone()
                                temp.clear()
                                for (idx in order) temp.append(ids[idx], vals[idx])
                                sendUpdateMethod.set(self, temp)
                            }
                            if (repo != null) {
                                HookRuntime.log("GLASS_HOTSWAP EVENT_SWAPPED ordered ascending (${ids.sorted()})")
                            }
                            true
                        } else if (updates is SparseArray<*> && updates.size() > 1) {
                            val keys = IntArray(updates.size()) { updates.keyAt(it) }
                            HookRuntime.log("GLASS_HOTSWAP EVENT_SWAPPED sparse keys=${keys.sorted()}")
                            true
                        } else {
                            false
                        }
                    }.getOrDefault(false)
                    if (handled) {
                        hotSwapUntilMs = SystemClock.uptimeMillis() + HOT_SWAP_WINDOW_MS
                    }
                    return chain.proceed()
                }
            })
            installed++
        }.onFailure {
            HookRuntime.log("GLASS_HOTSWAP 挂 sendUpdatesForDisplaysLocked 失败：${it.javaClass.simpleName}: ${it.message}")
        }

        HookRuntime.log("GLASS_HOTSWAP system_server 安装完成（$installed/3 hooks）")
    }

    /**
     * Installs SystemUI-side CoverLeash suppression hooks on `DefaultTransitionImpl`.
     */
    fun installSystemUi(module: XposedModule, loader: ClassLoader) {
        if (!systemUiInstalled.compareAndSet(false, true)) return
        val candidates = listOf(
            "com.android.wm.shell.transition.DefaultTransitionImpl",
            "com.android.wm.shell.miuifreeform.DefaultTransitionImpl",
            "com.android.systemui.wm.DefaultTransitionImpl",
        )
        val cls = candidates.firstNotNullOfOrNull { name ->
            runCatching { Class.forName(name, false, loader) }.getOrNull()
        }
        if (cls == null) {
            HookRuntime.log("GLASS_HOTSWAP SystemUI 未找到 DefaultTransitionImpl，跳过 CoverLeash 屏蔽")
            return
        }
        val targets = setOf("handleFoldChanged", "preShowCoverLeash", "showCoverLeashIfNeeded")
        var count = 0
        for (method in cls.declaredMethods) {
            if (method.name !in targets || Modifier.isAbstract(method.modifiers)) continue
            runCatching {
                method.isAccessible = true
                val defaultRet: Any? = when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    else -> null
                }
                val mName = method.name
                module.hook(method).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        if (isHotSwapActive()) {
                            HookRuntime.log("GLASS_HOTSWAP 屏蔽原生 CoverLeash：$mName")
                            return defaultRet
                        }
                        return chain.proceed()
                    }
                })
                count++
            }.onFailure {
                HookRuntime.log("GLASS_HOTSWAP 挂 ${method.name} 失败：${it.javaClass.simpleName}: ${it.message}")
            }
        }
        HookRuntime.log("GLASS_HOTSWAP SystemUI 安装完成（${cls.name}，$count hooks）")
    }
}
