package com.wakesteps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 声かけの文面と判断。文面は穏やかに統一し、AIには生成させない。
 * 夜は「早く寝なきゃ」と焦らせない（眠ろうと努力するほど眠れなくなるため）。
 */
enum class BedtimeState { NORMAL, FAILED_TODAY, PROTECTED_TODAY, MILESTONE, PROPOSAL }

object Coach {
    private val milestones = setOf(3, 7, 14, 21, 30, 50, 100, 150, 200, 365)

    /** [days] は古い順で最後が今日。今日の判定が終わった夜に呼ぶ。 */
    fun bedtimeState(days: List<DayStatus>, streak: Int, hasProposal: Boolean): BedtimeState {
        return when (days.lastOrNull()) {
            DayStatus.FAILURE -> BedtimeState.FAILED_TODAY
            DayStatus.PROTECTED -> BedtimeState.PROTECTED_TODAY
            else -> when {
                streak + 1 in milestones -> BedtimeState.MILESTONE
                hasProposal -> BedtimeState.PROPOSAL
                else -> BedtimeState.NORMAL
            }
        }
    }

    /** 同じ状況が続いても7日以内に同じ文面が重ならないよう、日付で回す。 */
    fun bedtimeText(state: BedtimeState, date: LocalDate, wake: LocalTime, streak: Int): Pair<String, String> {
        val time = "%d:%02d".format(wake.hour, wake.minute)
        val options = when (state) {
            BedtimeState.NORMAL -> listOf(
                "明日は $time" to "そろそろ画面を閉じて、ゆっくりしよう。",
                "今日もおつかれさま" to "明日の $time に向けて、灯りを少し落としてみよう。",
                "明日は $time" to "眠くなったら布団へ。それで十分。",
                "ひと息つこう" to "温かい飲み物やストレッチで、体をゆるめる時間に。",
                "明日の朝は $time" to "起きたら外の光を浴びに行こう。今夜はのんびりで大丈夫。",
                "夜の時間です" to "スマホを置いて、明日の自分にバトンを渡そう。",
                "明日は $time" to "部屋を暗めにすると、自然と眠気がやってきます。"
            )
            BedtimeState.FAILED_TODAY -> listOf(
                "今夜はのんびりで大丈夫" to "眠くなったら布団へ。明日もいつもの $time で。",
                "今日もおつかれさま" to "明日の朝 $time、また外の光を浴びに行こう。",
                "肩の力を抜いて" to "眠気は自然にやってきます。明日はいつもの時刻で大丈夫。"
            )
            BedtimeState.PROTECTED_TODAY -> listOf(
                "連続 $streak 日は守られています" to "明日の $time でまたつなごう。",
                "散歩で連続をつなげました" to "明日はいつもの $time に。今夜はゆっくり。",
                "ちゃんと取り返せた日" to "明日の朝 $time、外の光を浴びに行こう。"
            )
            BedtimeState.MILESTONE -> listOf(
                "明日で連続 ${streak + 1} 日" to "いつもの $time に起きれば達成です。",
                "あと1日で ${streak + 1} 日連続" to "眠くなったら布団へ。明日は $time。",
                "${streak + 1} 日連続まであと少し" to "明日の朝 $time、外の光が待っています。"
            )
            BedtimeState.PROPOSAL -> listOf(
                "設定の提案が届いています" to "アプリで内容を確認できます。明日は $time。",
                "AIから提案があります" to "今週の記録をもとにした提案です。明日は $time。",
                "提案を確認してみよう" to "承認するかは、あなたが決められます。明日は $time。"
            )
        }
        return options[(date.toEpochDay() % options.size).toInt()]
    }

    fun nudgeText(outdoorMin: Int) =
        "外の光を浴びに行こう" to "外を $outdoorMin 分歩くと、体内時計がリセットされます。"

    /** [protectedDay] は、成功しなかった日に、散歩で連続が保護されるか。 */
    fun outdoorText(success: Boolean, comeback: Boolean, streak: Int, protectedDay: Boolean): Pair<String, String> = when {
        success && comeback -> "取り戻した！" to "昨日の分まで、今日の光でリセット。連続 $streak 日。"
        success -> "光を浴びた！今日の目標達成" to "連続 $streak 日。いい一日を。"
        protectedDay -> "外を歩けた！" to "正午までの散歩で、今日は保護の日になります。"
        else -> "外を歩けた！" to "朝の光で体内時計が整います。今日は連続には数えません。"
    }

