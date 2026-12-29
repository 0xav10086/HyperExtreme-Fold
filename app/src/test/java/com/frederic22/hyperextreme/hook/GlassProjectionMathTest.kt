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

        // Closing from flat -> stays -1 above 177.0°, enters state 5 at <= 177.0°
        assertEquals(-1, model.update(177.1f, allowed = true, primaryInner = true, inApp = false))
        assertEquals(5, model.update(176.5f, allowed = true, primaryInner = true, inApp = false))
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
