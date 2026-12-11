package com.wakesteps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import java.time.LocalDate
import java.time.LocalTime

/**
 * 声かけの文面と判断。文面は穏やかに統一し、AIには生成させない。
 * 夜は「早く寝なきゃ」と焦らせない（眠ろうと努力するほど眠れなくなるため）。
 */
enum class BedtimeState { NORMAL, FAILED_TODAY, PROTECTED_TODAY, MILESTONE, PROPOSAL, PAUSE, SILENT }

object Coach {
    private val milestones = setOf(3, 7, 14, 21, 30, 50, 100, 150, 200, 365)

    /** [days] は古い順で最後が今日。今日の判定が終わった夜に呼ぶ。 */
    fun bedtimeState(days: List<DayStatus>, streak: Int, hasProposal: Boolean, paused: Boolean): BedtimeState {
        val lastThree = days.takeLast(3)
        if (lastThree.size == 3 && lastThree.all { it == DayStatus.FAILURE }) {
            return if (paused) BedtimeState.SILENT else BedtimeState.PAUSE
        }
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
    fun bedtimeText(state: BedtimeState, date: LocalDate, wake: LocalTime, streak: Int): Pair<String, String>? {
        val time = "%d:%02d".format(wake.hour, wake.minute)
        val options = when (state) {
            BedtimeState.SILENT -> return null
            BedtimeState.PAUSE -> return "しばらくお知らせをお休みします" to
                "戻りたくなったら、いつでも朝のアラームから再開できます。"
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

    fun wakeText(outdoorMin: Int) =
        "おはよう！外の光を浴びに行こう" to "外を $outdoorMin 分歩けば、今日の目標達成です。"

    fun nudgeText(outdoorMin: Int) =
        "外の光を浴びに行こう" to "外を $outdoorMin 分歩くと、体内時計がリセットされます。"

    fun outdoorText(success: Boolean, comeback: Boolean, streak: Int): Pair<String, String> = when {
        success && comeback -> "取り戻した！" to "昨日の分まで、今日の光でリセット。連続 $streak 日。"
        success -> "光を浴びた！今日の目標達成" to "連続 $streak 日。いい一日を。"
        else -> "外を歩けた！" to "正午までの散歩で、今日は保護の日になります。"
    }

    /** 外歩きの判定窓（起床から60分）が過ぎたときの一言。正午まで取り返せることを伝える。 */
    fun missedText(streak: Int, protections: Int, outdoorMin: Int): Pair<String, String> =
        if (streak > 0 && protections > 0) {
            "まだ間に合う" to "正午までに外を $outdoorMin 分歩けば、連続 $streak 日を守れます。"
        } else {
            "まだ間に合う" to "正午までに外を歩くと、体内時計が整います。"
        }

    /** 予定時刻から30分を過ぎてもまだ起きていないときのアラーム通知の文面。 */
    fun lateText(remaining: Int) =
        "まだ間に合う" to "今起きれば、朝の光は浴びられる。あと $remaining 歩。"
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
