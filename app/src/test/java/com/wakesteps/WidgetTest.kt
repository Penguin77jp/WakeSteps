package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

class WidgetTest {
    private val zone = ZoneOffset.ofHours(9)
    private fun at(h: Int, m: Int = 0, day: Int = 1): ZonedDateTime = LocalDateTime.of(2026, 12, day, h, m).atZone(zone)
    private val settings = AlarmSettings(enabled = true, time = LocalTime.of(7, 0), weekendTime = LocalTime.of(7, 30), sleepWindow = 480)
    private val week = listOf("火" to DayStatus.SUCCESS, "水" to DayStatus.PROTECTED, "木" to DayStatus.FAILURE, "金" to DayStatus.REST)
    private fun phase(minutes: Int = 4) = OutdoorPhase(
        LocalDate.of(2026, 12, 1), at(7, 2).toInstant(), at(7).toInstant(), 10, Instant.EPOCH, false, false, minutes
    )

    private fun build(now: ZonedDateTime, phase: OutdoorPhase? = null, streak: Int = 12, total: Int = 48,
                      today: DayRecord? = null, enabled: Boolean = true) =
        WidgetRules.build(now, settings.copy(enabled = enabled), phase, streak, total, week, today,
            if (enabled) settings.nextWake(now) else null)

    @Test fun modeFollowsPhaseAndDaytime() {
        val wake = LocalTime.of(7, 0)
        assertEquals(WidgetMode.MORNING, WidgetRules.mode(at(7, 5), wake, true))
        assertEquals(WidgetMode.DAY, WidgetRules.mode(at(9), wake, false))
        assertEquals(WidgetMode.DAY, WidgetRules.mode(at(7), wake, false))
        assertEquals(WidgetMode.NIGHT, WidgetRules.mode(at(18), wake, false))
        assertEquals(WidgetMode.NIGHT, WidgetRules.mode(at(6, 59), wake, false))
        assertTrue(WidgetRules.phaseActive(phase(), at(11, 59)))
        assertFalse(WidgetRules.phaseActive(phase(), at(12)))
        assertFalse(WidgetRules.phaseActive(phase(), at(8, 0, day = 2)))
        assertFalse(WidgetRules.phaseActive(null, at(8)))
    }

    @Test fun morningShowsProgress() {
        val model = build(at(7, 20), phase(4))
        assertEquals(WidgetMode.MORNING, model.mode)
        assertEquals(4, model.minutes)
        assertEquals(10, model.target)
        assertEquals(LocalTime.of(7, 2), model.wokeAt)
    }

    @Test fun morningSubShowsTheDeadlineUntilItPasses() {
        assertEquals("8:30 までに歩き終えると達成", build(at(7, 20), phase()).morningSub)
        assertEquals("8:30 までに歩き終えると達成", build(at(8, 30), phase()).morningSub)
        assertEquals("7:02 起床", build(at(8, 31), phase()).morningSub)
        assertEquals("", build(at(7, 20)).morningSub)
    }

    @Test fun morningDeadlineStopsAtNoon() {
        val late = phase().copy(since = at(11, 5).toInstant(), scheduled = at(11).toInstant())
        assertEquals("12:00 までに歩き終えると達成", build(at(11, 10), late).morningSub)
        assertEquals(at(12), build(at(11, 10), late).nextSwitch)
    }

    @Test fun nextSwitchIncludesTheMorningDeadline() {
        assertEquals(at(8, 30), build(at(7, 20), phase()).nextSwitch)
        assertEquals(at(12), build(at(8, 31), phase()).nextSwitch)
    }

    @Test fun widgetShowsEverythingOnlyWhenItFits() {
        for (mode in WidgetMode.entries) for (wide in listOf(false, true)) {
            // 最小の高さでは、どの表示も小さいほうを使う。
            assertFalse(WidgetSize.full(mode, wide, 110, 1f))
            assertTrue(WidgetSize.full(mode, wide, 200, 1.3f))
            val normal = WidgetSize.fullHeight(mode, wide, 1f)
            assertTrue(WidgetSize.fullHeight(mode, wide, 1.3f) > normal)
            assertTrue(WidgetSize.full(mode, wide, kotlin.math.ceil(normal).toInt(), 1f))
            assertFalse(WidgetSize.full(mode, wide, normal.toInt() - 1, 1f))
        }
    }

    @Test fun morningShowsStepsAndTheNextOne() {
        val done = setOf(MorningStep.CURTAIN, MorningStep.FACE)
        val model = WidgetRules.build(at(7, 20), settings, phase(), 12, 48, week, null, settings.nextWake(at(7, 20)), done)
        assertEquals(done, model.done)
        assertEquals("次は着替え", model.nextLabel)
        assertEquals("次はカーテン", build(at(7, 20), phase()).nextLabel)
        val all = WidgetRules.build(at(7, 20), settings, phase(), 12, 48, week, null, null, setOf(MorningStep.ENTRANCE))
        assertEquals("次は外へ", all.nextLabel)
    }

