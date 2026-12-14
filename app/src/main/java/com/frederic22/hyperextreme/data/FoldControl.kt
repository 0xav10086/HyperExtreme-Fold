package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠屏四壁纸：槽位状态、裁剪/渲染、root 应用与恢复（新增，2026-12-08，0xav10086）。
// 裁剪/渲染算法移植自 0xav10086 本人的 HyperWallpaper4 项目（AGPL-3.0）；
// 应用/恢复走本项目的 [RootShell]，与上游其它功能同一套 root 通道。
// 系统文件契约保持 wallpaper4_{inner|outer}_{home|lock}.jpg 不变。

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** 显示方式：填满（裁切）/ 适应（留边）。 */
enum class FoldFitMode { FILL, FIT }

/** 槽位内容类型（2026-12-10：静态/视差/空间/光栅/Alive；2026-12-13：折叠动态；2026-12-14：方向壁纸；2026-12-15：滚动壁纸）。 */
enum class FoldSlotEffect { NONE, PARALLAX, SPATIAL, RASTER, ALIVE, FOLD_VIDEO, ORIENTATION, SCROLL }

/** 一个槽位的裁剪参数（scale 是相对"刚好铺满"的倍率，1..4）。 */
data class FoldCrop(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val rotation: Int = 0,
    val fitMode: FoldFitMode = FoldFitMode.FILL,
    val whiteBackground: Boolean = false,
) {
    companion object {
        val DEFAULT = FoldCrop()
    }
}

/** 四个槽位。key 与模块读取的文件名后缀保持一致（wallpaper4_<key>.jpg）。 */
enum class FoldSlot(
    val key: String,
    val title: String,
    val targetWidth: Int,
    val targetHeight: Int,
) {
    INNER_LOCK("inner_lock", "内屏锁屏", 1916, 2160),
    INNER_HOME("inner_home", "内屏桌面", 1916, 2160),
    OUTER_LOCK("outer_lock", "外屏锁屏", 1080, 2520),
    OUTER_HOME("outer_home", "外屏桌面", 1080, 2520);

    val aspectRatio: Float get() = targetWidth.toFloat() / targetHeight.toFloat()

    /** 是否内屏槽位（`inner_*`）。 */
    val isInner: Boolean get() = key.startsWith("inner_")

    /** 是否锁屏槽位（`*_lock`）。 */
    val isLock: Boolean get() = key.endsWith("_lock")

    /** 是否桌面槽位（`*_home`）。 */
    val isHome: Boolean get() = key.endsWith("_home")

    /** 同一屏幕的另一个槽位（锁屏 ↔ 桌面）。 */
    val sibling: FoldSlot
        get() = when (this) {
            INNER_LOCK -> INNER_HOME
            INNER_HOME -> INNER_LOCK
            OUTER_LOCK -> OUTER_HOME
            OUTER_HOME -> OUTER_LOCK
        }

    val systemFileName: String get() = "wallpaper4_$key.jpg"

    companion object {
        fun fromKey(key: String): FoldSlot? = entries.firstOrNull { it.key == key }
    }
}

/** 一个槽位当前的源图/渲染图 + 裁剪参数（文件是否存在由 [FoldControl.loadState] 判定）。 */
data class FoldSlotState(
    val sourcePath: String? = null,
    val renderedPath: String? = null,
    val crop: FoldCrop = FoldCrop.DEFAULT,
    val updatedAt: Long = 0L,
    /** 槽位内容类型；同一时刻最多一个槽位使用 PARALLAX / RASTER（2026-12-09）。 */
    val effect: FoldSlotEffect = FoldSlotEffect.NONE,
    /** 光栅组 id（仅 effect == RASTER 时有意义）。 */
    val rasterGroupId: String? = null,
    /** 空间壁纸缓存 key（仅 effect == SPATIAL 时有意义；16 位 hex）。 */
    val spatialKey: String? = null,
    /** Alive 卡 id（仅 effect == ALIVE 时有意义）。 */
    val aliveId: String? = null,
    /** 动态壁纸素材 id（仅 effect == FOLD_VIDEO 时有意义；2026-12-13）。 */
    val dynamicId: String? = null,
) {
    val hasImage: Boolean get() = !renderedPath.isNullOrBlank()
}

