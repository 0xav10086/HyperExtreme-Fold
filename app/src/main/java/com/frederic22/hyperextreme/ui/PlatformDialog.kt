package com.frederic22.hyperextreme.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.frederic22.hyperextreme.R
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 项目仓库（本 fork：README / Issue / Release 都在这儿）。
 *
 * MODIFIED(2026-12-08, 0xav10086)：开发者卡指向本 fork 仓库
 * https://github.com/0xav10086/HyperExtreme-Fold；删除上游作者的 B 站 / 酷安入口
 * （上游信息保留在关于页的「上游：HyperExtreme / 22Frederic」credit 卡片）。详见 MODIFICATIONS.md。
 */
internal const val DeveloperGithubUrl = "https://github.com/0xav10086/HyperExtreme-Fold"

/**
 * 可选平台列表（fork 只有 GitHub 一项）。
 */
private val PlatformEntries = listOf(
    R.string.github to DeveloperGithubUrl,
)

/**
 * 「选择平台」弹窗（2026-10-31）—— 关于页开发者卡点一下弹它，**不再直接跳酷安**。
 *
 * 三个平台**直接可点**（用户原话），所以没有确认按钮，只在底部留一个「取消」。
 * 行的排版照 [RestartDialog]：整行可点、12dp 圆角、12dp 内边距、`textStyles.main`
 * （与 `WindowDialog` 标题同号）。
 *
 * 点某一项 = 关弹窗 + 打开链接，顺序与 [RestartDialog] 的确认一致：
 * 先 `onDismissRequest` 再 `dismissState.invoke()`，让退出动画正常播。
 *
 * 2026-11-16：[title] / [entries] 提成参数（**都有默认值**，现有调用一个字不用改）——
 * 「发现新版本 → 确认」也用它，条目换成 [ReleaseEntries]（本 fork 只有 GitHub Release）。
 */
@Composable
internal fun PlatformDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
    onPick: (String) -> Unit,
    title: String = stringResource(R.string.platform),
    entries: List<Pair<Int, String>> = PlatformEntries,
) {
    AppGlassDialog(
        title = title,
        show = show,
        onDismissRequest = onDismissRequest,
    ) {
        val dismissState = LocalDismissState.current
        Column(modifier = Modifier.fillMaxWidth()) {
            entries.forEach { (label, url) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            onDismissRequest()
                            dismissState?.invoke()
                            onPick(url)
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(label),
                        style = MiuixTheme.textStyles.main,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                // 单按钮右对齐（项目里其余弹窗都是「取消 / 确认」两个 ⇒ SpaceBetween）。
                horizontalArrangement = Arrangement.End,
            ) {
                TextButtonLike(
                    text = stringResource(R.string.cancel),
                    onClick = {
                        onDismissRequest()
                        dismissState?.invoke()
                    },
                )
            }
        }
    }
}
