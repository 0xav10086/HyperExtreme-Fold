package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠动态壁纸渲染器（新增，2026-12-13, 0xav10086）。
//
// 与 AliveRenderer 的分工：
//   * Alive 是「照片 + 透镜转场」，逻辑很重、绑定 AOD；
//   * 这里是轻量动态贴图层：只做「两帧交叉淡化 + cover 裁剪」，挂到壁纸 leash 上，
//     不参与 AOD、不接管系统壁纸。
//
// 角度来源：Sensor.TYPE_HINGE_ANGLE（字面量 36，oem_hinge_angle）。
// 平滑：临界阻尼弹簧（stiffness 由素材 meta 决定，默认 200，与系统折叠动态壁纸同一量纲）。
// 帧：导入阶段抽好的 JPEG 序列，运行时按角度取相邻两帧；纹理 LRU 预加载，避免开合时解码卡死。

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Surface
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal object DynamicRenderer {

    private const val TAG = "DYN"
    private const val AUTHORITY = "io.github.bemlyav86happy.hyperextreme.fold.provider"
    private const val HINGE_SENSOR_TYPE = 36
    private const val MAX_TEXTURES_SMALL = 6
    private const val UNLOCK_PLAY_DURATION_MS = 1400L

    private fun log(msg: String) = HookRuntime.log("$TAG $msg")

    // ───────────────────────────── 线程 / 生命周期 ─────────────────────────────

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var decodeThread: HandlerThread? = null
    private var decodeHandler: Handler? = null

    @Volatile
    private var runningKey: String? = null

    @Volatile
    private var runningScope = Int.MIN_VALUE

    @Volatile
    private var runningDisplay = Int.MIN_VALUE

    @Volatile
    private var started = false

    private val lock = Any()

    private fun ensureThread() {
        synchronized(lock) {
            if (thread == null) {
                thread = HandlerThread("he-dynamic-gl").apply { start() }
                handler = Handler(thread!!.looper)
            }
            if (decodeThread == null) {
                decodeThread = HandlerThread("he-dynamic-decode").apply { start() }
                decodeHandler = Handler(decodeThread!!.looper)
            }
        }
    }

    /**
     * 启动（或复用）折叠动态层。
     *
     * @param scope [com.frederic22.hyperextreme.data.MaskPrefs.SPATIAL_SCOPE_LOCK] /
     *              `..._DESKTOP` / `..._GLOBAL`
     */
    fun start(
        ctx: Context,
        key: String,
        scope: Int,
        displayId: Int,
        sourceSlot: String,
        triggerUnlockPlay: Boolean = false,
    ) {
        if (key.isEmpty()) return
        if (runningKey == key && runningScope == scope && runningDisplay == displayId && started) {
            if (triggerUnlockPlay) onUnlockedFromLock()
            return
        }
        runningKey = key
        runningScope = scope
        runningDisplay = displayId
        ensureThread()
        val h = handler ?: return
        val appCtx = ctx.applicationContext ?: ctx
        lastStartRunnable?.let { h.removeCallbacks(it) }
        val r = startRunnable(appCtx, key, scope, displayId, sourceSlot, triggerUnlockPlay)
        lastStartRunnable = r
        h.post(r)
    }

    /** 锁屏与桌面复用同一折叠动态链时，从锁屏解锁到内屏桌面触发一次从头播放（若素材已开启）。 */
    fun onUnlockedFromLock() {
        if (!started) return
        handler?.post {
            val m = meta ?: return@post
            if (!started || !m.playOnUnlock) return@post
            if (!isUnfoldedForUnlockPlay(m)) return@post
            beginUnlockPlay()
        }
    }

    private var lastStartRunnable: Runnable? = null

    fun stop() {
        runningKey = null
        runningScope = Int.MIN_VALUE
        runningDisplay = Int.MIN_VALUE
        val h = handler ?: return
        lastStartRunnable?.let { h.removeCallbacks(it) }
        h.post { stopInternal("stop") }
    }

    fun isRunning(): Boolean = started && runningKey != null

    /** 当前挂载是否完整且壁纸 leash 未换代（供折叠路由与亮屏恢复判定，2026-12-14）。 */
    fun isHealthy(expectedScope: Int): Boolean {
        if (!isRunning() || runningScope != expectedScope) return false
        val needLock = expectedScope != com.frederic22.hyperextreme.data.MaskPrefs.SPATIAL_SCOPE_DESKTOP
        val needDesk = expectedScope != com.frederic22.hyperextreme.data.MaskPrefs.SPATIAL_SCOPE_LOCK && !sharedLeash
        if (needLock && !hasLockMountLive) return false
        if (needDesk && !hasDeskMountLive) return false
        return !isLeashStale()
    }

    fun isLeashStale(): Boolean {
        val old = attachedLeashSig ?: return false
        val now = WallpaperLeash.signature(javaClass.classLoader) ?: return false
        return now != old
    }

    private fun startRunnable(
        ctx: Context,
        key: String,
        scope: Int,
        displayId: Int,
        sourceSlot: String,
        triggerUnlockPlay: Boolean,
    ): Runnable = Runnable {
        if (runningKey != key || runningScope != scope || runningDisplay != displayId) return@Runnable
        stopInternal("restart")
        try {
            startInternal(ctx, key, scope, displayId, sourceSlot, triggerUnlockPlay)
            started = true
        } catch (t: Throwable) {
            log("启动失败：${t.javaClass.simpleName}: ${t.message}")
            stopInternal("启动失败")
        }
    }

    // ───────────────────────────── 运行态（仅 GL 线程）─────────────────────────────

    private var appCtx: Context? = null
    private var key: String = ""
    private var sourceSlot: String = ""

    private var meta: Meta? = null
    private var frameW = 0
    private var frameH = 0
    private var maxTextures = MAX_TEXTURES_SMALL
    private var screenW = 0
    private var screenH = 0
    private var cropX = 1f
    private var cropY = 1f

    private class Meta(
        val frames: Int,
        val angleStart: Float,
        val angleEnd: Float,
        val stiffness: Float,
        val playOnUnlock: Boolean,
    )

    private class Mount(
        val locked: Boolean,
        val sc: android.view.SurfaceControl,
        val surface: Surface,
        var eglSurface: EGLSurface? = null,
    )

    private val layers = WallpaperLayerCleanup("DYN")
    private var mountRequest = 0L
    private val mounts = ArrayList<Mount>(2)
    @Volatile private var attachedLeashSig: String? = null
    @Volatile private var sharedLeash = false
    @Volatile private var hasLockMountLive = false
    @Volatile private var hasDeskMountLive = false
    private var display: EGLDisplay? = null
    private var context: EGLContext? = null
    private var eglConfig: EGLConfig? = null

    private var program = 0
    private var uUvScale = -1
    private var uUvOffset = -1
    private var uTexA = -1
    private var uTexB = -1
    private var uMix = -1
    private var uCropA = -1
    private var uCropB = -1
    private var quad: FloatBuffer? = null

    /** 帧索引 → GL 纹理。只在 GL 线程读写。 */
    private val textures = LinkedHashMap<Int, Int>()
    private val textureFullRes = HashMap<Int, Boolean>()
    private val pending = HashSet<Int>()
    private var frameGen = 0
    @Volatile private var unlockMinFrame = 0
    private var unlockDrawCount = 0

    private var sensorManager: SensorManager? = null
    private var sensor: Sensor? = null
    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val m = meta ?: return
            val raw = event.values.firstOrNull() ?: return
            if (rawLogCount < 5) {
                rawLogCount++
                log("铰链原始角度=$raw")
            }
            if (abs(raw - lastRawAngle) < 0.15f) return
            lastRawAngle = raw
            val t = ((raw - m.angleStart) / (m.angleEnd - m.angleStart)).coerceIn(0f, 1f)
            target = t
            lastAngleHint = raw
            // 解锁播放途中如果用户真的开始合拢折叠屏，立刻交回铰链弹簧控制
            if (unlockPlaying && raw < m.angleEnd - 18f) {
                unlockPlaying = false
                log("检测到合拢动作（${raw.toInt()}°）→ 中断解锁播放，交回铰链控制")
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private var lastRawAngle = Float.NaN
    private var rawLogCount = 0

    /** 跨重启记住最后一次铰链角度：切换槽位/锁屏后首帧不再从中间位置跳。 */
    @Volatile private var lastAngleHint = -1f
    private var target = 0.5f
    private var pos = 0.5f
    private var vel = 0f
    private var unlockPlaying = false
    private var unlockPlayStartAt = 0L
    private var lastStepAt = 0L
    private var lastDrawnIndex = -Int.MAX_VALUE
    private var lastDrawnMix = -1f
    private var startedAt = 0L
    private var paused = false
    private var interactive = true
    private var lastInteractiveCheck = 0L
    private var drawing = false
    private var drawScheduled = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            drawScheduled = false
            val now = SystemClock.uptimeMillis()
            try {
                if (now - lastInteractiveCheck > 500L) {
                    lastInteractiveCheck = now
                    refreshInteractive()
                }
                if (!paused) {
                    val dt = if (lastStepAt == 0L) 0.016f else
                        ((now - lastStepAt) / 1000f).coerceIn(0.001f, 0.05f)
                    lastStepAt = now
                    if (unlockPlaying) {
                        stepUnlockPlay(now)
                    } else {
                        stepSpring(dt)
                    }
                    drawIfNeeded(now)
                }
            } catch (t: Throwable) {
                log("绘制异常：${t.javaClass.simpleName}: ${t.message}")
            }
            scheduleNext()
        }
    }

    private fun scheduleNext() {
        if (!started) return
        if (drawScheduled) return
        drawScheduled = true
        handler?.postDelayed(frameRunnable, if (paused) 500L else 16L)
    }

    // ───────────────────────────── 启动 / 停止 ─────────────────────────────

    private fun startInternal(
        ctx: Context,
        key: String,
        scope: Int,
        displayId: Int,
        slot: String,
        triggerUnlockPlay: Boolean = false,
    ) {
        appCtx = ctx
        this.key = key
        sourceSlot = slot
        runningDisplay = displayId
        frameGen++
        mounted = false
        target = 1f
        pos = 1f
        vel = 0f
        unlockPlaying = false
        unlockPlayStartAt = 0L
        lastRawAngle = Float.NaN
        lastDrawnIndex = -Int.MAX_VALUE
        lastDrawnMix = -1f
        paused = false
        interactive = true
        lastInteractiveCheck = 0L
        lastStepAt = 0L
        startedAt = SystemClock.uptimeMillis()

        val m = readMeta(ctx, key)
        if (m == null) throw IllegalStateException("动态素材 meta 读不出来")
        meta = m
        val hint = lastAngleHint
        if (hint >= 0f) {
            val t = ((hint - m.angleStart) / (m.angleEnd - m.angleStart)).coerceIn(0f, 1f)
            target = t
            pos = t
        }
        val shouldPlayUnlock = triggerUnlockPlay && m.playOnUnlock && isUnfoldedForUnlockPlay(m)
        if (shouldPlayUnlock) {
            pos = 0f
            target = 1f
            vel = 0f
            unlockPlaying = true
            unlockPlayStartAt = SystemClock.uptimeMillis()
        }
        val screenSize = HookRuntime.wallpaperScreenSize()
        screenW = screenSize.width
        screenH = screenSize.height
        if (screenW <= 0 || screenH <= 0) throw IllegalStateException("屏幕尺寸异常")
        val fm = readFrameSize(ctx, key)
        frameW = fm.first
        frameH = fm.second
        // 内屏分辨率帧单张约 16 MB，纹理预算不能按小图算：大帧只留 4 张，避免 SystemUI 内存暴涨。
        maxTextures = when {
            frameW * frameH > 2_500_000 -> 4
            frameW * frameH > 1_300_000 -> 5
            else -> MAX_TEXTURES_SMALL
        }
        val screenAspect = screenW.toFloat() / screenH
        val frameAspect = if (frameW > 0 && frameH > 0) frameW.toFloat() / frameH else screenAspect
        cropX = if (frameAspect > screenAspect) screenAspect / frameAspect else 1f
        cropY = if (frameAspect > screenAspect) 1f else frameAspect / screenAspect

        // 一、EGL
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(display, ver, 0, ver, 1)) { "eglInitialize 失败" }
        val cfgAttrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(
            EGL14.eglChooseConfig(display, cfgAttrs, 0, configs, 0, 1, num, 0) && num[0] > 0,
        ) { "eglChooseConfig 失败" }
        eglConfig = configs[0]
        context = EGL14.eglCreateContext(
            display, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )

        // 二、挂载目标（与 Alive / 光栅同一套 leash）
        val wantLock = scope != com.frederic22.hyperextreme.data.MaskPrefs.SPATIAL_SCOPE_DESKTOP
        val wantDesk = scope != com.frederic22.hyperextreme.data.MaskPrefs.SPATIAL_SCOPE_LOCK
        mountRequest = layers.requestStart()
        layers.begin(mountRequest)
        for (locked in booleanArrayOf(true, false)) {
            if (locked && !wantLock) continue
            if (!locked && !wantDesk) continue
            val name = if (locked) "he-dyn-lock" else "he-dyn-desk"
            val sc = android.view.SurfaceControl.Builder()
                .setName(name)
                .setBufferSize(screenW, screenH)
                .build()
            layers.track(sc)
            val surface = Surface(sc)
            val es = EGL14.eglCreateWindowSurface(
                display, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0,
            )
            mounts.add(Mount(locked, sc, surface, es))
        }
        check(mounts.isNotEmpty()) { "没有可挂载的目标（scope=$scope）" }
        check(EGL14.eglMakeCurrent(display, mounts[0].eglSurface, mounts[0].eglSurface, context)) {
            "eglMakeCurrent 失败"
        }

        // 三、程序 / quad
        program = buildProgram(VERT, FRAG)
        check(program != 0) { "shader 编译失败" }
        uUvScale = GLES20.glGetUniformLocation(program, "uUvScale")
        uUvOffset = GLES20.glGetUniformLocation(program, "uUvOffset")
        uTexA = GLES20.glGetUniformLocation(program, "uTexA")
        uTexB = GLES20.glGetUniformLocation(program, "uTexB")
        uMix = GLES20.glGetUniformLocation(program, "uMix")
        uCropA = GLES20.glGetUniformLocation(program, "uCropA")
        uCropB = GLES20.glGetUniformLocation(program, "uCropB")
        quad = ByteBuffer.allocateDirect(QUAD.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(QUAD); position(0) }

        // 四、首帧（同步解一张并传真实 GL 纹理句柄，避免帧下标当纹理导致首帧黑闪）
        val first = frameIndexAt(pos)
        val firstSample = if (unlockPlaying) unlockSampleSize() else 1
        ensureFrame(first, sync = true, sampleSize = firstSample)
        val firstTex = textures[first] ?: textures.values.firstOrNull()
            ?: throw IllegalStateException("首帧解码失败")
        drawFrame(firstTex, firstTex, 0f)
        lastDrawnIndex = first
        lastDrawnMix = 0f
        if (unlockPlaying) {
            // 同步首帧已就绪后重置播放起点，并按步长预热前几帧半分辨率纹理
            unlockMinFrame = 0
            unlockDrawCount = 1
            unlockPlayStartAt = SystemClock.uptimeMillis()
            val stride = unlockStride(m.frames)
            for (s in 1..3) {
                ensureFrame(min(s * stride, m.frames - 1), sync = false, sampleSize = firstSample)
            }
            log("完全展开解锁 → 从第 0 帧完整播放（${UNLOCK_PLAY_DURATION_MS}ms，步长=$stride，采样=1/$firstSample）")
        }

        // 五、传感器 + 循环
        sensorManager = ctx.getSystemService(SensorManager::class.java)
        sensor = sensorManager?.getDefaultSensor(HINGE_SENSOR_TYPE, false)
        if (sensor == null) {
            log("设备没有 TYPE_HINGE_ANGLE(36)，折叠动态保持静态首帧")
        } else {
            registerSensor()
        }
        attachToLeashWithRetry(scope)
        mounted = true
        val mountedNow = SystemClock.uptimeMillis()
        if (unlockPlaying) {
            // 在 SurfaceControl 真正挂到桌面 leash 后对齐起点，确保 1400ms 从头播放不因挂层耗时被吃掉。
            unlockPlayStartAt = mountedNow
        }
        lastStepAt = mountedNow
        // ⚠️ 必须在 scheduleNext 之前置位：runnable 的第一行就是 `if (!started) return`，
        // 否则 startInternal 里排的这帧会被直接丢掉，整个绘制循环永远起不来。
        started = true
        scheduleNext()
        log(
            "已启动 key=$key scope=$scope 屏幕=${screenW}×$screenH 帧=$frameW×$frameH " +
                "frames=${meta!!.frames} 角度=${meta!!.angleStart}..${meta!!.angleEnd} " +
                "stiffness=${meta!!.stiffness} slot=$sourceSlot",
        )
    }

    private var mounted = false

    private fun stopInternal(reason: String) {
        if (!started && display == null && mounts.isEmpty()) return
        started = false
        handler?.removeCallbacks(frameRunnable)
        drawScheduled = false
        runCatching { sensorManager?.unregisterListener(sensorListener) }
        sensorManager = null
        sensor = null

        for (m in mounts) {
            runCatching { m.surface.release() }
            display?.let { d -> m.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } } }
            m.eglSurface = null
        }
        mounts.clear()
        hasLockMountLive = false
        hasDeskMountLive = false
        attachedLeashSig = null
        sharedLeash = false
        runCatching { layers.detach() }

        // 先删 GL 对象，再销毁上下文（否则 glDelete* 没有当前上下文，纹理只会在进程退出时回收）。
        if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
        program = 0
        textures.values.forEach { runCatching { GLES20.glDeleteTextures(1, intArrayOf(it), 0) } }
        textures.clear()
        textureFullRes.clear()
        pending.clear()

        if (display != null && context != null) {
            runCatching { EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
            runCatching { EGL14.eglDestroyContext(display, context) }
            runCatching { EGL14.eglTerminate(display) }
        }
        display = null
        context = null
        eglConfig = null
        frameGen++
        mounted = false
        unlockPlaying = false
        meta = null
        appCtx = null
        log("已停止（$reason）")
    }

    // ───────────────────────────── 角度 / 渲染 ─────────────────────────────

    private fun registerSensor() {
        val mgr = sensorManager ?: return
        val s = sensor ?: return
        runCatching { mgr.unregisterListener(sensorListener) }
        mgr.registerListener(sensorListener, s, SensorManager.SENSOR_DELAY_GAME, handler)
    }

    private fun refreshInteractive() {
        val ctx = appCtx ?: return
        val pm = ctx.getSystemService(PowerManager::class.java)
        val now = pm?.isInteractive ?: true
        if (now == interactive) return
        interactive = now
        paused = !now
        if (paused) {
            runCatching { sensorManager?.unregisterListener(sensorListener) }
            log("屏幕熄灭 → 暂停渲染")
        } else {
            lastStepAt = 0L
            registerSensor()
            // 壁纸层可能被系统重建过：SC 失效或父 leash 签名变化都要重挂。
            if (mounts.any { !it.sc.isValid } || isLeashStale()) {
                log("壁纸层已失效或 leash 变化 → 重新挂载")
                val k = key
                val s = runningScope
                val d = runningDisplay
                val slot = sourceSlot
                val ctx2 = appCtx
                if (ctx2 != null) {
                    stopInternal("层失效")
                    handler?.post {
                        if (runningKey == k) {
                            runCatching { startInternal(ctx2, k, s, d, slot); started = true }
                        }
                    }
                }
            } else {
                log("屏幕点亮 → 恢复渲染")
            }
        }
    }

    private fun isUnfoldedForUnlockPlay(m: Meta): Boolean {
        val h = lastAngleHint
        return h < 0f || h >= (m.angleEnd - 15f)
    }

    private fun unlockStride(frames: Int): Int = ((frames - 1) / 24).coerceAtLeast(1)

    private fun unlockSampleSize(): Int = if (frameW >= 1400) 2 else 1

    private fun beginUnlockPlay() {
        val m = meta ?: return
        pos = 0f
        target = 1f
        vel = 0f
        unlockPlaying = true
        unlockMinFrame = 0
        unlockDrawCount = 0
        unlockPlayStartAt = SystemClock.uptimeMillis()
        lastDrawnIndex = -Int.MAX_VALUE
        lastDrawnMix = -1f
        val sample = unlockSampleSize()
        val stride = unlockStride(m.frames)
        ensureFrame(0, sync = true, sampleSize = sample)
        for (s in 1..3) {
            ensureFrame(min(s * stride, m.frames - 1), sync = false, sampleSize = sample)
        }
        log("解锁复用链路 → 从第 0 帧完整播放（${UNLOCK_PLAY_DURATION_MS}ms，步长=$stride，采样=1/$sample）")
    }

    private fun stepUnlockPlay(now: Long) {
        val u = ((now - unlockPlayStartAt) / UNLOCK_PLAY_DURATION_MS.toFloat()).coerceIn(0f, 1f)
        // 轻度缓出：前段明快、末段自然收停在展开末帧
        pos = (u * (1.35f - 0.35f * u)).coerceIn(0f, 1f)
        vel = 1f
        if (u >= 1f) {
            unlockPlaying = false
            pos = 1f
            target = 1f
            vel = 0f
            log("解锁播放完成（共绘制 $unlockDrawCount 帧）")
        }
    }

    private fun stepSpring(dt: Float) {
        val m = meta ?: return
        val w = sqrt(m.stiffness.coerceIn(20f, 1000f))
        val acc = w * w * (target - pos) - 2f * w * vel
        vel += acc * dt
        pos += vel * dt
        if (pos < 0f) { pos = 0f; vel = 0f }
        if (pos > 1f) { pos = 1f; vel = 0f }
        if (abs(target - pos) < 0.0004f && abs(vel) < 0.0015f) {
            pos = target
            vel = 0f
        }
    }

    private fun frameIndexAt(t: Float): Int {
        val m = meta ?: return 0
        if (m.frames <= 1) return 0
        return (t.coerceIn(0f, 1f) * (m.frames - 1)).roundToInt().coerceIn(0, m.frames - 1)
    }

    private fun drawIfNeeded(now: Long) {
        val m = meta ?: return
        val maxIndex = m.frames - 1
        val p = (pos.coerceIn(0f, 1f) * maxIndex)
        if (unlockPlaying) {
            val stride = unlockStride(m.frames)
            val sample = unlockSampleSize()
            val k0 = ((floor(p).toInt() / stride) * stride).coerceIn(0, maxIndex)
            val k1 = min(k0 + stride, maxIndex)
            val span = (k1 - k0).coerceAtLeast(1)
            val mix = if (k0 == k1) 0f else ((p - k0) / span.toFloat()).coerceIn(0f, 1f)
            unlockMinFrame = k0

            ensureFrame(k0, sync = false, sampleSize = sample)
            ensureFrame(k1, sync = false, sampleSize = sample)
            if (pending.size < 4) {
                ensureFrame(min(k1 + stride, maxIndex), sync = false, sampleSize = sample)
                ensureFrame(min(k1 + stride * 2, maxIndex), sync = false, sampleSize = sample)
            }

            val texA = textures[k0] ?: 0
            val texB = textures[k1] ?: 0
            if (texA == 0 && texB == 0) return
            val a = if (texA != 0) texA else texB
            val b = if (texB != 0) texB else a
            val actualMix = if (texA != 0 && texB != 0) mix else 0f
            if (k0 == lastDrawnIndex && abs(actualMix - lastDrawnMix) < 0.002f) return
            drawFrame(a, b, actualMix)
            unlockDrawCount++
            lastDrawnIndex = k0
            lastDrawnMix = actualMix
            evictTextures(k0, budget = maxOf(maxTextures, 6), protectNext = k1)
            return
        }

        val i0 = floor(p).toInt().coerceIn(0, maxIndex)
        val i1 = min(i0 + 1, maxIndex)
        val mix = if (i0 == i1) 0f else (p - i0).coerceIn(0f, 1f)

        val needUpgrade = abs(target - pos) < 0.001f && textureFullRes[i0] == false
        ensureFrame(i0, sync = false, sampleSize = 1, upgradeFullRes = needUpgrade)
        ensureFrame(i1, sync = false, sampleSize = 1)
        if (pending.size < 4) {
            prefetchAround(i0, if (vel >= 0f) 1 else -1)
        }

        val texA = textures[i0] ?: 0
        val texB = textures[i1] ?: 0
        if (texA == 0 && texB == 0) return
        val a = if (texA != 0) texA else texB
        val b = if (texB != 0) texB else a
        val actualMix = if (texA != 0 && texB != 0) mix else 0f
        if (i0 == lastDrawnIndex && abs(actualMix - lastDrawnMix) < 0.002f) return
        drawFrame(a, b, actualMix)
        lastDrawnIndex = i0
        lastDrawnMix = actualMix
        evictTextures(i0)
    }

    private fun drawFrame(texA: Int, texB: Int, mix: Float) {
        val d = display ?: return
        val c = context ?: return
        for (mount in mounts) {
            val es = mount.eglSurface ?: continue
            if (!EGL14.eglMakeCurrent(d, es, es, c)) continue
            GLES20.glViewport(0, 0, screenW, screenH)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glUniform2f(uUvScale, 1f, 1f)
            GLES20.glUniform2f(uUvOffset, 0f, 0f)
            GLES20.glUniform2f(uCropA, cropX, cropY)
            GLES20.glUniform2f(uCropB, cropX, cropY)
            GLES20.glUniform1f(uMix, mix.coerceIn(0f, 1f))
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texA)
            GLES20.glUniform1i(uTexA, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texB)
            GLES20.glUniform1i(uTexB, 1)
            val q = quad ?: continue
            q.position(0)
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            val aUv = GLES20.glGetAttribLocation(program, "aUv")
            if (aPos >= 0) {
                GLES20.glEnableVertexAttribArray(aPos)
                GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 20, q)
            }
            if (aUv >= 0) {
                q.position(3)
                GLES20.glEnableVertexAttribArray(aUv)
                GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 20, q)
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            val sw = EGL14.eglSwapBuffers(d, es)
            if (!sw) log("eglSwapBuffers 失败：0x${Integer.toHexString(EGL14.eglGetError())}")
            val err = GLES20.glGetError()
            if (err != GLES20.GL_NO_ERROR) log("GL error 0x${Integer.toHexString(err)}")
        }
    }

    // ───────────────────────────── 帧纹理 ─────────────────────────────

    private fun ensureFrame(
        index: Int,
        sync: Boolean,
        sampleSize: Int = 1,
        upgradeFullRes: Boolean = false,
    ) {
        val hasTex = textures.containsKey(index)
        if (hasTex && !(upgradeFullRes && textureFullRes[index] == false)) return
        if (index in pending) return
        val m = meta ?: return
        if (index < 0 || index >= m.frames) return
        if (sync) {
            val bmp = decodeFrame(index, sampleSize) ?: return
            uploadFrame(index, bmp, fullRes = sampleSize <= 1, replace = upgradeFullRes)
            return
        }
        pending.add(index)
        val gen = frameGen
        val ctx = appCtx ?: return
        val h = decodeHandler ?: return
        val k = key
        val forUnlock = unlockPlaying && !upgradeFullRes
        h.post {
            // 解锁播放时丢弃已被播头越过的过期帧，确保解码线程始终领先播头
            if (forUnlock && unlockPlaying && index < unlockMinFrame) {
                handler?.post { if (gen == frameGen) pending.remove(index) }
                return@post
            }
            val bmp = decodeFrame(ctx, k, index, sampleSize)
            handler?.post {
                if (gen != frameGen) {
                    bmp?.recycle()
                    return@post
                }
                pending.remove(index)
                if (bmp != null) {
                    uploadFrame(index, bmp, fullRes = sampleSize <= 1, replace = upgradeFullRes)
                    if (upgradeFullRes) {
                        lastDrawnIndex = -Int.MAX_VALUE
                    }
                }
            }
        }
    }

    private fun prefetchAround(center: Int, direction: Int) {
        if (direction >= 0) {
            for (i in 1..2) ensureFrame(center + i, sync = false, sampleSize = 1)
        } else {
            for (i in 1..2) ensureFrame(center - i, sync = false, sampleSize = 1)
        }
    }

    private fun uploadFrame(index: Int, bmp: Bitmap, fullRes: Boolean = true, replace: Boolean = false) {
        val existing = textures[index]
        if (existing != null) {
            if (!replace || textureFullRes[index] == true) {
                bmp.recycle()
                return
            }
            runCatching { GLES20.glDeleteTextures(1, intArrayOf(existing), 0) }
            textures.remove(index)
            textureFullRes.remove(index)
        }
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        textures[index] = t[0]
        textureFullRes[index] = fullRes
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun evictTextures(current: Int, budget: Int = maxTextures, protectNext: Int = current + 1) {
        if (textures.size <= budget) return
        val candidates = textures.keys
            .filter { it != current && it != protectNext && it != current - 1 }
            .sortedByDescending { abs(it - current) }
        for (idx in candidates) {
            if (textures.size <= budget) break
            val tex = textures.remove(idx) ?: continue
            textureFullRes.remove(idx)
            runCatching { GLES20.glDeleteTextures(1, intArrayOf(tex), 0) }
        }
    }

    // ───────────────────────────── 读图 / meta ─────────────────────────────

    private fun readMeta(ctx: Context, key: String): Meta? = runCatching {
        val text = ctx.contentResolver.openInputStream(
            Uri.parse("content://$AUTHORITY/dynamic/$key/meta"),
        )?.bufferedReader()?.use { it.readText() } ?: return null
        val o = JSONObject(text)
        if (o.optString("kind") != "fold") return null
        val frames = o.optInt("frames", 0)
        if (frames <= 1) return null
        Meta(
            frames = frames,
            angleStart = o.optDouble("angleStart", 60.0).toFloat(),
            angleEnd = o.optDouble("angleEnd", 175.0).toFloat(),
            stiffness = o.optInt("stiffness", 200).toFloat(),
            playOnUnlock = o.optBoolean("playOnUnlock", false),
        )
    }.getOrNull()

    private fun readFrameSize(ctx: Context, key: String): Pair<Int, Int> = runCatching {
        val text = ctx.contentResolver.openInputStream(
            Uri.parse("content://$AUTHORITY/dynamic/$key/meta"),
        )?.bufferedReader()?.use { it.readText() } ?: return 0 to 0
        val o = JSONObject(text)
        o.optInt("frameWidth", 0) to o.optInt("frameHeight", 0)
    }.getOrDefault(0 to 0)

    private fun decodeFrame(ctx: Context, k: String, index: Int, sampleSize: Int = 1): Bitmap? = runCatching {
        ctx.contentResolver.openInputStream(
            Uri.parse("content://$AUTHORITY/dynamic/$k/frame/$index"),
        )?.use {
            BitmapFactory.decodeStream(
                it, null,
                BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = sampleSize.coerceAtLeast(1)
                },
            )
        }
    }.getOrNull()

    private fun decodeFrame(index: Int, sampleSize: Int = 1): Bitmap? {
        val ctx = appCtx ?: return null
        return decodeFrame(ctx, key, index, sampleSize)
    }

    // ───────────────────────────── 挂载（与 Alive 同构）─────────────────────────────

    private fun attachToLeash(
        scope: Int,
        allowSharedFallback: Boolean = false,
        finalAttempt: Boolean = false,
    ) {
        val wmgClass = Class.forName("android.view.WindowManagerGlobal", false, javaClass.classLoader)
        val inst = wmgClass.getMethod("getInstance").invoke(null)
        val gw = wmgClass.getMethod(
            "getWallpaperByShowWhenLocked",
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        val txClass = Class.forName(
            "android.view.SurfaceControl\$Transaction", false, javaClass.classLoader,
        )
        val tx = txClass.getConstructor().newInstance()
        val reparent = txClass.getMethod(
            "reparent", android.view.SurfaceControl::class.java, android.view.SurfaceControl::class.java,
        )
        val show = txClass.getMethod("show", android.view.SurfaceControl::class.java)

        fun leashOf(locked: Boolean): Any? {
            val token = runCatching { gw.invoke(inst, 0, locked) }.getOrNull() ?: return null
            return runCatching { token.javaClass.getMethod("getLeash").invoke(token) }.getOrNull()
        }

        val leashes = HashMap<Boolean, Any?>()
        leashes[true] = leashOf(true)
        leashes[false] = leashOf(false)
        val hasLockMount = mounts.any { it.locked }
        val hasDeskMount = mounts.any { !it.locked }
        val separateLock = WallpaperLeash.hasSeparateLockWallpaper(appCtx)
        if (hasLockMount && leashes[true] == null && !finalAttempt) {
            throw IllegalStateException("锁屏壁纸 leash 尚未就绪（桌面 leash=${leashes[false] != null}）")
        }
        if (hasDeskMount && leashes[false] == null) {
            if (leashes[true] == null) {
                throw IllegalStateException("锁屏与桌面壁纸 leash 均未就绪")
            }
            if (separateLock == true && !finalAttempt) {
                throw IllegalStateException("桌面壁纸 leash 尚未就绪（双壁纸模式）")
            }
            if (separateLock == null && !allowSharedFallback && !finalAttempt) {
                throw IllegalStateException("桌面壁纸 leash 暂未就绪，等待确认共用状态")
            }
        }
        val shared = leashes[false] == null && hasDeskMount && leashes[true] != null
        sharedLeash = shared
        val dropDesk = shared && hasLockMount
        val kept = ArrayList<Mount>(mounts.size)
        for (m in mounts) {
            if (dropDesk && !m.locked) {
                log("共用 leash：桌面份丢弃")
                continue
            }
            val leash = leashes[m.locked] ?: leashes[true]
            if (leash == null) {
                log("挂载跳过：showWhenLocked=${m.locked} 没有 leash")
                continue
            }
            runCatching {
                reparent.invoke(tx, m.sc, leash)
                show.invoke(tx, m.sc)
                kept.add(m)
            }.onFailure {
                log("挂载失败：${it.javaClass.simpleName}: ${it.message}")
            }
        }
        layers.mount(tx as android.view.SurfaceControl.Transaction)
        if (kept.size != mounts.size && kept.isNotEmpty()) {
            val drop = mounts.filter { it !in kept }
            layers.discard(drop.map { it.sc })
            for (m in drop) {
                runCatching { m.surface.release() }
                display?.let { d -> m.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } } }
            }
            mounts.clear()
            mounts.addAll(kept)
        }
        check(kept.isNotEmpty()) { "全部目标挂载失败（scope=$scope）" }
        hasLockMountLive = mounts.any { it.locked }
        hasDeskMountLive = mounts.any { !it.locked }
        attachedLeashSig = WallpaperLeash.signature(javaClass.classLoader)
        log("挂载完成：${mounts.size} 层（lock=${mounts.count { it.locked }}）")
    }

    private fun attachToLeashWithRetry(scope: Int) {
        var attempt = 0
        while (true) {
            try {
                attachToLeash(
                    scope,
                    allowSharedFallback = attempt >= 4,
                    finalAttempt = attempt >= 23,
                )
                if (attempt > 0) log("挂载重试成功（第 ${attempt + 1} 次）")
                return
            } catch (e: IllegalStateException) {
                if (!layers.acceptingLayers) throw e
                attempt++
                if (attempt >= 24) {
                    log("挂载重试耗尽（24 次），判启动失败：${e.message}")
                    throw e
                }
                if (attempt == 1 || attempt % 4 == 0) {
                    log("壁纸层未就绪（$attempt/24），250ms 后重试：${e.message}")
                }
                try {
                    Thread.sleep(250L)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
            }
        }
    }

    // ───────────────────────────── GL 编译 ─────────────────────────────

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs) ?: return 0
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs) ?: return 0
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] != GLES20.GL_TRUE) {
            log("link 失败：${GLES20.glGetProgramInfoLog(p)}")
            return 0
        }
        return p
    }

    private fun compile(type: Int, src: String): Int? {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] != GLES20.GL_TRUE) {
            log("shader 编译失败：${GLES20.glGetShaderInfoLog(s)}")
            return null
        }
        return s
    }

    private val QUAD = floatArrayOf(
        -1f, 1f, 0f, 0f, 0f,
        1f, 1f, 0f, 1f, 0f,
        -1f, -1f, 0f, 0f, 1f,
        1f, -1f, 0f, 1f, 1f,
    )

    private const val VERT = """
attribute vec3 aPos;
attribute vec2 aUv;
uniform vec2 uUvScale;
uniform vec2 uUvOffset;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPos, 1.0);
    vUv = aUv * uUvScale + uUvOffset;
}
"""

    private const val FRAG = """
precision highp float;
varying vec2 vUv;
uniform sampler2D uTexA;
uniform sampler2D uTexB;
uniform float uMix;
uniform vec2 uCropA;
uniform vec2 uCropB;
void main() {
    vec2 uvA = (vUv - 0.5) * uCropA + 0.5;
    vec2 uvB = (vUv - 0.5) * uCropB + 0.5;
    gl_FragColor = mix(texture2D(uTexA, uvA), texture2D(uTexB, uvB), clamp(uMix, 0.0, 1.0));
}
"""
}
