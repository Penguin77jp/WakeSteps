package com.wakesteps

import org.junit.Assert.*
import org.junit.Test

class PhoneUsageTest {
    private val h = 3_600_000L
    private val min = 60_000L

    @Test fun picksTheLongestDarkStretchEvenIfThePhoneWasCheckedAtNight() {
        // 23:00 消灯、3:00 に1分だけ時計を見る、7:00 起床
        val events = listOf(22 * h to true, 23 * h to false, 27 * h to true, 27 * h + min to false, 31 * h to true)
        assertEquals(23 * h, PhoneUsage.sleepGapStart(events, 31 * h, 2 * h))
    }

    @Test fun usesTheAlarmAsTheEndWhenThePhoneStayedOffAndIgnoresShortGaps() {
        assertEquals(25 * h, PhoneUsage.sleepGapStart(listOf(24 * h to true, 25 * h to false), 31 * h, 2 * h))
        assertNull(PhoneUsage.sleepGapStart(listOf(24 * h to false, 25 * h to true), 26 * h, 2 * h))
        assertNull(PhoneUsage.sleepGapStart(emptyList(), 31 * h, 2 * h))
    }
}
