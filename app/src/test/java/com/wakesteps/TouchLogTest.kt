package com.wakesteps

import org.junit.Assert.*
import org.junit.Test

class TouchLogTest {
    private val h = 3_600_000L
    private val min = 60_000L

    @Test fun lastTouchBeforeTheLongestQuietStretchIsTheBedtime() {
        // 18:00〜9:30 の区間。4:30 まで触り、そのあとアラームまで触らない（6:55 に画面は点いたが操作はない）
        val touches = listOf(22 * h, 26 * h, 28 * h + 30 * min)
        assertEquals(28 * h + 30 * min, TouchLog.lastTouchBeforeSleep(touches, 18 * h, 33 * h + 30 * min, 2 * h))
    }

    @Test fun aShortUseAtNightDoesNotHideTheEarlierSleep() {
        // 0:00 に寝て、3:00 に1分だけ使い、7:00 起床。長いほう（0:00〜3:00 より 3:01〜7:00）が選ばれる
        val touches = listOf(23 * h, 24 * h, 27 * h, 27 * h + min)
        assertEquals(27 * h + min, TouchLog.lastTouchBeforeSleep(touches, 18 * h, 31 * h, 2 * h))
        // 起床の30分前に少し触っただけなら、前の長い区間が選ばれる
        val early = listOf(24 * h, 30 * h + 30 * min)
        assertEquals(24 * h, TouchLog.lastTouchBeforeSleep(early, 18 * h, 31 * h, 2 * h))
    }

    @Test fun noTouchesOrNoLongGapGivesNothing() {
        assertNull(TouchLog.lastTouchBeforeSleep(emptyList(), 18 * h, 31 * h, 2 * h))
        assertNull(TouchLog.lastTouchBeforeSleep(listOf(30 * h), 18 * h, 31 * h, 2 * h))
        assertNull(TouchLog.lastTouchBeforeSleep(listOf(10 * h, 32 * h), 18 * h, 31 * h, 2 * h))
    }

    @Test fun coverageNeedsTheServiceRunningAllNight() {
        assertTrue(TouchLog.covered(listOf(1L to true), 18 * h, 31 * h))
        assertFalse(TouchLog.covered(emptyList(), 18 * h, 31 * h))
        assertFalse(TouchLog.covered(listOf(20 * h to true), 18 * h, 31 * h))
        assertFalse(TouchLog.covered(listOf(1L to true, 25 * h to false), 18 * h, 31 * h))
        assertFalse(TouchLog.covered(listOf(1L to true, 10 * h to false), 18 * h, 31 * h))
        assertTrue(TouchLog.covered(listOf(1L to true, 10 * h to false, 12 * h to true), 18 * h, 31 * h))
    }

    @Test fun parsesTheFileFormat() {
        val entries = TouchLog.parse(listOf("S100", "T300", "T200", "E400", "", "X1", "Tbad"))
        assertEquals(listOf(200L, 300L), entries.touches)
        assertEquals(listOf(100L to true, 400L to false), entries.marks)
    }

    @Test fun statusShowsWhetherRecordingAndTodaysMinutes() {
        val running = TouchLog.status(TouchLog.Entries(listOf(5 * h, 25 * h, 26 * h), listOf(1L to true)), 24 * h)
        assertEquals(TouchLog.Status(true, 1L, 26 * h, 2), running)
        val stopped = TouchLog.status(TouchLog.Entries(listOf(5 * h), listOf(1L to true, 6 * h to false)), 24 * h)
        assertFalse(stopped.recording)
        assertNull(stopped.since)
        assertFalse(TouchLog.status(TouchLog.Entries(emptyList(), emptyList()), 0).recording)
    }
}
