package com.wakesteps

import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

/*
 * 夜の声かけと寝つきの記録の、端末に依存しない決まり。「今夜」は次の起床の日付で区別する。
 * 起床の記録（[DayRecord]）とは別に持ち、達成や連続日数の判定には使わない。
 */

/** 眠った時刻の決め方（シートの asleep_source）。 */
internal object AsleepSource {
    const val CONFIRMED = "confirmed"
    const val CORRECTED = "corrected"
    const val MANUAL = "manual"
    const val ESTIMATED = "estimated"
}

/**
 * 1晩の記録と、夜の流れの状態。端末の再起動やプロセスの終了のあとも続けられるよう、まとめて保存する。
 * [date] は起床の日付。
 */
internal data class NightRecord(
    val date: LocalDate,
    /** 決めた終わりの時刻。起床時刻を変えても動かさない。 */
    val stopPlan: Instant? = null,
    /** 「これから寝ます」を最初に押した時刻。 */
    val stopPressed: Instant? = null,
    /** 「15分後にまた教えて」を押した回数。終わりの声かけを出していない夜は null。 */
    val extensions: Int? = null,
    /** Sleep API からの推定（補正する前の値）。 */
    val estimate: Instant? = null,
    val asleepAt: Instant? = null,
    val asleepSource: String? = null,
    /** 朝の質問に答えた（「分からない」を含む）。 */
    val answered: Boolean = false,
    /** 決める画面を出した。 */
    val asked: Boolean = false,
    /** 「15分後にまた教えて」や、選ばずに離れたあとの、次に声をかける時刻。 */
    val snoozeUntil: Instant? = null,
    /** 直近の「これから寝ます」。 */
    val quitAt: Instant? = null,
    /** 「これから寝ます」のあとで、一度スマホを使うのをやめた。 */
    val released: Boolean = false
) {
    /** 今夜の流れが始まっている。起床時刻を遅らせて、決める画面の時刻より前に戻っても続ける。 */
    val started: Boolean get() = asked || stopPlan != null || extensions != null || quitAt != null || snoozeUntil != null

    fun toJson(): JSONObject = JSONObject().apply {
        put("date", date.toString())
        put("stop_plan", stopPlan?.toString() ?: JSONObject.NULL)
        put("stop_pressed", stopPressed?.toString() ?: JSONObject.NULL)
        put("extensions", extensions ?: JSONObject.NULL)
        put("estimate", estimate?.toString() ?: JSONObject.NULL)
        put("asleep_at", asleepAt?.toString() ?: JSONObject.NULL)
        put("asleep_source", asleepSource ?: JSONObject.NULL)
        put("answered", answered)
        put("asked", asked)
        put("snooze_until", snoozeUntil?.toString() ?: JSONObject.NULL)
        put("quit_at", quitAt?.toString() ?: JSONObject.NULL)
        put("released", released)
    }

    companion object {
        /** 項目がなくても読める。 */
        fun fromJson(row: JSONObject) = NightRecord(
            date = LocalDate.parse(row.getString("date")),
            stopPlan = row.field("stop_plan")?.let(Instant::parse),
            stopPressed = row.field("stop_pressed")?.let(Instant::parse),
            extensions = row.field("extensions")?.toInt(),
            estimate = row.field("estimate")?.let(Instant::parse),
            asleepAt = row.field("asleep_at")?.let(Instant::parse),
            asleepSource = row.field("asleep_source"),
            answered = row.optBoolean("answered", false),
            asked = row.optBoolean("asked", false),
            snoozeUntil = row.field("snooze_until")?.let(Instant::parse),
            quitAt = row.field("quit_at")?.let(Instant::parse),
            released = row.optBoolean("released", false)
        )

        const val KEEP_DAYS = 60L

        /** いちばん新しい日付から数えて60日分だけ残す。 */
        fun pruned(records: Collection<NightRecord>): List<NightRecord> {
            val newest = records.maxOfOrNull { it.date } ?: return emptyList()
            return records.filter { it.date > newest.minusDays(KEEP_DAYS) }.sortedBy { it.date }
        }
    }
}

internal enum class NightAction { NONE, ASK, STOP }

/** [next] は次に見直す時刻。null なら、画面が点くまで見直さない。 */
internal data class NightDecision(val action: NightAction, val next: Instant?, val state: NightRecord)

