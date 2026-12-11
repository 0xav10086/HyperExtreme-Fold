package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「静态壁纸」二级页（新增，2026-12-12, 0xav10086）：
// 折叠屏四槽位的静态图片 + 裁剪配置。与「折叠屏四壁纸」分离：
// 这里只负责“图片素材”，那里只负责“效果分配 + 应用”。

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.frederic22.hyperextreme.data.FoldControl
import com.frederic22.hyperextreme.data.FoldSlot
import com.frederic22.hyperextreme.data.FoldSlotState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 二级页「静态壁纸」：只配置折叠屏四个槽位的静态图片与裁剪。
 *
 * 效果素材（视差/空间/光栅/Alive）仍由各自功能页配置；
 * 配置完成后到「折叠屏四壁纸」里分配到槽位并应用。
 */
@Composable
internal fun StaticWallpaperDetail() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var slots by remember { mutableStateOf(FoldControl.loadStates(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var pickSlot by remember { mutableStateOf<FoldSlot?>(null) }

    LaunchedEffect(reload) {
        slots = withContext(Dispatchers.IO) { FoldControl.loadStates(ctx) }
    }

    val cropLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { reload++ }

    val picker = rememberLauncherForActivityResult(ImagePick.One()) { r ->
        val uri = ImagePick.consume(ctx, r).firstOrNull()
            ?: return@rememberLauncherForActivityResult
        val slot = pickSlot ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching { FoldControl.importFromUri(ctx, uri, slot) }
            }
            busy = false
            result.onSuccess {
                reload++
                cropLauncher.launch(FoldCropActivity.intent(ctx, slot.key))
            }.onFailure {
                Toast.makeText(ctx, "导入失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun openSlot(slot: FoldSlot, current: FoldSlotState) {
        if (busy) return
        if (current.hasImage) {
            cropLauncher.launch(FoldCropActivity.intent(ctx, slot.key))
        } else {
            pickSlot = slot
            picker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }
    }

    fun pick(slot: FoldSlot) {
        if (busy) return
        pickSlot = slot
        picker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberPageScroll())
            .padding(top = LocalTopBarHeight.current, bottom = 32.dp),
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "这里只配置内屏 / 外屏、锁屏 / 桌面的四张静态图片。" +
                        "视差 / 空间 / 光栅 / Alive 的素材请到对应功能页配置；" +
                        "配置完成后到「折叠屏四壁纸」里分配槽位并应用。",
                    style = MiuixTheme.textStyles.body1,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "点击卡片可调整裁剪；未配置静态图的槽位在折叠页仍可使用纯效果。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        FoldSlot.entries.forEach { slot ->
            val current = slots[slot] ?: FoldSlotState()
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(top = 12.dp),
                insideMargin = PaddingValues(0.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { openSlot(slot, current) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SlotThumbnail(current.renderedPath, if (current.hasImage) "静态图" else "选图")
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = slot.title, style = MiuixTheme.textStyles.headline1)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (current.hasImage) {
                                "${slot.targetWidth} × ${slot.targetHeight} · 点击调整裁剪"
                            } else {
                                "${slot.targetWidth} × ${slot.targetHeight} · 未设置"
                            },
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Text(
                        text = if (current.hasImage) "换图" else "选图",
                        color = MiuixTheme.colorScheme.primary,
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clickable(enabled = !busy) { pick(slot) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "打开 功能 → 折叠屏四壁纸",
                    color = MiuixTheme.colorScheme.primary,
                    style = MiuixTheme.textStyles.button,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) {
                            MaskDetailActivity.start(ctx, DetailPage.FoldWallpaper)
                        }
                        .padding(vertical = 6.dp),
                )
                Text(
                    text = "静态图在折叠页只用于「静态图片」槽位，以及效果未就绪时的兜底。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}
