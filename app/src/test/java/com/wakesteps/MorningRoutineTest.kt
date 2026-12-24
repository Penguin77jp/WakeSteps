package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class MorningRoutineTest {
    private val now = Instant.parse("2026-12-01T22:30:00Z")
    private fun show(
        phase: Boolean = true, ringing: Boolean = false, call: Boolean = false, shown: Boolean = false,
        dismissed: Instant? = null, gentle: Boolean = false, entrance: Boolean = false, walking: Boolean = false,
        inBed: Boolean = false
    ) = MorningRoutine.shouldShow(phase, ringing, call, shown, dismissed, now, gentle, entrance, walking, inBed)

    private fun session(ringing: Boolean, activeAt: Long) = WakeSession(
        1, 1, 0, 5, 0, ringing, 0, 0, LocalDate.of(2026, 12, 2), java.time.LocalTime.of(7, 0), activeAt = activeAt
    )

    @Test fun preparingNeedsActivityNotJustSilence() {
        assertFalse(session(ringing = true, activeAt = 0).preparing)
        assertFalse(session(ringing = false, activeAt = 0).preparing)   // 「音を止める」だけ
        assertTrue(session(ringing = false, activeAt = 5).preparing)
    }

    @Test fun twentyStepsSinceTheLastActivityCount() {
        assertEquals(Pace.Count(1_000, false), Pace.count(null, 1_000))   // 数え始め
        assertEquals(Pace.Count(1_000, false), Pace.count(1_000, 1_019))
        assertEquals(Pace.Count(1_020, true), Pace.count(1_000, 1_020))
        assertEquals(Pace.Count(3, false), Pace.count(1_000, 3))          // 端末の再起動で累計が戻った
    }

    @Test fun smallMovesStopCountingThirtyMinutesAfterTheAlarmStarts() {
        val min = 60_000L
        assertFalse(Pace.overdue(1_000, 1_000 + 30 * min - 1))
        assertTrue(Pace.overdue(1_000, 1_000 + 30 * min))
    }

    @Test fun onlyANewRecentWalkQuietsAnOverdueAlarm() {
        val min = 60_000L
        assertFalse(Pace.walkQuiets(null, 0, 40 * min, 5))
        assertTrue(Pace.walkQuiets(38 * min, 0, 40 * min, 5))
        assertTrue(Pace.walkQuiets(38 * min, 36 * min, 40 * min, 5))
        // もう数えた歩行、再通知間隔より前に終わった歩行では延びない。
        assertFalse(Pace.walkQuiets(38 * min, 38 * min, 40 * min, 5))
        assertFalse(Pace.walkQuiets(35 * min, 0, 40 * min, 5))
    }

    @Test fun volumeRestartsAfterActivityAndRisesWithoutIt() {
        assertEquals(2, Pace.nextLevel(1, false))
        assertEquals(3, Pace.nextLevel(2, false))
        assertEquals(1, Pace.nextLevel(3, true))
    }

    @Test fun entranceFollowsWakingNotTheSavedList() {
        val done = setOf(MorningStep.CURTAIN)
        assertEquals(done + MorningStep.ENTRANCE, MorningRoutine.withEntrance(done, true))
        assertEquals(done, MorningRoutine.withEntrance(done + MorningStep.ENTRANCE, false))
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
        assertEquals(MorningStep.ENTRANCE, MorningRoutine.next(setOf(MorningStep.CURTAIN, MorningStep.FACE, MorningStep.CLOTHES)))
        // 先にコードを読んだら、残りの手順は求めない。
        assertEquals(MorningStep.OUTSIDE, MorningRoutine.next(setOf(MorningStep.ENTRANCE)))
        assertNull(MorningRoutine.next(MorningStep.entries.toSet()))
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

    @Test fun staysQuietAfterTheEntranceOnCallsAndWhileWalking() {
        assertFalse(show(entrance = true))
        assertTrue(show(entrance = true, gentle = true))
        assertTrue(show(entrance = true, inBed = true))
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
