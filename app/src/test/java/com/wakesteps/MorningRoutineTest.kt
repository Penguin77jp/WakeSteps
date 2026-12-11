package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class MorningRoutineTest {
    private val now = Instant.parse("2026-12-01T22:30:00Z")
    private fun show(
        phase: Boolean = true, ringing: Boolean = false, call: Boolean = false, shown: Boolean = false,
        dismissed: Instant? = null, gentle: Boolean = false, indoor: Boolean = false, walking: Boolean = false
    ) = MorningRoutine.shouldShow(phase, ringing, call, shown, dismissed, now, gentle, indoor, walking)

    @Test fun lightAloneDoesNotMakeItHalfAwake() {
        // 30歩に届くまでは、洗顔が済んでいても布団のまま。光（カーテン）は条件に入らない。
        assertEquals(MorningStage.BED, MorningRoutine.stage(false, false, false))
        assertEquals(MorningStage.BED, MorningRoutine.stage(false, true, false))
        assertEquals(MorningStage.HALF, MorningRoutine.stage(true, false, false))
        assertEquals(MorningStage.PREP, MorningRoutine.stage(true, true, false))
        assertEquals(MorningStage.DONE, MorningRoutine.stage(true, true, true))
        assertEquals(MorningStage.DONE, MorningRoutine.stage(false, false, true))
    }

    @Test fun progressIsPerDayAndSurvivesRewake() {
        val today = LocalDate.of(2026, 12, 2)
        val done = setOf(MorningStep.CURTAIN, MorningStep.FACE)
        assertEquals(done, MorningRoutine.load(today, done, today))
        assertTrue(MorningRoutine.load(today.minusDays(1), done, today).isEmpty())
        assertTrue(MorningRoutine.load(null, done, today).isEmpty())
        assertEquals(MorningRoutine.decode(MorningRoutine.encode(done)), done)
        assertEquals(emptySet<MorningStep>(), MorningRoutine.decode(null))
    }

    @Test fun nextIsTheFirstUndoneStep() {
        assertEquals(MorningStep.CURTAIN, MorningRoutine.next(emptySet()))
        assertEquals(MorningStep.CLOTHES, MorningRoutine.next(setOf(MorningStep.CURTAIN, MorningStep.FACE)))
        assertEquals(MorningStep.FACE, MorningRoutine.next(setOf(MorningStep.CURTAIN, MorningStep.CLOTHES)))
        assertEquals(MorningStep.OUTSIDE, MorningRoutine.next(MorningRoutine.INDOOR.toSet()))
        assertTrue(MorningRoutine.indoorDone(MorningRoutine.INDOOR.toSet()))
        assertFalse(MorningRoutine.indoorDone(setOf(MorningStep.CURTAIN)))
    }

    @Test fun lightNeedsEightyLuxForTwoAndAHalfSeconds() {
        val gate = LightGate()
        gate.onLux(100f, 0)
        assertFalse(gate.passed(2_499))
        assertTrue(gate.passed(2_500))
        gate.onLux(40f, 3_000)       // 途中で下回ったらやり直し
        assertFalse(gate.passed(9_000))
        gate.onLux(80f, 10_000)
        assertFalse(gate.passed(12_000))
        assertTrue(gate.passed(12_500))
    }

    @Test fun faceNeedsConsecutiveBrightFrames() {
        val gate = FaceGate()
        assertFalse(gate.onFrame(true, 120f))
        assertFalse(gate.onFrame(true, 120f))
        assertFalse(gate.onFrame(false, 120f))   // 途切れたらやり直し
        assertFalse(gate.onFrame(true, 40f))     // 暗い
        assertFalse(gate.onFrame(true, 100f))
        assertFalse(gate.onFrame(true, 100f))
        assertTrue(gate.onFrame(true, 100f))
        assertEquals(10 to 3, FaceGate.toSensor(10, 3, 100, 50, 0))
        assertEquals(3 to 79, FaceGate.toSensor(10, 3, 90, 100, 90))
        assertEquals(89 to 46, FaceGate.toSensor(10, 3, 100, 50, 180))
        assertEquals(89 to 3, FaceGate.toSensor(3, 10, 50, 100, 270))
    }

    @Test fun showsOnlyDuringTheSession() {
        assertTrue(show())
        assertFalse(show(phase = false))
        assertFalse(show(ringing = true))
    }

    @Test fun staysQuietAfterDismissForTenMinutesUnlessGentleCheckIsPending() {
        assertFalse(show(dismissed = now.minusSeconds(9 * 60)))
        assertTrue(show(dismissed = now.minusSeconds(10 * 60)))
        assertTrue(show(dismissed = now.minusSeconds(60), gentle = true))
    }

    @Test fun staysQuietOnceIndoorStepsAreDoneOnCallsAndWhileWalking() {
        assertFalse(show(indoor = true))
        assertFalse(show(indoor = true, gentle = true))
        assertFalse(show(call = true))
        assertFalse(show(walking = true))
        assertFalse(show(shown = true))
        assertFalse(show(shown = true, gentle = true))
    }

    @Test fun recentlyWalkingNeedsThreeBriskMinutes() {
        assertTrue(OutdoorWalk.recentlyWalking(listOf(0, 90, 85, 80)))
        assertFalse(OutdoorWalk.recentlyWalking(listOf(90, 85, 79)))
        assertFalse(OutdoorWalk.recentlyWalking(listOf(90, 85)))
    }
}