/** 裁剪几何（与渲染时完全同一套公式，预览不会"看到的和存下来的不一样"）。 */
data class FoldTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val rotation: Int,
)

object FoldControl {

    private const val PREFS = "fold_wallpaper_slots"
    private const val SYSTEM_IMAGE_DIR = "/data/system/theme_magic/users/0/wallpaper/image"
    private const val MAX_SOURCE_DIMENSION = 3000
    private const val MAX_USER_SCALE = 4f

    fun sourceFile(ctx: Context, slot: FoldSlot): File =
        File(ctx.filesDir, "fold_wallpaper/sources/${slot.key}.jpg")

    fun renderedFile(ctx: Context, slot: FoldSlot): File =
        File(ctx.filesDir, "fold_wallpaper/rendered/${slot.key}.jpg")

    fun isActive(ctx: Context): Boolean = MaskPrefs(ctx).foldActive

    // ───────────────────────────── 状态 ─────────────────────────────

    fun loadState(ctx: Context, slot: FoldSlot): FoldSlotState {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("slot_${slot.key}", null)
        var crop = FoldCrop.DEFAULT
        var updatedAt = 0L
        var effect = FoldSlotEffect.NONE
        var rasterGroupId: String? = null
        var spatialKey: String? = null
        var aliveId: String? = null
        var dynamicId: String? = null
        if (raw != null) {
            runCatching {
                val o = JSONObject(raw)
                effect = runCatching {
                    FoldSlotEffect.valueOf(o.optString("effect", FoldSlotEffect.NONE.name))
                }.getOrDefault(FoldSlotEffect.NONE)
                rasterGroupId = o.optString("rasterGroupId", "").takeIf { it.isNotEmpty() }
                spatialKey = o.optString("spatialKey", "").takeIf { it.isNotEmpty() }
                aliveId = o.optString("aliveId", "").takeIf { it.isNotEmpty() }
                dynamicId = o.optString("dynamicId", "").takeIf { it.isNotEmpty() }
                val c = o.optJSONObject("crop")
                if (c != null) {
                    crop = FoldCrop(
                        scale = c.optDouble("scale", 1.0).toFloat(),
                        offsetX = c.optDouble("offsetX", 0.0).toFloat(),
                        offsetY = c.optDouble("offsetY", 0.0).toFloat(),
                        rotation = c.optInt("rotation", 0),
                        fitMode = runCatching {
                            FoldFitMode.valueOf(c.optString("fitMode", FoldFitMode.FILL.name))
                        }.getOrDefault(FoldFitMode.FILL),
                        whiteBackground = c.optBoolean("whiteBackground", false),
                    )
                }
                updatedAt = o.optLong("updatedAt", 0L)
            }
        }
        return FoldSlotState(
            sourcePath = sourceFile(ctx, slot).takeIf { it.isFile }?.absolutePath,
            renderedPath = renderedFile(ctx, slot).takeIf { it.isFile }?.absolutePath,
            crop = crop,
            updatedAt = updatedAt,
            effect = effect,
            rasterGroupId = rasterGroupId,
            spatialKey = spatialKey,
            aliveId = aliveId,
            dynamicId = dynamicId,
        )
    }

    fun loadStates(ctx: Context): Map<FoldSlot, FoldSlotState> =
        FoldSlot.entries.associateWith { loadState(ctx, it) }

