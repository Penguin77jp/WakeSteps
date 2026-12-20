package com.wakesteps

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class RuleEngineTest {
    private val engine = RuleEngine()
    private val now = Instant.parse("2026-11-28T00:00:00Z")
    private val settings = AlarmSettings()

    @Test fun absoluteBoundsAndWeekdayWeekendDifference() {
        assertNull(engine.validateSettings(settings.copy(
            time = LocalTime.of(5, 0), weekendTime = LocalTime.of(4, 0),
            sleepWindow = 450, interval = 2, outdoorMin = 5
        )))
        assertNull(engine.validateSettings(settings.copy(
            time = LocalTime.of(11, 0), weekendTime = LocalTime.of(11, 0),
            sleepWindow = 540, interval = 10, outdoorMin = 30
        )))
        listOf(
            settings.copy(time = LocalTime.of(4, 59)),
            settings.copy(time = LocalTime.of(11, 1)), settings.copy(time = LocalTime.of(10, 30), weekendTime = LocalTime.of(11, 1)),
            settings.copy(weekendTime = LocalTime.of(8, 1)),
            settings.copy(sleepWindow = 449), settings.copy(sleepWindow = 541),
            settings.copy(outdoorMin = 4), settings.copy(outdoorMin = 31),
            settings.copy(interval = 1), settings.copy(interval = 11)
        ).forEach { assertNotNull(engine.validateSettings(it)) }

        val atMaximumDifference = settings.copy(time = LocalTime.of(7, 0), weekendTime = LocalTime.of(8, 0))
        assertNotNull(engine.rejection(atMaximumDifference, proposal("wake_weekday", "06:59"), emptyList(), now))
    }

    @Test fun manualSettingsAllowAWiderWakeRangeButKeepTheWeekendDifference() {
        assertNull(engine.validateSettings(settings.copy(time = LocalTime.of(4, 0), weekendTime = LocalTime.of(4, 30)), manual = true))
        assertNull(engine.validateSettings(settings.copy(time = LocalTime.of(11, 0), weekendTime = LocalTime.of(11, 0)), manual = true))
        assertNotNull(engine.validateSettings(settings.copy(time = LocalTime.of(3, 59), weekendTime = LocalTime.of(4, 0)), manual = true))
        assertNotNull(engine.validateSettings(settings.copy(time = LocalTime.of(11, 1), weekendTime = LocalTime.of(11, 1))))
        assertNotNull(engine.validateSettings(settings.copy(time = LocalTime.of(6, 0)), manual = true))
        assertEquals(LocalTime.of(7, 0), settings.copy(time = LocalTime.of(6, 0)).withWeekendFollowing().weekendTime)
    }

    @Test fun aiCanProposeUpToElevenAndWeekendFollowsTheCap() {
        val late = settings.copy(time = LocalTime.of(11, 0), weekendTime = LocalTime.of(11, 0))
        assertNull(engine.rejection(late, proposal("wake_weekday", "10:45"), emptyList(), now))
        assertNull(engine.validateSettings(late))
        assertEquals(LocalTime.of(11, 0), late.copy(weekendTime = LocalTime.of(11, 45)).withWeekendFollowing().weekendTime)
        assertNotNull(engine.validateSettings(late.copy(weekendTime = LocalTime.of(11, 15)), manual = true))
        assertEquals("05:00", SettingRule.WEEKDAY.min)
        assertEquals("11:00", SettingRule.WEEKDAY.max)
        assertTrue(SettingRule.entries.none { it.key == "wake_steps" })
    }

    @Test fun perChangeLimitsIncludeBoundaries() {
        assertNull(rejection("wake_weekday", "07:15"))
        assertNotNull(rejection("wake_weekday", "07:16"))
        assertNull(rejection("wake_weekend", "07:45"))
        assertNotNull(rejection("wake_weekend", "07:46"))
        assertNull(rejection("sleep_window_min", "465"))
        assertNotNull(rejection("sleep_window_min", "464"))
        assertNull(rejection("outdoor_min", "15"))
        assertNotNull(rejection("outdoor_min", "16"))
        assertNull(rejection("outdoor_min", "5"))
        assertNull(rejection("realarm_min", "10"))
    }

    @Test fun invalidKeyAndValueHaveReasons() {
        assertEquals("未知の設定項目です。", rejection("unknown", "1"))
        assertEquals("設定値を読み取れません。", rejection("wake_weekday", "7:00"))
        assertEquals("設定値を読み取れません。", rejection("wake_weekday", "07:90"))
        assertEquals("設定値を読み取れません。", rejection("outdoor_min", "3.5"))
        assertEquals("現在の設定値と同じです。", rejection("outdoor_min", "10"))
        // 廃止した項目の古い提案は読めるが、新しくは通らない。
        assertEquals("未知の設定項目です。", rejection("wake_steps", "30"))
    }

    @Test fun sevenDaysUseDecisionTimeAndIncludeManualChanges() {
        val recent = proposal("wake_weekend", "07:45").copy(
            createdAt = now.minus(Duration.ofDays(20)),
            proposer = "user", status = ProposalStatus.accepted,
            decidedAt = now.minus(Duration.ofDays(7)).plusMillis(1)
        )
        val next = proposal("outdoor_min", "15")
        assertNotNull(engine.rejection(settings, next, listOf(recent), now))
        assertNull(engine.rejection(settings, next, listOf(recent.copy(
            decidedAt = now.minus(Duration.ofDays(7))
        )), now))
        assertNull(engine.rejection(settings, next, listOf(recent.copy(
            status = ProposalStatus.reverted
        )), now))
    }

    @Test fun reviewsInNumericIdOrderWithOnlyOneWaitingAndExpiresAfterThreeDays() {
        val first = proposal("outdoor_min", "15").copy(id = "2")
        val invalid = proposal("outdoor_min", "99").copy(id = "3")
        val later = proposal("realarm_min", "8").copy(id = "10")
        val reviewed = engine.review(settings, listOf(later, invalid, first), now)
        assertEquals(listOf("2", "3", "10"), reviewed.map { it.id })
        assertEquals(listOf(ProposalStatus.waiting_user, ProposalStatus.rejected_rule, ProposalStatus.pending),
            reviewed.map { it.status })
        assertEquals("10", reviewed.first().oldValue)
        assertFalse(engine.isExpired(reviewed.first(), now.plus(Duration.ofDays(3)).minusMillis(1)))
        val expired = engine.review(settings, reviewed, now.plus(Duration.ofDays(3)))
        assertEquals(listOf(ProposalStatus.expired, ProposalStatus.rejected_rule, ProposalStatus.waiting_user),
            expired.map { it.status })
        assertNotNull(expired.first().resultReason)
    }

    private fun rejection(key: String, value: String) = engine.rejection(settings, proposal(key, value), emptyList(), now)
    private fun proposal(key: String, value: String) = Proposal("1", now, "AI", key, value, "理由")
}
