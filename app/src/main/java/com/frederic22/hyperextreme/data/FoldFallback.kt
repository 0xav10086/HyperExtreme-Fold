package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 效果槽位的「系统壁纸兜底层」（新增，2026-12-14, 0xav10086）。
//
// 问题：纯效果槽位（Alive / 折叠动态 / 空间 / 光栅 / 视差）没有 wallpaper4_*.jpg，
// 锁屏↔桌面效果不同时要 stop/start 渲染器，空档会露出用户原来的系统壁纸。
//
// 解决：应用时为每个「没有静态图的效果槽位」生成一张效果封面，写进同一个
// wallpaper4_<slot>.jpg 契约。这样 FoldWallpaper hook 返回的底层始终是 HEF 配置内容，
// 过渡时最多闪一下「效果封面」，而不是完全无关的旧壁纸。
//
// 注意：只替换**显示层**，不调用 WallpaperManager 改系统壁纸文件；恢复原生后原壁纸立即回来。

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.frederic22.hyperextreme.spatial.SpatialDepth
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

internal object FoldFallback {

    private const val DIR = "fold_wallpaper/fallback"

    fun dir(ctx: Context): File = File(ctx.filesDir, DIR)

    fun file(ctx: Context, slot: FoldSlot): File = File(dir(ctx), "${slot.key}.jpg")

    /**
     * 为一个效果槽位生成兜底封面（IO 线程）。已经有静态图的槽位不需要调用。
     *
     * 返回生成的文件；效果没有可用的源图时返回 null（保持系统原生壁纸）。
     */
    fun ensure(ctx: Context, slot: FoldSlot, state: FoldSlotState): File? {
        val source = when (state.effect) {
            FoldSlotEffect.NONE -> null
            FoldSlotEffect.ALIVE -> aliveSource(ctx, slot, state.aliveId.orEmpty())
            FoldSlotEffect.FOLD_VIDEO -> foldFrameSource(ctx, state.dynamicId.orEmpty())
            FoldSlotEffect.SPATIAL -> spatialSource(ctx, state.spatialKey.orEmpty())
            FoldSlotEffect.RASTER -> rasterSource(ctx, state.rasterGroupId.orEmpty())
            FoldSlotEffect.PARALLAX -> parallaxSource(ctx, state.renderedPath)
        } ?: return null

        var decoded: Bitmap? = null
        var rendered: Bitmap? = null
        try {
            decoded = decodeScaled(source, slot)
            if (decoded == null) return null
            rendered = FoldControl.renderBitmap(decoded, slot, FoldCrop.DEFAULT)
            val out = file(ctx, slot)
            out.parentFile?.mkdirs()
            FileOutputStream(out).use { stream ->
                if (!rendered.compress(Bitmap.CompressFormat.JPEG, 90, stream)) {
                    throw IllegalStateException("兜底图写入失败：${out.name}")
                }
            }
            return out
        } catch (_: Throwable) {
            return null
        } finally {
            if (rendered != null && rendered !== decoded) rendered.recycle()
            decoded?.recycle()
        }
    }

    private fun aliveSource(ctx: Context, slot: FoldSlot, id: String): File? {
        if (id.isEmpty()) return null
        val item = AliveStore.list(ctx, MaskPrefs(ctx).aliveGroupOrder)
            .firstOrNull { it.id == id && it.usable } ?: return null
        return if (slot.isHome) {
            item.desktopSource ?: item.coverFile
        } else {
            item.coverFile
        }
    }

    private fun foldFrameSource(ctx: Context, id: String): File? {
        val item = DynamicStore.load(ctx, id) ?: return null
        if (item.kind != DynamicKind.FOLD_VIDEO) return null
        // 取中间帧：锁屏 / 桌面都可能是半开或全开，中间帧的观感最不突兀。
        return item.frameFile(item.frameCount / 2) ?: item.preview
    }

    private fun spatialSource(ctx: Context, key: String): File? {
        if (key.isEmpty()) return null
        return SpatialDepth.listCandidates(ctx, MaskPrefs(ctx).spatialCandidateOrder)
            .firstOrNull { it.key == key }?.cover
    }

    private fun rasterSource(ctx: Context, groupId: String): File? {
        if (groupId.isEmpty()) return null
        return RasterStore.load(File(RasterStore.root(ctx), groupId))?.coverFile
    }

    private fun parallaxSource(ctx: Context, renderedPath: String?): File? {
        val slot = renderedPath?.let { File(it) }
        if (slot != null && slot.isFile) return slot
        return MaskStore.parallaxFile(ctx).takeIf { it.isFile }
    }

    private fun decodeScaled(file: File, slot: FoldSlot): Bitmap? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val target = max(slot.targetWidth, slot.targetHeight)
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
    }
}
