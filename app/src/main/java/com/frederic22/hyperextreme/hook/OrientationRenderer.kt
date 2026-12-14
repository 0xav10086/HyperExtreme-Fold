package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「方向壁纸」渲染器（1.1.4，新增，2026-12-14，0xav10086）。
//
// 内屏专用（锁屏 / 桌面 / 双槽复用全局链）：
//   * 最多 4 张方向图：0=竖屏(0°) / 1=横屏左(90°) / 2=竖屏倒置(180°) / 3=横屏右(270°)；
//     未配置的方向自动按就近方向回退，全部 4 张一次性上传 GPU，切换零解码延迟；
//   * 支持两种触发方式：
//       - followSensor=true（默认）：监听重力/加速度传感器（平面重力 >= 3.5 m/s²，平放桌面不乱跳），
//         带 ±15° 滞回与 180ms 稳定防抖，即使系统关闭自动旋转也能随手持方向平滑切换；
//       - followSensor=false：仅跟随系统 Display.rotation 切换；
//   * 内屏发生物理旋转（1916×2160 ↔ 2160×1916）时，在 GL 线程原子重建新尺寸 SurfaceControl
//     并按每张图的独立宽高比做 center-crop 铺满，先出首帧再同事务替换旧层，零闪烁、零错位。

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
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
import android.provider.Settings
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import com.frederic22.hyperextreme.data.MaskPrefs
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

internal object OrientationRenderer {

    private const val TAG = "ORIENT"
    private const val AUTHORITY = "io.github.bemlyav86happy.hyperextreme.fold.provider"
    private const val FLAT_GRAVITY_MIN = 3.5f
    private const val SWITCH_HYSTERESIS_DEG = 60f // 45° + 15° 滞回防边界抖动
    private const val CANDIDATE_SETTLE_MS = 180L

    private fun log(msg: String) = HookRuntime.log("$TAG $msg")

    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    @Volatile
    private var runningKey: String? = null

    @Volatile
    private var runningScope = Int.MIN_VALUE

    @Volatile
    private var runningDisplay = Int.MIN_VALUE

    @Volatile
    private var started = false

    private val lock = Any()
    private var lastStartRunnable: Runnable? = null

    private fun ensureThread() {
        synchronized(lock) {
            if (thread == null) {
                thread = HandlerThread("he-orient-gl").apply { isDaemon = true; start() }
                handler = Handler(thread!!.looper)
            }
        }
    }

    fun start(ctx: Context, key: String, scope: Int, displayId: Int, sourceSlot: String) {
        if (key.isEmpty()) return
        if (runningKey == key && runningScope == scope && runningDisplay == displayId && started) return
        runningKey = key
        runningScope = scope
        runningDisplay = displayId
        ensureThread()
        val h = handler ?: return
        val appCtx = ctx.applicationContext ?: ctx
        lastStartRunnable?.let { h.removeCallbacks(it) }
        val r = Runnable {
            if (runningKey != key || runningScope != scope || runningDisplay != displayId) return@Runnable
            stopInternal("restart")
            try {
                startInternal(appCtx, key, scope, displayId, sourceSlot)
                started = true
            } catch (t: Throwable) {
                log("启动失败：${t.javaClass.simpleName}: ${t.message}")
                stopInternal("启动失败")
            }
        }
        lastStartRunnable = r
        h.post(r)
    }

    fun stop() {
        runningKey = null
        runningScope = Int.MIN_VALUE
        runningDisplay = Int.MIN_VALUE
        val h = handler ?: return
        lastStartRunnable?.let { h.removeCallbacks(it) }
        h.post { stopInternal("stop") }
    }

    fun onDisplaySizeChanged() {
        val h = handler ?: return
        h.post { handleDisplayChanged() }
    }

    fun isRunning(): Boolean = started && runningKey != null

    fun isHealthy(expectedScope: Int): Boolean {
        if (!isRunning() || runningScope != expectedScope) return false
        val needLock = expectedScope != MaskPrefs.SPATIAL_SCOPE_DESKTOP
        val needDesk = expectedScope != MaskPrefs.SPATIAL_SCOPE_LOCK && !sharedLeash
        if (needLock && !hasLockMountLive) return false
        if (needDesk && !hasDeskMountLive) return false
        return !isLeashStale()
    }

    fun isLeashStale(): Boolean {
        val old = attachedLeashSig ?: return false
        val now = WallpaperLeash.signature(javaClass.classLoader) ?: return false
        return now != old
    }

