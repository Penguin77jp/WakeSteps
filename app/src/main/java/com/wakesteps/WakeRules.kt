package com.wakesteps

import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 玄関のコード。画像も生の値も残さず、形式と値を合わせた SHA-256 だけを持つ。 */
internal object EntranceCode {
    fun hash(format: Int, value: String): String =
        MessageDigest.getInstance("SHA-256").digest("$format:$value".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun matches(stored: String?, format: Int, value: String): Boolean =
        stored != null && stored == hash(format, value)
}

/** アラームの終わり方。コードを読むのが通常で、読めないときだけ歩数でも終われる。 */
internal object WakeMethod {
    const val QR = "qr"
    const val FALLBACK = "fallback"
    const val REST = "rest"
    const val STEPS = "steps"

    /** コードを読めないときの代わりの歩数。 */
    const val FALLBACK_STEPS = 200

    /** 登録したコードがなければ、最初から歩数で終わる。 */
    fun startsInFallback(entranceHash: String?): Boolean = entranceHash == null

    /**
     * 代わりの歩数に実際に達した時刻。歩数は遅れて届くことがあるので、アプリが気づいた [now] ではなく、
     * [from]（数え始め）から1分刻みの歩数 [perMinute] の累計が [FALLBACK_STEPS] に届いた分の終わりを使う。
     * 1分刻みの歩数が読めない、またはまだ終わっていない分で届いたときは [now]。
     */
    fun fallbackReachedAt(from: Instant, perMinute: List<Long>?, now: Instant): Instant {
        var total = 0L
        perMinute.orEmpty().forEachIndexed { index, steps ->
            total += steps
            if (total >= FALLBACK_STEPS) return minOf(from.plus(Duration.ofMinutes(index + 1L)), now)
        }
        return now
    }
}

/** 今日は休む。長押し10秒、週2回まで（月曜始まり）。 */
internal object RestRules {
    const val HOLD_MS = 10_000L
    const val PER_WEEK = 2

    fun used(restDates: Collection<LocalDate>, today: LocalDate): Int {
        val monday = today.with(DayOfWeek.MONDAY)
        return restDates.count { it >= monday && it < monday.plusDays(7) }
    }

    fun remaining(restDates: Collection<LocalDate>, today: LocalDate): Int =
        (PER_WEEK - used(restDates, today)).coerceAtLeast(0)

    /** 長押しの進み（0〜1）。 */
    fun progress(heldMs: Long): Float = (heldMs.toFloat() / HOLD_MS).coerceIn(0f, 1f)
}

/** 鳴っている間の音量。上限は40%、60%、以降は70%まで。コードを読む間と歩いている間は20%に下げる。 */
internal object AlarmVolume {
    const val DUCKED = 0.2f

    fun limitFor(rings: Int): Float = when {
        rings <= 1 -> 0.4f
        rings == 2 -> 0.6f
        else -> 0.7f
    }

    fun apply(base: Float, ducking: Boolean): Float = if (ducking) minOf(base, DUCKED) else base

    /** スキャナーを開いたあと、音量を下げておく長さ。開いたままでも、これを過ぎたら元の音量に戻す。 */
    const val DUCK_MS = 60_000L

    /** [openedAt] はスキャナーを開いた時刻（0なら閉じている）。開いてから60秒の間だけ true。 */
    fun scannerDucked(openedAt: Long, now: Long): Boolean = openedAt > 0 && now >= openedAt && now - openedAt < DUCK_MS
}

/** スマホを置く目標。起床の何分前か（lead）を、3日ごとに見直して15分ずつ早める。 */
internal object PhoneTarget {
    const val START = 390
    const val STEP = 15
    const val EVAL_DAYS = 3L
    private val GRACE: Duration = Duration.ofMinutes(15)

    fun clamp(lead: Int, sleepWindow: Int): Int = lead.coerceAtMost(sleepWindow)

    fun time(wake: LocalTime, lead: Int): LocalTime = wake.minusMinutes(lead.toLong())

    /** その夜は目標に合っていたか。最後の使用が目標＋15分以内。記録がなければ合っていない扱い。 */
    fun met(lastUse: Instant?, scheduled: Instant, lead: Int): Boolean =
        lastUse != null && lastUse <= scheduled.minus(Duration.ofMinutes(lead.toLong())).plus(GRACE)

    /** 直近3夜のうち2夜以上で合っていたら15分伸ばす。それ以外は据え置き。下げることはしない。 */
    fun next(lead: Int, sleepWindow: Int, nights: List<Boolean>): Int {
        val grown = if (nights.takeLast(3).count { it } >= 2) lead + STEP else lead
        return clamp(grown, sleepWindow)
    }

