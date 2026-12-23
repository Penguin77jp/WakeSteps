package com.wakesteps

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class NightTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val date: LocalDate = LocalDate.parse("2026-12-10")

    private fun at(text: String, day: LocalDate = date): Instant =
        day.atTime(LocalTime.parse(text)).atZone(zone).toInstant()

    private fun zoned(text: String): ZonedDateTime = LocalDateTime.parse(text).atZone(zone)

    // 10:00起床・390分前が目標なので、目標は3:30、決める画面は1:30から。
    private val wake = at("10:00")
    private val target = at("03:30")
    private val empty = NightRecord(date)

    private fun decide(
        time: String, state: NightRecord = empty, inUse: Boolean = true, inCall: Boolean = false,
        ringing: Boolean = false, enabled: Boolean = true, wakeAt: Instant = wake, targetAt: Instant = target
    ) = NightRules.decide(at(time), wakeAt, targetAt, state, enabled, inUse, inCall, ringing)

    // ---- いつ出すか ----

    @Test fun asksTwoHoursBeforeTheTargetOnTheWakeDate() {
        val settings = AlarmSettings(enabled = true, time = LocalTime.of(10, 0), weekendTime = LocalTime.of(10, 0))
        val night = Night.of(settings, zoned("2026-12-09T20:00"))
        assertEquals(date, night.date)
        assertEquals(at("03:30"), night.target)
        assertEquals(at("01:30"), NightRules.askAt(night.target))
        assertEquals(at("01:30"), Night.nextAsk(settings, zoned("2026-12-09T20:00")))
    }

    @Test fun sevenOClockWakeAsksOnTheEveningBefore() {
        val settings = AlarmSettings(enabled = true, time = LocalTime.of(7, 0), weekendTime = LocalTime.of(7, 0))
        val night = Night.of(settings, zoned("2026-12-09T20:00"))
        assertEquals(date, night.date)
        assertEquals(at("22:30", date.minusDays(1)), NightRules.askAt(night.target))
    }

    @Test fun nextAskFollowsWeekdayAndWeekendWakeAcrossMidnight() {
        val settings = AlarmSettings(enabled = true, time = LocalTime.of(7, 0), weekendTime = LocalTime.of(8, 0))
        // 金曜の23:00：今夜（土曜8:00起床）の決める画面は23:30。
        val friday = LocalDate.parse("2026-12-11")
        assertEquals(at("23:30", friday), Night.nextAsk(settings, zoned("2026-12-11T23:00")))
        // 日曜の23:45（月曜7:00起床、22:30は過ぎた）：次は月曜の22:30。
        assertEquals(at("22:30", friday.plusDays(3)), Night.nextAsk(settings, zoned("2026-12-13T23:45")))
        // 日付をまたいでも、同じ起床の夜。
        assertEquals(friday.plusDays(1), Night.of(settings, zoned("2026-12-12T00:30")).date)
    }

    @Test fun showsTheAskScreenOncePerNight() {
        assertEquals(NightAction.NONE, decide("01:00").action)
        assertEquals(at("01:30"), decide("01:00").next)
        assertEquals(NightAction.ASK, decide("01:30").action)
        val asked = NightRules.asked(empty)
        val later = decide("02:00", asked)
        assertEquals(NightAction.NONE, later.action)
        assertEquals(target, later.next)
        assertEquals(NightAction.STOP, decide("03:30", asked).action)
    }

    @Test fun firstUseAfterTheTargetGoesStraightToTheStop() {
        assertNull(decide("02:00", inUse = false).next)
        assertEquals(NightAction.STOP, decide("03:45").action)
    }

    @Test fun nothingWhileNotInUseInACallRingingOrOff() {
        assertEquals(NightAction.NONE, decide("02:00", inUse = false).action)
        val call = decide("04:00", inCall = true)
        assertEquals(NightAction.NONE, call.action)
        assertEquals(at("04:01"), call.next)
        assertEquals(NightAction.NONE, decide("04:00", ringing = true).action)
        assertEquals(NightAction.NONE, decide("04:00", enabled = false).action)
    }

    @Test fun endsNinetyMinutesBeforeTheScheduledWake() {
        val asked = NightRules.asked(empty)
        // 起床10:00の夜は8:30まで。91分前は出し、90分前・89分前は出さない。
        assertEquals(NightAction.STOP, decide("08:29", asked).action)
        assertTrue(NightRules.active(at("08:29"), wake, target, asked))
        listOf("08:30", "08:31", "10:00").forEach {
            val result = decide(it, asked)
            assertEquals(it, NightAction.NONE, result.action)
            assertNull(it, result.next)
            assertFalse(it, NightRules.active(at(it), wake, target, asked))
        }
    }

    @Test fun firstUnlockNearWakeAfterALongGapShowsNothing() {
        val off = decide("02:00", NightRules.asked(empty), inUse = false)
        assertNull(off.next)
        assertEquals(NightAction.NONE, decide("09:00", off.state).action)
        // 一度も出していない夜も、同じ。
        assertEquals(NightAction.NONE, decide("09:00").action)
    }

    @Test fun planLaterThanTheEndIsKeptButNeverCalled() {
        val state = NightRules.planned(empty, at("09:00"))
        val waiting = decide("05:30", state)
        assertEquals(NightAction.NONE, waiting.action)
        assertEquals(at("08:30"), waiting.next)
        assertEquals(NightAction.NONE, decide("09:00", state).action)
        assertEquals(at("09:00"), state.stopPlan)
        // 夜の終わりの直前に延長しても、終わりを過ぎた分は出さない。
        val extended = NightRules.extend(NightRules.stopShown(state), at("08:20"))
        assertEquals(at("08:30"), decide("08:25", extended).next)
        assertEquals(NightAction.NONE, decide("08:35", extended).action)
    }

    @Test fun stopsAtThePlanAndExtendsByFifteenMinutesRepeatedly() {
        var state = NightRules.planned(empty, at("02:30"))
        assertEquals(at("02:30"), decide("02:00", state).next)
        assertEquals(NightAction.STOP, decide("02:30", state).action)
        state = NightRules.stopShown(state)
        assertEquals(0, state.extensions)
        state = NightRules.extend(state, at("02:30"))
        assertEquals(NightAction.NONE, decide("02:44", state).action)
        assertEquals(NightAction.STOP, decide("02:45", state).action)
        state = NightRules.extend(NightRules.stopShown(state), at("02:45"))
        assertEquals(2, state.extensions)
        assertEquals(at("03:00"), decide("02:50", state).next)
    }

    @Test fun leavingWithoutChoosingShowsAgainAfterOneMinute() {
        val state = NightRules.left(NightRules.stopShown(NightRules.asked(empty)), at("03:31"))
        assertEquals(NightAction.NONE, decide("03:31", state).action)
        assertEquals(NightAction.STOP, decide("03:32", state).action)
        assertEquals(0, state.extensions)
    }

    @Test fun afterQuittingShowsAgainWhenStillUsingOrUsingAgain() {
        val quit = NightRules.quit(NightRules.stopShown(NightRules.asked(empty)), at("03:30"))
        assertEquals(NightAction.NONE, decide("03:44", quit).action)
        assertEquals(NightAction.STOP, decide("03:45", quit).action)
        // 一度使うのをやめて、また使い始めたら、15分たたなくても出す。
        val off = decide("03:33", quit, inUse = false).state
        assertTrue(off.released)
        assertEquals(NightAction.STOP, decide("03:35", off).action)
        // 最初に押した時刻は変わらない。
        assertEquals(at("03:30"), NightRules.quit(NightRules.stopShown(off), at("03:35")).stopPressed)
    }

    @Test fun zeroFreeTimeIsTheSameAsQuitting() {
        val state = NightRules.quit(empty, at("01:40"))
        assertEquals(at("01:40"), state.stopPressed)
        assertNull(state.stopPlan)
        assertNull(state.extensions)
        assertEquals(NightAction.NONE, decide("01:45", state).action)
        assertEquals(NightAction.STOP, decide("01:55", state).action)
    }

    @Test fun changingTheWakeTimeKeepsThePlan() {
        val state = NightRules.planned(empty, at("02:00"))
        // 起床を1時間遅らせて決める画面の時刻より前に戻っても、決めた時刻に声をかける。
        val later = decide("02:00", state, wakeAt = at("11:00"), targetAt = at("04:30"))
        assertEquals(NightAction.STOP, later.action)
        assertEquals(at("02:00"), later.state.stopPlan)
    }

    // ---- 決める画面の計算 ----

    @Test fun forecastRoundsAndAddsUp() {
        val now = at("01:32")
        // 出す時刻（5分単位で1:30）から目標の3:30まで。
        assertEquals(120, NightForecast.initialFree(now, wake, target, 30))
        assertEquals(120, NightForecast.initialFree(at("01:30").plusMillis(120), wake, target, 30))
        val result = NightForecast.forecast(now, wake, 60, 30)
        assertEquals(at("02:30"), result.stop)
        assertEquals(at("03:00"), result.asleep)
        assertEquals(420, result.sleepMin)
        assertEquals(510, result.untilWakeMin)
    }

    @Test fun initialFreeIsCappedSoSleepIsNeverNegative() {
        assertEquals(240, NightForecast.initialFree(at("00:00", date.minusDays(1)), wake, target, 30))
        assertEquals(0, NightForecast.initialFree(at("04:00"), wake, target, 30))
        assertEquals(15, NightForecast.initialFree(at("09:00"), wake, at("10:00"), 40))
        assertEquals(0, NightForecast.forecast(at("09:50"), wake, 240, 30).sleepMin)
    }

    @Test fun formatsDurations() {
        assertEquals("8時間30分", NightForecast.duration(510))
        assertEquals("7時間", NightForecast.duration(420))
        assertEquals("45分", NightForecast.duration(45))
        assertEquals("0分", NightForecast.duration(0))
    }

    // ---- 押し間違えた ----

    @Test fun undoingTheFirstPressRestoresTheNight() {
        val before = NightRules.stopShown(NightRules.planned(empty, at("02:30")))
        val pressed = NightRules.quit(before, at("02:31"))
        // 取り消すまでの間に画面が消えていても、押す前に戻る。
        val undone = NightRules.undoQuit(pressed.copy(released = true), before)
        assertEquals(before, undone)
        assertNull(undone.stopPressed)
        assertEquals(NightAction.STOP, decide("02:32", undone).action)
    }

    @Test fun undoingASecondPressKeepsTheFirst() {
        val first = NightRules.quit(NightRules.stopShown(NightRules.asked(empty)), at("03:31"))
        val before = NightRules.stopShown(first)
        val undone = NightRules.undoQuit(NightRules.quit(before, at("04:00")), before)
        assertEquals(at("03:31"), undone.stopPressed)
        assertNull(undone.quitAt)
        assertEquals(before, undone)
    }

    @Test fun undoingFromTheAskScreenThenPressingAgain() {
        val before = NightRules.asked(empty)
        val undone = NightRules.undoQuit(NightRules.quit(before, at("01:40")), before)
        assertEquals(before, undone)
        assertEquals(NightAction.NONE, decide("01:41", undone).action)
        val again = NightRules.quit(NightRules.stopShown(undone), at("03:35"))
        assertEquals(at("03:35"), again.stopPressed)
        assertEquals(at("03:35"), again.quitAt)
    }

    @Test fun prepSamplesIgnoreAnUndoneNight() {
        val before = NightRules.stopShown(empty).copy(asleepAt = at("03:50"))
        val pressed = NightRules.quit(before, at("03:30"))
        val down = mapOf(date to at("03:30"))
        assertEquals(listOf(20L), PrepTime.samples(listOf(pressed), down))
        assertEquals(emptyList<Long>(), PrepTime.samples(listOf(NightRules.undoQuit(pressed, before)), down))
    }

    // ---- 寝る準備と寝つき ----

    private fun sleepNights(count: Int, minutes: (Int) -> Long, pressed: Boolean = true): Pair<List<NightRecord>, Map<LocalDate, Instant>> {
        val days = (0 until count).map { date.minusDays((count - it).toLong()) }
        val down = days.associateWith { at("01:00", it) }
        val nights = days.mapIndexed { i, day ->
            NightRecord(day, stopPressed = if (pressed) at("01:00", day) else null,
                asleepAt = at("01:00", day).plus(Duration.ofMinutes(minutes(i))))
        }
        return nights to down
    }

    @Test fun latencyStaysThirtyUntilSevenNights() {
        val (six, down6) = sleepNights(6, { 52 })
        assertEquals(30, PrepTime.auto(PrepTime.samples(six, down6)))
        val (seven, down7) = sleepNights(7, { 52 })
        assertEquals(50, PrepTime.auto(PrepTime.samples(seven, down7)))
    }

    @Test fun latencyUsesTheLastFourteenQuitNightsAndClamps() {
        val (nights, down) = sleepNights(20, { if (it < 6) 200 else 40 })
        assertEquals(40, PrepTime.auto(PrepTime.samples(nights, down)))
        val (notPressed, down2) = sleepNights(10, { 60 }, pressed = false)
        assertEquals(30, PrepTime.auto(PrepTime.samples(notPressed, down2)))
        assertEquals(120, PrepTime.auto(List(7) { 500L }))
        assertEquals(10, PrepTime.auto(List(7) { 0L }))
        // スマホを置いた時刻や眠った時刻がない夜は数えない。
        assertEquals(0, PrepTime.samples(nights, emptyMap()).size)
    }

    @Test fun manualLatencyStepsInQuarterHours() {
        assertEquals(45, PrepTime.step(30, 1))
        assertEquals(15, PrepTime.step(30, -1))
        assertEquals(45, PrepTime.step(35, 1))
        assertEquals(30, PrepTime.step(35, -1))
        assertEquals(15, PrepTime.step(15, -1))
        assertEquals(120, PrepTime.step(120, 1))
    }

    // ---- 眠った時刻 ----

    private fun guess(time: String, confidence: Int) = SleepGuess(at(time), confidence)

    @Test fun prefersTheSegmentStartingAfterThePhoneWasPutDown() {
        assertEquals(at("03:50"), SleepOnset.raw(at("03:30"), wake, listOf(at("03:50")), emptyList()))
    }

    @Test fun segmentBeforeLaterPhoneUseFallsBackToTwoConfidentGuesses() {
        val guesses = listOf(guess("03:00", 90), guess("03:10", 90), guess("03:40", 80), guess("03:50", 40),
            guess("04:00", 75), guess("04:10", 75))
        assertEquals(at("04:00"), SleepOnset.raw(at("03:30"), wake, listOf(at("03:00")), guesses))
        assertNull(SleepOnset.raw(at("03:30"), wake, listOf(at("03:00")), guesses.take(4)))
        assertNull(SleepOnset.raw(at("03:30"), wake, emptyList(), emptyList()))
    }

    private fun answeredNight(back: Long, source: String, errorMin: Long) = NightRecord(
        date.minusDays(back), estimate = at("03:00"), asleepAt = at("03:00").plus(Duration.ofMinutes(errorMin)),
        asleepSource = source, answered = true
    )

    @Test fun correctionNeedsThreeAnswers() {
        val two = listOf(answeredNight(3, AsleepSource.CORRECTED, 30), answeredNight(2, AsleepSource.CORRECTED, 30))
        assertEquals(Duration.ZERO, SleepOnset.correction(two))
        assertEquals(Duration.ZERO, SleepOnset.correction(two + answeredNight(1, AsleepSource.ESTIMATED, 30)))
        assertEquals(Duration.ofMinutes(30), SleepOnset.correction(two + answeredNight(1, AsleepSource.CORRECTED, 45)))
        // 「はい」も、表示した時刻と補正前の推定の差を数える。
        assertEquals(Duration.ofMinutes(20), SleepOnset.correction(listOf(
            answeredNight(3, AsleepSource.CONFIRMED, 20), answeredNight(2, AsleepSource.CONFIRMED, 20),
            answeredNight(1, AsleepSource.CORRECTED, 30)
        )))
    }

    @Test fun aStableCorrectionStaysAfterManyYesAnswers() {
        var nights = (1L..3L).map { answeredNight(40 + it, AsleepSource.CORRECTED, 20) }
        repeat(30) { i ->
            val day = date.minusDays(30L - i)
            val raw = at("03:00", day)
            val question = SleepQuestion.of(
                day, at("02:30", day), at("10:00", day), raw, SleepOnset.correction(nights), 30
            )
            assertEquals(at("03:20", day), question.estimate)
            nights = nights + SleepAnswers.apply(NightRecord(day), question, SleepAnswer.Yes)
        }
        assertEquals(Duration.ofMinutes(20), SleepOnset.correction(nights))
    }

    @Test fun correctedEstimateStaysBetweenPhoneDownAndOneHourBeforeWake() {
        val down = at("03:30")
        assertEquals(at("04:05"), SleepOnset.corrected(at("03:52"), Duration.ofMinutes(11), down, wake))
        assertEquals(down, SleepOnset.corrected(at("03:40"), Duration.ofMinutes(-60), down, wake))
        assertEquals(at("09:00"), SleepOnset.corrected(at("08:40"), Duration.ofMinutes(60), down, wake))
        assertEquals(at("03:35"), SleepOnset.corrected(at("03:32"), Duration.ofMinutes(-60), at("03:32"), wake))
    }

    private fun question(raw: Instant?) = SleepQuestion.of(date, at("03:30"), wake, raw, Duration.ofMinutes(10), 30)

    @Test fun questionWithoutEstimateStartsAtPhoneDownPlusPrep() {
        val manual = question(null)
        assertNull(manual.estimate)
        assertEquals(at("04:00"), manual.initial)
        assertEquals(at("00:30"), manual.step(at("00:30"), -1))
        assertEquals(wake, manual.step(wake, 1))
        assertEquals(at("04:15"), manual.step(manual.initial, 1))
    }

    @Test fun answersSetTheSourceAndKeepTheRawEstimate() {
        val q = question(at("03:50"))
        assertEquals(at("04:00"), q.estimate)
        val yes = SleepAnswers.apply(empty, q, SleepAnswer.Yes)
        assertEquals(AsleepSource.CONFIRMED, yes.asleepSource)
        assertEquals(at("04:00"), yes.asleepAt)
        assertEquals(at("03:50"), yes.estimate)
        val no = SleepAnswers.apply(empty, q, SleepAnswer.At(at("04:30")))
        assertEquals(AsleepSource.CORRECTED, no.asleepSource)
        val unknown = SleepAnswers.apply(empty, q, SleepAnswer.Unknown)
        assertEquals(AsleepSource.ESTIMATED, unknown.asleepSource)
        assertTrue(unknown.answered)
        assertEquals(AsleepSource.MANUAL, SleepAnswers.apply(empty, question(null), SleepAnswer.At(at("04:00"))).asleepSource)
        val blank = SleepAnswers.apply(empty, question(null), SleepAnswer.Unknown)
        assertNull(blank.asleepAt)
        assertNull(blank.asleepSource)
    }

    @Test fun finalisingNeverOverwritesAnAnswerAndALaterAnswerOverwritesTheEstimate() {
        val q = question(at("03:50"))
        val estimated = SleepAnswers.estimated(empty, q)
        assertFalse(estimated.answered)
        assertEquals(AsleepSource.ESTIMATED, estimated.asleepSource)
        val answered = SleepAnswers.apply(estimated, q, SleepAnswer.At(at("05:00")))
        assertEquals(at("05:00"), answered.asleepAt)
        assertEquals(answered, SleepAnswers.estimated(answered, q))
    }

    // ---- 保存 ----

    @Test fun nightRecordRoundTripsAndToleratesMissingFields() {
        val full = NightRecord(date, at("02:30"), at("02:40"), 2, at("03:00"), at("03:10"), AsleepSource.CORRECTED,
            answered = true, asked = true, snoozeUntil = at("02:45"), quitAt = at("02:40"), released = true)
        assertEquals(full, NightRecord.fromJson(JSONObject(full.toJson().toString())))
        assertEquals(empty, NightRecord.fromJson(JSONObject("""{"date":"2026-12-10"}""")))
        assertEquals(empty, NightRecord.fromJson(empty.toJson()))
    }

    @Test fun keepsSixtyDays() {
        val records = (0L until 70L).map { NightRecord(date.minusDays(it)) }
        val kept = NightRecord.pruned(records)
        assertEquals(60, kept.size)
        assertEquals(date.minusDays(59), kept.first().date)
        assertEquals(date, kept.last().date)
    }

    // ---- シートの行 ----

    @Test fun sheetRowPutsTheNightOfThatDate() {
        val day = DayRecord(date, scheduledWake = LocalTime.of(10, 0), phoneLastUse = at("03:00"), alarmStartedAt = wake)
        val night = NightRecord(date, stopPlan = at("02:30"), stopPressed = at("02:50"), extensions = 1,
            asleepAt = at("03:20"), asleepSource = AsleepSource.CONFIRMED)
        val row = SheetLog.row(day, night, null, null, null, zone)
        assertEquals("02:30", row.getString("stop_plan"))
        assertEquals("02:50", row.getString("stop_pressed"))
        assertEquals(1, row.getInt("extensions"))
        assertEquals("03:20", row.getString("asleep_at"))
        assertEquals("confirmed", row.getString("asleep_source"))
        assertEquals(400, row.getInt("sleep_min"))
        val without = SheetLog.row(day, null, null, null, null, zone)
        listOf("stop_plan", "stop_pressed", "extensions", "asleep_at", "asleep_source", "sleep_min")
            .forEach { assertTrue(it, without.isNull(it)) }
        assertEquals("03:00", without.getString("phone_last_use"))
        // アラームの開始の記録がなければ、予定の起床まで。
        assertEquals(400, SheetLog.row(day.copy(alarmStartedAt = null), night, null, null, null, zone).getInt("sleep_min"))
    }
}