    // ───────────────────────────── 运行态（仅 GL 线程）─────────────────────────────

    private class Meta(
        val orientMask: Int,
        val fadeMs: Long,
        val followSensor: Boolean,
    )

    private class Mount(
        val locked: Boolean,
        var sc: SurfaceControl,
        var surface: Surface,
        var eglSurface: EGLSurface?,
    )

    private val layers = WallpaperLayerCleanup("ORIENT")
    private var mountRequest = 0L
    private val mounts = ArrayList<Mount>(2)

    @Volatile private var attachedLeashSig: String? = null
    @Volatile private var sharedLeash = false
    @Volatile private var hasLockMountLive = false
    @Volatile private var hasDeskMountLive = false

    private var appCtx: Context? = null
    private var key = ""
    private var sourceSlot = ""
    private var meta: Meta? = null

    private var screenW = 0
    private var screenH = 0
    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglConfig: EGLConfig? = null

    private var program = 0
    private var uTexA = -1
    private var uTexB = -1
    private var uCropA = -1
    private var uCropB = -1
    private var uRotA = -1
    private var uRotB = -1
    private var uMix = -1
    private var quad: FloatBuffer? = null

    // 4 方向已解析纹理槽：texIds[d] 与 texAspect[d]（未配方向映射到就近已配方向，共享纹理 id）
    private val ownTexIds = IntArray(4)
    private val resolvedTex = IntArray(4)
    private val resolvedAspect = FloatArray(4) { 1f }

    @Volatile private var lastKnownDir = 0
    private var currentDir = 0
    private var fromDir = 0
    private var lastDisplayRot = 0
    @Volatile private var forced180 = false
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var pendingThawRunnable: Runnable? = null
    @Volatile private var pendingThawTarget = -1
    private var transitionStartAt = 0L
    private var transitioning = false

    private var candidateDir = -1
    private var candidateSince = 0L

    private var sensorManager: SensorManager? = null
    private var gravitySensor: Sensor? = null
    private var sensorRegistered = false
    private var displayManager: DisplayManager? = null
    private var displayListenerRegistered = false

    private var interactive = true
    private var lastInteractiveCheck = 0L
    private var tickScheduled = false

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val m = meta ?: return
            if (!started || !interactive || !m.followSensor) return
            val gx = event.values.getOrNull(0) ?: return
            val gy = event.values.getOrNull(1) ?: return
            if (hypot(gx.toDouble(), gy.toDouble()) < FLAT_GRAVITY_MIN) {
                candidateDir = -1
                return
            }
            // 与 Android OrientationEventListener 同一坐标系：
            // 0°=竖屏(dir 0), 270°=横屏左(ROTATION_90, dir 1), 180°=倒置(dir 2), 90°=横屏右(ROTATION_270, dir 3)
            val x = -gx
            val y = -gy
            var deg = 90f - (atan2((-y).toDouble(), x.toDouble()) * 180.0 / PI).toFloat()
            while (deg >= 360f) deg -= 360f
            while (deg < 0f) deg += 360f