/** 夜の流れ。いつ決める画面を出し、いつ終わりの声かけをするか。 */
internal object NightRules {
    const val ASK_BEFORE_MIN = 120L
    /** 起床予定のこの時間前で夜を終える。早く目が覚めてスマホを見た人に、終わりの声かけを出さないため。 */
    const val END_BEFORE_MIN = 90L
    const val EXTEND_MIN = 15L
    const val QUIT_GRACE_MIN = 15L
    const val LEFT_MIN = 1L
    private const val RETRY_MIN = 1L

    fun target(wake: Instant, lead: Int): Instant = wake.minus(Duration.ofMinutes(lead.toLong()))

    fun askAt(target: Instant): Instant = target.minus(Duration.ofMinutes(ASK_BEFORE_MIN))

    /** 夜が終わる時刻。これより後は何も出さない。 */
    fun end(wake: Instant): Instant = wake.minus(Duration.ofMinutes(END_BEFORE_MIN))

    fun active(now: Instant, wake: Instant, target: Instant, state: NightRecord): Boolean =
        now < end(wake) && (now >= askAt(target) || state.started)

    /** 次に終わりの声かけをする時刻。 */
    fun stopAt(state: NightRecord, target: Instant): Instant {
        state.quitAt?.let { return if (state.released) it else it.plus(Duration.ofMinutes(QUIT_GRACE_MIN)) }
        return state.snoozeUntil ?: state.stopPlan ?: target
    }

    /**
     * いま何を出すか。[inUse] は画面が点いていてロックを解除している状態。
     * 使っていない間は何も出さず、次に使い始めたときに決める。
     */
    fun decide(
        now: Instant, wake: Instant, target: Instant, state: NightRecord,
        enabled: Boolean, inUse: Boolean, inCall: Boolean, ringing: Boolean
    ): NightDecision {
        fun none(next: Instant?, updated: NightRecord = state) = NightDecision(NightAction.NONE, next, updated)
        if (!enabled || ringing) return none(null)
        if (!active(now, wake, target, state)) return none(askAt(target).takeIf { now < it })
        if (!inUse) return none(null, if (state.quitAt != null) state.copy(released = true) else state)
        val stopAt = stopAt(state, target)
        val action = when {
            !state.started && now < target -> NightAction.ASK
            now >= stopAt -> NightAction.STOP
            // 決めた時刻が夜の終わりより後なら、声をかけずに夜を終える。
            else -> return none(minOf(stopAt, end(wake)))
        }
        val retry = now.plus(Duration.ofMinutes(RETRY_MIN))
        return if (inCall) none(retry) else NightDecision(action, retry, state)
    }

    fun asked(state: NightRecord) = state.copy(asked = true)

    fun planned(state: NightRecord, stop: Instant) = state.copy(asked = true, stopPlan = stop)

    /** 終わりの声かけを出した。選ぶまでは、次の予定を持たない。 */
    fun stopShown(state: NightRecord) =
        state.copy(extensions = state.extensions ?: 0, snoozeUntil = null, quitAt = null, released = false)

    fun quit(state: NightRecord, now: Instant) =
        state.copy(asked = true, stopPressed = state.stopPressed ?: now, quitAt = now, released = false, snoozeUntil = null)

    fun extend(state: NightRecord, now: Instant) = state.copy(
        extensions = (state.extensions ?: 0) + 1, snoozeUntil = now.plus(Duration.ofMinutes(EXTEND_MIN))
    )

    /**
     * 押し間違いの取り消し。その回の「これから寝ます」が書き換えた項目だけを、押す前の [before] に戻す。
     * 前に一度きちんと押していた夜は、最初に押した時刻が残る。
     */
    fun undoQuit(state: NightRecord, before: NightRecord) = state.copy(
        stopPressed = before.stopPressed, quitAt = before.quitAt, released = before.released,
        snoozeUntil = before.snoozeUntil, asked = before.asked, stopPlan = before.stopPlan
    )

    /** 終わりの声かけを通知で出した。回数は増やさず、15分は重ねない。 */
    fun extendQuietly(state: NightRecord, now: Instant) =
        stopShown(state).copy(snoozeUntil = now.plus(Duration.ofMinutes(EXTEND_MIN)))

    /** 終わりの声かけを選ばずに離れた。1分後にまだ使っていれば、もう一度出す。 */
    fun left(state: NightRecord, now: Instant) = state.copy(snoozeUntil = now.plus(Duration.ofMinutes(LEFT_MIN)))
}

/** 決める画面の計算。 */
internal object NightForecast {
    const val MAX_FREE_MIN = 240
    const val STEP_MIN = 15

