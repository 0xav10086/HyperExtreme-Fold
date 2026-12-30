package com.frederic22.hyperextreme.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassProjectionMathTest {

    @Test
    fun dualScreenHomeEndpointHandoffAndHysteresis() {
        val model = GlassEarlyDisplayModel()
        model.configure(open = 5, close = 2, dualScreen = true)

        // Fully closed -> releases override (-1)
        assertEquals(-1, model.update(0.0f, allowed = true, primaryInner = false, inApp = false))
        assertEquals(-1, model.update(1.4f, allowed = true, primaryInner = false, inApp = false))

        // Open past 1.5° on home -> enters state 6 (outer primary + inner secondary)
        assertEquals(6, model.update(2.0f, allowed = true, primaryInner = false, inApp = false))
        // Mid-fold stays in state 6 (no primary swap on home/lockscreen)
        assertEquals(6, model.update(45.0f, allowed = true, primaryInner = false, inApp = false))
        assertEquals(6, model.update(130.0f, allowed = true, primaryInner = false, inApp = false))
        // Stays in state 6 until exit threshold 177.5°
        assertEquals(6, model.update(177.2f, allowed = true, primaryInner = false, inApp = false))
        assertEquals(-1, model.update(177.5f, allowed = true, primaryInner = false, inApp = false))

        // Closing from flat -> stays -1 above 173.5°, enters state 5 at <= 173.5°
        assertEquals(-1, model.update(175.0f, allowed = true, primaryInner = true, inApp = false))
        assertEquals(-1, model.update(173.6f, allowed = true, primaryInner = true, inApp = false))
        assertEquals(5, model.update(173.5f, allowed = true, primaryInner = true, inApp = false))
        assertEquals(5, model.update(173.0f, allowed = true, primaryInner = true, inApp = false))
        // Mid-fold stays in state 5
        assertEquals(5, model.update(60.0f, allowed = true, primaryInner = true, inApp = false))
        assertEquals(5, model.update(1.0f, allowed = true, primaryInner = true, inApp = false))
        // Releases back to closed (-1) at <= 0.5°
        assertEquals(-1, model.update(0.5f, allowed = true, primaryInner = true, inApp = false))
    }

    @Test
    fun dualScreenInAppDirectSwitchAndClose() {
        val model = GlassEarlyDisplayModel()
        model.configure(open = 5, close = 2, dualScreen = true)

        // Start closed in app
        assertEquals(-1, model.update(0.0f, allowed = true, primaryInner = false, inApp = true))
        // Open between 1.5° and 5° -> state 0 until reaching openAngle 5°
        assertEquals(0, model.update(3.0f, allowed = true, primaryInner = false, inApp = true))
        // Cross 5° -> jumps straight to state 5 (inner primary + outer live mirror)
        assertEquals(5, model.update(5.0f, allowed = true, primaryInner = false, inApp = true))
        // Mid-fold stays state 5; unfolding to 177.5° releases cleanly to state 3 with no swap
        assertEquals(5, model.update(100.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(-1, model.update(177.6f, allowed = true, primaryInner = true, inApp = true))

        // Closing from flat -> enters state 5, returns to state 0 at closeAngle 2°
        assertEquals(5, model.update(170.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(5, model.update(3.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(0, model.update(2.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(-1, model.update(0.4f, allowed = true, primaryInner = false, inApp = true))
    }

    @Test
    fun naturalFlatLatchMatchesMixFold3Calibration() {
        var pose = GlassFoldPose(physicalSensor = true, contactSupported = true)
        val foldOpen = floatArrayOf(0f, 176f, 1f, 0f, 3f, 0f, 0f, 0f, 0f, 0f, 0f)
        pose = pose.withFoldEvent(foldOpen, at = 100L)
        pose = pose.withAngle(175.0f, at = 200L)
        assertFalse("175.0° should not yet latch flat (threshold 175.5°)", pose.flatLatched)

        pose = pose.withAngle(176.0f, at = 300L)
        assertTrue("176.0° should latch flat on MIX Fold 3", pose.flatLatched)
        assertEquals(180f, pose.angle(), 0.001f)

        // Sensor deadband 3.0°: 173.0° stays latched (>= 172.5°)
        pose = pose.withAngle(173.0f, at = 400L)
        assertTrue("173.0° should stay flat-latched within 3.0° deadband", pose.flatLatched)

        // Dropping below 172.5° releases flat latch
        pose = pose.withAngle(172.0f, at = 500L)
        assertFalse("172.0° should release flat latch", pose.flatLatched)
        assertEquals(172.0f, pose.angle(), 0.001f)
    }

    @Test
    fun dualHandoffDarknessSCurveAndDisabledFlag() {
        // Disabled always returns 0f
        assertEquals(0f, GlassProjectionMath.dualHandoffDarkness(177.0f, 6, enabled = false), 0.001f)
        assertEquals(0f, GlassProjectionMath.dualHandoffDarkness(1.0f, 5, enabled = false), 0.001f)

        // State 6 opening endpoint: 170.5° -> 177.5°
        assertEquals(0f, GlassProjectionMath.dualHandoffDarkness(170.5f, 6, enabled = true), 0.001f)
        assertEquals(0.5f, GlassProjectionMath.dualHandoffDarkness(174.0f, 6, enabled = true), 0.001f)
        assertEquals(1f, GlassProjectionMath.dualHandoffDarkness(177.5f, 6, enabled = true), 0.001f)

        // State 5 closing endpoint: 7.5° -> 0.5°; unfolding > 7.5° stays 0f
        assertEquals(0f, GlassProjectionMath.dualHandoffDarkness(170.0f, 5, enabled = true), 0.001f)
        assertEquals(0f, GlassProjectionMath.dualHandoffDarkness(7.5f, 5, enabled = true), 0.001f)
        assertEquals(0.5f, GlassProjectionMath.dualHandoffDarkness(4.0f, 5, enabled = true), 0.001f)
        assertEquals(1f, GlassProjectionMath.dualHandoffDarkness(0.5f, 5, enabled = true), 0.001f)
    }

    @Test
    fun dualHandoffFadeRapidCloseAndReveal() {
        val fade = GlassDualHandoffFade()
        // Initialize steady state 5 inner
        assertEquals(
            0f,
            fade.update(0L, 45f, true, 5, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        // Rapid close jump to state 0 triggers rapid fade-out (90ms ramp)
        val rapidStart = fade.update(10L, 1.5f, true, 0, "1916x2160:0", false, true, inApp = true, closeAngle = 2)
        assertTrue("rapid close should activate fade", fade.active())
        assertEquals(0f, rapidStart, 0.001f)
        val rapidMid = fade.update(55L, 1.2f, true, 0, "1916x2160:0", false, true, inApp = true, closeAngle = 2)
        assertTrue("rapid dim should ramp up smoothly: $rapidMid", rapidMid in 0.2f..0.8f)
        // Primary swap enters WAIT -> solid black
        assertEquals(
            1f,
            fade.update(100L, 1.0f, false, 0, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        // Fresh frame arrives at 190ms (starts 60ms stability window)
        assertEquals(
            1f,
            fade.update(190L, 0.5f, false, 0, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        // After 60ms stability (260ms), enters REVEAL (phaseAt = 260, dark starts at 1f)
        assertEquals(
            1f,
            fade.update(260L, 0.5f, false, 0, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        // Mid-reveal at 350ms (90ms into 180ms reveal -> 0.5)
        val midReveal = fade.update(350L, 0.5f, false, 0, "1080x2520:0", true, true, inApp = true, closeAngle = 2)
        assertTrue("reveal should decrease darkness smoothly: $midReveal", midReveal in 0.01f..0.99f)
        // Reveal finishes cleanly at 500ms (> 260 + 180)
        assertEquals(
            0f,
            fade.update(500L, 0.0f, false, -1, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertFalse(fade.active())
    }

    @Test
    fun flatUnlockAt175DoesNotEnterDualState5() {
        val model = GlassEarlyDisplayModel()
        model.configure(open = 5, close = 2, dualScreen = true)

        assertEquals(-1, model.update(180.0f, allowed = true, primaryInner = true, inApp = false))
        assertEquals(-1, model.update(175.0f, allowed = true, primaryInner = true, inApp = false))
        assertEquals(-1, model.update(175.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(5, model.update(173.5f, allowed = true, primaryInner = true, inApp = true))
    }

    @Test
    fun dualHandoffFadeHoldsBlackAcrossDelayedSwapWithoutDoubleBlink() {
        val fade = GlassDualHandoffFade()
        // Steady state 5 inner in-app at 10° (above 7.5° handoff close start)
        assertEquals(
            0f,
            fade.update(0L, 10.0f, true, 5, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        // T+0ms: closeAngle reached -> 5 -> 0
        fade.update(0L, 2.0f, true, 0, "1916x2160:0", false, true, inApp = true, closeAngle = 2)
        assertTrue(fade.active())
        // Ramps up over 90ms and locks into HOLD_FOR_SWAP (dark = 1f)
        val mid = fade.update(45L, 1.5f, true, 0, "1916x2160:0", false, true, inApp = true, closeAngle = 2)
        assertEquals(0.5f, mid, 0.001f)
        assertEquals(
            1f,
            fade.update(100L, 1.0f, true, 0, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertTrue(fade.isBlackout())
        // T+240ms: 0 -> -1 before physical swap arrives -> MUST remain locked solid black
        assertEquals(
            1f,
            fade.update(240L, 0.0f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertTrue(fade.isBlackout())
        assertEquals(
            1f,
            fade.update(300L, 0.0f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        // T+332ms: physical swap finally arrives -> enters WAIT (still solid black, single blackout)
        assertEquals(
            1f,
            fade.update(332L, 0.0f, false, -1, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertTrue(fade.isBlackout())
        // Frame arrives at 420ms, stable after 60ms at 490ms -> single REVEAL
        assertEquals(
            1f,
            fade.update(420L, 0.0f, false, -1, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertEquals(
            1f,
            fade.update(490L, 0.0f, false, -1, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertTrue(fade.isRevealing())
        val revMid = fade.update(580L, 0.0f, false, -1, "1080x2520:0", true, true, inApp = true, closeAngle = 2)
        assertTrue("expected single smooth reveal: $revMid", revMid in 0.01f..0.99f)
        assertEquals(
            0f,
            fade.update(700L, 0.0f, false, -1, "1080x2520:0", true, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertFalse(fade.active())

        // Safety timeout: if physical swap never arrives, HOLD_FOR_SWAP releases after 900ms
        val timeoutFade = GlassDualHandoffFade()
        timeoutFade.update(0L, 2.0f, true, 5, "1916x2160:0", false, true, inApp = true, closeAngle = 2)
        timeoutFade.update(10L, 1.5f, true, 0, "1916x2160:0", false, true, inApp = true, closeAngle = 2)
        assertEquals(1f, timeoutFade.update(120L, 0.0f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2), 0.001f)
        assertEquals(1f, timeoutFade.update(800L, 0.0f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2), 0.001f)
        assertTrue(timeoutFade.isBlackout())
        timeoutFade.update(920L, 0.0f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2)
        assertTrue("timeout should enter reveal", timeoutFade.isRevealing())
        assertEquals(0f, timeoutFade.update(1150L, 0.0f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2), 0.001f)
        assertFalse(timeoutFade.active())
    }

    @Test
    fun dualHandoffFadeInAppUnfold5ToMinus1DoesNotBlackout() {
        val fade = GlassDualHandoffFade()
        assertEquals(
            0f,
            fade.update(0L, 120.0f, true, 5, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertEquals(
            0f,
            fade.update(100L, 177.6f, true, 5, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertEquals(
            0f,
            fade.update(130L, 177.6f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertFalse(fade.active())
        assertFalse(fade.isBlackout())
        assertEquals(
            0f,
            fade.update(200L, 180.0f, true, -1, "1916x2160:0", false, true, inApp = true, closeAngle = 2),
            0.001f,
        )
        assertFalse(fade.active())
    }

    @Test
    fun crossAspectUvKeepsFullHeightAndCentersNarrowToWide() {
        // Wide source (inner 1916×2160) -> narrow dest (outer 1080×2520): full height, centered horizontal crop
        for (py in floatArrayOf(0.0f, 0.25f, 0.5f, 0.75f, 1.0f)) {
            val mid = GlassProjectionMath.mapCrossAspectUv(0.5f, py, 1916f, 2160f, 0, 1080f, 2520f, 0)
            assertEquals(0.5f, mid.sx, 0.001f)
            assertEquals("sy must match py without Y compression", py, mid.sy, 0.001f)
            assertEquals(1f, mid.inside, 0.001f)
        }
        val leftEdge = GlassProjectionMath.mapCrossAspectUv(0.0f, 0.5f, 1916f, 2160f, 0, 1080f, 2520f, 0)
        val rightEdge = GlassProjectionMath.mapCrossAspectUv(1.0f, 0.5f, 1916f, 2160f, 0, 1080f, 2520f, 0)
        assertTrue("left edge should crop inward: ${leftEdge.sx}", leftEdge.sx in 0.2f..0.3f)
        assertTrue("right edge should crop inward: ${rightEdge.sx}", rightEdge.sx in 0.7f..0.8f)
        assertEquals(1f, leftEdge.sx + rightEdge.sx, 0.001f)

        // Narrow source (outer 1080×2520) -> wide dest (inner 1916×2160): equal-height centered + blurred wings
        val narrowMid = GlassProjectionMath.mapCrossAspectUv(0.5f, 0.2f, 1080f, 2520f, 0, 1916f, 2160f, 0)
        assertEquals(0.5f, narrowMid.sx, 0.001f)
        assertEquals(0.2f, narrowMid.sy, 0.001f)
        assertEquals(1f, narrowMid.inside, 0.001f)
        val wing = GlassProjectionMath.mapCrossAspectUv(0.05f, 0.5f, 1080f, 2520f, 0, 1916f, 2160f, 0)
        assertEquals(0f, wing.inside, 0.001f)
    }

    @Test
    fun secondaryDisplaySizeRejectsStalePrimaryDimensions() {
        val staleOuter = GlassProjectionMath.resolveSecondaryDisplaySize(
            rawW = 1916, rawH = 2160, rawRotation = 0,
            activeDeviceState = GlassProjectionMath.STATE_DUAL_INNER_PRIMARY,
            primaryInner = true,
            knownOuterW = 1080, knownOuterH = 2520, knownInnerW = 1916, knownInnerH = 2160,
        )
        assertTrue(staleOuter.corrected)
        assertFalse(staleOuter.inner)
        assertEquals(1080, staleOuter.width)
        assertEquals(2520, staleOuter.height)

        val validOuter = GlassProjectionMath.resolveSecondaryDisplaySize(
            rawW = 1080, rawH = 2520, rawRotation = 0,
            activeDeviceState = GlassProjectionMath.STATE_DUAL_INNER_PRIMARY,
            primaryInner = true,
            knownOuterW = 1080, knownOuterH = 2520, knownInnerW = 1916, knownInnerH = 2160,
        )
        assertFalse(validOuter.corrected)
        assertFalse(validOuter.inner)
        assertEquals(1080, validOuter.width)
        assertEquals(2520, validOuter.height)

        val staleInner = GlassProjectionMath.resolveSecondaryDisplaySize(
            rawW = 1080, rawH = 2520, rawRotation = 0,
            activeDeviceState = GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY,
            primaryInner = false,
            knownOuterW = 1080, knownOuterH = 2520, knownInnerW = 1916, knownInnerH = 2160,
        )
        assertTrue(staleInner.corrected)
        assertTrue(staleInner.inner)
        assertEquals(1916, staleInner.width)
        assertEquals(2160, staleInner.height)

        val validInner = GlassProjectionMath.resolveSecondaryDisplaySize(
            rawW = 1916, rawH = 2160, rawRotation = 0,
            activeDeviceState = GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY,
            primaryInner = false,
            knownOuterW = 1080, knownOuterH = 2520, knownInnerW = 1916, knownInnerH = 2160,
        )
        assertFalse(validInner.corrected)
        assertTrue(validInner.inner)
        assertEquals(1916, validInner.width)
        assertEquals(2160, validInner.height)
    }

    @Test
    fun dualScreenInAppSymmetricClose150EntersState6AndReleasesCleanly() {
        val model = GlassEarlyDisplayModel()
        model.configure(open = 5, close = 150, dualScreen = true)

        // Open in-app past 5° -> state 5 (inner primary + outer live mirror)
        assertEquals(-1, model.update(0.0f, allowed = true, primaryInner = false, inApp = true))
        assertEquals(0, model.update(3.0f, allowed = true, primaryInner = false, inApp = true))
        assertEquals(5, model.update(5.0f, allowed = true, primaryInner = false, inApp = true))
        // Unfold flat -> releases cleanly to -1 (state 3)
        assertEquals(-1, model.update(177.6f, allowed = true, primaryInner = true, inApp = true))

        // Close from flat with closeAngle=150 -> enters state 5 then switches symmetrically to state 6 at <= 150°
        assertEquals(5, model.update(170.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(5, model.update(160.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(6, model.update(150.0f, allowed = true, primaryInner = true, inApp = true))

        // Once primaryInner becomes false under state 6, continuing to close MUST stay in state 6 (no bounce to 5)
        assertEquals(6, model.update(120.0f, allowed = true, primaryInner = false, inApp = true))
        assertEquals(6, model.update(40.0f, allowed = true, primaryInner = false, inApp = true))
        assertEquals(6, model.update(3.0f, allowed = true, primaryInner = false, inApp = true))
        // Fully closed releases to -1 (state 0) with zero primary swap
        assertEquals(-1, model.update(0.5f, allowed = true, primaryInner = false, inApp = true))

        // Also test closeAngle=2 compatibility (stays state 5 -> 0 -> -1)
        val compat = GlassEarlyDisplayModel()
        compat.configure(open = 5, close = 2, dualScreen = true)
        assertEquals(-1, compat.update(180.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(5, compat.update(170.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(5, compat.update(3.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(0, compat.update(2.0f, allowed = true, primaryInner = true, inApp = true))
        assertEquals(-1, compat.update(0.4f, allowed = true, primaryInner = false, inApp = true))
    }

    @Test
    fun dualHandoffFadeInAppCloseToState6SingleTransitionAndZeroBlackoutAtClosedEnd() {
        val fade = GlassDualHandoffFade()
        // Steady state 5 inner in-app at 160°
        assertEquals(
            0f,
            fade.update(0L, 160.0f, true, 5, "1916x2160:0", false, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        // Closing hits closeAngle=150° -> 5 -> 6 triggers single transition
        fade.update(10L, 150.0f, true, 6, "1916x2160:0", false, true, inApp = true, closeAngle = 150)
        assertTrue("5 -> 6 should activate single handoff fade", fade.active())
        val mid = fade.update(55L, 148.0f, true, 6, "1916x2160:0", false, true, inApp = true, closeAngle = 150)
        assertEquals(0.5f, mid, 0.001f)
        // Locks at 1f waiting for physical swap
        assertEquals(
            1f,
            fade.update(110L, 145.0f, true, 6, "1916x2160:0", false, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        assertTrue(fade.isBlackout())
        // Physical swap arrives -> WAIT (sets lastGeom="1080x2520:0", stableAt=-1)
        assertEquals(
            1f,
            fade.update(160L, 140.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        // First fresh frame after swap marks stableAt=250ms (starts 60ms stability window)
        assertEquals(
            1f,
            fade.update(250L, 130.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        // After 60ms stability (320ms, waited=160ms>=80ms) -> single REVEAL
        assertEquals(
            1f,
            fade.update(320L, 120.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        assertTrue(fade.isRevealing())
        assertEquals(
            0f,
            fade.update(520L, 100.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        assertFalse(fade.active())

        // Continuing to fully close under state 6 -> -1 (outer already primary): ZERO blackout
        assertEquals(
            0f,
            fade.update(600L, 2.0f, false, 6, "1080x2520:0", false, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        assertEquals(
            0f,
            fade.update(650L, 0.5f, false, -1, "1080x2520:0", false, true, inApp = true, closeAngle = 150),
            0.001f,
        )
        assertFalse(fade.active())
        assertFalse(fade.isBlackout())
    }

    @Test
    fun dualHandoffFadeRespectsCyberHoldMinWait() {
        val fade = GlassDualHandoffFade()
        // Initialize state 5 inner, then jump to state 6 & physical swap with minHoldMs=350
        fade.update(0L, 160.0f, true, 5, "1916x2160:0", false, true, inApp = true, closeAngle = 150, minHoldMs = 350L)
        fade.update(10L, 150.0f, true, 6, "1916x2160:0", false, true, inApp = true, closeAngle = 150, minHoldMs = 350L)
        // Swap at t=100ms
        assertEquals(
            1f,
            fade.update(100L, 145.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150, minHoldMs = 350L),
            0.001f,
        )
        // Even though fresh frame already arrived at 100ms and >60ms passed, at t=260ms (waited=160ms < 350ms) MUST stay blackout
        assertEquals(
            1f,
            fade.update(260L, 140.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150, minHoldMs = 350L),
            0.001f,
        )
        assertTrue("should still hold blackout before cyberHoldMs=350", fade.isBlackout())
        assertFalse(fade.isRevealing())

        // At t=450ms (waited=350ms >= 350ms and frame stable), enters REVEAL smoothly
        fade.update(450L, 135.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150, minHoldMs = 350L)
        assertTrue("should enter reveal once cyberHoldMs elapsed", fade.isRevealing())
        val midRev = fade.update(540L, 130.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150, minHoldMs = 350L)
        assertTrue("reveal should descend smoothly: $midRev", midRev in 0.01f..0.99f)
        assertEquals(
            0f,
            fade.update(650L, 120.0f, false, 6, "1080x2520:0", true, true, inApp = true, closeAngle = 150, minHoldMs = 350L),
            0.001f,
        )
        assertFalse(fade.active())
    }

    @Test
    fun holdGateDisabledAtZeroSeconds() {
        val gate = GlassFoldHoldGate()
        gate.configure(seconds = 0, startDeg = 1)
        assertFalse(gate.update(0L, 90f, eligible = true))
        assertFalse(gate.update(5_000L, 90f, eligible = true))
        assertFalse(gate.update(20_000L, 90f, eligible = true))

        // Normal 3s hold triggers after 3000ms of continuous samples within 10°
        gate.configure(seconds = 3, startDeg = 1)
        assertFalse(gate.update(0L, 90f, eligible = true))
        assertFalse(gate.update(800L, 90.5f, eligible = true))
        assertFalse(gate.update(1_600L, 91f, eligible = true))
        assertFalse(gate.update(2_400L, 91.5f, eligible = true))
        assertFalse(gate.update(2_900L, 91f, eligible = true))
        assertTrue(gate.update(3_100L, 92f, eligible = true))
    }
}
