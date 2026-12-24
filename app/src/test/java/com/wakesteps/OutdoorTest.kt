package com.wakesteps

import com.wakesteps.ui.HomeUi
import com.wakesteps.ui.Screen
import com.wakesteps.ui.Stats
import com.wakesteps.ui.route
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class OutdoorTest {
    @Test fun countsOnlyRunsOfThreeWalkingMinutes() {
        // 家の中の細切れの移動（2分以下の歩行、1分79歩）は数えない
        val minutes = listOf(120L, 120L, 0L, 79L, 100L, 100L, 100L, 30L, 90L, 85L, 80L, 81L)
        assertEquals(7, OutdoorWalk.minutes(minutes))
        assertEquals(5, OutdoorWalk.reachedIndex(minutes, 2))
        assertEquals(10, OutdoorWalk.reachedIndex(minutes, 6))
        assertNull(OutdoorWalk.reachedIndex(minutes, 8))
        assertEquals(0, OutdoorWalk.minutes(emptyList()))
    }

    @Test fun shakingInBurstsNeverMakesAThreeMinuteWalk() {
        // 1〜2分振っては休む、をくり返しても、続けて歩いたことにはならない。
        val shaken = listOf(200L, 0L, 150L, 150L, 0L, 90L)
        assertNull(OutdoorWalk.firstRun(shaken))
        assertNull(OutdoorWalk.lastRun(shaken))
        assertEquals(1, OutdoorWalk.progress(shaken))
        assertEquals(2, OutdoorWalk.progress(shaken + 80L))
        assertEquals(3, OutdoorWalk.progress(shaken + 80L + 80L))
        assertEquals(0, OutdoorWalk.progress(emptyList()))
        val twice = listOf(0L, 90L, 90L, 90L, 90L, 0L, 90L, 90L, 90L, 0L)
        assertEquals(3, OutdoorWalk.firstRun(twice))
        assertEquals(8, OutdoorWalk.lastRun(twice))
    }

    @Test fun successNeedsOutdoorWithinNinetyMinutesOfTheSchedule() {
        val wake = Instant.parse("2026-11-28T07:00:00Z")
        assertTrue(isSuccessfulDay(wake, wake))
        assertTrue(isSuccessfulDay(wake, wake.plusSeconds(90 * 60)))
        assertFalse(isSuccessfulDay(wake, wake.plusSeconds(90 * 60 + 1)))
        assertFalse(isSuccessfulDay(wake, wake.minusSeconds(1)))
        assertFalse(isSuccessfulDay(wake, null))
    }

    @Test fun walkIsCountedFromTheAlarmStartIncludingTheFallbackWalk() {
        // 最初の3分がコードの代わりの歩行、そのあと7分歩いて10分。
        val perMinute = List(3) { 90L } + List(7) { 100L }
        val result = judgeOutdoor(at(7, 0), at(7, 0), perMinute, 10)
        assertEquals(OutdoorResult(at(7, 10), 10, true), result)
        // 起床の記録の時刻から数えると足りない。
        assertNull(judgeOutdoor(at(7, 0), at(7, 3), perMinute.drop(3), 10).reachedAt)
    }

    @Test fun judgeAppliesTheDeadlineToTheReachedMinute() {
        val walk = List(10) { 100L }
        assertTrue(judgeOutdoor(at(7, 0), at(7, 0), List(80) { 0L } + walk, 10).success)
        val late = judgeOutdoor(at(7, 0), at(7, 0), List(81) { 0L } + walk, 10)
        assertEquals(at(8, 31), late.reachedAt)
        assertFalse(late.success)
        assertEquals(OutdoorResult(null, 0, false), judgeOutdoor(at(7, 0), at(7, 0), emptyList(), 10))
    }

    @Test fun unfinishedAlarmStillSucceedsWhenWalkedInTime() {
        val result = judgeOutdoor(at(11, 0), at(11, 0), List(10) { 100L }, 10)
        assertTrue(result.success)
        val record = missed(null, result.reachedAt, null).copy(success = result.success)
        assertNull(missReason(record, zone))
    }

    @Test fun lateWakingStillSucceedsButDoesNotCountAsSteady() {
        val record = missed(at(11, 39), at(12, 0), null).copy(success = true)
        assertTrue(isSuccessfulDay(at(11, 0), record.outdoorReachedAt))
        assertFalse(AutoAdvance.daily(record, zone).second)
        assertTrue(AutoAdvance.daily(record.copy(goalReachedAt = at(11, 30)), zone).second)
    }

    @Test fun lateTextAndShownDeadlineSwitchAtNinetyMinutes() {
        val seven = LocalTime.of(7, 0)
        assertFalse(pastSuccessDeadline(day, seven, zone, at(8, 30)))
        assertTrue(pastSuccessDeadline(day, seven, zone, at(8, 30).plusMillis(1)))
        assertEquals(at(8, 30), openDeadline(day, at(7, 0), zone, at(8, 30)))
        assertNull(openDeadline(day, at(7, 0), zone, at(8, 31)))
        // 11:00起床は、正午が締め切りになる。
        assertEquals(at(12, 0), openDeadline(day, at(11, 0), zone, at(11, 20)))
        assertNull(openDeadline(day, at(11, 0), zone, at(12, 1)))
    }

    @Test fun morningScreenTurnsIntoRecoveryAfterTheDeadline() {
        val phase = OutdoorPhase(day, at(7, 50), at(7, 0), 10, at(7, 50), false, false, 0)
        fun screen(now: Instant) = route(HomeUi(
            now = now.atZone(zone), settings = AlarmSettings(enabled = true), streak = 0, protections = 2,
            week = emptyList(), today = null, yesterday = null, nextWake = null, bedtime = null, session = null,
            phase = phase, proposal = null, history = emptyList(), stats = Stats(0, 0, null)
        ), null)
        assertEquals(Screen.MORNING, screen(at(8, 30)))
        assertEquals(Screen.RECOVERY, screen(at(8, 30).plusSeconds(1)))
    }

    private val zone = java.time.ZoneId.of("Asia/Tokyo")
    private val day = LocalDate.parse("2026-12-22")
    private fun at(hour: Int, minute: Int) = day.atTime(hour, minute).atZone(zone).toInstant()
    private fun missed(woke: Instant?, outdoor: Instant?, recovery: Boolean?) = DayRecord(
        day, scheduledWake = LocalTime.of(11, 0), alarmStartedAt = at(11, 0), goalReachedAt = woke,
        outdoorReachedAt = outdoor, outdoorMinutes = 9, success = false, recoveryWalk = recovery, wakeMethod = WakeMethod.FALLBACK
    )

    private fun early(outdoor: Instant?) = missed(at(10, 1), outdoor, true)
        .copy(scheduledWake = LocalTime.of(10, 0), alarmStartedAt = at(10, 0))

    @Test fun explainsWhichConditionWasMissed() {
        // アラームを終えていなくても、歩きが足りなければ理由は外歩き。
        assertEquals(MissReason.SHORT_WALK, missReason(missed(null, null, false), zone))
        assertNull(missReason(missed(null, null, true), zone))
        assertNull(missReason(missed(at(11, 10), null, true), zone))
        assertEquals(MissReason.SHORT_WALK, missReason(missed(at(11, 39), null, false), zone))
        assertEquals(MissReason.LATE_WALK, missReason(early(at(11, 31)), zone))
        assertEquals(MissReason.LATE_WALK, missReason(early(at(11, 31)).copy(goalReachedAt = null), zone))
        // 締め切り内の記録（古いルールで成功にならなかった日）には理由を付けない。
        assertNull(missReason(early(at(11, 30)), zone))
    }

    @Test fun givesNoReasonWhileJudgingOrOnSuccessAndRest() {
        assertNull(missReason(missed(at(11, 39), null, null), zone))
        assertNull(missReason(missed(at(11, 10), at(11, 30), null).copy(success = true), zone))
        assertNull(missReason(missed(null, null, false).copy(wakeMethod = WakeMethod.REST), zone))
        assertNull(missReason(missed(null, null, false).copy(alarmStartedAt = null), zone))
    }

    @Test fun missTextStatesFactsWithoutBlame() {
        val record = early(at(11, 45))
        val text = Coach.missText(MissReason.LATE_WALK, record, 10, zone)
        assertTrue(text.contains("11:45") && text.contains("10:00") && text.contains("90分以内"))
        assertTrue(Coach.missText(MissReason.SHORT_WALK, record, 10, zone).contains("9分"))
        MissReason.entries.forEach { assertFalse(Coach.missText(it, record, 10, zone).contains("失敗")) }
        // 保護されない日に、保護されるとは伝えない。
        assertFalse(Coach.outdoorText(false, false, 0, protectedDay = false).second.contains("保護"))
        assertFalse(Coach.outdoorText(false, false, 0, protectedDay = false).second.contains("ホーム"))
        assertTrue(Coach.outdoorText(false, false, 3, protectedDay = true).second.contains("保護"))
    }

    @Test fun bedtimeIsCalmAfterFailureAndNeverPauses() {
        val f = DayStatus.FAILURE
        val s = DayStatus.SUCCESS
        assertEquals(BedtimeState.FAILED_TODAY, Coach.bedtimeState(listOf(s, s, f), 0, true))
        // 3日続けて成功しなくても、お知らせは止めない。やさしい文面のまま。
        assertEquals(BedtimeState.FAILED_TODAY, Coach.bedtimeState(listOf(s, f, f, f), 0, false))
        assertEquals(BedtimeState.FAILED_TODAY, Coach.bedtimeState(listOf(f, f, f), 0, false))
        assertEquals(BedtimeState.MILESTONE, Coach.bedtimeState(listOf(s, s), 6, true))
        assertEquals(BedtimeState.PROPOSAL, Coach.bedtimeState(listOf(s, s), 4, true))
        assertEquals(setOf("NORMAL", "FAILED_TODAY", "PROTECTED_TODAY", "MILESTONE", "PROPOSAL"), BedtimeState.entries.map { it.name }.toSet())
        val texts = (0L until 7L).map {
            Coach.bedtimeText(BedtimeState.NORMAL, LocalDate.parse("2026-12-01").plusDays(it), LocalTime.of(7, 0), 3)
        }
        assertEquals(7, texts.toSet().size)
        Coach.bedtimeText(BedtimeState.FAILED_TODAY, LocalDate.now(), LocalTime.of(7, 0), 0).let {
            assertFalse((it.first + it.second).contains("失敗"))
        }
    }
}
