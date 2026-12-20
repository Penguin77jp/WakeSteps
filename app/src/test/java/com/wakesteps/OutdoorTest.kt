package com.wakesteps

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

    @Test fun successNeedsWakeWithinThirtyMinutesAndOutdoorWithinSixtyMinutes() {
        val wake = Instant.parse("2026-11-28T07:00:00Z")
        val woke = wake.plusSeconds(20 * 60)
        assertTrue(isSuccessfulDay(wake, woke, woke.plusSeconds(60 * 60)))
        assertFalse(isSuccessfulDay(wake, woke, woke.plusSeconds(60 * 60 + 1)))
        assertFalse(isSuccessfulDay(wake, woke, null))
        assertFalse(isSuccessfulDay(wake, wake.plusSeconds(31 * 60), wake.plusSeconds(40 * 60)))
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