    @Test fun morningStartsWithTheAlarm() {
        val session = WakeSession(1, 1, 0, 5, 0, true, 0, 0, LocalDate.of(2026, 12, 1), LocalTime.of(7, 0), walked = 3)
        fun waking(now: ZonedDateTime) =
            WidgetRules.build(now, settings, null, 12, 48, week, null, settings.nextWake(now), session = session)
        val model = waking(at(7, 1))
        assertEquals(WidgetMode.MORNING, model.mode)
        assertEquals("8:30 までに歩き終えると達成", model.morningSub)
        assertEquals(3, model.minutes)
        assertEquals("次はカーテン", model.nextLabel)
        assertEquals("", waking(at(8, 31)).morningSub)
        assertEquals(WidgetMode.DAY, waking(at(12)).mode)
        assertEquals(WidgetMode.NIGHT, waking(at(6, 0, day = 2)).mode)
    }

    @Test fun dayShowsStreakTotalAndNext() {
        val record = DayRecord(LocalDate.of(2026, 12, 1), outdoorReachedAt = at(7, 30).toInstant(), outdoorMinutes = 14)
        val model = build(at(10), today = record)
        assertEquals(WidgetMode.DAY, model.mode)
        assertEquals("12", model.dayBig)
        assertEquals("日連続", model.dayUnit)
        assertEquals("48日", model.totalText)
        assertEquals("今朝 14分", model.todayWalk)
        assertEquals("次は 水 7:00", model.nextWakeLabel)
        assertEquals(listOf(DotKind.SUCCESS, DotKind.PROTECT, DotKind.SOFT, DotKind.SOFT), model.dots.map { it.second })
        assertNull(build(at(10), today = record.copy(outdoorReachedAt = null)).todayWalk)
        assertNull(build(at(10)).todayWalk)
    }

    @Test fun zeroStreakShowsTheTotalBig() {
        val model = build(at(10), streak = 0)
        assertEquals("48", model.dayBig)
        assertNotEquals("日連続", model.dayUnit)
        assertNull(model.totalText)
    }

    @Test fun nightShowsTomorrowOrThisMorning() {
        val evening = build(at(22))
        assertEquals("明日の朝", evening.nightTitle)
        assertEquals("7:00", evening.nightTime)
        assertEquals("0:30", evening.bedtime)
        assertEquals("12日連続", evening.streakText)
        val afterMidnight = build(at(1, 0, day = 2))
        assertEquals("今朝", afterMidnight.nightTitle)
        // 土曜の朝は休日の時刻
        assertEquals("7:30", build(at(22, 0, day = 4)).nightTime)
        assertNull(build(at(22), streak = 0).streakText)
    }

    @Test fun nightIsCalmWhenThereIsNoNextAlarm() {
        val model = build(at(22), enabled = false)
        assertEquals("明日はお休み", model.nightTitle)
        assertNull(model.nightTime)
        assertNull(model.bedtime)
    }

    @Test fun nightIsCalmWhenTomorrowIsSkipped() {
        val skipping = settings.copy(skips = setOf(LocalDate.of(2026, 12, 2)))
        fun skipped(now: ZonedDateTime) = WidgetRules.build(now, skipping, null, 12, 48, week, null, skipping.nextWake(now))
        val evening = skipped(at(22))
        assertEquals("明日はお休み", evening.nightTitle)
        assertNull(evening.nightTime)
        assertNull(evening.bedtime)
        assertEquals("次は 木 7:00", skipped(at(10)).nextWakeLabel)
        // 日付が変われば、次の朝は明日。
        assertEquals("明日の朝", skipped(at(1, 0, day = 2)).nightTitle)
        assertEquals("7:00", skipped(at(1, 0, day = 2)).nightTime)
    }

    @Test fun nextSwitchIsTheNearestBoundary() {
        val wakeOf = { _: LocalDate -> LocalTime.of(7, 0) }
        assertEquals(at(7), WidgetRules.nextSwitch(at(1), wakeOf))
        assertEquals(at(12), WidgetRules.nextSwitch(at(7), wakeOf))
        assertEquals(at(18), WidgetRules.nextSwitch(at(12), wakeOf))
        assertEquals(at(0, 0, day = 2), WidgetRules.nextSwitch(at(18), wakeOf))
        assertEquals(at(7, 0, day = 2), WidgetRules.nextSwitch(at(0, 0, day = 2), wakeOf))
    }
}
