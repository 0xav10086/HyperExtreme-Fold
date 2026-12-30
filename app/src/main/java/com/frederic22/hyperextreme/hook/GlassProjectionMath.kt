package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// Core projection math, motion filters, hold/return gates, fold pose latch,
// screen fade and custom display-switch model adapted from GlassProjection / TabFold
// (MIT License: Copyright (c) 2026 spideytznn and GlassProjection contributors;
//  Copyright (c) 2026 6ZLeo and TabFold contributors;
//  inspired by Elijah Semyonov's foldable paper projection concept).

import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal object GlassProjectionMath {
    const val LEAF_WIDTH = 0.073f
    const val HEIGHT = 0.16f
    const val CROP_PER_DEGREE = 0.004f
    const val INNER_SPILL_FRACTION = 0.22f
    const val OUTER_HINGE_DISTANCE_FRACTION = 0.18f
    const val DEFAULT_STRETCH_PERCENT = 100
    const val MAX_STRETCH_PERCENT = 125

    // MIX Fold 3 (babylon) natural flat calibration (rawAngle ≈ 176.0°, reference 178.0°).
    // DUAL_FLAT_ENTER_DEGREES is kept below 175.0° so unlocking flat at ~175° never falsely enters state 5.
    const val NATURAL_FLAT_REFERENCE = 178.0f
    const val DUAL_FLAT_ENTER_DEGREES = 173.5f
    const val DUAL_FLAT_EXIT_DEGREES = 177.5f
    const val DUAL_CLOSED_ENTER_DEGREES = 1.5f
    const val DUAL_CLOSED_EXIT_DEGREES = 0.5f
    const val FLAT_ENTER_MARGIN = 2.5f
    const val FLAT_SENSOR_DEADBAND = 3.0f

    const val STATE_CLOSED = 0
    const val STATE_HALF_OPENED = 2
    const val STATE_OPENED = 3
    const val STATE_DUAL_INNER_PRIMARY = 5
    const val STATE_DUAL_OUTER_PRIMARY = 6

    const val HANDOFF_OPEN_START = 170.5f
    const val HANDOFF_OPEN_END = 177.5f
    const val HANDOFF_CLOSE_START = 7.5f
    const val HANDOFF_CLOSE_END = 0.5f

    /**
     * Endpoint S-curve pre-dimming for dual-screen primary handoff:
     * - state 6 (outer primary -> inner opened): 170.5° -> 177.5° smoothly dims 0 -> 1;
     * - state 5 (inner primary -> outer closed): 7.5° -> 0.5° smoothly dims 0 -> 1;
     * - state 5 unfolding (> 7.5°) stays at 0f (5 -> 3 requires no primary swap).
     */
    fun dualHandoffDarkness(angle: Float, activeDeviceState: Int, enabled: Boolean): Float {
        if (!enabled || !angle.isFinite()) return 0f
        return when (activeDeviceState) {
            STATE_DUAL_OUTER_PRIMARY -> {
                if (angle <= HANDOFF_OPEN_START) 0f
                else smoothUnit((angle - HANDOFF_OPEN_START) / (HANDOFF_OPEN_END - HANDOFF_OPEN_START))
            }
            STATE_DUAL_INNER_PRIMARY -> {
                if (angle >= HANDOFF_CLOSE_START) 0f
                else smoothUnit((HANDOFF_CLOSE_START - angle) / (HANDOFF_CLOSE_START - HANDOFF_CLOSE_END))
            }
            else -> 0f
        }
    }

    /**
     * Complementary secondary-display geometry guard:
     * - Under state 5 (inner primary), Display 1 MUST be the outer panel (min/max < 0.6);
     * - Under state 6 (outer primary), Display 1 MUST be the inner panel (min/max > 0.7 && min >= 1500).
     * Rejects stale Display 1 sizes during swap transitions and falls back to cached physical dimensions.
     */
    fun resolveSecondaryDisplaySize(
        rawW: Int,
        rawH: Int,
        rawRotation: Int,
        activeDeviceState: Int,
        primaryInner: Boolean,
        knownOuterW: Int,
        knownOuterH: Int,
        knownInnerW: Int,
        knownInnerH: Int,
    ): SecondaryDisplaySize {
        val expectInner = when (activeDeviceState) {
            STATE_DUAL_INNER_PRIMARY -> false
            STATE_DUAL_OUTER_PRIMARY -> true
            else -> !primaryInner
        }
        if (rawW > 0 && rawH > 0) {
            val minDim = min(rawW, rawH)
            val maxDim = max(rawW, rawH)
            val ratio = minDim.toFloat() / maxDim.toFloat()
            val valid = if (expectInner) {
                ratio > 0.7f && minDim >= 1500
            } else {
                ratio < 0.6f
            }
            if (valid) {
                return SecondaryDisplaySize(rawW, rawH, rawRotation and 3, expectInner, corrected = false)
            }
        }
        return if (expectInner) {
            SecondaryDisplaySize(knownInnerW, knownInnerH, 0, inner = true, corrected = true)
        } else {
            SecondaryDisplaySize(knownOuterW, knownOuterH, 0, inner = false, corrected = true)
        }
    }

    /**
     * Cross-aspect canonical UV mapping (mirrors GLSL `FOLD_FRAG` `at()`):
     * - Wide source -> narrow dest (e.g. inner 1916×2160 -> outer 1080×2520): keeps full height (sy == py)
     *   and center-crops horizontally; NEVER compresses Y axis.
     * - Narrow source -> wide dest (e.g. outer 1080×2520 -> inner 1916×2160): centered equal-height projection
     *   with soft blurred side wings indicated by [CrossAspectUv.inside].
     */
    fun mapCrossAspectUv(
        px: Float,
        py: Float,
        srcW: Float,
        srcH: Float,
        srcTurn: Int,
        dstW: Float,
        dstH: Float,
        dstTurn: Int,
    ): CrossAspectUv {
        val dstSizeW = if (dstTurn and 1 == 0) dstW else dstH
        val dstSizeH = if (dstTurn and 1 == 0) dstH else dstW
        val srcSizeW = if (srcTurn and 1 == 0) srcW else srcH
        val srcSizeH = if (srcTurn and 1 == 0) srcH else srcW
        val dstAspect = dstSizeW / max(dstSizeH, 1f)
        val srcAspect = srcSizeW / max(srcSizeH, 1f)
        if (dstAspect > srcAspect * 1.005f) {
            val w = srcAspect / dstAspect
            val sx = (px - 0.5f) / w + 0.5f
            val edge = min(sx, 1f - sx)
            val inside = smoothUnit((edge + 0.02f) / 0.035f)
            return CrossAspectUv(sx, py, inside)
        }
        if (srcAspect > dstAspect * 1.005f) {
            val s = dstAspect / srcAspect
            val sx = (px - 0.5f) * s + 0.5f
            return CrossAspectUv(sx, py, 1f)
        }
        return CrossAspectUv(px, py, 1f)
    }

    fun secondaryProjectionTilt(angle: Float, blocked: Boolean): Float =
        if (blocked || !angle.isFinite()) 0f else min(angle, 180f - angle).coerceIn(0f, 24f)

    fun clampStretchPercent(percent: Int): Int = percent.coerceIn(0, MAX_STRETCH_PERCENT)

    fun clampStartAngle(angle: Int): Int = angle.coerceIn(1, 30)

    fun smoothUnit(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun followAngle(
        current: Float,
        target: Float,
        elapsedMs: Long,
        inner: Boolean,
        responsiveness: Float = 0f,
    ): Float {
        if (!target.isFinite()) return current
        if (!current.isFinite()) return target
        val onsetAngle = if (inner) 180f - target else target
        val visibleOnset = smoothUnit((onsetAngle - 2f) / 2f) * (1f - smoothUnit((onsetAngle - 9f) / 5f))
        var timeConstantMs = 12.0 + 12.0 * (1f - smoothUnit((onsetAngle - 10f) / 4f)) + 48.0 * visibleOnset
        timeConstantMs += (12.0 - timeConstantMs) * responsiveness.coerceIn(0f, 1f)
        val step = (1.0 - exp(-max(0L, elapsedMs) / timeConstantMs)).toFloat()
        return current + (target - current) * step
    }

    fun openingAmount(angle: Float, startAngle: Int, physicallyBlocked: Boolean): Float {
        if (physicallyBlocked || !angle.isFinite()) return 0f
        return smoothUnit((angle - clampStartAngle(startAngle)) / 8f)
    }

    fun endpointOpacity(angle: Float, inner: Boolean, startAngle: Int, physicallyBlocked: Boolean): Float {
        val opening = openingAmount(angle, startAngle, physicallyBlocked)
        if (opening == 0f) return 0f
        return if (inner) min(opening, smoothUnit((175f - angle) / 10f)) else opening
    }

    fun onsetMotion(endpoint: Float, entry: Float): Float {
        if (!endpoint.isFinite() || !entry.isFinite()) return 0f
        return endpoint.coerceIn(0f, 1f) * entry.coerceIn(0f, 1f)
    }

    fun onsetOpacity(endpoint: Float): Float = if (endpoint.isFinite() && endpoint > 0f) 1f else 0f

    fun tilt(angle: Float, inner: Boolean): Float =
        (if (inner) 180f - angle else angle).coerceIn(0f, 85f)

    fun effectTilt(angle: Float, inner: Boolean, startAngle: Int, physicallyBlocked: Boolean): Float {
        val opening = openingAmount(angle, startAngle, physicallyBlocked)
        return if (opening == 0f) 0f else tilt(angle, inner) * opening
    }

    fun cropFraction(angle: Float, inner: Boolean, stretchPercent: Int = DEFAULT_STRETCH_PERCENT): Float =
        if (angle.isFinite()) tilt(angle, inner) * CROP_PER_DEGREE * (clampStretchPercent(stretchPercent) / 100f) else 0f

    /**
     * 计算逻辑屏幕到规范竖屏（铰链垂直）的旋转步数（0..3）。
     * - MIX Fold 3（babylon）内屏原生竖屏 `1916×2160`（偶旋转时 sw <= sh），故内外屏均为 `rotation % 4`；
     * - 原生横屏内屏机型（如 lhasa `2364×1672`，偶旋转时 sw > sh）自动采用 `(rotation + 1) % 4`。
     */
    fun turn(inner: Boolean, rotation: Int, screenWidth: Int, screenHeight: Int): Int {
        val rot = rotation and 3
        if (!inner) return rot
        val landscapeNative = if (rot % 2 == 0) screenWidth > screenHeight else screenHeight > screenWidth
        return if (landscapeNative) (rot + 1) and 3 else rot
    }
}

/** Preserve slow integer-step smoothing; shorten lag only for deliberate movement. */
internal class GlassAdaptiveAngleFollow {
    private var frameAt = 0L
    private var changeAt = 0L
    private var runAt = 0L
    private var boostAt = 0L
    private var target = Float.NaN
    private var runDistance = 0f
    private var boost = 0f
    private var direction = 0

    fun reset(now: Long, value: Float) {
        frameAt = now
        changeAt = now
        runAt = now
        boostAt = now
        target = value
        runDistance = 0f
        boost = 0f
        direction = 0
    }

    fun update(now: Long, current: Float, next: Float, inner: Boolean): Float {
        if (!next.isFinite()) return current
        if (!target.isFinite()) {
            reset(now, next)
            return next
        }
        val elapsed = max(0L, now - frameAt)
        val delta = next - target
        var strength = boost * max(0f, 1f - (now - boostAt) / 120f)
        if (delta != 0f) {
            val sign = if (delta > 0f) 1 else -1
            if (sign != direction || now - changeAt > 120L || now - runAt > 120L) {
                runAt = changeAt
                runDistance = 0f
            }
            runDistance += abs(delta)
            direction = sign
            val speed = runDistance * 1000f / max(16L, now - runAt)
            var measured = if (runDistance >= 3f) ((speed - 30f) / 90f).coerceIn(0f, 1f) else 0f
            if (abs(delta) >= 4f) measured = 1f
            strength = max(strength, measured)
            boost = strength
            boostAt = now
            target = next
            changeAt = now
        }
        frameAt = now
        return GlassProjectionMath.followAngle(current, next, elapsed, inner, strength)
    }
}

/** Visual-only endpoint return; control/pose telemetry stays physically gated. */
internal class GlassAngleMotion {
    private var angle = Float.NaN
    private var flatFrom = 0f
    private var flatAt = 0L
    private var flat = false
    private val follower = GlassAdaptiveAngleFollow()

    fun update(
        now: Long,
        target: Float,
        inner: Boolean,
        blocked: Boolean,
        fullyOpened: Boolean,
        sceneChanged: Boolean,
    ): Float {
        val nextFlat = inner && fullyOpened
        if (!target.isFinite()) {
            follower.reset(now, target)
            angle = Float.NaN
            flat = false
            return angle
        }
        if (sceneChanged || !angle.isFinite() || hardBlocked(blocked, fullyOpened, inner)) {
            follower.reset(now, target)
            angle = if (nextFlat) 180f else target
            flatFrom = angle
            flatAt = now
            flat = nextFlat
            return angle
        }
        if (nextFlat) {
            follower.reset(now, target)
            if (!flat) {
                flatFrom = angle
                flatAt = now
            }
            val t = ((now - flatAt) / FLAT_RETURN_MS.toFloat()).coerceIn(0f, 1f)
            angle = flatFrom + (180f - flatFrom) * t * t * (3f - 2f * t)
        } else if (!flat) {
            angle = follower.update(now, angle, target, inner)
        } else {
            follower.reset(now, target)
        }
        flat = nextFlat
        return angle
    }

    companion object {
        const val FLAT_RETURN_MS = 100L

        fun hardBlocked(blocked: Boolean, fullyOpened: Boolean, inner: Boolean): Boolean =
            blocked && !(fullyOpened && inner)
    }
}

/** Join the untransformed desktop before following an already nonzero sensor pose. */
internal class GlassEntrance {
    private var active = false
    private var started = 0L
    private var duration = 180

    fun update(
        now: Long,
        visible: Boolean,
        sceneChanged: Boolean,
        sceneStartedAt: Long = now,
        handoffDuration: Int = 180,
    ): Float {
        if (!visible) {
            active = false
            return 0f
        }
        if (!active || sceneChanged) {
            active = true
            duration = if (sceneChanged) max(1, handoffDuration) else 180
            started = if (sceneChanged) sceneStartedAt.coerceIn(now - duration, now) else now
        }
        val t = ((now - started) / duration.toFloat()).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** Sliding-window hover detection: returns true once angle stays within 10° for windowMs. */
internal class GlassFoldHoldGate {
    private data class Sample(val time: Long, val angle: Float)

    private var windowMs = 3000L
    private var startAngle = 1
    private val samples = ArrayDeque<Sample>()
    private var held = false
    private var anchor = 0f
    private var last = -1L

    fun configure(seconds: Int, startDeg: Int) {
        val nextMs = seconds.coerceIn(0, 10) * 1000L
        val nextStart = GlassProjectionMath.clampStartAngle(startDeg)
        if (nextMs != windowMs || nextStart != startAngle) {
            windowMs = nextMs
            startAngle = nextStart
            samples.clear()
            last = -1L
            if (nextMs == 0L) held = false
        }
    }

    fun update(now: Long, angle: Float, eligible: Boolean): Boolean {
        if (windowMs == 0L) {
            reset()
            return false
        }
        if (!eligible || !angle.isFinite() || angle <= startAngle || angle >= 175f) {
            reset()
            return false
        }
        if (last >= 0L && (now < last || now - last > 1000L)) reset()
        last = now
        if (held) {
            if (abs(angle - anchor) <= SWING) return true
            held = false
            samples.clear()
        }
        samples.addLast(Sample(now, angle))
        val cutoff = now - windowMs
        while (samples.size > 1) {
            val first = samples.removeFirst()
            if (samples.peekFirst()!!.time > cutoff) {
                samples.addFirst(first)
                break
            }
        }
        val oldest = samples.peekFirst() ?: return false
        if (now - oldest.time < windowMs) return false
        var minA = Float.POSITIVE_INFINITY
        var maxA = Float.NEGATIVE_INFINITY
        for (s in samples) {
            minA = min(minA, s.angle)
            maxA = max(maxA, s.angle)
        }
        if (maxA - minA <= SWING) {
            held = true
            anchor = angle
            samples.clear()
        }
        return held
    }

    fun reset() {
        samples.clear()
        held = false
        last = -1L
    }

    companion object {
        private const val SWING = 10f
    }
}

/** Time-based return of projection geometry to the undeformed screen plane. */
internal class GlassFoldReturnMotion {
    private var initialized = false
    private var held = false
    private var started = 0L
    private var from = 1f
    private var target = 1f

    fun update(now: Long, suspended: Boolean, physicallyBlocked: Boolean): Float {
        if (physicallyBlocked) {
            initialized = false
            return 0f
        }
        if (!initialized) {
            initialized = true
            held = suspended
            from = if (suspended) 0f else 1f
            target = from
            started = now
        }
        if (held != suspended) {
            from = value(now)
            held = suspended
            target = if (suspended) 0f else 1f
            started = now
        }
        return value(now)
    }

    private fun value(now: Long): Float {
        val denom = if (held) 220f else 160f
        val t = ((now - started) / denom).coerceIn(0f, 1f)
        val ease = t * t * (3f - 2f * t)
        return from + (target - from) * ease
    }

    companion object {
        fun coverage(amount: Float): Float {
            val t = (amount / 0.15f).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }
}

/** Angle-led pre-switch dim, blackout backing, layout-gated wait, then smooth reveal. */
internal class GlassScreenFade {
    private var phase = IDLE
    private var direction = 0
    private var open = 60
    private var close = 120
    private var extreme = Float.NaN
    private var dark = 0f
    private var cancelFrom = 0f
    private var initialized = false
    private var previousInner = false
    private var backing = false
    private var targetInner = false
    private var serial = 0L
    private var token = 0L
    private var switchedAt = 0L
    private var phaseAt = 0L
    private var crossedAt = -1L

    fun configure(opening: Int, closing: Int) {
        val o = opening.coerceIn(5, 175)
        val c = closing.coerceIn(2, 170)
        if (open != o || close != c) {
            open = o
            close = c
            direction = 0
            extreme = Float.NaN
            if (phase == APPROACH) {
                phase = CANCEL
                cancelFrom = dark
                phaseAt = -1L
            }
        }
    }

    private fun track(angle: Float) {
        if (angle <= 3f || angle >= 175f) {
            direction = if (angle <= 3f) 1 else -1
            extreme = angle
            return
        }
        if (!extreme.isFinite()) extreme = angle
        if (direction > 0) {
            extreme = max(extreme, angle)
            if (extreme - angle >= 3f) {
                direction = -1
                extreme = angle
            }
        } else if (direction < 0) {
            extreme = min(extreme, angle)
            if (angle - extreme >= 3f) {
                direction = 1
                extreme = angle
            }
        } else if (angle - extreme >= 3f) {
            direction = 1
            extreme = angle
        } else if (extreme - angle >= 3f) {
            direction = -1
            extreme = angle
        }
    }

    fun update(now: Long, angle: Float, inner: Boolean, enabled: Boolean, held: Boolean, minHoldMs: Long = 0L) {
        val switched = initialized && previousInner != inner
        initialized = true
        previousInner = inner
        if (!enabled || !angle.isFinite()) {
            phase = IDLE
            dark = 0f
            backing = false
            direction = 0
            extreme = Float.NaN
            return
        }
        track(angle)
        if (switched) {
            phase = WAIT
            token = ++serial
            switchedAt = now
            phaseAt = now
            dark = 1f
            backing = true
            crossedAt = -1L
        }
        if (phase == WAIT) {
            dark = 1f
            backing = true
            val effectiveMaxWait = max(MAX_WAIT_MS, minHoldMs.coerceIn(0L, 800L) + MAX_WAIT_MS)
            if (now - switchedAt >= effectiveMaxWait) {
                phase = REVEAL
                phaseAt = now
            } else {
                return
            }
        }
        if (phase == REVEAL) {
            dark = 1f - GlassProjectionMath.smoothUnit((now - phaseAt) / REVEAL_MS.toFloat())
            if (dark <= 0f) {
                dark = 0f
                phase = IDLE
                backing = false
            } else {
                return
            }
        }
        if (phase == CANCEL) {
            if (phaseAt < 0L) phaseAt = now
            dark = cancelFrom * (1f - GlassProjectionMath.smoothUnit((now - phaseAt) / CANCEL_MS.toFloat()))
            if (dark <= 0f) {
                dark = 0f
                phase = IDLE
                backing = false
            } else {
                return
            }
        }
        val toward = if (inner) direction < 0 else direction > 0
        val lead = if (inner) min(LEAD_DEGREES, (175 - close).toFloat().coerceAtLeast(1f))
        else min(LEAD_DEGREES, (open - 3).toFloat().coerceAtLeast(1f))
        val progress = if (inner) (close + lead - angle) / lead else (angle - (open - lead)) / lead
        if (phase == APPROACH && (!toward || held || targetInner == inner)) {
            phase = CANCEL
            phaseAt = now
            cancelFrom = dark
            return
        }
        if (phase == IDLE && toward && !held && progress > 0f) {
            phase = APPROACH
            targetInner = !inner
            crossedAt = -1L
        }
        if (phase == APPROACH) {
            dark = GlassProjectionMath.smoothUnit(progress)
            backing = dark >= 1f
            if (dark >= 1f) {
                if (crossedAt < 0L) crossedAt = now
                if (now - crossedAt >= MAX_WAIT_MS) {
                    phase = CANCEL
                    phaseAt = now
                    cancelFrom = dark
                    direction = 0
                    extreme = angle
                }
            } else {
                crossedAt = -1L
            }
        } else {
            dark = 0f
            backing = false
        }
    }

    fun token(): Long = if (phase == WAIT) token else 0L
    fun startedAt(): Long = switchedAt
    fun darkness(): Float = dark
    fun active(): Boolean = phase != IDLE
    fun backing(): Boolean = backing

    fun contentReady(expected: Long, now: Long): Boolean {
        if (phase != WAIT || token != expected) return false
        phase = REVEAL
        phaseAt = now
        dark = 1f
        return true
    }

    fun reset() {
        phase = IDLE
        dark = 0f
        backing = false
        direction = 0
        extreme = Float.NaN
        initialized = false
    }

    companion object {
        const val LEAD_DEGREES = 8f
        const val REVEAL_MS = 160L
        const val CANCEL_MS = 90L
        const val MAX_WAIT_MS = 900L
        private const val IDLE = 0
        private const val APPROACH = 1
        private const val WAIT = 2
        private const val REVEAL = 3
        private const val CANCEL = 4
    }
}

/** Geometry and fresh-source heuristic; never mistakes a reused texture for post-switch readiness. */
internal class GlassCoverLayoutReady {
    private var token = 0L
    private var stableAt = 0L
    private var key = ""
    private var freshFrames = 0
    private var ready = false

    fun update(
        now: Long,
        nextToken: Long,
        started: Long,
        geometry: String,
        on: Boolean,
        valid: Boolean,
        fresh: Boolean,
        minimumWait: Long,
    ): Boolean {
        if (nextToken == 0L) {
            token = 0L
            key = ""
            freshFrames = 0
            ready = false
            return false
        }
        if (token != nextToken || key != geometry || !on || !valid) {
            token = nextToken
            key = geometry
            stableAt = now
            freshFrames = 0
            ready = false
        }
        if (!on || !valid) return false
        if (fresh) freshFrames++
        ready = ready || (now - started >= minimumWait && now - stableAt >= 120L && freshFrames >= 2 && fresh)
        return ready
    }

    fun reset() {
        token = 0L
        key = ""
        freshFrames = 0
        ready = false
    }
}

internal data class SecondaryDisplaySize(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val inner: Boolean,
    val corrected: Boolean,
)

internal data class CrossAspectUv(
    val sx: Float,
    val sy: Float,
    val inside: Float,
)

/**
 * Dual-screen primary-display handoff blackout fade controller:
 * - Follows endpoint 7° S-curve ([GlassProjectionMath.dualHandoffDarkness]) during slow motion;
 * - Provides 90ms fast fade-out fallback for rapid slams on actual primary-display swaps only
 *   (in-app 5 -> -1 unfold does NOT swap primary display and NEVER triggers blackout);
 * - Once dimmed for a requested swap, locks in [HOLD_FOR_SWAP] (dark = 1f) until physical `swapped`
 *   arrives (with 900ms safety timeout), preventing "black -> flash -> black" double-blinks;
 * - After physical primary swap, holds black until target frame is stable (80ms min / 280ms max),
 *   then reveals smoothly once over 180ms.
 */
internal class GlassDualHandoffFade {
    private var phase = IDLE
    private var dark = 0f
    private var startDark = 0f
    private var phaseAt = 0L
    private var holdStartedAt = 0L
    private var switchedAt = 0L
    private var stableAt = -1L
    private var lastGeom = ""
    private var initialized = false
    private var lastInner = false
    private var lastState = -1
    private var lastFiniteAngle = Float.NaN

    fun reset() {
        phase = IDLE
        dark = 0f
        startDark = 0f
        phaseAt = 0L
        holdStartedAt = 0L
        switchedAt = 0L
        stableAt = -1L
        lastGeom = ""
        initialized = false
        lastInner = false
        lastState = -1
        lastFiniteAngle = Float.NaN
    }

    fun update(
        now: Long,
        angle: Float,
        inner: Boolean,
        activeDeviceState: Int,
        geometry: String,
        freshFrame: Boolean,
        enabled: Boolean,
        inApp: Boolean,
        closeAngle: Int,
        minHoldMs: Long = 0L,
    ): Float {
        if (!enabled) {
            val prev = initialized
            val prevAngle = if (angle.isFinite()) angle else lastFiniteAngle
            reset()
            initialized = prev
            lastInner = inner
            lastState = activeDeviceState
            lastGeom = geometry
            lastFiniteAngle = prevAngle
            return 0f
        }

        val prevInner = lastInner
        val prevState = lastState
        val effAngle = if (angle.isFinite()) angle else lastFiniteAngle
        if (angle.isFinite()) lastFiniteAngle = angle
        val swapped = initialized && prevInner != inner
        val swapRequested = initialized && !swapped && (
            (prevState == GlassProjectionMath.STATE_DUAL_INNER_PRIMARY &&
                activeDeviceState == GlassProjectionMath.STATE_CLOSED && prevInner) ||
                (prevState == GlassProjectionMath.STATE_DUAL_INNER_PRIMARY &&
                    activeDeviceState < 0 && prevInner && effAngle.isFinite() && effAngle < 90f) ||
                (prevState == GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY &&
                    activeDeviceState != GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY &&
                    !prevInner && effAngle.isFinite() && effAngle >= 90f) ||
                (prevState != GlassProjectionMath.STATE_DUAL_INNER_PRIMARY &&
                    activeDeviceState == GlassProjectionMath.STATE_DUAL_INNER_PRIMARY && !prevInner) ||
                (prevState != GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY &&
                    activeDeviceState == GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY && prevInner)
            )
        initialized = true
        lastInner = inner
        lastState = activeDeviceState

        if (swapped) {
            phase = WAIT
            switchedAt = now
            phaseAt = now
            stableAt = -1L
            lastGeom = geometry
            dark = 1f
            return 1f
        }

        when (phase) {
            HOLD_FOR_SWAP -> {
                if (now - holdStartedAt >= HOLD_FOR_SWAP_MAX_MS) {
                    phase = REVEAL
                    phaseAt = now
                    startDark = 1f
                }
                dark = 1f
                return 1f
            }
            WAIT -> {
                if (geometry != lastGeom) {
                    lastGeom = geometry
                    stableAt = now
                } else if (freshFrame && stableAt < 0L) {
                    stableAt = now
                }
                val holdMs = minHoldMs.coerceIn(0L, 800L)
                val effectiveMinWait = max(MIN_WAIT_MS, holdMs)
                val effectiveMaxWait = max(MAX_WAIT_MS, holdMs + MAX_WAIT_MS)
                val waited = now - switchedAt
                val stableReady = waited >= effectiveMinWait && stableAt >= 0L && (now - stableAt) >= STABLE_MS
                if (stableReady || waited >= effectiveMaxWait) {
                    phase = REVEAL
                    phaseAt = now
                    startDark = 1f
                }
                dark = 1f
                return 1f
            }
            REVEAL -> {
                if (swapRequested) {
                    val prevDark = max(dark, GlassProjectionMath.dualHandoffDarkness(angle, activeDeviceState, true))
                    if (prevDark >= 0.99f) {
                        phase = HOLD_FOR_SWAP
                        holdStartedAt = now
                        dark = 1f
                        return 1f
                    }
                    phase = RAPID_DIM
                    phaseAt = now
                    holdStartedAt = now
                    startDark = prevDark
                    dark = prevDark
                    return dark
                }
                val t = ((now - phaseAt) / REVEAL_MS.toFloat()).coerceIn(0f, 1f)
                dark = startDark * (1f - GlassProjectionMath.smoothUnit(t))
                if (t >= 1f) {
                    phase = IDLE
                    dark = 0f
                }
                return dark
            }
            RAPID_DIM -> {
                val endpoint = GlassProjectionMath.dualHandoffDarkness(angle, activeDeviceState, true)
                val t = ((now - phaseAt) / RAPID_DIM_MS.toFloat()).coerceIn(0f, 1f)
                val ramp = startDark + (1f - startDark) * GlassProjectionMath.smoothUnit(t)
                dark = max(endpoint, ramp)
                if (t >= 1f || dark >= 0.999f) {
                    phase = HOLD_FOR_SWAP
                    dark = 1f
                    return 1f
                }
                return dark
            }
        }

        if (swapRequested) {
            val prevDark = max(dark, GlassProjectionMath.dualHandoffDarkness(angle, activeDeviceState, true))
            if (prevDark >= 0.99f) {
                phase = HOLD_FOR_SWAP
                holdStartedAt = now
                dark = 1f
                return 1f
            }
            phase = RAPID_DIM
            phaseAt = now
            holdStartedAt = now
            startDark = prevDark
            dark = prevDark
            return dark
        }
        dark = GlassProjectionMath.dualHandoffDarkness(angle, activeDeviceState, true)
        return dark
    }

    fun isBlackout(): Boolean = phase == HOLD_FOR_SWAP || phase == WAIT || dark >= 0.999f

    fun isRevealing(): Boolean = phase == REVEAL

    fun active(): Boolean = phase != IDLE || dark > 0.001f

    fun darkness(): Float = dark

    companion object {
        const val RAPID_DIM_MS = 90L
        const val HOLD_FOR_SWAP_MAX_MS = 900L
        const val MIN_WAIT_MS = 80L
        const val STABLE_MS = 60L
        const val MAX_WAIT_MS = 280L
        const val REVEAL_MS = 180L
        private const val IDLE = 0
        private const val WAIT = 1
        private const val REVEAL = 2
        private const val RAPID_DIM = 3
        private const val HOLD_FOR_SWAP = 4
    }
}

/**
 * Directional display-state handoff:
 * - Single-screen mode (`dualScreen=false`): opening >= openAngle -> 2, closing <= closeAngle -> 0, -1 releases.
 * - Dual-screen mode (`dualScreen=true`):
 *   - Home/lockscreen (`inApp=false`): endpoint handoff (`0 -> 6 -> 3`, `3 -> 5 -> 0`), never swaps mid-fold;
 *   - In-app (`inApp=true`): opening >= openAngle jumps straight to `5` (`5 -> 3` zero blackout);
 *     closing <= closeAngle switches symmetrically to `6` when `closeAngle > 5` (native outer UI,
 *     zero blackout on `6 -> 0`), or falls back to `0` when `closeAngle <= 5`.
 */
internal class GlassEarlyDisplayModel {
    private var state = -1
    private var direction = 0
    private var extreme = Float.NaN
    private var openAngle = 60
    private var closeAngle = 120
    private var dualScreen = false

    fun configure(open: Int, close: Int, dualScreen: Boolean = false) {
        val o = open.coerceIn(5, 175)
        val c = close.coerceIn(2, 170)
        if (o == openAngle && c == closeAngle && this.dualScreen == dualScreen) return
        openAngle = o
        closeAngle = c
        this.dualScreen = dualScreen
        state = -1
        direction = 0
        extreme = Float.NaN
    }

    fun update(angle: Float, allowed: Boolean, primaryInner: Boolean, inApp: Boolean = false): Int {
        if (!allowed || !angle.isFinite()) {
            reset()
            return state
        }
        if (dualScreen) {
            return updateDual(angle, primaryInner, inApp)
        }
        if (angle <= 3f || angle >= 175f) {
            direction = if (angle <= 3f) 1 else -1
            extreme = angle
            state = -1
            return state
        }
        if (state < 0) state = if (primaryInner) 2 else 0
        trackDirection(angle)
        if (direction > 0 && angle >= openAngle) state = 2
        else if (direction < 0 && angle <= closeAngle) state = 0
        return state
    }

    private fun updateDual(angle: Float, primaryInner: Boolean, inApp: Boolean): Int {
        val inDual = state == GlassProjectionMath.STATE_DUAL_INNER_PRIMARY ||
            state == GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY
        if (inDual) {
            if (angle <= GlassProjectionMath.DUAL_CLOSED_EXIT_DEGREES ||
                angle >= GlassProjectionMath.DUAL_FLAT_EXIT_DEGREES
            ) {
                direction = if (angle <= GlassProjectionMath.DUAL_CLOSED_EXIT_DEGREES) 1 else -1
                extreme = angle
                state = -1
                return state
            }
        } else if (state < 0) {
            if (angle < GlassProjectionMath.DUAL_CLOSED_ENTER_DEGREES ||
                angle > GlassProjectionMath.DUAL_FLAT_ENTER_DEGREES
            ) {
                direction = if (angle < GlassProjectionMath.DUAL_CLOSED_ENTER_DEGREES) 1 else -1
                extreme = angle
                return -1
            }
            // Entered mid-fold from an endpoint
            if (inApp) {
                state = if (primaryInner && closeAngle > 5 && angle <= closeAngle) {
                    GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY
                } else if (primaryInner || angle >= openAngle) {
                    GlassProjectionMath.STATE_DUAL_INNER_PRIMARY
                } else {
                    GlassProjectionMath.STATE_CLOSED
                }
            } else {
                state = if (primaryInner) {
                    GlassProjectionMath.STATE_DUAL_INNER_PRIMARY
                } else {
                    GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY
                }
            }
        } else if (state == GlassProjectionMath.STATE_CLOSED &&
            angle <= GlassProjectionMath.DUAL_CLOSED_EXIT_DEGREES
        ) {
            direction = 1
            extreme = angle
            state = -1
            return state
        }

        trackDirection(angle)

        if (inApp) {
            val wantOpenToInner = when (state) {
                GlassProjectionMath.STATE_CLOSED -> direction >= 0 && angle >= openAngle
                GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY -> direction > 0 && angle >= openAngle
                else -> false
            }
            if (wantOpenToInner) {
                state = GlassProjectionMath.STATE_DUAL_INNER_PRIMARY
            } else if (state == GlassProjectionMath.STATE_DUAL_INNER_PRIMARY &&
                direction < 0 && angle <= closeAngle
            ) {
                state = if (closeAngle > 5) {
                    GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY
                } else {
                    GlassProjectionMath.STATE_CLOSED
                }
            }
        }
        // Desktop/lockscreen (`!inApp`) keeps current dual state (6 or 5) until endpoint hysteresis releases to -1
        return state
    }

    private fun trackDirection(angle: Float) {
        if (!extreme.isFinite()) extreme = angle
        if (direction > 0) {
            extreme = max(extreme, angle)
            if (extreme - angle >= 3f) {
                direction = -1
                extreme = angle
            }
        } else if (direction < 0) {
            extreme = min(extreme, angle)
            if (angle - extreme >= 3f) {
                direction = 1
                extreme = angle
            }
        } else if (angle - extreme >= 3f) {
            direction = 1
            extreme = angle
        } else if (extreme - angle >= 3f) {
            direction = -1
            extreme = angle
        }
    }

    fun reset() {
        state = -1
        direction = 0
        extreme = Float.NaN
    }
}

/**
 * Immutable fold pose fusing `TYPE_HINGE_ANGLE` (36) + `xiaomi.sensor.fold_status` (33171087).
 * Validated on MIX Fold 3 (`babylon`):
 *   - values[0]: coarse fold (1=CLOSED, 0=OPENED)
 *   - values[1]: raw hinge angle
 *   - values[2]: magnetic physical contact (0=closed/touching, 1=separated)
 *   - values[4]: posture (0=<30°, 1=30-89°, 2=90-159° HALF_OPENED, 3=>=160° OPENED)
 */
internal class GlassFoldPose private constructor(
    val rawAngle: Float,
    val foldStatus: Int,
    val contactStatus: Int,
    val postureStatus: Int,
    wasFlat: Boolean,
    private val angleAt: Long,
    private val foldAt: Long,
    private val closedAt: Long,
    private val physicalRequired: Boolean,
) {
    val flatLatched: Boolean = run {
        val enterThreshold = GlassProjectionMath.NATURAL_FLAT_REFERENCE - GlassProjectionMath.FLAT_ENTER_MARGIN
        val exitThreshold = enterThreshold - GlassProjectionMath.FLAT_SENSOR_DEADBAND
        val postureOk = postureStatus == 3 || postureStatus == -2
        if (closed() || !postureOk) {
            false
        } else if (wasFlat) {
            !rawAngle.isFinite() || rawAngle > exitThreshold
        } else {
            rawAngle.isFinite() && rawAngle >= enterThreshold
        }
    }

    constructor(physicalSensor: Boolean, contactSupported: Boolean) : this(
        rawAngle = Float.NaN,
        foldStatus = if (physicalSensor) -1 else -2,
        contactStatus = if (physicalSensor && contactSupported) -1 else -2,
        postureStatus = if (physicalSensor && contactSupported) -1 else -2,
        wasFlat = false,
        angleAt = 0L,
        foldAt = 0L,
        closedAt = 0L,
        physicalRequired = physicalSensor && contactSupported,
    )

    fun withAngle(angle: Float, at: Long): GlassFoldPose {
        if (!angle.isFinite() || angle < 0f || angle > 180f || at <= angleAt) return this
        var closure = closedAt
        if (contactStatus >= 0 && foldStatus == 1 && postureStatus == 0 && angle <= 1f && at >= foldAt) {
            closure = at
        }
        return GlassFoldPose(
            rawAngle = angle,
            foldStatus = foldStatus,
            contactStatus = contactStatus,
            postureStatus = postureStatus,
            wasFlat = flatLatched,
            angleAt = at,
            foldAt = foldAt,
            closedAt = closure,
            physicalRequired = physicalRequired,
        )
    }

    fun withFoldEvent(values: FloatArray?, at: Long): GlassFoldPose {
        if (foldStatus == -2 || values == null || values.isEmpty() || at <= foldAt) return this
        val validFold = values[0] == 0f || values[0] == 1f
        val fold = if (validFold) values[0].toInt() else foldStatus
        var contact = contactStatus
        var posture = postureStatus
        var closure = closedAt
        if (contactStatus != -2 && values.size >= 11) {
            val validContact = values[2] == 0f || values[2] == 1f
            val validPosture = values[4] == 0f || values[4] == 1f || values[4] == 2f || values[4] == 3f
            if (validContact) contact = values[2].toInt()
            if (validPosture) posture = values[4].toInt()
            if (validContact && contact == 0) {
                closure = max(closure, at)
            } else if (validContact && contact == 1 && validFold && validPosture && at > closure &&
                ((values[1].isFinite() && values[1] > 1f && values[1] <= 180f) || fold == 0)
            ) {
                closure = 0L
            }
            if (contact >= 0 && fold == 1 && posture == 0 && rawAngle.isFinite() && rawAngle <= 1f && angleAt >= at) {
                closure = max(closure, angleAt)
            }
        }
        return GlassFoldPose(
            rawAngle = rawAngle,
            foldStatus = fold,
            contactStatus = contact,
            postureStatus = posture,
            wasFlat = flatLatched,
            angleAt = angleAt,
            foldAt = at,
            closedAt = closure,
            physicalRequired = physicalRequired,
        )
    }

    fun closedLatched(): Boolean = closedAt > 0L

    private fun closed(): Boolean =
        (physicalRequired && foldStatus == -2) ||
            closedLatched() ||
            (if (contactStatus >= 0) contactStatus == 0 else foldStatus == -1 || foldStatus == 1)

    fun fullyOpened(): Boolean = flatLatched

    fun blocksProjection(): Boolean = closed() || fullyOpened()

    fun angle(): Float = when {
        closed() -> 0f
        fullyOpened() -> 180f
        else -> rawAngle
    }
}

/** Keep short endpoint reversals warm; detach capture only after a quiet endpoint. */
internal class GlassRenderIdleGate {
    private var quietAt = -1L
    private var clear = false
    var clearFrame = false
        private set

    fun update(now: Long, visible: Boolean, fadeActive: Boolean, sceneChanged: Boolean): Boolean {
        val idle = !visible && !fadeActive
        clearFrame = false
        if (!idle) {
            quietAt = -1L
            clear = false
            return false
        }
        if (quietAt < 0L) quietAt = now
        clearFrame = !clear || sceneChanged
        clear = true
        return true
    }

    fun detach(now: Long): Boolean = quietAt >= 0L && now - quietAt >= DETACH_DELAY_MS

    fun reset() {
        quietAt = -1L
        clear = false
        clearFrame = false
    }

    companion object {
        const val DETACH_DELAY_MS = 200L
    }
}

/** Identical source + identical final parameters need no new output buffer. */
internal class GlassRenderDrawGate {
    private var initialized = false
    private var inner = false
    private var fade = false
    private var width = 0
    private var height = 0
    private var turn = 0
    private var tilt = 0f
    private var crop = 0f
    private var opacity = 0f
    private var darkness = 0f
    private var strength = 0f
    var parametersChanged = false
        private set

    fun draw(
        sourceChanged: Boolean,
        force: Boolean,
        w: Int,
        h: Int,
        r: Int,
        inside: Boolean,
        fading: Boolean,
        t: Float,
        c: Float,
        o: Float,
        d: Float,
        s: Float,
    ): Boolean {
        parametersChanged = !initialized || width != w || height != h || turn != r ||
            inner != inside || fade != fading ||
            tilt != t || crop != c || opacity != o || darkness != d || strength != s
        initialized = true
        width = w
        height = h
        turn = r
        inner = inside
        fade = fading
        tilt = t
        crop = c
        opacity = o
        darkness = d
        strength = s
        return sourceChanged || force || parametersChanged
    }

    fun reset() {
        initialized = false
    }
}