            val curCenter = dirCenterDeg(currentDir)
            if (angularDist(deg, curCenter) <= SWITCH_HYSTERESIS_DEG) {
                candidateDir = -1
                return
            }
            val nextDir = closestDir(deg)
            val now = SystemClock.uptimeMillis()
            if (nextDir != candidateDir) {
                candidateDir = nextDir
                candidateSince = now
            } else if (now - candidateSince >= CANDIDATE_SETTLE_MS) {
                candidateDir = -1
                switchToDir(nextDir, "sensor(${deg.toInt()}°)")
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            handleDisplayChanged()
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            tickScheduled = false
            val now = SystemClock.uptimeMillis()
            try {
                if (now - lastInteractiveCheck >= 500L) {
                    lastInteractiveCheck = now
                    refreshInteractive()
                }
                if (interactive && transitioning) {
                    val m = meta
                    val dur = (m?.fadeMs ?: 300L).coerceAtLeast(1L)
                    val t = ((now - transitionStartAt) / dur.toFloat()).coerceIn(0f, 1f)
                    val ease = t * t * (3f - 2f * t)
                    drawFrame(fromDir, currentDir, ease)
                    if (t >= 1f) {
                        transitioning = false
                        fromDir = currentDir
                    }
                }
            } catch (t: Throwable) {
                log("绘制异常：${t.javaClass.simpleName}: ${t.message}")
            }
            scheduleNext()
        }
    }

    private fun scheduleNext() {
        if (!started || tickScheduled) return
        tickScheduled = true
        val delay = if (interactive && transitioning) 16L else 500L
        handler?.postDelayed(tickRunnable, delay)
    }

    // ───────────────────────────── 启动 / 停止 ─────────────────────────────

    private fun startInternal(ctx: Context, key: String, scope: Int, displayId: Int, slot: String) {
        appCtx = ctx
        this.key = key
        sourceSlot = slot
        runningDisplay = displayId
        transitioning = false
        candidateDir = -1
        interactive = true
        lastInteractiveCheck = 0L

        val m = readMeta(ctx, key) ?: throw IllegalStateException("方向壁纸 meta 读不出来")
        meta = m

        val screenSize = HookRuntime.wallpaperScreenSize()
        screenW = screenSize.width
        screenH = screenSize.height
        if (screenW <= 0 || screenH <= 0) throw IllegalStateException("屏幕尺寸异常")

        // 一、EGL
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) { "eglInitialize 失败" }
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
            EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, configs, 0, 1, num, 0) && num[0] > 0,
        ) { "eglChooseConfig 失败" }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )

        // 二、创建 SurfaceControl 挂载目标
        val wantLock = scope != MaskPrefs.SPATIAL_SCOPE_DESKTOP
        val wantDesk = scope != MaskPrefs.SPATIAL_SCOPE_LOCK
        mountRequest = layers.requestStart()
        layers.begin(mountRequest)
        for (locked in booleanArrayOf(true, false)) {
            if (locked && !wantLock) continue
            if (!locked && !wantDesk) continue
            val sc = SurfaceControl.Builder()
                .setName(if (locked) "he-orient-lock" else "he-orient-desk")
                .setBufferSize(screenW, screenH)
                .build()
            layers.track(sc)
            val surface = Surface(sc)
            val es = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0,
            )
            mounts.add(Mount(locked, sc, surface, es))
        }
        check(mounts.isNotEmpty()) { "没有可挂载目标（scope=$scope）" }
        check(EGL14.eglMakeCurrent(eglDisplay, mounts[0].eglSurface, mounts[0].eglSurface, eglContext)) {
            "eglMakeCurrent 失败"
        }

        // 三、着色器与 quad
        program = buildProgram(VERT, FRAG)
        check(program != 0) { "shader 编译失败" }
        uTexA = GLES20.glGetUniformLocation(program, "uTexA")
        uTexB = GLES20.glGetUniformLocation(program, "uTexB")
        uCropA = GLES20.glGetUniformLocation(program, "uCropA")
        uCropB = GLES20.glGetUniformLocation(program, "uCropB")
        uRotA = GLES20.glGetUniformLocation(program, "uRotA")
        uRotB = GLES20.glGetUniformLocation(program, "uRotB")
        uMix = GLES20.glGetUniformLocation(program, "uMix")
        quad = ByteBuffer.allocateDirect(QUAD.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(QUAD); position(0) }

        // 四、一次性加载所有已配置方向纹理（最多 4 张）
        loadAllDirectionTextures(ctx, key, m.orientMask)

        // 五、确定初始方向并绘制首帧
        displayManager = ctx.getSystemService(DisplayManager::class.java)
        val sysRot = currentDisplayRotation()
        lastDisplayRot = sysRot
        forced180 = false
        currentDir = if (m.followSensor) lastKnownDir.coerceIn(0, 3) else sysRot
        if (!m.followSensor) lastKnownDir = currentDir
        fromDir = currentDir
        drawFrame(currentDir, currentDir, 1f)

        // 六、挂载到壁纸 leash + 注册监听
        attachToLeashWithRetry(scope)
        registerDisplayListener()
        if (m.followSensor) {
            sensorManager = ctx.getSystemService(SensorManager::class.java)
            gravitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            registerSensor()
        }
        started = true
        scheduleNext()
        log(
            "已启动 key=$key scope=$scope 屏幕=${screenW}×$screenH mask=0x${m.orientMask.toString(16)} " +
                "followSensor=${m.followSensor} fadeMs=${m.fadeMs} initDir=$currentDir slot=$sourceSlot",
        )
    }

    private fun stopInternal(reason: String) {
        if (!started && eglDisplay == null && mounts.isEmpty()) return
        started = false
        handler?.removeCallbacks(tickRunnable)
        tickScheduled = false
        if (forced180) restoreSystemRotation(Surface.ROTATION_0, "stop:$reason")
        unregisterSensor()
        unregisterDisplayListener()
        sensorManager = null
        gravitySensor = null
        displayManager = null

        for (m in mounts) {
            runCatching { m.surface.release() }
            eglDisplay?.let { d -> m.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } } }
            m.eglSurface = null
        }
        mounts.clear()
        hasLockMountLive = false
        hasDeskMountLive = false
        attachedLeashSig = null
        sharedLeash = false
        runCatching { layers.detach() }

        if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
        program = 0
        for (i in 0..3) {
            if (ownTexIds[i] != 0) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(ownTexIds[i]), 0) }
                ownTexIds[i] = 0
            }
            resolvedTex[i] = 0
            resolvedAspect[i] = 1f
        }
        eglDisplay?.let { d ->
            runCatching {
                EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            eglContext?.let { c -> runCatching { EGL14.eglDestroyContext(d, c) } }
            runCatching { EGL14.eglTerminate(d) }
        }
        eglContext = null
        eglDisplay = null
        eglConfig = null
        meta = null
        appCtx = null
        log("已停止（$reason）")
    }

    // ───────────────────────────── 方向切换与旋转自适应 ─────────────────────────────

    private fun switchToDir(nextDir: Int, why: String) {
        val d = nextDir.coerceIn(0, 3)
        if (d == currentDir) return
        val prevTex = resolvedTex[currentDir]
        val nextTex = resolvedTex[d]
        fromDir = currentDir
        currentDir = d
        lastKnownDir = d
        // 自动旋转开启时，HyperOS 原生拦截 180° 倒置（mAllowAllRotations=false）；
        // 在内屏补齐 180° 系统旋转，使桌面图标/状态栏/锁屏与壁纸一起翻转，
        // 保持「竖屏/倒竖」与「左横/右横」体验一致；切离 180° 时立即还原自由旋转。
        syncSystem180Rotation(d)
        if (prevTex == nextTex) {
            // 即使复用同一张纹理，若相对屏幕角度变了仍需立即重绘对齐方向
            drawFrame(currentDir, currentDir, 1f)
            log("方向变化 $fromDir → $currentDir（$why，复用同纹理已同步朝向）")
            return
        }
        transitionStartAt = SystemClock.uptimeMillis()
        transitioning = true
        log("方向切换 $fromDir → $currentDir（$why，fade=${meta?.fadeMs ?: 300}ms）")
        drawFrame(fromDir, currentDir, 0f)
        handler?.removeCallbacks(tickRunnable)
        tickScheduled = false
        scheduleNext()
    }

    private fun isAutoRotateEnabled(): Boolean {
        val ctx = appCtx ?: return false
        return runCatching {
            Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        }.getOrDefault(false)
    }

    private fun cancelPendingThaw(): Boolean {
        val r = pendingThawRunnable ?: return false
        mainHandler.removeCallbacks(r)
        pendingThawRunnable = null
        pendingThawTarget = -1
        return true
    }

    private fun syncSystem180Rotation(targetDir: Int) {
        val m = meta ?: return
        if (!m.followSensor) return
        if (targetDir == 2) {
            val hadPendingThaw = cancelPendingThaw()
            if (!forced180 && HookRuntime.isInnerDisplay() && (hadPendingThaw || isAutoRotateEnabled())) {
                if (freezeSystemRotation(Surface.ROTATION_180)) {
                    forced180 = true
                    log("自动旋转开启 → 同步内屏系统方向至 ROTATION_180")
                }
            }
        } else if (forced180) {
            restoreSystemRotation(targetDir, "dir=$targetDir")
        }
    }

    private fun freezeSystemRotation(rotation: Int): Boolean = runCatching {
        val wmg = Class.forName("android.view.WindowManagerGlobal", false, javaClass.classLoader)
        val iwm = wmg.getMethod("getWindowManagerService").invoke(null) ?: return false
        val cls = iwm.javaClass
        val invoked = runCatching {
            cls.getMethod(
                "freezeDisplayRotation",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
            ).invoke(iwm, Display.DEFAULT_DISPLAY, rotation, "he-orient-180")
            true
        }.getOrElse {
            runCatching {
                cls.getMethod(
                    "freezeDisplayRotation",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).invoke(iwm, Display.DEFAULT_DISPLAY, rotation)
                true
            }.getOrElse {
                cls.getMethod("freezeRotation", Int::class.javaPrimitiveType).invoke(iwm, rotation)
                true
            }
        }
        invoked
    }.onFailure {
        log("设置系统旋转($rotation)失败：${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(false)

    private fun thawSystemRotation(reason: String) {
        runCatching {
            val wmg = Class.forName("android.view.WindowManagerGlobal", false, javaClass.classLoader)
            val iwm = wmg.getMethod("getWindowManagerService").invoke(null) ?: return
            val cls = iwm.javaClass
            runCatching {
                cls.getMethod(
                    "thawDisplayRotation",
                    Int::class.javaPrimitiveType,
                    String::class.java,
                ).invoke(iwm, Display.DEFAULT_DISPLAY, "he-orient-restore")
            }.recoverCatching {
                cls.getMethod("thawDisplayRotation", Int::class.javaPrimitiveType)
                    .invoke(iwm, Display.DEFAULT_DISPLAY)
            }.recoverCatching {
                cls.getMethod("thawRotation").invoke(iwm)
            }
            log("已恢复系统自由旋转（reason=$reason）")
        }.onFailure {
            log("恢复系统自由旋转失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun restoreSystemRotation(targetRot: Int, reason: String) {
        forced180 = false
        cancelPendingThaw()
        val rot = targetRot.coerceIn(0, 3)
        // 必须先 freeze 到目标方向并等 WMS 提交该次旋转后再 thaw（立即连调会被 WMS 合并而滞留在 180°）。
        // 挂载到 SystemUI 主线程（mainHandler），确保即便 GL 线程已在 stopInternal 中退出也能可靠释放。
        freezeSystemRotation(rot)
        pendingThawTarget = rot
        val r = Runnable {
            pendingThawRunnable = null
            pendingThawTarget = -1
            if (!forced180) {
                thawSystemRotation("$reason/target=$rot")
            }
        }
        pendingThawRunnable = r
        mainHandler.postDelayed(r, 380L)
    }

    private fun handleDisplayChanged() {
        if (!started) return
        val m = meta ?: return
        val sysRot = currentDisplayRotation()
        val rotChanged = sysRot != lastDisplayRot
        lastDisplayRot = sysRot
        // 目标还原旋转已由 WMS 提交后，尽快解除锁定回到 USER_ROTATION_FREE
        val thawTarget = pendingThawTarget
        if (thawTarget >= 0 && sysRot == thawTarget && !forced180) {
            if (cancelPendingThaw()) {
                val r = Runnable {
                    pendingThawRunnable = null
                    pendingThawTarget = -1
                    if (!forced180) thawSystemRotation("settled=$sysRot")
                }
                pendingThawRunnable = r
                mainHandler.postDelayed(r, 80L)
            }
        }
        if (!m.followSensor && sysRot != currentDir) {
            switchToDir(sysRot, "displayRot=$sysRot")
        }
        val sz = HookRuntime.wallpaperScreenSize()
        if (sz.width > 0 && sz.height > 0 && (sz.width != screenW || sz.height != screenH)) {
            resizeMountsAtomically(sz.width, sz.height)
        } else if (rotChanged) {
            // 0° ↔ 180° 时宽高均为 1916×2160，但显示旋转变了，必须立即重绘以对齐相对 UV 旋转
            val mix = if (transitioning) {
                val dur = m.fadeMs.coerceAtLeast(1L)
                val t = ((SystemClock.uptimeMillis() - transitionStartAt) / dur.toFloat()).coerceIn(0f, 1f)
                t * t * (3f - 2f * t)
            } else {
                1f
            }
            drawFrame(fromDir, currentDir, mix)
        }
    }

    /** 内屏竖↔横切换（1916×2160 ↔ 2160×1916）时原地原子重建新尺寸 SurfaceControl，零闪烁。 */
    private fun resizeMountsAtomically(newW: Int, newH: Int) {
        val d = eglDisplay ?: return
        val cfg = eglConfig ?: return
        val ctx = eglContext ?: return
        if (mounts.isEmpty()) return

        val oldW = screenW
        val oldH = screenH
        screenW = newW
        screenH = newH

        val newMounts = ArrayList<Mount>(mounts.size)
        val oldScs = ArrayList<SurfaceControl>(mounts.size)
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal", false, javaClass.classLoader)
            val inst = wmgClass.getMethod("getInstance").invoke(null)
            val gw = wmgClass.getMethod(
                "getWallpaperByShowWhenLocked",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
            fun leashOf(locked: Boolean): SurfaceControl? {
                val token = runCatching { gw.invoke(inst, 0, locked) }.getOrNull() ?: return null
                return runCatching { token.javaClass.getMethod("getLeash").invoke(token) as? SurfaceControl }.getOrNull()
            }
            val lockLeash = leashOf(true)
            val deskLeash = leashOf(false)

            for (old in mounts) {
                val sc = SurfaceControl.Builder()
                    .setName(if (old.locked) "he-orient-lock" else "he-orient-desk")
                    .setBufferSize(newW, newH)
                    .build()
                layers.track(sc)
                val surface = Surface(sc)
                val es = EGL14.eglCreateWindowSurface(d, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
                newMounts.add(Mount(old.locked, sc, surface, es))
                oldScs.add(old.sc)
            }
            // 先在新画布上渲染当前帧，避免切换瞬间露黑
            val mix = if (transitioning) {
                val dur = (meta?.fadeMs ?: 300L).coerceAtLeast(1L)
                val t = ((SystemClock.uptimeMillis() - transitionStartAt) / dur.toFloat()).coerceIn(0f, 1f)
                t * t * (3f - 2f * t)
            } else {
                1f
            }
            for (nm in newMounts) {
                val es = nm.eglSurface ?: continue
                if (EGL14.eglMakeCurrent(d, es, es, ctx)) {
                    renderQuad(fromDir, currentDir, mix)
                    EGL14.eglSwapBuffers(d, es)
                }
            }
            // 同事务挂载新层 + 隐藏移除旧层
            SurfaceControl.Transaction().use { tx ->
                for (nm in newMounts) {
                    val leash = (if (nm.locked) lockLeash else deskLeash) ?: lockLeash ?: continue
                    tx.reparent(nm.sc, leash)
                    tx.setVisibility(nm.sc, true)
                }
                for (osc in oldScs) {
                    if (osc.isValid) {
                        tx.setVisibility(osc, false)
                        tx.reparent(osc, null)
                    }
                }
                tx.apply()
            }
            for (old in mounts) {
                runCatching { old.surface.release() }
                old.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } }
            }
            layers.discard(oldScs)
            mounts.clear()
            mounts.addAll(newMounts)
            attachedLeashSig = WallpaperLeash.signature(javaClass.classLoader)
            log("画布原子重建：${oldW}×$oldH → ${newW}×$newH（dir=$currentDir）")
        } catch (t: Throwable) {
            log("画布重建失败：${t.javaClass.simpleName}: ${t.message}")
            screenW = oldW
            screenH = oldH
            for (nm in newMounts) {
                runCatching { nm.surface.release() }
                nm.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } }
            }
            layers.discard(newMounts.map { it.sc })
        }
    }

    private fun refreshInteractive() {
        val ctx = appCtx ?: return
        val pm = ctx.getSystemService(PowerManager::class.java)
        val now = pm?.isInteractive ?: true
        if (now == interactive) return
        interactive = now
        if (!now) {
            unregisterSensor()
            if (forced180) restoreSystemRotation(Surface.ROTATION_0, "screen_off")
        } else {
            if (meta?.followSensor == true) registerSensor()
            if (mounts.any { !it.sc.isValid } || isLeashStale()) {
                val k = key
                val s = runningScope
                val d = runningDisplay
                val slot = sourceSlot
                val c = appCtx
                if (c != null) {
                    stopInternal("层失效")
                    handler?.post {
                        if (runningKey == k) {
                            runCatching { startInternal(c, k, s, d, slot); started = true }
                        }
                    }
                }
            }
        }
    }

    private fun currentDisplayRotation(): Int = runCatching {
        displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation?.and(3) ?: 0
    }.getOrDefault(0)

    private fun registerSensor() {
        if (sensorRegistered) return
        val sm = sensorManager ?: return
        val s = gravitySensor ?: return
        sensorRegistered = sm.registerListener(sensorListener, s, SensorManager.SENSOR_DELAY_UI, handler)
    }

    private fun unregisterSensor() {
        if (!sensorRegistered) return
        runCatching { sensorManager?.unregisterListener(sensorListener) }
        sensorRegistered = false
    }

    private fun registerDisplayListener() {
        if (displayListenerRegistered) return
        runCatching {
            displayManager?.registerDisplayListener(displayListener, handler)
            displayListenerRegistered = true
        }
    }

    private fun unregisterDisplayListener() {
        if (!displayListenerRegistered) return
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        displayListenerRegistered = false
    }

    // ───────────────────────────── GL 渲染与纹理加载 ─────────────────────────────

    private fun drawFrame(dirA: Int, dirB: Int, mix: Float) {
        val d = eglDisplay ?: return
        val c = eglContext ?: return
        for (m in mounts) {
            val es = m.eglSurface ?: continue
            if (!m.sc.isValid) continue
            if (!EGL14.eglMakeCurrent(d, es, es, c)) continue
            renderQuad(dirA, dirB, mix)
            EGL14.eglSwapBuffers(d, es)
        }
    }

    private fun renderQuad(dirA: Int, dirB: Int, mix: Float) {
        val dA = dirA.coerceIn(0, 3)
        val dB = dirB.coerceIn(0, 3)
        val texA = resolvedTex[dA]
        val texB = resolvedTex[dB]
        if (texA == 0 || texB == 0) return

        val dispRot = currentDisplayRotation()
        val relA = (dA - dispRot) and 3
        val relB = (dB - dispRot) and 3

        val effAspectA = if (relA % 2 == 1) {
            screenH.toFloat() / screenW.coerceAtLeast(1)
        } else {
            screenW.toFloat() / screenH.coerceAtLeast(1)
        }
        val effAspectB = if (relB % 2 == 1) {
            screenH.toFloat() / screenW.coerceAtLeast(1)
        } else {
            screenW.toFloat() / screenH.coerceAtLeast(1)
        }
        val aspA = resolvedAspect[dA]
        val aspB = resolvedAspect[dB]
        val cropAX = if (aspA > effAspectA) effAspectA / aspA else 1f
        val cropAY = if (aspA > effAspectA) 1f else aspA / effAspectA
        val cropBX = if (aspB > effAspectB) effAspectB / aspB else 1f
        val cropBY = if (aspB > effAspectB) 1f else aspB / effAspectB

        GLES20.glViewport(0, 0, screenW, screenH)
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        val q = quad ?: return
        q.position(0)
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, q)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texA)
        GLES20.glUniform1i(uTexA, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texB)
        GLES20.glUniform1i(uTexB, 1)

        GLES20.glUniform2f(uCropA, cropAX, cropAY)
        GLES20.glUniform2f(uCropB, cropBX, cropBY)
        GLES20.glUniform1f(uRotA, relA.toFloat())
        GLES20.glUniform1f(uRotB, relB.toFloat())
        GLES20.glUniform1f(uMix, mix.coerceIn(0f, 1f))
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun loadAllDirectionTextures(ctx: Context, k: String, mask: Int) {
        val rawAspect = FloatArray(4) { 1f }
        var loadedCount = 0
        for (i in 0..3) {
            if ((mask and (1 shl i)) == 0) continue
            val bmp = decodeFrame(ctx, k, i) ?: continue
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            rawAspect[i] = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
            bmp.recycle()
            ownTexIds[i] = t[0]
            loadedCount++
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        check(loadedCount > 0) { "方向壁纸没有解码出任何可用纹理" }

        // 未配置的方向按就近原则回退：竖↔倒竖，左横↔右横，最后兜底任意已配方向
        val fallbackOrder = arrayOf(
            intArrayOf(0, 2, 1, 3),
            intArrayOf(1, 3, 0, 2),
            intArrayOf(2, 0, 1, 3),
            intArrayOf(3, 1, 0, 2),
        )
        for (d in 0..3) {
            val chosen = fallbackOrder[d].first { ownTexIds[it] != 0 }
            resolvedTex[d] = ownTexIds[chosen]
            resolvedAspect[d] = rawAspect[chosen]
        }
    }

    private fun readMeta(ctx: Context, key: String): Meta? = runCatching {
        val text = ctx.contentResolver.openInputStream(
            Uri.parse("content://$AUTHORITY/dynamic/$key/meta"),
        )?.bufferedReader()?.use { it.readText() } ?: return null
        val o = JSONObject(text)
        if (o.optString("kind") != "orient") return null
        val mask = o.optInt("orientMask", 0)
        if (mask == 0) return null
        Meta(
            orientMask = mask,
            fadeMs = o.optLong("fadeMs", 300L).coerceIn(100L, 1000L),
            followSensor = o.optBoolean("followSensor", true),
        )
    }.getOrNull()

    private fun decodeFrame(ctx: Context, k: String, index: Int): Bitmap? = runCatching {
        ctx.contentResolver.openInputStream(
            Uri.parse("content://$AUTHORITY/dynamic/$k/frame/$index"),
        )?.use {
            BitmapFactory.decodeStream(
                it, null,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
            )
        }
    }.getOrNull()

    // ───────────────────────────── 挂载（与 DynamicRenderer 同构）─────────────────────────────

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
        val tx = SurfaceControl.Transaction()

        fun leashOf(locked: Boolean): SurfaceControl? {
            val token = runCatching { gw.invoke(inst, 0, locked) }.getOrNull() ?: return null
            return runCatching { token.javaClass.getMethod("getLeash").invoke(token) as? SurfaceControl }.getOrNull()
        }

        val lockLeash = leashOf(true)
        val deskLeash = leashOf(false)
        val hasLockMount = mounts.any { it.locked }
        val hasDeskMount = mounts.any { !it.locked }
        val separateLock = WallpaperLeash.hasSeparateLockWallpaper(appCtx)
        if (hasLockMount && lockLeash == null && !finalAttempt) {
            throw IllegalStateException("锁屏壁纸 leash 尚未就绪")
        }
        if (hasDeskMount && deskLeash == null) {
            if (lockLeash == null) throw IllegalStateException("锁屏与桌面壁纸 leash 均未就绪")
            if (separateLock == true && !finalAttempt) throw IllegalStateException("桌面壁纸 leash 尚未就绪")
            if (separateLock == null && !allowSharedFallback && !finalAttempt) {
                throw IllegalStateException("桌面壁纸 leash 暂未就绪")
            }
        }
        val shared = deskLeash == null && hasDeskMount && lockLeash != null
        sharedLeash = shared
        val dropDesk = shared && hasLockMount
        val kept = ArrayList<Mount>(mounts.size)
        for (m in mounts) {
            if (dropDesk && !m.locked) continue
            val leash = (if (m.locked) lockLeash else deskLeash) ?: lockLeash ?: continue
            tx.reparent(m.sc, leash)
            tx.setVisibility(m.sc, true)
            kept.add(m)
        }
        layers.mount(tx)
        if (kept.size != mounts.size && kept.isNotEmpty()) {
            val drop = mounts.filter { it !in kept }
            layers.discard(drop.map { it.sc })
            for (m in drop) {
                runCatching { m.surface.release() }
                eglDisplay?.let { d -> m.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } } }
            }
            mounts.clear()
            mounts.addAll(kept)
        }
        check(kept.isNotEmpty()) { "全部目标挂载失败（scope=$scope）" }
        hasLockMountLive = mounts.any { it.locked }
        hasDeskMountLive = mounts.any { !it.locked }
        attachedLeashSig = WallpaperLeash.signature(javaClass.classLoader)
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
                return
            } catch (e: IllegalStateException) {
                if (!layers.acceptingLayers) throw e
                attempt++
                if (attempt >= 24) throw e
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    throw e
                }
            }
        }
    }

    // ───────────────────────────── 角度辅助 & 着色器 ─────────────────────────────

    private fun dirCenterDeg(dir: Int): Float = when (dir) {
        1 -> 270f
        2 -> 180f
        3 -> 90f
        else -> 0f
    }

    private fun angularDist(a: Float, b: Float): Float {
        var d = abs(a - b) % 360f
        if (d > 180f) d = 360f - d
        return d
    }

    private fun closestDir(deg: Float): Int {
        var best = 0
        var bestDist = 999f
        for (d in 0..3) {
            val dist = angularDist(deg, dirCenterDeg(d))
            if (dist < bestDist) {
                bestDist = dist
                best = d
            }
        }
        return best
    }

    private fun buildProgram(vert: String, frag: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vert)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, frag)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compileShader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    private val QUAD = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)

    private const val VERT = """
        attribute vec2 aPos;
        varying vec2 vUv;
        void main() {
            gl_Position = vec4(aPos, 0.0, 1.0);
            vUv = vec2((aPos.x + 1.0) * 0.5, (1.0 - aPos.y) * 0.5);
        }
    """

    private const val FRAG = """
        precision highp float;
        uniform sampler2D uTexA;
        uniform sampler2D uTexB;
        uniform vec2 uCropA;
        uniform vec2 uCropB;
        uniform float uRotA;
        uniform float uRotB;
        uniform float uMix;
        varying vec2 vUv;
        vec2 rotUv(vec2 p, float r) {
            if (r < 0.5) return p;
            if (r < 1.5) return vec2(p.y, 1.0 - p.x);
            if (r < 2.5) return vec2(1.0 - p.x, 1.0 - p.y);
            return vec2(1.0 - p.y, p.x);
        }
        void main() {
            vec2 uvA = (rotUv(vUv, uRotA) - 0.5) * uCropA + 0.5;
            vec2 uvB = (rotUv(vUv, uRotB) - 0.5) * uCropB + 0.5;
            vec4 ca = texture2D(uTexA, uvA);
            vec4 cb = texture2D(uTexB, uvB);
            gl_FragColor = mix(ca, cb, uMix);
        }
    """
}