    /** 達成にならなかった朝のカード。何が起きたかと達成の条件を、事実だけで伝える。 */
    fun missTitle(record: DayRecord) = if (record.recoveryWalk == true) "今朝は外を歩けた" else "今朝の記録"

    internal fun missText(reason: MissReason, record: DayRecord, target: Int, zone: ZoneId): String = when (reason) {
        MissReason.SHORT_WALK -> "外歩きは ${record.outdoorMinutes ?: 0}分。達成の条件は${target}分です。"
        MissReason.LATE_WALK -> {
            val reached = record.outdoorReachedAt?.atZone(zone)?.toLocalTime()?.let(WidgetRules::clock) ?: "—"
            val scheduled = record.scheduledWake?.let(WidgetRules::clock) ?: "—"
            "外歩きが目標に届いたのは $reached。達成の条件は、予定の $scheduled から${SUCCESS_WINDOW_MIN}分以内です。"
        }
    }

    /** 朝のTODOの上に出す、達成の締め切り。 */
    fun deadlineText(time: LocalTime) = "${WidgetRules.clock(time)} までに歩き終えると達成"

    /** 達成の締め切り（予定時刻から90分）が過ぎたときの一言。正午まで取り返せることを伝える。 */
    fun missedText(streak: Int, protections: Int, outdoorMin: Int): Pair<String, String> =
        if (streak > 0 && protections > 0) {
            "まだ間に合う" to "正午までに外を $outdoorMin 分歩けば、連続 $streak 日を守れます。"
        } else {
            LATE_TITLE to "正午までに外を歩くと、体内時計が整います。"
        }

    /**
     * 二度寝の優しい確認（第1段階）。直近3回を避けてランダムに選ぶ。絵文字は使わない。
     * 本人の自律を支える言い方で、理由（光・動き）を一言添える。
     */
    val gentleChecks = listOf(
        "起きてる？" to "朝の光を浴びると、頭が少しずつ冴えてきます。",
        "まだ眠い時間帯" to "起きてすぐの眠気は自然なこと。外の光が助けになります。",
        "ゆっくり動きだす朝" to "少し歩くだけでも、体が目覚めてきます。",
        "外の光まで、あと少し" to "光を浴びると、体内時計が朝に切り替わります。",
        "ひと呼吸のあとに" to "立ち上がると、眠気が少しほどけます。"
    )
    fun gentleFact(minutes: Long) = "${minutes}分動きがないとアラームが鳴ります"
    const val GENTLE_BUTTON = "起きてる"
    /** 起床から30分は「起きてる」では止まらない。歩くか、玄関のコードを読むと止まる。 */
    const val GENTLE_SCAN_BUTTON = "玄関のコードを読む"
    const val GENTLE_STRICT_HINT = "歩くか、玄関のコードを読むと止まります。"

    /** 起床アラームの画面（コードが主、歩数は代わり）。 */
    const val ALARM_SCAN_TITLE = "歩くと静かになります"
    const val ALARM_SCAN_HINT = "まずはカーテンを開けて、支度を始めよう。\n玄関のコードを読むと終わります。"
    /** 支度で静かになっている間の一言と、また鳴る1分前の知らせ。 */
    const val PREPARING = "動いている間は鳴りません"
    const val SOON_TITLE = "1分後に鳴ります"
    const val SOON_TEXT = "少し歩くと延びます。"
    const val SILENCE = "音を止める"
    /** 鳴り始めから30分を過ぎたあと。軽い動きやボタンでは止まらない。 */
    const val OVERDUE_TITLE = "玄関のコードを読むと終わります"
    const val OVERDUE_HINT = "3分続けて歩いている間も静かになります。"
    const val SOFTEN = "1分だけ音を小さくする"
    const val OVERDUE_NOTE = "支度の30分が過ぎたので、音は止まりません"
    const val ALARM_WRONG_CODE = "このコードではないようです。玄関のコードを映してみよう。"
    const val ALARM_NO_CAMERA = "カメラを使えません。「コードを読めないとき」から続けられます。"
    const val ALARM_ALLOW_CAMERA = "カメラを許可する"
    const val ALARM_FALLBACK_BUTTON = "コードを読めないとき"
    fun alarmFallbackHint(minutes: Int) = "${minutes}分続けて歩くと終わります。"
    const val ALARM_NO_CODE = "玄関のコードは設定で登録できます。それまでは3分続けて歩くと終わります。"
    /** アラームが終わるまで変えられない設定。 */
    const val ENTRANCE_LOCKED = "今朝のアラームが終わるまで、登録は変えられません。"
    const val ALARM_LOCKED = "今朝のアラームが終わるまで、オフにはできません。玄関のコードを読むと終わります。"
    const val REST_BUTTON = "今日は休む"
    const val REST_HOLD = "10秒押し続けると、今日は休みます。休む日も、体を整える一部です。"
    fun restLeft(count: Int) = "今週あと${count}回"
    const val REST_USED_UP = "今週の休みは使い終わりました"

