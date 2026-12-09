package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 锁屏遮罩替换的「生效屏幕」跨进程属性（2026-12-10, 0xav10086）。
// AOD / SystemUI 进程读不到模块 prefs，所以用 debug.* 属性；
// 值：0 = 内屏+外屏，1 = 仅内屏，2 = 仅外屏。

object MaskScopeFlag {

    const val PROP = "debug.hyperextreme.mask_scope"

    fun push(scope: Int) {
        Thread {
            val r = runCatching {
                RootShell.run("setprop $PROP ${scope.coerceIn(0, 2)}")
            }.getOrNull()
            if (r == null || !r.ok) {
                android.util.Log.w(
                    "HyperExtreme",
                    "MaskScopeFlag: setprop 失败（${r?.output?.take(160) ?: "异常"}）",
                )
            }
        }.start()
    }
}
