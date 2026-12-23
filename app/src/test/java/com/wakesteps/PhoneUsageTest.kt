package com.wakesteps

import android.app.usage.UsageEvents.Event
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

    private val on = Event.SCREEN_INTERACTIVE
    private val off = Event.SCREEN_NON_INTERACTIVE
    private val lock = Event.KEYGUARD_SHOWN
    private val unlock = Event.KEYGUARD_HIDDEN

    private fun lastUse(vararg events: Pair<Long, Int>) =
        PhoneUsage.sleepGapStart(PhoneUsage.inUseChanges(events.toList()), 31 * h, 2 * h)

    @Test fun aGlanceWithoutUnlockingIsIgnored() {
        // 3:00 にロックを解除せず時計を見る
        assertEquals(23 * h, lastUse(22 * h to on, 22 * h to unlock, 23 * h to off, 23 * h + min to lock,
            27 * h to on, 27 * h + min to off))
    }

    @Test fun unlockMayComeBeforeOrAfterTheScreenTurnsOn() {
        val expected = listOf(22 * h + min to true, 23 * h to false)
        assertEquals(expected, PhoneUsage.inUseChanges(listOf(
            22 * h to unlock, 22 * h + min to on, 23 * h to off, 23 * h + min to lock)))
        assertEquals(expected, PhoneUsage.inUseChanges(listOf(
            22 * h to on, 22 * h + min to unlock, 23 * h to off, 23 * h + min to lock)))
    }

    @Test fun lockingDuringAVideoEndsUseWhenTheScreenGoesOff() {
        // 動画を流したままロック。ロックの知らせは消灯より後に来る。
        assertEquals(24 * h, lastUse(23 * h to on, 23 * h to unlock, 24 * h to off, 24 * h + min to lock))
        // 画面が点いたままロックの知らせが先に来た場合は、その時刻で終わる。
        assertEquals(24 * h, lastUse(23 * h to on, 23 * h to unlock, 24 * h to lock, 24 * h + min to off))
    }

    @Test fun aScreenLeftOnUntilLateGivesTheLateTime() {
        assertEquals(27 * h, lastUse(23 * h to on, 23 * h to unlock, 27 * h to off, 27 * h + min to lock))
    }

    @Test fun withoutKeyguardEventsOnlyTheScreenCounts() {
        assertEquals(23 * h, lastUse(22 * h to on, 23 * h to off, 27 * h to on, 27 * h + min to off))
    }

    @Test fun infersTheStateBeforeTheFirstEvents() {
        // 区間の始まりから使っていて、消灯して終わる
        assertEquals(listOf(23 * h to false), PhoneUsage.inUseChanges(listOf(23 * h to off, 23 * h + min to lock)))
        assertEquals(23 * h, lastUse(23 * h to off, 23 * h + min to lock))
        // 最初が解除なら、それまではロック中。最初が点灯なら、それまでは消灯。
        assertEquals(listOf(23 * h to true), PhoneUsage.inUseChanges(listOf(22 * h to on, 23 * h to unlock)))
        assertEquals(listOf(22 * h to true), PhoneUsage.inUseChanges(listOf(22 * h to on)))
    }

    @Test fun noStretchOfTwoHoursGivesNothing() {
        assertNull(lastUse(29 * h + min to off, 29 * h + 2 * min to lock))
        assertNull(lastUse())
    }
}
