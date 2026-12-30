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
import android.util.SparseIntArray
import com.frederic22.hyperextreme.data.GlassFlag
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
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

    private fun readDeviceStateId(field: Field?, target: Any, getIdMethod: Method?): Int {
        return runCatching {
            val raw = field?.get(target) ?: return@runCatching -1
            if (raw is Number) {
                raw.toInt()
            } else {
                val m = getIdMethod ?: raw.javaClass.getMethod("getIdentifier").apply { isAccessible = true }
                (m.invoke(raw) as? Int) ?: -1
            }
        }.getOrDefault(-1)
    }

    private fun findOnEventMethod(listenerCls: Class<*>, logicalDisplayCls: Class<*>?): Method? {
        var cur: Class<*>? = listenerCls
        while (cur != null) {
            val hit = cur.declaredMethods.firstOrNull { m ->
                m.name == "onLogicalDisplayEventLocked" &&
                    m.parameterCount == 2 &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    (logicalDisplayCls == null || m.parameterTypes[0].isAssignableFrom(logicalDisplayCls))
            }
            if (hit != null) {
                hit.isAccessible = true
                return hit
            }
            cur = cur.superclass
        }
        return listenerCls.methods.firstOrNull { m ->
            m.name == "onLogicalDisplayEventLocked" &&
                m.parameterCount == 2 &&
                m.parameterTypes[1] == Int::class.javaPrimitiveType
        }?.apply { isAccessible = true }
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
            val getIdMethod = runCatching {
                Class.forName("android.hardware.devicestate.DeviceState", false, loader)
                    .getMethod("getIdentifier")
                    .apply { isAccessible = true }
            }.getOrNull()

            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (!isHotSwapActive()) return chain.proceed()
                    val self = chain.getThisObject() ?: return chain.proceed()
                    val interactive = runCatching { interactiveField?.getBoolean(self) != false }.getOrDefault(true)
                    if (!interactive) return chain.proceed()
                    val cur = readDeviceStateId(stateField, self, getIdMethod)
                    val pending = readDeviceStateId(pendingField, self, getIdMethod)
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
            val updatesField = mapperCls.declaredFields.firstOrNull { it.name == "mLogicalDisplaysToUpdate" }
                ?.apply { isAccessible = true }
            val listenerField = mapperCls.declaredFields.firstOrNull { it.name == "mListener" }
                ?.apply { isAccessible = true }
            val getDisplay1 = mapperCls.declaredMethods.firstOrNull {
                it.name == "getDisplayLocked" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            val getDisplay2 = if (getDisplay1 == null) {
                mapperCls.declaredMethods.firstOrNull {
                    it.name == "getDisplayLocked" &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        it.parameterTypes[1] == Boolean::class.javaPrimitiveType
                }?.apply { isAccessible = true }
            } else {
                null
            }
            val logicalDisplayCls = runCatching {
                Class.forName("com.android.server.display.LogicalDisplay", false, loader)
            }.getOrNull()
            var cachedListenerCls: Class<*>? = null
            var cachedOnEvent: Method? = null

            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val msg = chain.getArg(0) as? Int ?: return chain.proceed()
                    if (msg != EVENT_SWAPPED || !isHotSwapActive() ||
                        SystemClock.uptimeMillis() > hotSwapUntilMs
                    ) {
                        return chain.proceed()
                    }
                    val self = chain.getThisObject() ?: return chain.proceed()
                    val dispatched = runCatching {
                        val updates = updatesField?.get(self) as? SparseIntArray ?: return@runCatching false
                        if (updates.size() < 2 || (updates.get(0, 0) and EVENT_SWAPPED) == 0) {
                            return@runCatching false
                        }
                        val listener = listenerField?.get(self) ?: return@runCatching false
                        val listenerCls = listener.javaClass
                        val onEvent = if (cachedListenerCls === listenerCls && cachedOnEvent != null) {
                            cachedOnEvent!!
                        } else {
                            findOnEventMethod(listenerCls, logicalDisplayCls)?.also {
                                cachedListenerCls = listenerCls
                                cachedOnEvent = it
                            } ?: return@runCatching false
                        }
                        if (getDisplay1 == null && getDisplay2 == null) return@runCatching false

                        // SparseIntArray stores keys strictly ascending, whereas AOSP iterates backwards.
                        val pending = ArrayList<Pair<Int, Any>>(updates.size())
                        for (i in 0 until updates.size()) {
                            val mask = updates.valueAt(i)
                            if ((mask and EVENT_SWAPPED) == 0) continue
                            val id = updates.keyAt(i)
                            val display = if (getDisplay1 != null) {
                                getDisplay1.invoke(self, id)
                            } else {
                                getDisplay2!!.invoke(self, id, true)
                            } ?: return@runCatching false
                            pending.add(id to display)
                        }
                        if (pending.size < 2) return@runCatching false

                        for ((_, display) in pending) {
                            onEvent.invoke(listener, display, EVENT_SWAPPED)
                        }
                        HookRuntime.log(
                            "GLASS_HOTSWAP 主屏优先分发 SWAPPED：${pending.joinToString(",") { it.first.toString() }}",
                        )
                        true
                    }.onFailure {
                        HookRuntime.log("GLASS_HOTSWAP 升序分发异常，回退原生：${it.javaClass.simpleName}: ${it.message}")
                    }.getOrDefault(false)
                    if (dispatched) {
                        hotSwapUntilMs = SystemClock.uptimeMillis() + HOT_SWAP_WINDOW_MS
                        return null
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
