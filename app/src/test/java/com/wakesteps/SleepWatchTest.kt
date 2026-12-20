package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.Random

class SleepWatchTest {
    private val since = Instant.parse("2026-12-01T22:00:00Z")
    private fun min(m: Long) = since.plusSeconds(m * 60)

    @Test fun stillAfterTwentyMinutesWithoutSteps() {
        assertTrue(SleepWatch.still(since, min(20), 10, 2, false, null))
    }

    @Test fun secondSleepStartsFromTheEndOfTheLatestWakeSession() {
        val rewoke = min(40)
        val origin = SleepWatch.origin(since, rewoke)
        assertEquals(rewoke, origin)
        assertEquals(since, SleepWatch.origin(since, null))
        assertEquals(since, SleepWatch.origin(since, since.minusSeconds(60)))
        assertFalse(SleepWatch.still(origin, min(49), 10, 0, false, null))
        assertTrue(SleepWatch.still(origin, min(50), 10, 0, false, null))
    }

    @Test fun noCheckDuringCooldownOrWithScreenOnOrBeforeTenMinutes() {
        assertFalse(SleepWatch.still(since, min(30), 10, 0, false, min(35)))
        assertTrue(SleepWatch.still(since, min(35), 10, 0, false, min(35)))
        assertFalse(SleepWatch.still(since, min(30), 10, 0, true, null))
        assertFalse(SleepWatch.still(since, min(9), 10, 0, false, null))
        assertTrue(SleepWatch.still(since, min(10), 10, 0, false, null))
    }

    @Test fun windowFollowsTheStageAndPhoneInBedNeedsTheScreenOn() {
        // 支度中は15分の窓。14分では判定しない。
        assertEquals(10, MorningRoutine.windowMin(MorningStage.HALF))
        assertEquals(15, MorningRoutine.windowMin(MorningStage.PREP))
        assertFalse(SleepWatch.still(since, min(14), 15, 0, false, null))
        assertTrue(SleepWatch.still(since, min(15), 15, 0, false, null))
        // 布団でスマホ：画面オンで動いていない。音を鳴らす静止とは排他。
        assertTrue(SleepWatch.phoneInBed(since, min(20), 10, 1, true, null))
        assertFalse(SleepWatch.still(since, min(20), 10, 1, true, null))
        assertFalse(SleepWatch.phoneInBed(since, min(20), 10, 1, false, null))
        assertFalse(SleepWatch.phoneInBed(since, min(20), 10, 5, true, null))
        assertFalse(SleepWatch.phoneInBed(since, min(20), 10, null, true, null))
        assertFalse(SleepWatch.phoneInBed(since, min(20), 10, 1, true, min(25)))
    }

    @Test fun fiveStepsIsNotStillAndUnknownStepsNeverStarts() {
        assertTrue(SleepWatch.still(since, min(20), 10, 4, false, null))
        assertFalse(SleepWatch.still(since, min(20), 10, 5, false, null))
        assertFalse(SleepWatch.still(since, min(20), 10, null, false, null))
    }

    @Test fun secondStageConfirmsOnlyWhenNothingChanged() {
        val noon = Instant.parse("2026-12-02T03:00:00Z")
        val now = min(30)
        assertTrue(SleepWatch.confirmSleep(true, now, noon, false, 0))
        assertTrue(SleepWatch.confirmSleep(true, now, noon, false, null))
        assertTrue(SleepWatch.confirmSleep(true, now, noon, false, 4))
        assertFalse(SleepWatch.confirmSleep(true, now, noon, false, 5))
        assertFalse(SleepWatch.confirmSleep(true, now, noon, true, 0))
        assertFalse(SleepWatch.confirmSleep(false, now, noon, false, 0))
        assertFalse(SleepWatch.confirmSleep(true, noon, noon, false, 0))
    }

