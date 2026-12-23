package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

class GuardTest {
    private val zone = ZoneOffset.ofHours(9)
    private fun at(h: Int, m: Int = 0, day: Int = 2): ZonedDateTime = LocalDateTime.of(2026, 12, day, h, m).atZone(zone)
    private val now = at(10).toInstant()
    private val today = LocalDate.of(2026, 12, 2)
    private fun ago(hours: Long, minutes: Long = 0) = now - Duration.ofHours(hours) - Duration.ofMinutes(minutes)
    private val up = Duration.ofDays(1)
    private val receiving = SleepTimes(registeredAt = ago(100), lastDataAt = ago(0, 20))
    private val failed = SleepTimes(registeredAt = ago(100), failure = SleepFailure.SERVICES, failedAt = now)

    private fun state(times: SleepTimes, supported: Boolean = true, enabled: Boolean = true) =
        GuardRules.sleepState(times, now, up, supported, enabled)

    private fun evaluate(
        missing: List<Need> = emptyList(), healthKnown: Boolean = true, sleepKnown: Boolean = true,
        times: SleepTimes = receiving, previous: List<String> = emptyList(), enabled: Boolean = true
    ) = GuardRules.evaluate(enabled, missing, healthKnown, sleepKnown, true, times, now, up, previous)

    @Test fun sleepStates() {
        assertEquals(SleepState.UNSUPPORTED, state(receiving, supported = false))
        assertEquals(SleepState.OFF, state(receiving, enabled = false))
        assertEquals(SleepState.RECEIVING, state(receiving))
        assertEquals(SleepState.WAITING, state(SleepTimes(registeredAt = ago(1))))
        // 1.0.112 からの更新直後は、何も記録がない。
        assertEquals(SleepState.CHECKING, state(SleepTimes()))
        assertEquals(SleepState.STALE, state(SleepTimes(registeredAt = ago(30))))
        assertEquals(SleepState.FAILED, state(failed))
    }

    @Test fun silenceStartsAtTwentyFourHours() {
        assertEquals(SleepState.WAITING, state(SleepTimes(registeredAt = ago(23, 59))))
        assertEquals(SleepState.STALE, state(SleepTimes(registeredAt = ago(24))))
        assertEquals(SleepState.RECEIVING, state(SleepTimes(ago(100), lastDataAt = ago(23, 59))))
        assertEquals(SleepState.STALE, state(SleepTimes(ago(100), lastDataAt = ago(24))))
    }

    @Test fun noSilenceRightAfterBoot() {
        val booting = Duration.ofMinutes(119)
        val booted = Duration.ofHours(2)
        fun state(times: SleepTimes, uptime: Duration) = GuardRules.sleepState(times, now, uptime, true, true)
        val old = SleepTimes(ago(100), lastDataAt = ago(30))
        assertEquals(SleepState.RECEIVING, state(old, booting))
        assertNull(GuardRules.sleepProblem(old, now, booting))
        assertEquals(SleepState.STALE, state(old, booted))
        assertEquals(SLEEP_STALE, GuardRules.sleepProblem(old, now, booted))
        assertEquals(SleepState.WAITING, state(SleepTimes(ago(30)), booting))
    }

    @Test fun countingRestartsAfterPermissionReturns() {
        // 許可がない間に記録は消えるので、3日後に登録できた時刻から数える。
        assertEquals(SleepState.WAITING, state(SleepTimes().registered(now)))
        assertEquals(now - Duration.ofHours(1), SleepTimes(ago(1)).registered(now).registeredAt)
    }

    @Test fun permissionProblemsAreNotPostedWhileTheAppIsOpen() {
        assertFalse(GuardRules.mayPost(listOf("CAMERA"), onScreen = true))
        assertFalse(GuardRules.mayPost(listOf("CAMERA", SLEEP_STALE), onScreen = true))
        assertTrue(GuardRules.mayPost(listOf(SLEEP_FAILED, SLEEP_STALE), onScreen = true))
        assertTrue(GuardRules.mayPost(listOf("CAMERA"), onScreen = false))
    }

    @Test fun recentDataSilencesARegistrationFailure() {
        assertNull(GuardRules.sleepProblem(failed.copy(lastDataAt = ago(1)), now, up))
        assertEquals(SLEEP_FAILED, GuardRules.sleepProblem(failed.copy(lastDataAt = ago(1, 1)), now, up))
        assertEquals(SLEEP_FAILED, GuardRules.sleepProblem(failed, now, up))
    }

    @Test fun clockMovedBackwards() {
        val future = now + Duration.ofDays(3)
        val times = SleepTimes(registeredAt = future, lastDataAt = future)
        assertEquals(SleepState.RECEIVING, state(times))
        assertEquals(now, times.clamped(now).lastDataAt)
        assertEquals(SleepState.STALE, GuardRules.sleepState(times.clamped(now), now + Duration.ofHours(24), up, true, true))
        assertEquals("眠りの推定：受信中（最後のデータ 今日 10:00）",
            GuardRules.sleepLine(times, at(10), up, true, true).text)
    }