    fun due(lastEval: LocalDate?, today: LocalDate): Boolean =
        lastEval == null || !today.isBefore(lastEval.plusDays(EVAL_DAYS))
}

/** 寝てから起きるまでの余裕（スマホを最後に使ってからアラームまで）。 */
internal object SleepOpportunity {
    const val ENOUGH_MIN = 7 * 60L
    private const val MIN_NIGHTS = 3

    fun minutes(record: DayRecord, zone: ZoneId): Long? {
        val use = record.phoneLastUse ?: return null
        val alarm = record.alarmStartedAt
            ?: record.scheduledWake?.let { record.date.atTime(it).atZone(zone).toInstant() } ?: return null
        return Duration.between(use, alarm).toMinutes()
    }

    /** 直近7日（今日まで）の中央値。3夜分に満たなければ null。 */
    fun median(records: Collection<DayRecord>, today: LocalDate, zone: ZoneId): Long? {
        val values = records.filter { it.date > today.minusDays(7) && it.date <= today }
            .mapNotNull { minutes(it, zone) }.sorted()
        if (values.size < MIN_NIGHTS) return null
        val mid = values.size / 2
        return if (values.size % 2 == 1) values[mid] else (values[mid - 1] + values[mid]) / 2
    }

    fun short(median: Long?): Boolean = median != null && median < ENOUGH_MIN
}

/** 起床時刻の自動調整。14日は何もせず、その後は7日ごとに前の7日を見て15分ずつ早める。 */
internal object AutoAdvance {
    const val STEP_MIN = 15L
    const val WAIT_DAYS = 14L
    const val INTERVAL_DAYS = 7L
    const val NEEDED = 5
    val FLOOR: LocalTime = LocalTime.of(9, 0)

    data class Decision(val advance: Boolean, val reason: String)

    /** その日が「睡眠の余裕が7時間以上」かつ「予定の30分以内に起きて、二度寝なし、休みでない」か。 */
    fun daily(record: DayRecord?, zone: ZoneId): Pair<Boolean, Boolean> {
        if (record == null) return false to false
        val sleep = (SleepOpportunity.minutes(record, zone) ?: 0) >= SleepOpportunity.ENOUGH_MIN
        val scheduled = record.scheduledWake?.let { record.date.atTime(it).atZone(zone).toInstant() }
        val woke = record.goalReachedAt
        val steady = record.wakeMethod != WakeMethod.REST && scheduled != null && woke != null &&
            reachedInTime(scheduled, woke) && (record.secondSleepAlarms ?: 0) == 0 && record.sleptAgain != true
        return sleep to steady
    }

    fun due(firstRun: LocalDate, lastEval: LocalDate?, today: LocalDate): Boolean = when {
        today.isBefore(firstRun.plusDays(WAIT_DAYS)) -> false
        lastEval == null -> true
        else -> !today.isBefore(lastEval.plusDays(INTERVAL_DAYS))
    }

    /** [days] は評価する7日分の記録（無い日は null）。 */
    fun decide(
        weekday: LocalTime, weekend: LocalTime, days: List<DayRecord?>, recentChange: Boolean, zone: ZoneId
    ): Decision {
        if (weekday <= FLOOR && weekend <= FLOOR) return Decision(false, "起床時刻がすでに9:00以前です。")
        if (recentChange) return Decision(false, "この7日間に設定の変更があったため、様子を見ます。")
        val results = days.map { daily(it, zone) }
        val sleepDays = results.count { it.first }
        val steadyDays = results.count { it.second }
        if (sleepDays < NEEDED) return Decision(false, "睡眠の余裕が7時間以上の日が${sleepDays}日でした。")
        if (steadyDays < NEEDED) return Decision(false, "予定の時刻に起きられた日が${steadyDays}日でした。")
        return Decision(true, "睡眠の余裕が7時間以上の日が${sleepDays}日、予定の時刻に起きられた日が${steadyDays}日でした。")
    }

    private fun earlier(time: LocalTime): LocalTime =
        if (time <= FLOOR) time else maxOf(FLOOR, time.minusMinutes(STEP_MIN))

    /** 15分早めた設定（9:00より早くしない）。休日は平日の±60分に収める。 */
    fun advanced(settings: AlarmSettings): AlarmSettings =
        settings.copy(time = earlier(settings.time), weekendTime = earlier(settings.weekendTime)).withWeekendFollowing()
}

/** 二度寝の自己申告。アラームが鳴った休みでない日の正午以降、答えがなければ尋ねる。 */
internal object SelfReport {
    fun due(record: DayRecord?, today: LocalDate, now: java.time.LocalDateTime): Boolean =
        record != null && record.date == today && now.toLocalTime() >= RECOVERY_DEADLINE &&
            record.alarmStartedAt != null && record.wakeMethod != WakeMethod.REST && record.sleptAgain == null
}