    @Test fun strictFirstThirtyMinutesUseFourMinuteWindowAndIgnoreTheScreen() {
        assertTrue(SleepWatch.strict(since, min(29)))
        assertFalse(SleepWatch.strict(since, min(30)))
        assertEquals(4L, SleepWatch.windowMin(true, 15))
        assertEquals(15L, SleepWatch.windowMin(false, 15))
        assertEquals(1L, SleepWatch.checkMin(true))
        assertEquals(5L, SleepWatch.checkMin(false))
        assertEquals(2L, SleepWatch.confirmMin(true))
        assertEquals(3L, SleepWatch.confirmMin(false))
        // 画面が点いていても静止（4分歩いていない）で確認を始める。4分たつまでは始めない。
        assertTrue(SleepWatch.still(since, min(4), 4, 0, true, null, strict = true))
        assertFalse(SleepWatch.still(since, min(3), 4, 0, true, null, strict = true))
        assertFalse(SleepWatch.still(since, min(4), 4, 0, true, null, strict = false))
        // 「起きてる」の猶予は厳しい間は効かない。歩数が読めなければ始めない。
        assertTrue(SleepWatch.still(since, min(10), 4, 0, false, min(15), strict = true))
        assertFalse(SleepWatch.still(since, min(10), 4, null, true, null, strict = true))
        assertFalse(SleepWatch.phoneInBed(since, min(10), 4, 0, true, null, strict = true))
    }

    @Test fun strictConfirmationNeedsTwentyStepsAndIsNotDismissedByTheScreenOrAnswer() {
        val noon = Instant.parse("2026-12-02T03:00:00Z")
        val now = min(10)
        assertTrue(SleepWatch.confirmSleep(true, now, noon, true, 19, strict = true))
        assertFalse(SleepWatch.confirmSleep(true, now, noon, true, 20, strict = true))
        assertTrue(SleepWatch.confirmSleep(true, now, noon, true, 3, strict = true))
        assertFalse(SleepWatch.confirmSleep(true, now, noon, true, 0, strict = false))
        assertEquals(20L, SleepWatch.walkSteps(true))
        assertEquals(5L, SleepWatch.walkSteps(false))
        assertFalse(SleepWatch.answerDismisses(true))
        assertTrue(SleepWatch.answerDismisses(false))
    }

    @Test fun strictPeriodCountsFromTheLatestWake() {
        val phase = OutdoorPhase(
            date = java.time.LocalDate.parse("2026-12-02"), since = since, scheduled = since, target = 10,
            lastWake = min(28), nudged = false, missNotified = false, minutes = 0
        )
        // 最初の起床から30分を過ぎていても、28分に鳴らし直して起きたなら、そこからまた30分は厳しく見る。
        assertFalse(SleepWatch.strict(since, min(40)))
        assertTrue(SleepWatch.strictNow(phase, min(40)))
        assertTrue(SleepWatch.strictNow(phase, min(57)))
        assertFalse(SleepWatch.strictNow(phase, min(58)))
        assertTrue(SleepWatch.strictNow(null, min(90)))
    }

    @Test fun indoorActivityRestartsTheStillnessWindow() {
        val activity = min(12)
        val origin = SleepWatch.origin(since, null, activity)
        assertEquals(activity, origin)
        assertEquals(since, SleepWatch.origin(since, null, since.minusSeconds(60)))
        assertFalse(SleepWatch.still(origin, min(15), 4, 0, false, null, strict = true))
        assertTrue(SleepWatch.still(origin, min(16), 4, 0, false, null, strict = true))
    }

    @Test fun volumeFadesLinearlyAndStaysInRange() {
        assertEquals(0.1f, fadeVolume(0, 18_000, 0.1f, 0.5f), 1e-6f)
        assertEquals(0.3f, fadeVolume(9_000, 18_000, 0.1f, 0.5f), 1e-6f)
        assertEquals(0.5f, fadeVolume(18_000, 18_000, 0.1f, 0.5f), 1e-6f)
        assertEquals(0.5f, fadeVolume(60_000, 18_000, 0.1f, 0.5f), 1e-6f)
        assertEquals(0.1f, fadeVolume(-5, 18_000, 0.1f, 0.4f), 1e-6f)
        assertEquals(0.25f, fadeVolume(6_000, 12_000, 0.1f, 0.4f), 1e-6f)
    }

    @Test fun textsAvoidTheLastThree() {
        val random = Random(1)
        repeat(200) {
            val recent = listOf(0, 2, 4)
            assertTrue(pickAvoiding(5, recent, random) in setOf(1, 3))
        }
        // 候補が少ないときも、直近すべては避けようとして破綻しない。
        repeat(50) { assertEquals(1, pickAvoiding(2, listOf(0), random)) }
        repeat(50) { assertTrue(pickAvoiding(2, listOf(0, 1, 0), random) in 0..1) }
        assertEquals(5, Coach.gentleChecks.size)
        assertTrue(Coach.gentleChecks.none { (a, b) -> Regex("[\\u2600-\\u27BF\\uD83C-\\uDBFF]").containsMatchIn(a + b) })
    }
}