    data class Result(val stop: Instant, val asleep: Instant, val sleepMin: Long, val untilWakeMin: Long)

    /** 5分単位に切り捨てた今。 */
    fun base(now: Instant): Instant = Instant.ofEpochSecond(Math.floorDiv(now.epochSecond, 300L) * 300L)

    /** つまみの初期値：目標の時刻までの長さを15分単位に切り捨てる。睡眠が負にならない範囲に収める。 */
    fun initialFree(now: Instant, wake: Instant, target: Instant, prep: Int): Int {
        fun floorStep(min: Long) = (min.coerceIn(0L, MAX_FREE_MIN.toLong()) / STEP_MIN * STEP_MIN).toInt()
        // 画面に出す時刻と同じ「今」から数える。数秒の端数で、目標より15分早い初期値にしないため。
        val wanted = floorStep(Duration.between(base(now), target).toMinutes())
        return minOf(wanted, floorStep(Duration.between(base(now), wake).toMinutes() - prep))
    }

    fun forecast(now: Instant, wake: Instant, free: Int, prep: Int): Result {
        val from = base(now)
        val stop = from.plus(free.toLong(), ChronoUnit.MINUTES)
        val asleep = stop.plus(prep.toLong(), ChronoUnit.MINUTES)
        return Result(
            stop, asleep, Duration.between(asleep, wake).toMinutes().coerceAtLeast(0),
            Duration.between(from, wake).toMinutes().coerceAtLeast(0)
        )
    }

    /** 「8時間30分」「7時間」「45分」。 */
    fun duration(minutes: Long): String {
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0L -> "${rest}分"
            rest == 0L -> "${hours}時間"
            else -> "${hours}時間${rest}分"
        }
    }
}

/** 寝る準備と寝つきの時間（分）。 */
internal object PrepTime {
    const val DEFAULT = 30
    const val NEEDED = 7
    const val WINDOW = 14
    const val MANUAL_MIN = 15
    const val MANUAL_MAX = 120
    const val MANUAL_STEP = 15

    /**
     * 「これから寝ます」を押した夜の、スマホを置いてから眠るまで（分）。古い順。
     * [phoneDown] は起床の日付ごとのスマホを置いた時刻。
     */
    fun samples(nights: Collection<NightRecord>, phoneDown: Map<LocalDate, Instant>): List<Long> =
        nights.sortedBy { it.date }.mapNotNull { night ->
            if (night.stopPressed == null) return@mapNotNull null
            val down = phoneDown[night.date] ?: return@mapNotNull null
            val asleep = night.asleepAt ?: return@mapNotNull null
            Duration.between(down, asleep).toMinutes()
        }

    /** 7晩分たまったら直近14晩の中央値（5分単位、10〜120分）。それまでは30分。 */
    fun auto(samples: List<Long>): Int {
        if (samples.size < NEEDED) return DEFAULT
        return ((median(samples.takeLast(WINDOW)) / 5.0).roundToLong() * 5).toInt().coerceIn(10, MANUAL_MAX)
    }

    /** 手動の15分刻み。[direction] は -1 か 1。刻みに合わない値（自動の値）からは、次の刻みへ進む。 */
    fun step(current: Int, direction: Int): Int {
        val next = if (direction > 0) (current / MANUAL_STEP + 1) * MANUAL_STEP
        else (current + MANUAL_STEP - 1) / MANUAL_STEP * MANUAL_STEP - MANUAL_STEP
        return next.coerceIn(MANUAL_MIN, MANUAL_MAX)
    }
}

internal fun median(values: List<Long>): Double {
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
}

/** Sleep API の「眠っている」らしさ（約10分おき）。 */
internal data class SleepGuess(val time: Instant, val confidence: Int)

/** 眠った時刻の推定と、本人の答えによる補正。 */
internal object SleepOnset {
    const val CONFIDENCE = 75
    const val ANSWERS_NEEDED = 3
    const val WINDOW = 14

    /**
     * 補正する前の推定。眠りの区間の始まりがスマホを置いた時刻以降ならそれ。なければ（始まりのあとにスマホを
     * 使っていた場合を含む）、置いたあとで確信度75以上が2回続いた最初の回。起床より後は使わない。
     */
    fun raw(phoneDown: Instant, wake: Instant, segmentStarts: List<Instant>, guesses: List<SleepGuess>): Instant? {
        segmentStarts.filter { it >= phoneDown && it < wake }.minOrNull()?.let { return it }
        val after = guesses.filter { it.time > phoneDown && it.time < wake }.sortedBy { it.time }
        return after.zipWithNext()
            .firstOrNull { (a, b) -> a.confidence >= CONFIDENCE && b.confidence >= CONFIDENCE }?.first?.time
    }

