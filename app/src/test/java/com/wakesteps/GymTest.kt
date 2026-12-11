package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class GymTest {
    private val zone: ZoneId = ZoneOffset.ofHours(9)
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant()

    @Test fun keepsRunningOnTheSameDay() {
        assertNull(GymRules.closeIfStale(at(1, 19), at(1, 23, 59), zone))
    }

    @Test fun closesAForgottenSessionWithTheDefaultLengthAfterMidnight() {
        val closed = GymRules.closeIfStale(at(1, 19), at(2, 7), zone)!!
        assertEquals(at(1, 20), closed.end)
        assertTrue(closed.estimated)
    }

    @Test fun countsGymDaysFromMondayAndIgnoresShortVisits() {
        // 2026-12-07 は月曜。前の週の日曜は数えない。
        val sessions = listOf(
            GymSession(at(6, 19), at(6, 20)),          // 前の週
            GymSession(at(8, 19), at(8, 20)),          // 火 60分
            GymSession(at(8, 21), at(8, 21, 15)),      // 同じ日の2回目 15分
            GymSession(at(10, 19), at(10, 19, 10))     // 木 10分（20分未満）
        )
        val week = GymRules.week(sessions, LocalDate.of(2026, 12, 10), zone)
        assertEquals(1, week.days)
        assertEquals(85, week.minutes)
        assertEquals(3, week.sessions.size)
    }

    @Test fun asksThreeHoursAfterStart() {
        assertEquals(at(1, 22), GymRules.checkAt(at(1, 19)))
    }

    @Test fun roundTripsAndSkipsBrokenRows() {
        val sessions = listOf(GymSession(at(1, 19), at(1, 20)), GymSession(at(2, 19), at(2, 20), estimated = true))
        assertEquals(sessions, GymRules.decode(GymRules.encode(sessions)))
        assertEquals(sessions, GymRules.decode(GymRules.encode(sessions) + ";x,y,z;5,3,0"))
        assertTrue(GymRules.decode(null).isEmpty())
    }
}
