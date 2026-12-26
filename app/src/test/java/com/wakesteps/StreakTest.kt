package com.wakesteps

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class StreakTest {
    private val first = LocalDate.parse("2026-01-28")
    private fun date(offset: Long) = first.plusDays(offset)

    @Test fun protectsOnlyAnActiveStreakWithRecoveryWalkAndOnlyTwicePerMonth() {
        val first = LocalDate.parse("2026-01-10")
        fun date(offset: Long) = first.plusDays(offset)
        val records = listOf(1L, 7L).associate { date(it) to DayRecord(date(it), success = true) } +
            listOf(2L, 3L, 4L).associate { date(it) to DayRecord(date(it), success = false, recoveryWalk = true) }
        val result = StreakCalculator.calculate(first, date(8), records) { true }
        assertEquals(
            listOf(DayStatus.FAILURE, DayStatus.SUCCESS, DayStatus.PROTECTED, DayStatus.PROTECTED,
                DayStatus.FAILURE, DayStatus.FAILURE, DayStatus.FAILURE, DayStatus.SUCCESS, DayStatus.FUTURE),
            result.days.values.map { it.status }
        )
        assertEquals(listOf(0, 1, 1, 1, 0, 0, 0, 1, 1), result.days.values.map { it.streak })
        assertEquals(0, result.remainingProtections)
    }

    @Test fun failureWithoutRecoveryWalkBreaksTheStreakAndKeepsProtections() {
        val records = mapOf(
            first to DayRecord(first, success = true),
            date(1) to DayRecord(date(1), success = false, recoveryWalk = false)
        )
        val result = StreakCalculator.calculate(first, date(2), records, todayClosed = true) { true }
        assertEquals(listOf(DayStatus.SUCCESS, DayStatus.FAILURE, DayStatus.FAILURE), result.days.values.map { it.status })
        assertEquals(2, result.remainingProtections)
    }

    @Test fun restDoesNotUseProtectionAndImportedRecordsCannotCountAsSuccess() {
        val records = mapOf(
            first to DayRecord(first, success = true),
            date(2) to DayRecord(date(2), source = "healthconnect", success = true)
        )
        val result = StreakCalculator.calculate(first, date(3), records, todayClosed = true) { it != date(1) }
        assertEquals(listOf(DayStatus.SUCCESS, DayStatus.REST, DayStatus.FAILURE, DayStatus.FAILURE),
            result.days.values.map { it.status })
        assertEquals(0, result.streak)
        assertEquals(2, result.remainingProtections)
    }

    @Test fun JanuaryProtectionsDoNotCarryOverIntoFebruary() {
        val january30 = LocalDate.parse("2026-01-30")
        val records = (0L..3L).associate { offset ->
            val day = january30.plusDays(offset)
            day to if (offset == 0L) DayRecord(day, success = true) else DayRecord(day, success = false, recoveryWalk = true)
        }
        val result = StreakCalculator.calculate(january30, january30.plusDays(3), records) { true }
        assertEquals(1, result.remainingProtections)
        assertEquals(1, result.streak)
    }

    @Test fun successWindowIncludesThirtyMinutesAndStartsAtScheduledWake() {
        val wake = Instant.parse("2026-11-28T07:00:00Z")
        assertTrue(reachedInTime(wake, wake))
        assertTrue(reachedInTime(wake, wake.plusSeconds(1800)))
        assertFalse(reachedInTime(wake, wake.minusMillis(1)))
        assertFalse(reachedInTime(wake, wake.plusSeconds(1800).plusMillis(1)))
    }

    @Test fun reminderUsesTheNextMorningsScheduleIncludingWeekendTransitions() {
        val zone = ZoneId.of("Asia/Tokyo")
        val friday = ZonedDateTime.of(2026, 11, 27, 12, 0, 0, 0, zone)
        val sunday = friday.plusDays(2)
        val settings = AlarmSettings(enabled = true)
        assertEquals(friday.plusDays(1).withHour(7).withMinute(30), settings.nextWake(friday))
        // 就寝リマインダーは、スマホを置く目標（起床の6時間30分前）の30分前。
        assertEquals(friday.plusDays(1).withHour(0).withMinute(30), settings.nextBedtimeReminder(friday))
        assertEquals(sunday.plusDays(1).withHour(0).withMinute(0), settings.nextBedtimeReminder(sunday))
    }

    @Test fun skippingTheNextWakeMovesEveryReservationToTheFollowingMorning() {
        val zone = ZoneId.of("Asia/Tokyo")
        val evening = ZonedDateTime.of(2026, 11, 30, 21, 0, 0, 0, zone)
        val tuesday = evening.plusDays(1).toLocalDate()
        val settings = AlarmSettings(enabled = true, skips = setOf(tuesday))
        val wednesday = tuesday.plusDays(1).atTime(7, 0).atZone(zone)
        assertEquals(wednesday, settings.nextWake(evening))
        assertEquals(wednesday.withHour(0), settings.nextBedtimeReminder(evening))
        assertEquals(wednesday.toLocalDate(), Night.of(settings, evening).date)
        assertEquals(wednesday.minusMinutes(settings.phoneLead + 120L).toInstant(), Night.nextAsk(settings, evening))
        // 鳴る予定の時刻までは取り消せて、過ぎたら次の回をまた選べる。
        assertEquals(tuesday.atTime(7, 0).atZone(zone), settings.skippedWake(evening))
        assertNull(settings.skippedWake(tuesday.atTime(7, 0).atZone(zone)))
        assertNull(AlarmSettings(enabled = true).skippedWake(evening))
    }
}
