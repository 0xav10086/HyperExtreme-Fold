package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// MODIFIED(2026-12-08, 0xav10086): 更新源改为本 fork 仓库
// https://github.com/0xav10086/HyperExtreme-Fold 的 releases/latest；
// 删除上游 Gitee 配置源与夸克/百度网盘入口，检测失败一律返回 Failed（不回落上游）。
// 其余基于上游 HyperExtreme（22Frederic，AGPL-3.0）。详见 MODIFICATIONS.md。

import android.content.Context
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 检查更新（fork：HyperExtreme Fold，2026-12-08 由 0xav10086 修改）。
 *
 * 数据源只有本 fork 的 GitHub `releases/latest`：1 个 GET（不跟随重定向），
 * 只读 302 的 `Location`，从 `/releases/tag/1-1.0.0` 拿 tag 里的 versionCode。
 *
 * ## 为什么不用 `api.github.com`
 *
 * 未认证限流 60 次/小时/IP；`github.com/.../releases/latest` 只返回 302，
 * 读 `Location` 头就够，不消耗 API 额度。
 *
 * ## 版本判据
 *
 * 只看 `versionCode`。解析不到 tag 里的数字时直接判「已是最新」，不做名称比较。
 */
object UpdateChecker {

    private const val TAG = "HXF-UPDATE"

    /** 本 fork 的 releases/latest（网页地址，不是 api.github.com）。 */
    private const val URL_GITHUB_LATEST =
        "https://github.com/0xav10086/HyperExtreme-Fold/releases/latest"

    /** 发布页（"发现新版本"弹窗跳这里）。 */
    const val RELEASE_GITHUB = "https://github.com/0xav10086/HyperExtreme-Fold/releases"

    private const val TIMEOUT_MS = 8000

    /** tag 末尾的 `(123456)`（上游旧格式 `1.0Beta5(1050000)`，兼容读取）。 */
    private val TAG_CODE = Regex("\\((\\d+)\\)\\s*$")

    /** 检查结果。 */
    sealed interface Result {
        /** 有新版。[versionName] 用于展示（GitHub 给 tag 去掉括号那段）。 */
        data class Newer(val versionName: String, val versionCode: Int) : Result

        /** 已是最新。 */
        data object Latest : Result

        /** 检测失败（无网 / 超时 / tag 解析不到）。 */
        data object Failed : Result
    }

    /** 同一时刻只允许一个请求在飞；撞上就返回 [Result.Failed]。 */
    private val inFlight = AtomicBoolean(false)

    /**
     * 本机**实际安装**的 `versionCode`。
     *
     * 用 `PackageManager` 而不是 `BuildConfig`：项目没开 `buildFeatures.buildConfig`，
     * 而且这个值是"装上去的那个包"的真实版本，比编译期常量更贴合"要不要更新"。
     */
    fun localVersionCode(context: Context): Int = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
    }.getOrDefault(0)

    /**
     * 同步检查 —— **必须在 IO 线程调用**（`HttpURLConnection` 会阻塞）。
     *
     * @param localCode 本机 versionCode，见 [localVersionCode]
     * @param fallbackName Tag 中解析不到名称时的兜底文案
     */
    fun check(localCode: Int, fallbackName: String = "新版本"): Result {
        if (!inFlight.compareAndSet(false, true)) {
            Log.i(TAG, "已有一次检查在飞，本次忽略")
            return Result.Failed
        }
        try {
            github(localCode, fallbackName)?.let {
                Log.i(TAG, "GitHub → $it")
                return it
            }
            Log.i(TAG, "没有拿到结果（检查更新失败）")
            return Result.Failed
        } finally {
            inFlight.set(false)
        }
    }

    /**
     * 只读 302 的 `Location`，从 tag 拿版本号。
     *
     * 本 fork 的 Release Tag 规范是 `[version code]-[version name]`（如 `1-1.0.0`）：
     * code = tag 第一段、name = 剩余部分。同时兼容上游旧格式 `1.0Beta5(1050000)`。
     * 解析不到 code ⇒ 判失败（Result.Failed），调用方显示「检查更新失败」。
     */
    private fun github(localCode: Int, fallbackName: String): Result? = runCatching {
        val conn = open(URL_GITHUB_LATEST, followRedirect = false) ?: return@runCatching null
        try {
            val status = conn.responseCode
            if (status !in 300..399) {
                Log.w(TAG, "GitHub latest 没有返回 302（$status）")
                return@runCatching null
            }
            val loc = conn.getHeaderField("Location") ?: return@runCatching null
            val tag = loc.substringAfterLast('/').trim()
            // 本 fork 格式：`<code>-<name>`；旧格式兜底：`name(code)`
            val remote = tag.substringBefore('-').trim().toIntOrNull()
                ?: TAG_CODE.find(tag)?.groupValues?.get(1)?.toIntOrNull()
            if (remote == null) {
                Log.i(TAG, "GitHub tag 里解析不到 code：$tag")
                return@runCatching null
            }
            val name = tag.substringAfter('-', missingDelimiterValue = "")
                .replace(TAG_CODE, "").trim().ifEmpty { fallbackName }
            if (remote > localCode) Result.Newer(name, remote) else Result.Latest
        } finally {
            runCatching { conn.disconnect() }
        }
    }.getOrNull()

    private fun open(url: String, followRedirect: Boolean): HttpURLConnection? = runCatching {
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = followRedirect
            requestMethod = "GET"
            // 有些 CDN 对空 UA 更严格；带上自己的名字，也方便对方识别流量来源
            setRequestProperty("User-Agent", "HyperExtremeFold-UpdateChecker")
            setRequestProperty("Accept", "application/json, text/plain, */*")
        }
    }.getOrNull()
}
