package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class ActivityTest {
    private val zone = ZoneOffset.ofHours(9)
    private fun at(hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, 1, hour, minute).atZone(zone).toInstant()

    @Test fun rangesFollowTheWeeklyTarget() {
        assertEquals(90..150, WeekMode.LIGHT.range(150))
        assertEquals(150..225, WeekMode.NORMAL.range(150))
        assertEquals(225..300, WeekMode.HARD.range(150))
    }

    @Test fun countsBriskMinutesButNotThoseInsideTheGym() {
        val dayStart = at(0)
        val perMinute = MutableList(24 * 60) { 0L }
        (7 * 60 until 7 * 60 + 10).forEach { perMinute[it] = 110 }   // 朝の散歩10分
        (8 * 60 until 8 * 60 + 5).forEach { perMinute[it] = 90 }     // ゆっくり歩き（数えない）
        (19 * 60 until 19 * 60 + 20).forEach { perMinute[it] = 120 } // ジムの中のトレッドミル
        val gym = listOf(GymSession(at(19), at(20)))
        assertEquals(10, ActivityRules.walkMinutes(perMinute, dayStart, gym))
    }

    @Test fun invalidatesWalkForBothDaysWhenAnEditRemovesTheOvernightPortion() {
        val first = LocalDate.of(2026, 12, 1)
        val dates = setOf(first, first.plusDays(1), first.plusDays(2))
        val previous = GymSession(at(23), at(0, 30).plusSeconds(24 * 3600L))
        val current = previous.copy(end = at(0).plusSeconds(24 * 3600L))
        assertEquals(dates - first.plusDays(2), ActivityRules.staleWalkDates(dates, listOf(previous), listOf(current), zone))
        assertEquals(setOf(first), ActivityRules.staleWalkDates(dates, listOf(current), emptyList(), zone))
        assertTrue(ActivityRules.staleWalkDates(dates, listOf(current), listOf(current), zone).isEmpty())
    }

    @Test fun sheetWeekTotalIncludesGymAndResetsAfterAnIncompleteWeek() {
        val monday = LocalDate.of(2026, 11, 30)
        val tuesday = monday.plusDays(1)
        val thursday = monday.plusDays(3)
        val nextMonday = monday.plusWeeks(1)
        val snapshot = ActivitySnapshot(
            from = monday,
            running = null,
            sessions = listOf(GymSession(at(19), at(20))),
            walk = mapOf(monday to 0, tuesday to 20, thursday to 10, nextMonday to 5),
            steps = emptyMap()
        )
        val days = sheetActivityDays(snapshot, nextMonday, zone)
        assertEquals(SheetActivityDay(0, 0), days[monday])
        assertEquals(SheetActivityDay(20, 80), days[tuesday])
        assertEquals(SheetActivityDay(null, null), days[monday.plusDays(2)])
        assertEquals(SheetActivityDay(10, null), days[thursday])
        assertEquals(SheetActivityDay(5, 5), days[nextMonday])
    }

    private fun week(total: Int, mode: WeekMode = WeekMode.NORMAL) = ActivityWeek(
        LocalDate.of(2026, 11, 30), mode, mode.range(150),
        listOf(DayActivity(LocalDate.of(2026, 11, 30), total, 0, false)), ActivityRules.DEFAULT_PLAN
    )

    @Test fun showsProgressSoFarEarlyAndWhatRemainsLate() {
        assertEquals("今週はこれから", ActivityRules.progressLine(week(0)))
        assertEquals("今週ここまで 40分", ActivityRules.progressLine(week(40)))
        assertEquals("あと 50分で幅に届く", ActivityRules.progressLine(week(100)))
        assertEquals("今週の幅に届いた", ActivityRules.progressLine(week(150)))
        assertEquals("幅を超えて動けた", ActivityRules.progressLine(week(230)))
    }

    @Test fun recentSumsTheLastSevenDaysAcrossTheWeekBoundary() {
        val today = LocalDate.of(2026, 12, 7) // 月曜
        val days = (0..9).map { DayActivity(today.minusDays(it.toLong()), 10, if (it == 3) 60 else 0, it == 3) }
        val recent = ActivityRules.recent(days, today, 150..225, firstDate = null)
        assertEquals(7 * 10 + 60, recent.total)
        assertEquals(7, recent.recordedDays)
    }

    @Test fun recentCountsOnlyDaysSinceTheFirstRecord() {
        val today = LocalDate.of(2026, 12, 7)
        val recent = ActivityRules.recent(emptyList(), today, 150..225, firstDate = today.minusDays(2))
        assertEquals(0, recent.total)
        assertEquals(3, recent.recordedDays)
    }

    @Test fun comparesSleepinessOnlyWithFourWeeksOnBothSides() {
        assertNull(ActivityRules.trend(listOf(200, 100, 180), listOf(listOf(2), listOf(3), listOf(2))).sleepiness)
        val trend = ActivityRules.trend(listOf(200, 100, 180, 120), listOf(listOf(2, 2), listOf(3), listOf(2), listOf(4)))
        assertEquals(150, trend.average)
        assertEquals(2.0 to 3.5, trend.sleepiness)
    }

    @Test fun planRoundTripsAndFallsBackToDefault() {
        val plan = ActivityRules.DEFAULT_PLAN + (DayOfWeek.WEDNESDAY to PlanDay.GO)
        assertEquals(plan, ActivityRules.decodePlan(ActivityRules.encodePlan(plan)))
        assertEquals(ActivityRules.DEFAULT_PLAN, ActivityRules.decodePlan(null))
        assertEquals(PlanDay.RESERVE, PlanDay.GO.next())
    }
}