    /**
     * 直近14回の「答え − 推定」の中央値。答え（はい・いいえ）が3回未満なら0。「はい」は表示した時刻、「いいえ」は
     * 直した時刻を答えとする（「はい」を0分と数えると、合っている補正が打ち消されるため）。
     * [nights] は、いま推定する夜より前のもの。
     */
    fun correction(nights: Collection<NightRecord>): Duration {
        val errors = nights.sortedBy { it.date }.mapNotNull { night ->
            val estimate = night.estimate ?: return@mapNotNull null
            if (night.asleepSource != AsleepSource.CONFIRMED && night.asleepSource != AsleepSource.CORRECTED) return@mapNotNull null
            night.asleepAt?.let { Duration.between(estimate, it).seconds }
        }
        if (errors.size < ANSWERS_NEEDED) return Duration.ZERO
        return Duration.ofSeconds(median(errors.takeLast(WINDOW)).roundToLong())
    }

    fun roundToFive(time: Instant): Instant = Instant.ofEpochSecond(Math.floorDiv(time.epochSecond + 150, 300L) * 300L)

    /** 補正を足し、スマホを置いた時刻より前にも、起床の1時間前より後にもしない。5分単位。 */
    fun corrected(raw: Instant, correction: Duration, phoneDown: Instant, wake: Instant): Instant {
        val latest = wake.minus(Duration.ofHours(1))
        var result = roundToFive(maxOf(minOf(raw.plus(correction), latest), phoneDown))
        if (result > latest) result = result.minusSeconds(300)
        if (result < phoneDown) result = result.plusSeconds(300)
        return result
    }
}

/**
 * 朝の1問。[estimate] は表示する推定（補正後。null なら時刻を選ぶ）、[raw] は補正する前の推定。
 * [initial] は、時刻を選ぶときの最初の値。
 */
data class SleepQuestion(
    val date: LocalDate,
    val phoneDown: Instant,
    val raw: Instant?,
    val estimate: Instant?,
    val initial: Instant,
    val earliest: Instant,
    val latest: Instant
) {
    fun step(current: Instant, direction: Int): Instant =
        current.plus(direction * 15L, ChronoUnit.MINUTES).coerceIn(earliest, latest)

    companion object {
        fun of(date: LocalDate, phoneDown: Instant, wake: Instant, raw: Instant?, correction: Duration, prep: Int): SleepQuestion {
            val estimate = raw?.let { SleepOnset.corrected(it, correction, phoneDown, wake) }
            val earliest = phoneDown.minus(Duration.ofHours(3))
            val latest = maxOf(wake, earliest)
            val initial = estimate
                ?: SleepOnset.roundToFive(phoneDown.plus(prep.toLong(), ChronoUnit.MINUTES)).coerceIn(earliest, latest)
            return SleepQuestion(date, phoneDown, raw, estimate, initial, earliest, latest)
        }
    }
}

sealed interface SleepAnswer {
    data object Yes : SleepAnswer
    /** 「いいえ」で直した、または推定がなく本人が選んだ時刻。 */
    data class At(val time: Instant) : SleepAnswer
    data object Unknown : SleepAnswer
}

internal object SleepAnswers {
    /** 本人の答えを記録する。あとからの答えは、推定のままにした値を置き換える。 */
    fun apply(night: NightRecord, question: SleepQuestion, answer: SleepAnswer): NightRecord {
        val answered = night.copy(answered = true, estimate = question.raw)
        return when (answer) {
            SleepAnswer.Yes -> answered.copy(asleepAt = question.estimate, asleepSource = AsleepSource.CONFIRMED)
            is SleepAnswer.At -> answered.copy(
                asleepAt = answer.time,
                asleepSource = if (question.estimate == null) AsleepSource.MANUAL else AsleepSource.CORRECTED
            )
            SleepAnswer.Unknown -> estimated(answered, question)
        }
    }

    /** 本人の答えがない夜は、推定をその日の値にする。本人が答えた値は変えない。 */
    fun estimated(night: NightRecord, question: SleepQuestion): NightRecord {
        if (night.asleepSource != null && night.asleepSource != AsleepSource.ESTIMATED) return night
        if (question.estimate == null) return night
        return night.copy(estimate = question.raw, asleepAt = question.estimate, asleepSource = AsleepSource.ESTIMATED)
    }
}
