package com.wakesteps

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WakeRulesTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val monday = LocalDate.parse("2026-12-07")

    // ---- 玄関のコード ----
    @Test fun entranceCodeIsStoredOnlyAsAHashOfFormatAndValue() {
        val hash = EntranceCode.hash(256, "https://example.com/door")
        assertEquals(64, hash.length)
        assertFalse(hash.contains("example"))
        assertTrue(EntranceCode.matches(hash, 256, "https://example.com/door"))
        assertFalse(EntranceCode.matches(hash, 32, "https://example.com/door"))
        assertFalse(EntranceCode.matches(hash, 256, "https://example.com/door2"))
        assertFalse(EntranceCode.matches(null, 256, "x"))
        assertTrue(WakeMethod.startsInFallback(null))
        assertFalse(WakeMethod.startsInFallback(hash))
        assertEquals(3, WakeMethod.FALLBACK_MIN)
    }

    // ---- 今日は休む ----
    @Test fun restIsLimitedToTwoPerWeekStartingMonday() {
        val rests = listOf(monday, monday.plusDays(2))
        assertEquals(0, RestRules.remaining(rests, monday.plusDays(3)))
        assertEquals(1, RestRules.remaining(listOf(monday), monday.plusDays(3)))
        // 日曜（前の週）の休みは今週に数えない。
        assertEquals(2, RestRules.remaining(listOf(monday.minusDays(1)), monday))
        assertEquals(2, RestRules.remaining(emptyList(), monday))
        assertEquals(0f, RestRules.progress(0), 0f)
        assertEquals(0.5f, RestRules.progress(5_000), 1e-6f)
        assertEquals(1f, RestRules.progress(20_000), 0f)
    }

    @Test fun restDayNeitherExtendsNorBreaksTheStreak() {
        val first = LocalDate.parse("2026-12-01")
        val records = mapOf(
            first to DayRecord(first, success = true),
            first.plusDays(1) to DayRecord(first.plusDays(1), alarmStartedAt = Instant.EPOCH, wakeMethod = WakeMethod.REST),
            first.plusDays(2) to DayRecord(first.plusDays(2), success = true)
        )
        val result = StreakCalculator.calculate(first, first.plusDays(3), records, todayClosed = true) { true }
        assertEquals(listOf(DayStatus.SUCCESS, DayStatus.REST, DayStatus.SUCCESS, DayStatus.FAILURE), result.days.values.map { it.status })
        assertEquals(listOf(1, 1, 2, 0), result.days.values.map { it.streak })
        assertEquals(2, result.remainingProtections)
    }

    // ---- 音量 ----
    @Test fun volumeCapsAreFortySixtySeventyAndDuckToTwenty() {
        assertEquals(0.4f, AlarmVolume.limitFor(1), 0f)
        assertEquals(0.6f, AlarmVolume.limitFor(2), 0f)
        assertEquals(0.7f, AlarmVolume.limitFor(3), 0f)
        assertEquals(0.7f, AlarmVolume.limitFor(12), 0f)
        assertEquals(0.2f, AlarmVolume.apply(0.6f, true), 0f)
        assertEquals(0.1f, AlarmVolume.apply(0.1f, true), 0f)
        assertEquals(0.6f, AlarmVolume.apply(0.6f, false), 0f)
        // 下げるのは、スキャナーを開いてから60秒だけ。開いたままでも元の音量に戻る。閉じている（0）なら下げない。
        assertTrue(AlarmVolume.scannerDucked(10_000, 10_000))
        assertTrue(AlarmVolume.scannerDucked(10_000, 69_999))
        assertFalse(AlarmVolume.scannerDucked(10_000, 70_000))
        assertFalse(AlarmVolume.scannerDucked(10_000, 5_000))
        assertFalse(AlarmVolume.scannerDucked(0, 1_000))
    }

    // ---- スマホを置く目標 ----
    @Test fun phoneLeadGrowsByFifteenWhenTwoOfThreeNightsMetTheTarget() {
        assertEquals(405, PhoneTarget.next(390, 480, listOf(true, false, true)))
        assertEquals(405, PhoneTarget.next(390, 480, listOf(false, true, true)))
        assertEquals(390, PhoneTarget.next(390, 480, listOf(true, false, false)))
        assertEquals(390, PhoneTarget.next(390, 480, listOf(false, false, false)))
        // 上限は布団にいる時間。下げることはしない（上限を下回るときだけ切り詰める）。
        assertEquals(480, PhoneTarget.next(480, 480, listOf(true, true, true)))
        assertEquals(450, PhoneTarget.next(480, 450, listOf(false, false, false)))
        assertEquals(480, PhoneTarget.next(470, 480, listOf(true, true, false)))
    }

    @Test fun nightMeetsTargetWithinFifteenMinutesAndMissingDataDoesNot() {
        val wake = Instant.parse("2026-12-07T00:00:00Z")
        val target = wake.minusSeconds(390 * 60L)
        assertTrue(PhoneTarget.met(target.plusSeconds(15 * 60), wake, 390))
        assertFalse(PhoneTarget.met(target.plusSeconds(15 * 60 + 1), wake, 390))
        assertFalse(PhoneTarget.met(null, wake, 390))
        assertEquals(LocalTime.of(2, 30), PhoneTarget.time(LocalTime.of(9, 0), 390))
        val settings = AlarmSettings(time = LocalTime.of(9, 0), weekendTime = LocalTime.of(9, 0))
        val next = settings.nextBedtimeReminder(java.time.ZonedDateTime.of(2026, 12, 7, 12, 0, 0, 0, zone))
        assertEquals(LocalTime.of(2, 0), next.toLocalTime())
        assertFalse(PhoneTarget.due(LocalDate.parse("2026-12-07"), LocalDate.parse("2026-12-09")))
        assertTrue(PhoneTarget.due(LocalDate.parse("2026-12-07"), LocalDate.parse("2026-12-10")))
        assertTrue(PhoneTarget.due(null, LocalDate.parse("2026-12-07")))
    }

    // ---- 睡眠の余裕 ----
    private fun night(date: LocalDate, hours: Double?, woke: Boolean = true, second: Int? = null, slept: Boolean? = null,
                      method: String? = WakeMethod.QR): DayRecord {
        val wake = LocalTime.of(10, 0)
        val scheduled = date.atTime(wake).atZone(zone).toInstant()
        return DayRecord(
            date, scheduledWake = wake, alarmStartedAt = scheduled,
            goalReachedAt = if (woke) scheduled.plusSeconds(10 * 60) else null,
            phoneLastUse = hours?.let { scheduled.minusSeconds((it * 3600).toLong()) },
            secondSleepAlarms = second, sleptAgain = slept, wakeMethod = method
        )
    }

    @Test fun medianNeedsThreeNightsAndSpansSevenDays() {
        val today = LocalDate.parse("2026-12-10")
        val records = listOf(6.0, 5.0, 8.0, 5.5).mapIndexed { i, h -> night(today.minusDays(i.toLong()), h) }
        assertEquals(345L, SleepOpportunity.median(records, today, zone))
        assertTrue(SleepOpportunity.short(330))
        assertFalse(SleepOpportunity.short(420))
        assertNull(SleepOpportunity.median(records.take(2), today, zone))
        assertNull(SleepOpportunity.median(records.map { it.copy(phoneLastUse = null) }, today, zone))
        assertFalse(SleepOpportunity.short(null))
        // 7日より前の夜は数えない。
        assertNull(SleepOpportunity.median(listOf(night(today.minusDays(7), 5.0), night(today.minusDays(8), 5.0), night(today.minusDays(9), 5.0)), today, zone))
    }

    // ---- 自動で早める ----
    private val steadyWeek = (1L..7L).map { night(monday.plusDays(it), 7.5) }

    @Test fun advancesOnlyWhenBothHoldOnFiveOfSevenDays() {
        val ok = AutoAdvance.decide(LocalTime.of(11, 0), LocalTime.of(11, 0), steadyWeek, false, zone)
        assertTrue(ok.advance)
        // 睡眠の余裕が足りない日が3日 → 4日だけ満たす。
        val shortSleep = steadyWeek.mapIndexed { i, d -> if (i < 3) night(d.date, 6.0) else d }
        assertFalse(AutoAdvance.decide(LocalTime.of(11, 0), LocalTime.of(11, 0), shortSleep, false, zone).advance)
        // 5日ちょうどなら動く。
        val five = steadyWeek.mapIndexed { i, d -> if (i < 2) night(d.date, 6.9) else d }
        assertTrue(AutoAdvance.decide(LocalTime.of(11, 0), LocalTime.of(11, 0), five, false, zone).advance)
        // データがない日は満たさない。
        val missing = steadyWeek.mapIndexed { i, d -> if (i < 3) null else d }
        assertFalse(AutoAdvance.decide(LocalTime.of(11, 0), LocalTime.of(11, 0), missing, false, zone).advance)
        val noPhone = steadyWeek.mapIndexed { i, d -> if (i < 3) d.copy(phoneLastUse = null) else d }
        assertFalse(AutoAdvance.decide(LocalTime.of(11, 0), LocalTime.of(11, 0), noPhone, false, zone).advance)
    }

    @Test fun steadyWakeNeedsOnTimeNoSecondSleepNoSelfReportAndNoRest() {
        fun decide(days: List<DayRecord?>) = AutoAdvance.decide(LocalTime.of(11, 0), LocalTime.of(11, 0), days, false, zone).advance
        assertFalse(decide(steadyWeek.mapIndexed { i, d -> if (i < 3) d.copy(secondSleepAlarms = 1) else d }))
        assertFalse(decide(steadyWeek.mapIndexed { i, d -> if (i < 3) d.copy(sleptAgain = true) else d }))
        assertTrue(decide(steadyWeek.mapIndexed { i, d -> if (i < 3) d.copy(sleptAgain = false, secondSleepAlarms = 0) else d }))
        assertFalse(decide(steadyWeek.mapIndexed { i, d -> if (i < 3) d.copy(wakeMethod = WakeMethod.REST) else d }))
        assertFalse(decide(steadyWeek.mapIndexed { i, d ->
            if (i < 3) d.copy(goalReachedAt = d.alarmStartedAt!!.plusSeconds(31 * 60)) else d
        }))
        assertFalse(decide(steadyWeek.mapIndexed { i, d -> if (i < 3) d.copy(goalReachedAt = null) else d }))
    }

    @Test fun holdsAfterARecentChangeAndNeverMovesBelowNine() {
        assertFalse(AutoAdvance.decide(LocalTime.of(11, 0), LocalTime.of(11, 0), steadyWeek, true, zone).advance)
        assertFalse(AutoAdvance.decide(LocalTime.of(9, 0), LocalTime.of(9, 0), steadyWeek, false, zone).advance)
        assertFalse(AutoAdvance.decide(LocalTime.of(8, 0), LocalTime.of(8, 30), steadyWeek, false, zone).advance)
        val at = { weekday: LocalTime, weekend: LocalTime ->
            AutoAdvance.advanced(AlarmSettings(time = weekday, weekendTime = weekend))
        }
        assertEquals(LocalTime.of(10, 45) to LocalTime.of(10, 45), at(LocalTime.of(11, 0), LocalTime.of(11, 0)).let { it.time to it.weekendTime })
        assertEquals(LocalTime.of(9, 0) to LocalTime.of(9, 0), at(LocalTime.of(9, 10), LocalTime.of(9, 10)).let { it.time to it.weekendTime })
        // 9:00以下の値は動かさない。休日は平日の±60分に収まる。
        assertEquals(LocalTime.of(9, 0) to LocalTime.of(9, 45), at(LocalTime.of(9, 0), LocalTime.of(10, 0)).let { it.time to it.weekendTime })
        assertEquals(LocalTime.of(7, 0) to LocalTime.of(7, 30), at(LocalTime.of(7, 0), LocalTime.of(7, 30)).let { it.time to it.weekendTime })
    }

    @Test fun firstFourteenDaysAreQuietThenOncePerSevenDays() {
        val start = LocalDate.parse("2026-12-01")
        assertFalse(AutoAdvance.due(start, null, start.plusDays(13)))
        assertTrue(AutoAdvance.due(start, null, start.plusDays(14)))
        assertFalse(AutoAdvance.due(start, start.plusDays(14), start.plusDays(20)))
        assertTrue(AutoAdvance.due(start, start.plusDays(14), start.plusDays(21)))
    }

    // ---- 自己申告 ----
    @Test fun selfReportAsksAfterNoonOnlyForRungNonRestDaysUntilAnswered() {
        val today = LocalDate.parse("2026-12-10")
        val rang = night(today, 7.0)
        fun due(record: DayRecord?, hour: Int) = SelfReport.due(record, today, LocalDateTime.of(today, LocalTime.of(hour, 0)))
        assertFalse(due(rang, 11))
        assertTrue(due(rang, 12))
        assertFalse(due(rang.copy(sleptAgain = false), 13))
        assertFalse(due(rang.copy(wakeMethod = WakeMethod.REST), 13))
        assertFalse(due(rang.copy(alarmStartedAt = null), 13))
        assertFalse(due(null, 13))
        assertFalse(due(rang.copy(date = today.minusDays(1)), 13))
    }

    // ---- シートの行 ----
    @Test fun sheetRowHasExactlyTheTwentyOneColumnsWithLocalClockTimes() {
        val day = night(LocalDate.parse("2026-12-10"), 7.0).copy(
            source = "app", success = true, streak = 3, sleepiness = 2, outdoorMinutes = 12, ringCount = 2,
            recoveryWalk = null, stepGoal = 30, steps60min = 4000, sleepStart = Instant.EPOCH, freezeUsed = true
        )
        val row = SheetLog.row(day, null, 31, 45L, "normal", zone)
        assertEquals(SheetLog.COLUMNS.toSet(), row.keys().asSequence().toSet())
        assertEquals(21, SheetLog.COLUMNS.size)
        assertEquals(SheetLog.COLUMNS.size, SheetLog.COLUMNS.toSet().size)
        assertEquals("10:10", row.getString("goal_reached_at"))
        assertEquals("03:00", row.getString("phone_last_use"))
        assertFalse(row.has("gym_start"))
        assertFalse(row.has("ring_count"))
        assertTrue(row.isNull("sleep_min"))
        assertEquals("10:00", row.getString("scheduled_wake"))
        assertEquals("qr", row.getString("wake_method"))
        assertTrue(row.isNull("slept_again"))
        assertEquals(31, row.getInt("active_min"))
    }

    @Test fun oldRecordsShowStepsAsTheMethodAndStillLoad() {
        val old = JSONObject("""{"date":"2026-11-20","source":"app","goal_reached_at":"2026-11-19T22:10:00Z","scheduled_wake":"07:00","success":true}""")
        val day = dayFromJson(old)
        assertNull(day.wakeMethod)
        assertNull(day.sleptAgain)
        assertEquals(WakeMethod.STEPS, SheetLog.method(day))
        assertNull(SheetLog.method(DayRecord(day.date)))
        val back = dayFromJson(day.copy(wakeMethod = "fallback", sleptAgain = true).toJson())
        assertEquals("fallback", back.wakeMethod)
        assertEquals(true, back.sleptAgain)
        assertEquals(WakeMethod.REST, SheetLog.method(DayRecord(day.date, wakeMethod = WakeMethod.REST)))
    }

    @Test fun settingsPayloadHasPhoneTargetAndNoWakeSteps() {
        val now = java.time.ZonedDateTime.of(2026, 12, 10, 20, 0, 0, 0, zone)
        val payload = WakeSheet.payload(AlarmSettings(time = LocalTime.of(9, 0), weekendTime = LocalTime.of(9, 0)), emptyList(), emptyList(), "", now)
        val rows = payload.getJSONArray("settings").objects()
        assertTrue(rows.none { it.getString("key") == "wake_steps" })
        assertEquals("02:30", rows.single { it.getString("key") == "phone_target" }.getString("value"))
        val auto = Proposal("auto-1", Instant.EPOCH, "auto", "wake_weekday", "10:45", "理由", ProposalStatus.accepted, Instant.EPOCH, null, "11:00")
        val sent = WakeSheet.payload(AlarmSettings(), emptyList(), listOf(auto, auto.copy(id = "12")), "", now).getJSONArray("proposals").objects()
        // 自動・手動の変更は行全体、AI の提案は状態だけを送る。
        assertTrue(sent[0].has("created_at") && sent[0].has("old_value") && sent[0].has("proposer"))
        assertFalse(sent[1].has("created_at"))
    }

    @Test fun fallbackWakeTimeIsWhenTheWalkEndedNotWhenItArrived() {
        val from = java.time.Instant.parse("2026-12-22T02:00:00Z")
        val now = from.plusSeconds(39 * 60)
        // 5〜8分目に歩いた歩数が、39分後にまとめて届いた。3分続いた時点（7分目の終わり）を使う。
        val late = List(39) { if (it in 4..7) 80L else 0L }
        assertEquals(from.plusSeconds(7 * 60), WakeMethod.fallbackReachedAt(from, late, now))
        // 1分刻みで届いていない、読めないときは、気づいた時刻。
        assertEquals(now, WakeMethod.fallbackReachedAt(from, List(39) { 5L }, now))
        assertEquals(now, WakeMethod.fallbackReachedAt(from, null, now))
        assertEquals(now, WakeMethod.fallbackReachedAt(from, emptyList(), now))
    }
}