    /**
     * Alive 是「锁屏+桌面」的原子配置（2026-12-13, 0xav10086）：
     * 同一屏幕只要任一槽位是 ALIVE，另一槽位也强制成 ALIVE 且使用同一张卡。
     *
     * 锁屏槽优先：两边都 Alive 但卡不同时，以锁屏槽的卡为准。
     * 返回的 map 已写回 SharedPreferences，供界面和 pushAll 使用。
     */
    fun normalizeAlivePairs(
        ctx: Context,
        states: Map<FoldSlot, FoldSlotState>,
    ): Map<FoldSlot, FoldSlotState> {
        val out = LinkedHashMap<FoldSlot, FoldSlotState>(FoldSlot.entries.size)
        for (s in FoldSlot.entries) out[s] = states[s] ?: FoldSlotState()
        for (lock in listOf(FoldSlot.INNER_LOCK, FoldSlot.OUTER_LOCK)) {
            val home = lock.sibling
            val lockState = out[lock] ?: FoldSlotState()
            val homeState = out[home] ?: FoldSlotState()
            val aliveId = when {
                lockState.effect == FoldSlotEffect.ALIVE &&
                    !lockState.aliveId.isNullOrEmpty() -> lockState.aliveId
                homeState.effect == FoldSlotEffect.ALIVE &&
                    !homeState.aliveId.isNullOrEmpty() -> homeState.aliveId
                else -> null
            } ?: continue
            val nextLock = lockState.copy(
                effect = FoldSlotEffect.ALIVE,
                aliveId = aliveId,
                rasterGroupId = null,
                spatialKey = null,
                dynamicId = null,
            )
            val nextHome = homeState.copy(
                effect = FoldSlotEffect.ALIVE,
                aliveId = aliveId,
                rasterGroupId = null,
                spatialKey = null,
                dynamicId = null,
            )
            if (nextLock != lockState) {
                saveState(ctx, lock, nextLock)
                out[lock] = nextLock
            }
            if (nextHome != homeState) {
                saveState(ctx, home, nextHome)
                out[home] = nextHome
            }
        }
        return out
    }

    /**
     * 设置槽位内容类型（2026-12-09, 0xav10086；v1.1 四槽位通用）。
     *
     * Alive 按「锁屏+桌面」成对处理：选 Alive 时两槽同一张卡；锁屏槽 Alive 时桌面槽
     * 的效果选择被锁定；锁屏槽改成别的效果时会解除桌面的 Alive。
     *
     * @return 写后的全部槽位状态（调用方直接替换本地 map，保证界面同步）。
     */
    fun setEffect(
        ctx: Context,
        slot: FoldSlot,
        effect: FoldSlotEffect,
        rasterGroupId: String? = null,
        spatialKey: String? = null,
        aliveId: String? = null,
        dynamicId: String? = null,
    ): Map<FoldSlot, FoldSlotState> {
        val original = FoldSlot.entries.associateWith { loadState(ctx, it) }
        val next = LinkedHashMap(original)
        val target = original[slot] ?: FoldSlotState()
        val sibling = slot.sibling
        val siblingState = original[sibling] ?: FoldSlotState()

        // 桌面槽被锁屏槽 Alive 锁住：卡和效果都跟随锁屏槽，忽略桌面槽的独立选择。
        if (slot.isHome && siblingState.effect == FoldSlotEffect.ALIVE) {
            val aid = siblingState.aliveId.orEmpty()
            if (target.effect != FoldSlotEffect.ALIVE || target.aliveId != aid) {
                next[slot] = target.copy(
                    effect = FoldSlotEffect.ALIVE,
                    aliveId = aid.ifEmpty { null },
                    rasterGroupId = null,
                    spatialKey = null,
                    dynamicId = null,
                )
            }
        } else if (effect == FoldSlotEffect.ALIVE) {
            val aid = aliveId ?: target.aliveId.orEmpty()
            next[slot] = target.copy(
                effect = FoldSlotEffect.ALIVE,
                aliveId = aid.ifEmpty { null },
                rasterGroupId = null,
                spatialKey = null,
                dynamicId = null,
            )
            if (aid.isNotEmpty()) {
                next[sibling] = siblingState.copy(
                    effect = FoldSlotEffect.ALIVE,
                    aliveId = aid,
                    rasterGroupId = null,
                    spatialKey = null,
                    dynamicId = null,
                )
            }
        } else {
            next[slot] = target.copy(
                effect = effect,
                rasterGroupId = if (effect == FoldSlotEffect.RASTER) rasterGroupId else null,
                spatialKey = if (effect == FoldSlotEffect.SPATIAL) spatialKey else null,
                aliveId = null,
                dynamicId = if (effect == FoldSlotEffect.FOLD_VIDEO ||
                    effect == FoldSlotEffect.ORIENTATION ||
                    effect == FoldSlotEffect.SCROLL
                ) {
                    dynamicId
                } else {
                    null
                },
            )
            // 锁屏槽离开 Alive：桌面槽的 Alive 一起解除，避免半对 Alive 在解锁时重启。
            if (slot.isLock && siblingState.effect == FoldSlotEffect.ALIVE) {
                next[sibling] = siblingState.copy(
                    effect = FoldSlotEffect.NONE,
                    aliveId = null,
                    rasterGroupId = null,
                    spatialKey = null,
                    dynamicId = null,
                )
            }
        }

        for (s in FoldSlot.entries) {
            val updated = next[s] ?: continue
            if (updated != original[s]) saveState(ctx, s, updated)
        }
        return next
    }

