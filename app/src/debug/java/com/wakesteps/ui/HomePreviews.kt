package com.wakesteps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.wakesteps.AlarmSettings
import com.wakesteps.DayRecord
import com.wakesteps.DayStatus
import com.wakesteps.RecentActivity
import com.wakesteps.WeekMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/*
 * Android Studio で「ここ7日の運動」とホームの見た目を確かめるためのプレビュー（debug ビルドだけ）。
 * 値を変えたいときは、下の PreviewValues の数字を書き換えるか、RecentStates に行を足す。
 * 実機の Health Connect やスマホの使用状況は読まないので、データがない端末でも見た目を確かめられる。
 */
private object PreviewValues {
    /** ここ7日の運動の合計（分）。 */
    const val TOTAL = 182
    /** 今週の気分。幅はこの気分と週の目標（150分）から決まる。 */
    val MODE = WeekMode.NORMAL
    /** 7日のうち記録がある日数。7未満で「記録 ◯日分」が出る。 */
    const val RECORDED_DAYS = 7
    /** 歩数を読めなかった場合を見るなら true。 */
    const val STEPS_MISSING = false
    /** 連続日数。 */
    const val STREAK = 12
}

private fun recent(total: Int, mode: WeekMode = WeekMode.NORMAL, days: Int = 7, missing: Boolean = false) =
    RecentActivity(total, mode.range(150), days, missing)

/** カード単体で並べて比べる状態。null は初回の読み込み中。 */
private class RecentStates : PreviewParameterProvider<RecentActivity?> {
    override val values = sequenceOf(
        null,
        recent(0, days = 1),
        recent(96, days = 3),
        recent(96),
        recent(182),
        recent(262),
        recent(420),
        recent(120, WeekMode.LIGHT),
        recent(240, WeekMode.HARD),
        recent(60, missing = true)
    )
}

@Preview(name = "ここ7日の運動・昼", widthDp = 360, showBackground = true)
@Composable
private fun RecentCardDay(@PreviewParameter(RecentStates::class) recent: RecentActivity?) {
    Box(Modifier.background(DayPalette.background).padding(16.dp)) { RecentActivityCard(recent, DayPalette) }
}

@Preview(name = "ここ7日の運動・夜", widthDp = 360, showBackground = true)
@Composable
private fun RecentCardNight(@PreviewParameter(RecentStates::class) recent: RecentActivity?) {
    Box(Modifier.background(NightPalette.background).padding(16.dp)) { RecentActivityCard(recent, NightPalette) }
}

private fun sampleHome(at: LocalTime, successToday: Boolean): HomeUi {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.of(2026, 12, 4)
    val now = LocalDateTime.of(today, at).atZone(zone)
    val week = (6 downTo 0).map { today.minusDays(it.toLong()) }.map { date ->
        dayLabel(date) to if (date < today || successToday) DayStatus.SUCCESS else DayStatus.FUTURE
    }
    val record = if (successToday) DayRecord(
        today, scheduledWake = LocalTime.of(7, 0), goalReachedAt = now.withHour(6).withMinute(52).toInstant(),
        success = true, sleepiness = 2, outdoorMinutes = 14
    ) else null
    val settings = AlarmSettings(enabled = true)
    return HomeUi(
        now = now, settings = settings, streak = PreviewValues.STREAK, protections = 1, week = week,
        today = record, yesterday = DayStatus.SUCCESS, nextWake = settings.nextWake(now),
        bedtime = settings.nextBedtimeReminder(now).plusMinutes(30), session = null, phase = null,
        proposal = null, history = emptyList(), stats = Stats(18, 192, 9)
    )
}

private val previewRecent
    get() = recent(PreviewValues.TOTAL, PreviewValues.MODE, PreviewValues.RECORDED_DAYS, PreviewValues.STEPS_MISSING)

@Preview(name = "ホーム・昼（今朝は達成）", widthDp = 360, heightDp = 900)
@Composable
private fun HomeDay() {
    HomeScreen(sampleHome(LocalTime.of(10, 20), successToday = true), previewRecent, {}, onSkip = { _, _ -> })
}

@Preview(name = "ホーム・昼（達成にならなかった）", widthDp = 360, heightDp = 900)
@Composable
private fun HomeMissed() {
    val ui = sampleHome(LocalTime.of(12, 20), successToday = false)
    val wake = ui.now.withHour(7).withMinute(0)
    HomeScreen(ui.copy(streak = 0, today = DayRecord(
        ui.now.toLocalDate(), scheduledWake = LocalTime.of(7, 0), alarmStartedAt = wake.toInstant(),
        goalReachedAt = wake.plusMinutes(39).toInstant(), outdoorReachedAt = wake.plusMinutes(100).toInstant(),
        outdoorMinutes = 10, success = false, recoveryWalk = true, wakeMethod = com.wakesteps.WakeMethod.FALLBACK
    )), previewRecent, {})
}

@Preview(name = "ホーム・夜", widthDp = 360, heightDp = 900)
@Composable
private fun HomeNight() {
    HomeScreen(sampleHome(LocalTime.of(21, 40), successToday = true), previewRecent, {})
}

@Preview(name = "ホーム・夜（明日は鳴らさない）", widthDp = 360, heightDp = 900)
@Composable
private fun HomeSkipped() {
    val ui = sampleHome(LocalTime.of(21, 40), successToday = true)
    val skipped = checkNotNull(ui.nextWake)
    val settings = ui.settings.copy(skips = setOf(skipped.toLocalDate()))
    HomeScreen(ui.copy(settings = settings, nextWake = settings.nextWake(ui.now), skippedWake = skipped), previewRecent, {},
        onSkip = { _, _ -> })
}

@Preview(name = "ホーム・読み込み中", widthDp = 360, heightDp = 900)
@Composable
private fun HomeLoading() {
    HomeScreen(sampleHome(LocalTime.of(21, 40), successToday = true), null, {})
}
