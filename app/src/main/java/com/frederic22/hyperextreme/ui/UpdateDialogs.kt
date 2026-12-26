package com.frederic22.hyperextreme.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.frederic22.hyperextreme.R
import com.frederic22.hyperextreme.data.UpdateChecker
import top.yukonga.miuix.kmp.theme.LocalDismissState

/**
 * 「模块发布页」入口（fork 只有 GitHub Release 一项）。
 *
 * MODIFIED(2026-12-08, 0xav10086)：删除上游夸克/百度网盘两项，链接改指本 fork
 * 仓库 https://github.com/0xav10086/HyperExtreme-Fold/releases。详见 MODIFICATIONS.md。
 */
internal val ReleaseEntries = listOf(
    R.string.releases to UpdateChecker.RELEASE_GITHUB,
)

/**
 * 「发现新版本」弹窗（2026-11-16）。
 *
 * 正文是用户给的原话模板：`v{versionName}({versionCode})已发布，点击“确认”打开模块发布页。`
 *
 * 点「确认」不直接跳转，而是再弹一个「选择平台」（[PlatformDialog]，本 fork 只有 GitHub
 * Release 一项）。
 *
 * 结构照 [FeatureConflictDialog]：`WindowDialog` 的官方 `summary` 位 + `SpaceBetween` 两个按钮。
 */
@Composable
internal fun UpdateFoundDialog(
    show: Boolean,
    versionName: String,
    versionCode: Int,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
) {
    AppGlassDialog(
        title = stringResource(R.string.update_available),
        summary = stringResource(R.string.update_summary, versionName, versionCode),
        show = show,
        onDismissRequest = onDismissRequest,
    ) {
        val dismissState = LocalDismissState.current
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButtonLike(
                    text = stringResource(R.string.cancel),
                    onClick = {
                        onDismissRequest()
                        dismissState?.invoke()
                    },
                )
                Spacer(Modifier.width(20.dp))
                TextButtonLike(
                    text = stringResource(R.string.confirm),
                    primary = true,
                    onClick = {
                        onConfirm()
                        dismissState?.invoke()
                    },
                )
            }
        }
    }
}

/**
 * 「检测更新失败」弹窗（2026-11-16）。
 *
 * 判据是**统一失败**：真没网 / 没给 `INTERNET` 权限 / 连接超时 / 配置格式不对，
 * 全部落到这里（用户 2026-11-16 定：「无论是真没网还是没给权限还是 ping 超时，都弹检测更新失败」）。
 *
 * 只有**手动**检测才弹；自动检测失败静默（否则墙内网络不稳时每次开 App 都吃一个弹窗）。
 *
 * 单按钮「知道了」右对齐 —— 照 [PlatformDialog] 的收尾写法（没有第二个动作）。
 */
@Composable
internal fun UpdateFailedDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
) {
    AppGlassDialog(
        title = stringResource(R.string.update_failed),
        show = show,
        onDismissRequest = onDismissRequest,
    ) {
        val dismissState = LocalDismissState.current
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButtonLike(
                    text = stringResource(R.string.got_it),
                    onClick = {
                        onDismissRequest()
                        dismissState?.invoke()
                    },
                )
            }
        }
    }
}
