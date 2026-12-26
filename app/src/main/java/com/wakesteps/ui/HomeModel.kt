package com.wakesteps.ui

import com.wakesteps.AlarmSettings
import com.wakesteps.DayRecord
import com.wakesteps.DayStatus
import com.wakesteps.OutdoorPhase
import com.wakesteps.Proposal
import com.wakesteps.RECOVERY_DEADLINE
import com.wakesteps.WaitingProposal
import com.wakesteps.WakeRepository
import com.wakesteps.WakeSession
import com.wakesteps.successDeadline
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/** 画面に必要な状態をまとめたもの。リポジトリから1回で作る。 */
data class HomeUi(
    val now: ZonedDateTime,
    val settings: AlarmSettings,
    val streak: Int,
    val protections: Int,
    val week: List<Pair<String, DayStatus>>,
    val today: DayRecord?,
    val yesterday: DayStatus?,
    val nextWake: ZonedDateTime?,
    val bedtime: ZonedDateTime?,
    val session: WakeSession?,
    val phase: OutdoorPhase?,
    val proposal: WaitingProposal?,
    val history: List<Proposal>,
    val stats: Stats,
    val latestPhoneUse: Instant? = null,
    /** 直近7日の、スマホを最後に使ってから起きるまでの中央値が7時間に届かない。起床を早める変更のそばに一言を添える。 */
    val shortSleep: Boolean = false,
    /** 正午以降で、二度寝の自己申告に答えていない。 */
    val sleptAsk: Boolean = false,
    /** 起床の自動調整の最後の結果。設定画面にだけ出す。 */
    val advanceNote: String? = null,
    /** まだ答えていない、眠った時刻の質問（18時まで）。 */
    val sleepQuestion: com.wakesteps.SleepQuestion? = null,
    val nightEnabled: Boolean = true,
    /** 寝る準備と寝つきの時間の手動の値。null なら自動。 */
    val prepManual: Int? = null,
    /** いま使っている寝る準備と寝つきの時間。 */
    val prep: Int = 30,
    /** 前もって鳴らさないと決めた、これから来る起床。 */
    val skippedWake: ZonedDateTime? = null
)

data class Stats(val lightDaysThisMonth: Int, val totalOutdoorMin: Int, val wakeSpreadMin: Int?)

data class Milestone(val previous: Int, val next: Int, val label: String)

enum class Screen { ALARM, MORNING, CELEBRATE, RECOVERY, HOME }

private val milestones = listOf(
    3 to "3日", 7 to "1週間", 14 to "2週間", 21 to "3週間", 30 to "1か月",
    50 to "50日", 100 to "100日", 150 to "150日", 200 to "200日", 365 to "1年"
)

fun milestone(streak: Int): Milestone {
    var previous = 0
    for ((days, label) in milestones) {
        if (streak < days) return Milestone(previous, days, label)
        previous = days
    }
    val next = (streak / 100 + 1) * 100
    return Milestone(previous, next, "${next}日")
}

fun dayLabel(date: LocalDate): String = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.JAPAN)

fun loadHome(repository: WakeRepository, zone: ZoneId = ZoneId.systemDefault()): HomeUi {
    val now = ZonedDateTime.now(zone)
    val today = now.toLocalDate()
    val records = repository.dailyRecords()
    val days = repository.lastSevenDays()
    return HomeUi(
        now = now,
        settings = repository.settings,
        streak = repository.streak,
        protections = repository.remainingProtections,
        week = days.map { (date, status) -> dayLabel(date) to status },
        today = records.firstOrNull { it.date == today },
        yesterday = days[today.minusDays(1)],
        nextWake = repository.nextWake,
        bedtime = repository.nextBedtimeReminder?.plusMinutes(30),
        session = repository.activeSession,
        phase = repository.outdoorPhase,
        proposal = repository.waitingProposal(),
        history = repository.proposalHistory().sortedByDescending { it.decidedAt ?: it.createdAt },
        stats = stats(records, today),
        latestPhoneUse = records.mapNotNull { it.phoneLastUse }.maxOrNull(),
        shortSleep = com.wakesteps.SleepOpportunity.short(repository.sleepMedian()),
        sleptAsk = repository.sleptAgainDue(),
        advanceNote = repository.advanceNote(),
        sleepQuestion = repository.sleepQuestion(now),
        nightEnabled = repository.nightEnabled,
        prepManual = repository.prepManual,
        prep = repository.prep(),
        skippedWake = repository.skippedWake
    )
}