    @Test fun sleepLines() {
        fun line(times: SleepTimes) = GuardRules.sleepLine(times, at(10), up, true, true)
        assertEquals(SleepLine("眠りの推定：受信中（最後のデータ 今日 9:40）"), line(receiving))
        assertEquals("眠りの推定：受信中（最後のデータ 昨日 23:00）", line(SleepTimes(lastDataAt = at(23, day = 1).toInstant())).text)
        assertEquals(SleepLine("眠りの推定：登録済み。最初のデータを待っています"), line(SleepTimes(ago(1))))
        assertEquals(SleepLine("眠りの推定：登録を確かめています"), line(SleepTimes()))
        assertEquals(SleepLine("眠りの推定：24時間以上データが届いていません", retry = true), line(SleepTimes(ago(30))))
        assertEquals(SleepLine("眠りの推定：登録できませんでした", SleepFailure.SERVICES.text, true), line(failed))
        assertFalse(GuardRules.sleepLine(receiving, at(10), up, false, true).retry)
    }

    @Test fun failureReasons() {
        assertEquals(SleepFailure.PERMISSION, SleepFailure.of(null, true))
        assertEquals(SleepFailure.SERVICES, SleepFailure.of(17, false))
        assertEquals(SleepFailure.TEMPORARY, SleepFailure.of(7, false))
        assertEquals(SleepFailure.OTHER, SleepFailure.of(null, false))
    }

    @Test fun alarmOffFindsNothing() {
        assertEquals(emptyList<String>(), evaluate(listOf(Need.OVERLAY), times = failed, enabled = false).problems)
    }

    @Test fun missingActivityIsReportedOnce() {
        assertEquals(listOf("ACTIVITY"), evaluate(listOf(Need.ACTIVITY), times = failed).problems)
    }

    @Test fun problemsAreOrderedAndSleepComesLast() {
        val found = evaluate(listOf(Need.OVERLAY, Need.CAMERA), times = SleepTimes(ago(30)))
        assertEquals(listOf("CAMERA", "OVERLAY", SLEEP_STALE), found.problems)
        assertFalse(GuardRules.opensSettings(found.problems))
        assertTrue(GuardRules.opensSettings(listOf(SLEEP_STALE)))
    }

    @Test fun unknownHealthKeepsThePreviousResultAndDoesNotNotify() {
        val kept = evaluate(healthKnown = false, previous = listOf("HEALTH"))
        assertEquals(listOf("HEALTH"), kept.problems)
        assertFalse(GuardRules.shouldNotify(kept, today, Notified()))
        assertEquals(emptyList<String>(), evaluate(listOf(Need.HEALTH), healthKnown = false).problems)
    }

    @Test fun unknownRegistrationIsNotAFailure() {
        assertEquals(emptyList<String>(), evaluate(sleepKnown = false, times = failed).problems)
        val kept = evaluate(sleepKnown = false, times = failed, previous = listOf(SLEEP_FAILED))
        assertEquals(listOf(SLEEP_FAILED), kept.problems)
        assertFalse(GuardRules.shouldNotify(kept, today, Notified()))
        // 途切れは時刻だけで分かる。
        assertEquals(listOf(SLEEP_STALE), evaluate(sleepKnown = false, times = SleepTimes(ago(30))).problems)
    }

    @Test fun notifiesOncePerDayAndAgainForANewProblem() {
        val one = Findings(listOf("CAMERA"))
        assertTrue(GuardRules.shouldNotify(one, today, Notified()))
        val after = GuardRules.notified(Notified(), today, one.problems)
        assertFalse(GuardRules.shouldNotify(one, today, after))
        assertTrue(GuardRules.shouldNotify(one, today.plusDays(1), after))
        val two = Findings(listOf("CAMERA", "OVERLAY"))
        assertTrue(GuardRules.shouldNotify(two, today, after))
        // 直って、また外れても、同じ日の同じ内容は知らせない。
        val both = GuardRules.notified(after, today, two.problems)
        assertFalse(GuardRules.shouldNotify(Findings(listOf("OVERLAY")), today, both))
        assertFalse(GuardRules.shouldNotify(Findings(emptyList()), today.plusDays(1), both))
    }

    @Test fun texts() {
        assertEquals("身体活動がオフです" to "歩数と眠った時刻を記録できません。押すと直せます",
            GuardRules.message(listOf("ACTIVITY")))
        assertEquals(
            "確かめたい設定が2件あります" to
                "・身体活動がオフです（歩数と眠った時刻を記録できません）\n" +
                "・眠りの推定にデータが届いていません（眠った時刻を推定できません）\n押すと直せます",
            GuardRules.message(listOf("ACTIVITY", SLEEP_STALE))
        )
        Need.entries.forEach { assertTrue(GuardRules.message(listOf(it.name)).first.isNotEmpty()) }
    }

    @Test fun widgetShowsSetupOnlyInDayAndNight() {
        val settings = AlarmSettings(enabled = true, time = LocalTime.of(7, 0))
        val phase = OutdoorPhase(today, at(7, 2).toInstant(), at(7).toInstant(), 10, now, false, false, 4)
        fun build(time: ZonedDateTime, needs: Boolean, walking: OutdoorPhase? = null) = WidgetRules.build(
            time, settings, walking, 12, 48, emptyList(), null, settings.nextWake(time), needsSetup = needs
        )
        for (time in listOf(at(9), at(22))) {
            assertNull(build(time, false).setup)
            val shown = build(time, true)
            assertEquals("設定が必要", shown.setup)
            // ほかの行は変えない（起床時刻と布団の目安は隠さない）。
            assertEquals(build(time, false), shown.copy(setup = null))
        }
        assertNull(build(at(7, 20), true, phase).setup)
    }
}