    /** 正午以降の自己申告。 */
    const val SLEPT_TITLE = "今朝は、もう一度寝ましたか？"
    const val SLEPT_BODY = "答えは記録にだけ使います。"
    const val SLEPT_YES = "はい"
    const val SLEPT_NO = "いいえ"

    /** 夜の声かけ。終わりの声かけは、時刻や回数を出さない。 */
    const val NIGHT_ASK_QUESTION = "今夜は、あとどのくらい自由に過ごす？"
    const val NIGHT_STOP_QUESTION = "ここで終わりにする？"
    const val NIGHT_QUIT = "これから寝ます"
    const val NIGHT_EXTEND = "15分後にまた教えて"
    const val NIGHT_GOODNIGHT = "おやすみなさい"
    const val NIGHT_STOP_NOTE = "寝るなら、スマホを置いてから眠るまでの時間を記録します。"
    const val NIGHT_GOODNIGHT_AUTO = "このまま画面を消してください。あとは自動で記録します。"
    const val NIGHT_GOODNIGHT_AGAIN = "まだ使っていたら、もう一度声をかけます。"
    const val NIGHT_UNDO = "押し間違えた"
    const val PREP_PURPOSE = "スマホを置いてから眠るまでの時間。7晩分たまると、あなたに合わせた長さになります。"
    const val NIGHT_RESIDENT_TITLE = "夜の声かけ"
    const val NIGHT_RESIDENT_BODY = "終わりの時刻に、画面で声をかけます。"

    /** 朝の1問：眠った時刻。 */
    fun sleepEstimate(down: String, asleep: String) = "$down にスマホを置いて、$asleep ごろに眠ったようです。合っていますか？"
    fun sleepAsk(down: String) = "$down にスマホを置いたようです。何時ごろに眠りましたか？"
    const val SLEEP_DECIDE = "決定"
    const val SLEEP_UNKNOWN = "分からない"

    /** 前もって、次の起床を1回だけ鳴らさない。 */
    private fun skipDay(date: LocalDate, today: LocalDate): String {
        val label = WidgetRules.dayLabel(date)
        return when (date) {
            today -> "今日（$label）"
            today.plusDays(1) -> "明日（$label）"
            else -> "${date.monthValue}/${date.dayOfMonth}（$label）"
        }
    }
    fun skipButton(date: LocalDate, today: LocalDate) = "${skipDay(date, today)}だけ鳴らさない"
    fun skipTitle(date: LocalDate, today: LocalDate) = "${skipDay(date, today)}のアラームは鳴りません"
    const val SKIP_NOTE = "連続日数はそのままです"
    const val SKIP_UNDO = "やっぱり鳴らす"
    fun skipUndone(date: LocalDate, today: LocalDate) = "${skipDay(date, today)}のアラームを鳴らします。"

    /** 起床時刻を自動で早めたときの通知。[skipped] は、明日を鳴らさないと決めているか。 */
    fun advancedText(time: LocalTime, skipped: Boolean = false): Pair<String, String> =
        "${if (skipped) "次から" else "明日"}の起床は ${"%d:%02d".format(time.hour, time.minute)}" to "最近の睡眠と起床が安定していたので、15分だけ早めました。設定で戻せます。"

    /** 起床を早める変更のそばに添える、睡眠の余裕についての一言。 */
    const val SHORT_SLEEP_CAUTION = "寝る前のスマホから起床までが7時間に届かない日が多めです。起床を早めると、さらに短くなります。"

    /** 朝の間、静かに出し続ける常駐通知。題は次の1手、本文は外歩きの進み。 */
    fun residentText(next: MorningStep, minutes: Int, target: Int) = stepTitle(next) to "外歩き $minutes / ${target}分"

