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
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Size
import com.frederic22.hyperextreme.hook.SpatialGlCore
import com.frederic22.hyperextreme.spatial.SpatialCrop
import com.frederic22.hyperextreme.spatial.SpatialDepth
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

internal object FoldFallback {

    private const val DIR = "fold_wallpaper/fallback"

    fun dir(ctx: Context): File = File(ctx.filesDir, DIR)

    fun file(ctx: Context, slot: FoldSlot): File = File(dir(ctx), "${slot.key}.jpg")

    /**
     * 为一个效果槽位生成兜底封面（IO 线程）。已经有静态图的槽位不需要调用。
     *
     * 构图 / 裁剪 / 模糊与对应渲染器 1:1 对齐（2026-12-14, 0xav10086）：
     * - Alive：按 `lockCrop` / `desktopCrop` + `desktopBlur` 走 `AliveCrop` / `AliveDesktopBlur`；
     * - 空间：按 `SpatialCrop` + `SpatialGlCore.geometry` 的中心可见范围裁切；
     * - 光栅 / 折叠动态 / 视差：按目标屏比例 cover 裁切。
     * 这样上划回桌面时 Launcher PassBlur 采样底层 `Wallpaper BBQ wrapper` 与效果层一致，不闪图。
     *
     * 返回生成的文件；效果没有可用的源图时返回 null（保持系统原生壁纸）。
     */
    fun ensure(ctx: Context, slot: FoldSlot, state: FoldSlotState): File? {
        val aliveItem = if (state.effect == FoldSlotEffect.ALIVE) {
            aliveItem(ctx, state.aliveId.orEmpty())
        } else {
            null
        }
        val source = when (state.effect) {
            FoldSlotEffect.NONE -> null
            FoldSlotEffect.ALIVE -> aliveItem?.let {
                if (slot.isHome) it.desktopSource ?: it.coverFile else it.coverFile
            }
            FoldSlotEffect.FOLD_VIDEO -> foldFrameSource(ctx, state.dynamicId.orEmpty(), slot)
            FoldSlotEffect.ORIENTATION -> orientFrameSource(ctx, state.dynamicId.orEmpty())
            FoldSlotEffect.SCROLL -> scrollFrameSource(ctx, state.dynamicId.orEmpty())
            FoldSlotEffect.SPATIAL -> spatialSource(ctx, state.spatialKey.orEmpty())
            FoldSlotEffect.RASTER -> rasterSource(ctx, state.rasterGroupId.orEmpty())
            FoldSlotEffect.PARALLAX -> parallaxSource(ctx, state.renderedPath)
        } ?: return null

        var decoded: Bitmap? = null
        var rendered: Bitmap? = null
        try {
            decoded = decodeScaled(source, slot)
            if (decoded == null) return null
            rendered = renderForEffect(ctx, decoded, slot, state, aliveItem)
            val out = file(ctx, slot)
            out.parentFile?.mkdirs()
            FileOutputStream(out).use { stream ->
                if (!rendered.compress(Bitmap.CompressFormat.JPEG, 92, stream)) {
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

    private fun renderForEffect(
        ctx: Context,
        decoded: Bitmap,
        slot: FoldSlot,
        state: FoldSlotState,
        aliveItem: AliveItem?,
    ): Bitmap = when (state.effect) {
        FoldSlotEffect.ALIVE -> {
            val crop = if (slot.isHome) {
                aliveItem?.desktopCrop ?: SpatialCrop.DEFAULT
            } else {
                aliveItem?.lockCrop ?: SpatialCrop.DEFAULT
            }
            if (slot.isHome && aliveItem?.desktopBlur == true) {
                val screen = Size(slot.targetWidth, slot.targetHeight)
                val radius = AliveDesktopBlur.maxRadiusPx(ctx)
                AliveDesktopBlur.render(decoded, crop, screen, slot.targetWidth, radius)
            } else {
                AliveCrop.render(decoded, crop, slot.targetWidth, slot.targetHeight)
            }
        }
        FoldSlotEffect.SPATIAL -> {
            val key = state.spatialKey.orEmpty()
            val crop = if (key.isNotEmpty()) SpatialCrop.read(ctx, key) else SpatialCrop.DEFAULT
            renderSpatial(decoded, slot, crop)
        }
        else -> FoldControl.renderBitmap(decoded, slot, FoldCrop.DEFAULT)
    }

    /** 按 SpatialGlCore 球面几何中心视角（含 SPHERE_SAFE 与用户裁剪）输出与空间层一致的静态封面。 */
    private fun renderSpatial(src: Bitmap, slot: FoldSlot, crop: SpatialCrop.Crop): Bitmap {
        val w = slot.targetWidth
        val h = slot.targetHeight
        val geom = SpatialGlCore.geometry(w, h, src.width, src.height)
        val clamped = SpatialCrop.clampWith(
            crop,
            geom.visibleHalfX,
            geom.visibleHalfY,
            geom.shiftMarginX,
            geom.shiftMarginY,
        )
        val halfW = geom.visibleHalfX / clamped.zoom
        val halfH = geom.visibleHalfY / clamped.zoom
        val left = ((clamped.cx - halfW).coerceIn(0f, 1f) * src.width).roundToInt()
        val top = ((clamped.cy - halfH).coerceIn(0f, 1f) * src.height).roundToInt()
        val right = ((clamped.cx + halfW).coerceIn(0f, 1f) * src.width).roundToInt()
        val bottom = ((clamped.cy + halfH).coerceIn(0f, 1f) * src.height).roundToInt()
        if (right - left < 2 || bottom - top < 2) {
            return FoldControl.renderBitmap(src, slot, FoldCrop.DEFAULT)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            src,
            Rect(left, top, right, bottom),
            Rect(0, 0, w, h),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        return out
    }

    private fun aliveItem(ctx: Context, id: String): AliveItem? {
        if (id.isEmpty()) return null
        return AliveStore.list(ctx, MaskPrefs(ctx).aliveGroupOrder)
            .firstOrNull { it.id == id && it.usable }
    }

    private fun foldFrameSource(ctx: Context, id: String, slot: FoldSlot): File? {
        val item = DynamicStore.load(ctx, id) ?: return null
        if (item.kind != DynamicKind.FOLD_VIDEO) return null
        // 若开启「展开解锁时从头播放」且为桌面槽位，兜底图对齐第 0 帧；否则对齐展开末帧。
        val idx = if (slot.isHome && item.playOnUnlock) {
            0
        } else {
            (item.frameCount - 1).coerceAtLeast(0)
        }
        return item.frameFile(idx) ?: item.preview
    }

    private fun orientFrameSource(ctx: Context, id: String): File? {
        val item = DynamicStore.load(ctx, id) ?: return null
        if (item.kind != DynamicKind.ORIENTATION) return null
        return item.firstOrientFile()
    }

    private fun scrollFrameSource(ctx: Context, id: String): File? {
        val item = DynamicStore.load(ctx, id) ?: return null
        if (item.kind != DynamicKind.SCROLL) return null
        return item.frameFile(0)?.takeIf { it.isFile } ?: item.preview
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