    fun saveState(ctx: Context, slot: FoldSlot, state: FoldSlotState) {
        val json = JSONObject().apply {
            put("updatedAt", state.updatedAt)
            put("effect", state.effect.name)
            put("rasterGroupId", state.rasterGroupId.orEmpty())
            put("spatialKey", state.spatialKey.orEmpty())
            put("aliveId", state.aliveId.orEmpty())
            put("dynamicId", state.dynamicId.orEmpty())
            put("crop", JSONObject().apply {
                put("scale", state.crop.scale.toDouble())
                put("offsetX", state.crop.offsetX.toDouble())
                put("offsetY", state.crop.offsetY.toDouble())
                put("rotation", state.crop.rotation)
                put("fitMode", state.crop.fitMode.name)
                put("whiteBackground", state.crop.whiteBackground)
            })
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("slot_${slot.key}", json.toString()).commit()
    }

    // ───────────────────────────── 导入 / 渲染 ─────────────────────────────

    /**
     * 从相册导入一张图（IO 线程调用）：解码（尊重 EXIF、最长边 ≤3000）→ 存源图 →
     * 按默认裁剪渲染一张 → 返回新状态。失败抛异常，由调用方 toast。
     */
    fun importFromUri(ctx: Context, uri: Uri, slot: FoldSlot): FoldSlotState {
        val existing = loadState(ctx, slot)
        val source = decodeUri(ctx, uri)
        try {
            val sourceFile = sourceFile(ctx, slot)
            saveBitmap(source, sourceFile, 95)
            val rendered = renderBitmap(source, slot, FoldCrop.DEFAULT)
            try {
                saveBitmap(rendered, renderedFile(ctx, slot), 92)
            } finally {
                rendered.recycle()
            }
            val state = FoldSlotState(
                sourcePath = sourceFile.absolutePath,
                renderedPath = renderedFile(ctx, slot).absolutePath,
                crop = FoldCrop.DEFAULT,
                updatedAt = System.currentTimeMillis(),
                effect = existing.effect,
                rasterGroupId = existing.rasterGroupId,
                spatialKey = existing.spatialKey,
                aliveId = existing.aliveId,
                dynamicId = existing.dynamicId,
            )
            saveState(ctx, slot, state)
            return state
        } finally {
            source.recycle()
        }
    }

    /** 按裁剪参数渲染并落盘（IO 线程）；返回渲染文件路径。 */
    fun renderToFile(ctx: Context, slot: FoldSlot, sourcePath: String, crop: FoldCrop): String {
        val source = BitmapFactory.decodeFile(sourcePath)
            ?: throw IllegalStateException("源图片不存在或无法解码")
        try {
            val rendered = renderBitmap(source, slot, crop)
            try {
                val file = renderedFile(ctx, slot)
                saveBitmap(rendered, file, 92)
                return file.absolutePath
            } finally {
                rendered.recycle()
            }
        } finally {
            source.recycle()
        }
    }

    fun renderBitmap(source: Bitmap, slot: FoldSlot, crop: FoldCrop): Bitmap {
        val constrained = constrainCrop(crop, source.width, source.height, slot)
        val t = computeTransform(source.width, source.height, slot, constrained)
        val out = Bitmap.createBitmap(slot.targetWidth, slot.targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val useWhite = constrained.fitMode == FoldFitMode.FIT && constrained.whiteBackground
        canvas.drawColor(if (useWhite) Color.WHITE else Color.BLACK)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        canvas.translate(
            out.width / 2f + t.offsetX,
            out.height / 2f + t.offsetY,
        )
        canvas.rotate(t.rotation.toFloat())
        canvas.scale(t.scale, t.scale)
        canvas.drawBitmap(source, -source.width / 2f, -source.height / 2f, paint)
        canvas.restore()
        return out
    }

    /** 手势/参数约束：FILL 下保证画面始终盖满目标、位移不露黑边；FIT 固定居中。 */
    fun constrainCrop(crop: FoldCrop, sourceWidth: Int, sourceHeight: Int, slot: FoldSlot): FoldCrop {
        if (crop.fitMode == FoldFitMode.FIT) {
            return crop.copy(scale = 1f, offsetX = 0f, offsetY = 0f)
        }
        val rotation = normalizeRotation(crop.rotation)
        val effWidth = if (rotation % 180 == 0) sourceWidth else sourceHeight
        val effHeight = if (rotation % 180 == 0) sourceHeight else sourceWidth
        val baseScale = max(
            slot.targetWidth.toFloat() / effWidth,
            slot.targetHeight.toFloat() / effHeight,
        )
        val scale = baseScale * crop.scale.coerceIn(1f, MAX_USER_SCALE)
        val drawWidth = effWidth * scale
        val drawHeight = effHeight * scale
        val maxOffsetX = max(0f, (drawWidth - slot.targetWidth) / 2f)
        val maxOffsetY = max(0f, (drawHeight - slot.targetHeight) / 2f)
        return crop.copy(
            scale = crop.scale.coerceIn(1f, MAX_USER_SCALE),
            offsetX = crop.offsetX.coerceIn(-maxOffsetX, maxOffsetX),
            offsetY = crop.offsetY.coerceIn(-maxOffsetY, maxOffsetY),
        )
    }

    /** 目标坐标系（像素）下的裁剪变换；预览与渲染共用。 */
    fun computeTransform(
        sourceWidth: Int,
        sourceHeight: Int,
        slot: FoldSlot,
        crop: FoldCrop,
    ): FoldTransform {
        val rotation = normalizeRotation(crop.rotation)
        val effWidth = if (rotation % 180 == 0) sourceWidth else sourceHeight
        val effHeight = if (rotation % 180 == 0) sourceHeight else sourceWidth
        val baseScale = if (crop.fitMode == FoldFitMode.FILL) {
            max(slot.targetWidth.toFloat() / effWidth, slot.targetHeight.toFloat() / effHeight)
        } else {
            min(slot.targetWidth.toFloat() / effWidth, slot.targetHeight.toFloat() / effHeight)
        }
        val scale = if (crop.fitMode == FoldFitMode.FILL) {
            baseScale * crop.scale.coerceIn(1f, MAX_USER_SCALE)
        } else {
            baseScale
        }
        var offsetX = if (crop.fitMode == FoldFitMode.FILL) crop.offsetX else 0f
        var offsetY = if (crop.fitMode == FoldFitMode.FILL) crop.offsetY else 0f
        if (crop.fitMode == FoldFitMode.FILL) {
            val maxOffsetX = max(0f, (effWidth * scale - slot.targetWidth) / 2f)
            val maxOffsetY = max(0f, (effHeight * scale - slot.targetHeight) / 2f)
            offsetX = offsetX.coerceIn(-maxOffsetX, maxOffsetX)
            offsetY = offsetY.coerceIn(-maxOffsetY, maxOffsetY)
        }
        return FoldTransform(scale, offsetX, offsetY, rotation)
    }

    fun normalizeRotation(rotation: Int): Int {
        val normalized = ((rotation % 360) + 360) % 360
        return when (normalized) {
            90, 180, 270 -> normalized
            else -> 0
        }
    }

    fun decodePreview(path: String?, maxSize: Int = 640): Bitmap? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.isFile) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxSize || bounds.outHeight / sample > maxSize) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }.getOrNull()
    }

    // ───────────────────────────── 应用 / 恢复（root）─────────────────────────────

    /**
     * 把四张已渲染的图写入系统目录并重启壁纸服务（IO 线程）。
     * 未设置的槽位不写文件，hook 会回退原生；成功后打开 [MaskPrefs.foldActive]。
     */
    fun apply(ctx: Context, states: Map<FoldSlot, FoldSlotState>): Result<String> {
        // Alive 成对：应用前先把锁屏/桌面归一成同一张卡，再写文件和规格。
        val normalized = normalizeAlivePairs(ctx, states)
        val files = normalized.mapNotNull { (slot, state) ->
            val static = state.renderedPath?.let { File(it) }?.takeIf { it.isFile }
            // 效果槽位（非静态/非视差）优先用当前效果的封面兜底，避免旧静态图覆盖新配置；
            // 视差使用本槽静态图作为背景，静态槽位直接使用静态图（2026-12-14）。
            val file = when (state.effect) {
                FoldSlotEffect.NONE -> static
                FoldSlotEffect.PARALLAX -> static ?: FoldFallback.ensure(ctx, slot, state)
                else -> FoldFallback.ensure(ctx, slot, state) ?: static
            } ?: return@mapNotNull null
            slot to file
        }
        // 纯效果槽位（例如只给外屏锁屏配 Alive）可以没有静态图：
        // 系统 wallpaper4 文件缺失时 FoldWallpaper 会回退原生，效果层由路由启动。
        val anyEffect = normalized.values.any { it.effect != FoldSlotEffect.NONE }
        if (files.isEmpty() && !anyEffect) {
            return Result.failure(IllegalStateException("还没有可应用的壁纸或效果"))
        }
        // 四槽位独立效果（2026-12-10, 0xav10086）：每个槽位可各配一种效果；
        // 运行时由 SystemUI 的 FoldEffectRouter 只启动「当前可见槽位」的那一个。
        // 先逐个校验配置，避免应用后发现某槽位效果不可用。
        for ((slot, state) in normalized) {
            when (state.effect) {
                FoldSlotEffect.NONE -> Unit
                FoldSlotEffect.PARALLAX -> {
                    val path = state.renderedPath
                    val hasSlotImage = !path.isNullOrBlank() && File(path).isFile
                    // 功能页的视差背景也可以作为折叠槽位背景；本槽静态图优先。
                    if (!hasSlotImage && !MaskStore.parallaxExists(ctx)) {
                        return Result.failure(
                            IllegalStateException(
                                "${slot.title}没有静态图，且 功能 → 视差壁纸 还没有选择背景",
                            ),
                        )
                    }
                }
                FoldSlotEffect.RASTER -> if (!FoldRasterControl.isConfigured(
                        ctx,
                        state.rasterGroupId.orEmpty(),
                    )
                ) {
                    return Result.failure(
                        IllegalStateException("${slot.title}选择的光栅组不存在（或为视频组）"),
                    )
                }
                FoldSlotEffect.SPATIAL -> if (!FoldSpatialControl.isConfigured(
                        ctx,
                        state.spatialKey.orEmpty(),
                    )
                ) {
                    return Result.failure(
                        IllegalStateException("${slot.title}选择的空间缓存不存在或层图未生成"),
                    )
                }
                FoldSlotEffect.ALIVE -> {
                    if (!FoldAliveControl.isConfigured(ctx, state.aliveId.orEmpty())) {
                        return Result.failure(
                            IllegalStateException("${slot.title}选择的 Alive 卡不存在或没有锁屏图"),
                        )
                    }
                    if (!AodState.enabled(ctx)) {
                        return Result.failure(
                            IllegalStateException("请先在系统设置开启「息屏显示」再应用 Alive"),
                        )
                    }
                }
                FoldSlotEffect.FOLD_VIDEO -> {
                    if (!slot.isInner) {
                        return Result.failure(
                            IllegalStateException("折叠动态壁纸仅支持内屏锁屏 / 桌面槽位"),
                        )
                    }
                    val item = DynamicStore.load(ctx, state.dynamicId.orEmpty())
                    if (item == null || item.kind != DynamicKind.FOLD_VIDEO) {
                        return Result.failure(
                            IllegalStateException("${slot.title}的折叠动态素材不存在，请重新导入视频"),
                        )
                    }
                }
                FoldSlotEffect.ORIENTATION -> {
                    if (!slot.isInner) {
                        return Result.failure(
                            IllegalStateException("方向壁纸仅支持内屏锁屏 / 桌面槽位"),
                        )
                    }
                    val item = DynamicStore.load(ctx, state.dynamicId.orEmpty())
                    if (item == null || item.kind != DynamicKind.ORIENTATION) {
                        return Result.failure(
                            IllegalStateException("${slot.title}的方向壁纸套图不存在，请在「功能 → 方向壁纸」重新创建"),
                        )
                    }
                }
                FoldSlotEffect.SCROLL -> {
                    if (!slot.isHome) {
                        return Result.failure(
                            IllegalStateException("滚动壁纸仅支持内屏 / 外屏桌面槽位"),
                        )
                    }
                    val item = DynamicStore.load(ctx, state.dynamicId.orEmpty())
                    if (item == null || item.kind != DynamicKind.SCROLL) {
                        return Result.failure(
                            IllegalStateException("${slot.title}的滚动壁纸素材不存在，请在「功能 → 滚动壁纸」重新创建"),
                        )
                    }
                }
            }
        }
        val script = buildString {
            appendLine("set -e")
            appendLine("DST='$SYSTEM_IMAGE_DIR'")
            appendLine("mkdir -p \"\$DST\"")
            appendLine("rm -f \"\$DST\"/wallpaper4_*.jpg")
            files.forEach { (slot, file) ->
                appendLine("cp ${shellQuote(file.absolutePath)} \"\$DST/${slot.systemFileName}\"")
            }
            appendLine("chown system:system \"\$DST\"/wallpaper4_*.jpg 2>/dev/null || true")
            appendLine("chmod 644 \"\$DST\"/wallpaper4_*.jpg 2>/dev/null || true")
            // 重启壁纸进程前先撤掉旧效果并清掉普通视差属性：
            // 1. 路由线程看到 multi=0 会停止当前链，避免旧层挂到即将销毁的 leash 上；
            // 2. parallax_cover 必须在 force-stop 前同步清零，否则 FoldWallpaper 在 miwallpaper
            //    启动瞬间可能误判冲突而回退系统壁纸（2026-12-14）。
            appendLine("OLD_WP_PID=\$(getprop debug.hyperextreme.wp_pid 2>/dev/null || true)")
            appendLine("setprop ${FoldFlag.PROP_MULTI} 0")
            appendLine("setprop ${ParallaxCoverFlag.PROP} 0")
            appendLine("setprop ${RasterFlag.PROP_ACTIVE} 0")
            appendLine("setprop ${SpatialFlag.PROP_ACTIVE} 0")
            appendLine("setprop ${AliveFlag.PROP_ACTIVE} 0")
            appendLine("setprop ${FoldFlag.PROP_ACTIVE} 1")
            appendLine("am force-stop com.miui.miwallpaper 2>/dev/null || true")
            // 等新 miwallpaper 进程拉起并沉降（约 1s），让桌面 ImageWallpaper 与锁屏
            // MiuiKeyguardPictorialWallpaper 两条 leash 都建好再推 fold_multi=1，
            // 避免渲染器在半就绪期只挂到桌面而丢掉锁屏（2026-12-14）。
            appendLine("i=0")
            appendLine("while [ \"\$i\" -lt 25 ]; do")
            appendLine("  NEW_WP_PID=\$(getprop debug.hyperextreme.wp_pid 2>/dev/null || true)")
            appendLine("  if [ -n \"\$NEW_WP_PID\" ] && [ \"\$NEW_WP_PID\" != \"\$OLD_WP_PID\" ]; then break; fi")
            appendLine("  sleep 0.1")
            appendLine("  i=\$((i + 1))")
            appendLine("done")
            appendLine("sleep 1.0")
            appendLine("echo FOLD_OK")
        }
        // prefs 先置位（失败回滚）；hook 侧以 setprop 为准。
        val prefs = MaskPrefs(ctx)
        val previous = prefs.foldActive
        prefs.setFoldActive(true)
        val result = RootShell.run(script, timeoutSeconds = 60)
        if (!result.ok || !result.output.contains("FOLD_OK")) {
            prefs.setFoldActive(previous)
            return Result.failure(
                IllegalStateException("root 执行失败（${result.exitCode}）：${result.output}"),
            )
        }
        // 写四槽位规格（root）；此时 miwallpaper 已重启沉降完毕，路由线程立刻按新代次拉起效果。
        WallpaperProc.noteKill()
        FoldSlotFlag.pushAll(ctx, normalized).onFailure {
            return Result.failure(
                IllegalStateException("效果规格写入失败：${it.message}"),
            )
        }
        return Result.success(result.output)
    }

    /** 删除四张自定义文件并恢复原生（IO 线程）；成功后关闭开关。 */
    fun restore(ctx: Context): Result<String> {
        val script = buildString {
            appendLine("set -e")
            appendLine("DST='$SYSTEM_IMAGE_DIR'")
            appendLine("rm -f \"\$DST\"/wallpaper4_*.jpg")
            appendLine("setprop ${FoldFlag.PROP_PARALLAX} 0")
            appendLine("setprop ${FoldFlag.PROP_RASTER} 0")
            appendLine("setprop ${FoldFlag.PROP_SPATIAL} 0")
            appendLine("setprop ${FoldFlag.PROP_ALIVE} 0")
            appendLine("setprop ${FoldFlag.PROP_MULTI} 0")
            appendLine("setprop ${RasterFlag.PROP_ACTIVE} 0")
            appendLine("setprop ${SpatialFlag.PROP_ACTIVE} 0")
            appendLine("setprop ${AliveFlag.PROP_ACTIVE} 0")
            appendLine("setprop ${FoldFlag.PROP_ACTIVE} 0")
            appendLine("am force-stop com.miui.miwallpaper 2>/dev/null || true")
            appendLine("echo FOLD_RESTORED")
        }
        val prefs = MaskPrefs(ctx)
        val previous = prefs.foldActive
        prefs.setFoldActive(false)
        val result = RootShell.run(script, timeoutSeconds = 60)
        if (!result.ok || !result.output.contains("FOLD_RESTORED")) {
            prefs.setFoldActive(previous)
            return Result.failure(
                IllegalStateException("root 执行失败（${result.exitCode}）：${result.output}"),
            )
        }
        // 四壁纸恢复原生时，清空四槽位规格；路由线程看到 fold_active=0/multi=0 会停止当前链。
        FoldSlotFlag.clearAll(ctx)
        return Result.success(result.output)
    }

    // ───────────────────────────── 内部 ─────────────────────────────

    private fun decodeUri(ctx: Context, uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(ctx.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val maxDimension = max(width, height)
            if (maxDimension > MAX_SOURCE_DIMENSION && width > 0 && height > 0) {
                val ratio = MAX_SOURCE_DIMENSION.toFloat() / maxDimension
                decoder.setTargetSize(
                    (width * ratio).toInt().coerceAtLeast(1),
                    (height * ratio).toInt().coerceAtLeast(1),
                )
            }
        }
    }

    private fun saveBitmap(bitmap: Bitmap, file: File, quality: Int) {
        file.parentFile?.mkdirs()
        file.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                "图片保存失败"
            }
        }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