    /** 朝のTODOの手順。題・補助文・短いラベル・「次は」。 */
    fun stepTitle(step: MorningStep) = when (step) {
        MorningStep.CURTAIN -> "カーテンを開ける"
        MorningStep.FACE -> "顔を洗う"
        MorningStep.CLOTHES -> "着替える"
        MorningStep.ENTRANCE -> "玄関のコードを読む"
        MorningStep.OUTSIDE -> MORNING_HEADLINE
    }

    fun stepHint(step: MorningStep) = when (step) {
        MorningStep.CURTAIN -> "部屋が明るくなると自動でチェック"
        MorningStep.FACE -> "鏡に映った顔でチェック。画像は保存しません"
        MorningStep.CLOTHES -> ""
        MorningStep.ENTRANCE -> "読むとアラームが終わります。そのまま外へ"
        MorningStep.OUTSIDE -> "外を歩くと自動でチェック"
    }

    fun stepLabel(step: MorningStep) = when (step) {
        MorningStep.CURTAIN -> "カーテン"
        MorningStep.FACE -> "洗顔"
        MorningStep.CLOTHES -> "着替え"
        MorningStep.ENTRANCE -> "玄関"
        MorningStep.OUTSIDE -> "外へ"
    }

    const val GREETING = "おはよう"
    const val CAMERA_BUTTON = "カメラを開く"
    const val CAMERA_GUIDE = "外カメラを鏡に向けて、少し斜めから顔を映そう"
    const val CLOTHES_BUTTON = "着替えた"
    const val CLOSE = "閉じる"
    const val BRIGHTNESS = "今の明るさ"

    /** ウィジェット（朝）の見出し。 */
    const val MORNING_HEADLINE = "外の光まで、あと少し"

    /** 達成の時間を過ぎてもまだ起きていないときの文面。達成に間に合うとは書かず、今からできることを伝える。 */
    const val LATE_TITLE = "今からでも、朝の光を"
    const val LATE_BODY = "達成の時間は過ぎました。正午までに外を歩くと、体内時計が整います。"

    /** 上の文面を使うアラーム通知。 */
    fun lateText(remaining: Int?) = LATE_TITLE to if (remaining == null) LATE_BODY else "$LATE_BODY アラームは、あと${remaining}分続けて歩くと終わります。"
}

private const val COACH_CHANNEL = "coach"

internal fun notifyCoach(context: Context, id: Int, text: Pair<String, String>) {
    if (!canNotify(context)) return
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(COACH_CHANNEL, "声かけ", NotificationManager.IMPORTANCE_DEFAULT)
    )
    manager.notify(id, Notification.Builder(context, COACH_CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(text.first)
        .setContentText(text.second)
        .setStyle(Notification.BigTextStyle().bigText(text.second))
        .setContentIntent(openApp(context))
        .setAutoCancel(true)
        .build())
}

internal const val BEDTIME_NOTIFICATION = 3
internal const val COACH_NOTIFICATION = 4
internal const val SLEPT_NOTIFICATION = 10
internal const val ADVANCE_NOTIFICATION = 11

/** 正午以降の自己申告。はい・いいえをこの通知から答えられる。 */
/** [date] は尋ねている日。夜中を過ぎてから答えても、その日の記録に書くため、通知に持たせる。 */
internal fun notifySleptAgain(context: Context, date: java.time.LocalDate) {
    if (!canNotify(context)) return
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(COACH_CHANNEL, "声かけ", NotificationManager.IMPORTANCE_DEFAULT))
    fun answer(label: String, action: String, code: Int) = Notification.Action.Builder(
        null, label, android.app.PendingIntent.getBroadcast(
            context, code, android.content.Intent(context, AlarmReceiver::class.java).setAction(action).putExtra(SLEPT_DATE, date.toString()),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
    ).build()
    manager.notify(SLEPT_NOTIFICATION, Notification.Builder(context, COACH_CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(Coach.SLEPT_TITLE)
        .setContentText(Coach.SLEPT_BODY)
        .setContentIntent(openApp(context))
        .addAction(answer(Coach.SLEPT_YES, ACTION_SLEPT_YES, 20))
        .addAction(answer(Coach.SLEPT_NO, ACTION_SLEPT_NO, 21))
        .setAutoCancel(true)
        .build())
}