fun stats(records: List<DayRecord>, today: LocalDate): Stats {
    val month = records.filter { it.date.year == today.year && it.date.month == today.month }
    val lightDays = month.count { it.outdoorReachedAt != null || it.recoveryWalk == true }
    val total = records.sumOf { it.outdoorMinutes ?: 0 }
    val zone = ZoneId.systemDefault()
    val spreads = records.filter { it.source == "app" && it.date > today.minusDays(14) }.mapNotNull { r ->
        val woke = r.goalReachedAt ?: return@mapNotNull null
        val wake = r.scheduledWake ?: return@mapNotNull null
        abs(Duration.between(r.date.atTime(wake).atZone(zone).toInstant(), woke).toMinutes())
    }
    return Stats(lightDays, total, if (spreads.isEmpty()) null else spreads.average().toInt())
}

/**
 * 起床時刻から夕方（18:00）までは明るいテーマ、それ以外は暗いテーマ。
 * 夜に明るい画面を見ると眠気が遠のくので、夕方からは暗くする。
 */
fun isDaytime(ui: HomeUi): Boolean =
    isDaytime(ui.now.toLocalTime(), ui.settings.wakeTime(ui.now.toLocalDate()))

fun isDaytime(time: LocalTime, wake: LocalTime): Boolean = time >= wake && time < EVENING

val EVENING: LocalTime = LocalTime.of(18, 0)

/** 設定で選ぶテーマ。自動は起床時刻から18時まで明るく、それ以外は暗くする。 */
enum class ThemeMode(val label: String) { AUTO("自動"), LIGHT("ライト"), DARK("ダーク") }

fun themePalette(mode: ThemeMode, ui: HomeUi): Palette = when (mode) {
    ThemeMode.AUTO -> if (isDaytime(ui)) DayPalette else NightPalette
    ThemeMode.LIGHT -> DayPalette
    ThemeMode.DARK -> NightPalette
}

/** ホーム・運動・設定・ボトムナビが共通で使う配色。 */
val LocalPalette = androidx.compose.runtime.staticCompositionLocalOf { NightPalette }

fun route(ui: HomeUi, celebrated: LocalDate?): Screen {
    val today = ui.now.toLocalDate()
    val noon = today.atTime(RECOVERY_DEADLINE).atZone(ui.now.zone)
    val record = ui.today
    // 支度で静かになっている間は、朝のTODO。
    ui.session?.let { return if (it.preparing) Screen.MORNING else Screen.ALARM }
    ui.phase?.takeIf { it.date == today }?.let { phase ->
        return if (ui.now.toInstant() <= successDeadline(phase.scheduled)) Screen.MORNING else Screen.RECOVERY
    }
    if (record?.success == true) return if (celebrated == today) Screen.HOME else Screen.CELEBRATE
    if (ui.now >= noon || record?.recoveryWalk != null) return Screen.HOME
    val started = record?.alarmStartedAt != null
    val missed = ui.settings.enabled && record == null &&
        ui.now.toLocalTime() > ui.settings.wakeTime(today).plusMinutes(30)
    return if (started || missed) Screen.RECOVERY else Screen.HOME
}

fun clock(time: LocalTime): String = "%d:%02d".format(time.hour, time.minute)
fun clock(time: ZonedDateTime): String = clock(time.toLocalTime())
